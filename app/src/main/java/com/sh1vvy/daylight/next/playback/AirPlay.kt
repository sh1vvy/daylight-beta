// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.playback

import android.content.Context
import android.database.ContentObserver
import android.media.AudioManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.sh1vvy.daylight.airplay.AirPlayCredentials
import com.sh1vvy.daylight.airplay.AirPlayNeedsPin
import com.sh1vvy.daylight.airplay.AirPlaySession
import com.sh1vvy.daylight.airplay.PcmRing
import com.sh1vvy.daylight.airplay.SenderInfo
import java.net.Inet4Address
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** An AirPlay receiver on the network. */
data class AirPlayDevice(val id: String, val name: String, val host: String, val port: Int, val model: String) {
  val kind: Kind
    get() =
      when {
        model.startsWith("AppleTV") -> Kind.TV
        model.startsWith("AudioAccessory") -> Kind.SPEAKER
        model.startsWith("Mac") -> Kind.COMPUTER
        else -> Kind.SPEAKER
      }

  enum class Kind { SPEAKER, TV, COMPUTER }
}

/** Where AirPlay is, as the output chip and picker show it. */
sealed interface AirPlayState {
  data object Off : AirPlayState
  data class Connecting(val device: AirPlayDevice) : AirPlayState
  /** The receiver shows a code; the person types it here. */
  data class NeedsCode(val device: AirPlayDevice, val wrong: Boolean = false) : AirPlayState
  data class On(val device: AirPlayDevice) : AirPlayState
  data class Failed(val device: AirPlayDevice, val reason: String) : AirPlayState
}

/**
 * AirPlay for the whole app: finds receivers, pairs (a code the first time, if the receiver
 * asks), and moves the phone's audio to one and back. The listening service hands over its
 * player and sink; the UI only reads [state] and [devices] and calls [connect]/[disconnect].
 */
@OptIn(UnstableApi::class)
object AirPlay {
  private const val TAG = "AirPlay"
  private val main = Handler(Looper.getMainLooper())
  private val network = Executors.newSingleThreadExecutor { Thread(it, "airplay-connect").apply { isDaemon = true } }

  private val _devices = MutableStateFlow<List<AirPlayDevice>>(emptyList())
  val devices: StateFlow<List<AirPlayDevice>> = _devices.asStateFlow()
  private val _state = MutableStateFlow<AirPlayState>(AirPlayState.Off)
  val state: StateFlow<AirPlayState> = _state.asStateFlow()

  private var player: ExoPlayer? = null
  private var sink: AirPlaySink? = null
  private var context: Context? = null
  @Volatile private var link: AirPlayLink? = null
  @Volatile private var pending: Pair<AirPlayDevice, AirPlaySession.PendingPairing>? = null
  private var volumeObserver: ContentObserver? = null

  /** Called by the listening service once its player exists. */
  internal fun bind(context: Context, player: ExoPlayer, sink: AirPlaySink) {
    this.context = context.applicationContext
    this.player = player
    this.sink = sink
    player.addListener(nowPlaying)
  }

  internal fun unbind() {
    disconnect()
    player?.removeListener(nowPlaying)
    player = null
    sink = null
  }

  fun connect(device: AirPlayDevice) {
    val context = context ?: return
    if ((state.value as? AirPlayState.On)?.device == device) return
    _state.value = AirPlayState.Connecting(device)
    network.execute { open(context, device) }
  }

  /** The code the receiver is showing. */
  fun submitCode(code: String) {
    val context = context ?: return
    val (device, pairing) = pending ?: return
    pending = null
    _state.value = AirPlayState.Connecting(device)
    network.execute {
      val credentials =
        runCatching { AirPlaySession.finishPairing(pairing, code, senderName(context)) }
          .onFailure { Log.w(TAG, "pairing failed", it) }
          .getOrNull()
      if (credentials == null) {
        // Ask for a fresh code; the old one is spent.
        askForCode(device, wrong = true)
        return@execute
      }
      prefs(context).edit().putString("credentials:${device.id}", credentials.encode()).apply()
      open(context, device)
    }
  }

  fun cancelCode() {
    pending?.second?.close()
    pending = null
    _state.value = AirPlayState.Off
  }

  /** Back to the phone. */
  fun disconnect() {
    pending?.second?.close()
    pending = null
    val old = link
    link = null
    main.post {
      reflush()
      sink?.requested = null
      stopVolume()
      player?.setWakeMode(androidx.media3.common.C.WAKE_MODE_NONE)
    }
    if (old != null) network.execute { runCatching { old.session.close() } }
    _state.value = AirPlayState.Off
  }

  private fun open(context: Context, device: AirPlayDevice) {
    val stored = prefs(context).getString("credentials:${device.id}", null)?.let(AirPlayCredentials::decode)
    val ring = PcmRing(AirPlaySession.RATE * 4)
    val session =
      try {
        AirPlaySession.open(device.host, device.port, stored, sender(context), ring) { Log.d(TAG, it) }
      } catch (e: AirPlayNeedsPin) {
        Log.i(TAG, "${device.name}: ${e.message}")
        if (stored != null) prefs(context).edit().remove("credentials:${device.id}").apply()
        askForCode(device, wrong = false)
        return
      } catch (e: Exception) {
        Log.w(TAG, "couldn't reach ${device.name}", e)
        _state.value = AirPlayState.Failed(device, "Couldn't reach ${device.name}")
        return
      }
    // Only the latest request wins: if the person moved on while this connected, let it go.
    if ((state.value as? AirPlayState.Connecting)?.device != device) {
      session.close()
      return
    }
    val previous = link
    val next = AirPlayLink(session, ring)
    link = next
    session.onLost = {
      main.post {
        if (link === next) {
          Log.w(TAG, "${device.name} went away")
          disconnect()
          _state.value = AirPlayState.Failed(device, "Lost ${device.name}")
        }
      }
    }
    session.onRemote = { command ->
      main.post {
        val player = player ?: return@post
        if (link !== next) return@post
        when (command) {
          com.sh1vvy.daylight.airplay.RemoteCommand.Play -> player.play()
          com.sh1vvy.daylight.airplay.RemoteCommand.Pause -> player.pause()
          com.sh1vvy.daylight.airplay.RemoteCommand.TogglePlayPause -> if (player.isPlaying) player.pause() else player.play()
          com.sh1vvy.daylight.airplay.RemoteCommand.Next -> player.seekToNext()
          com.sh1vvy.daylight.airplay.RemoteCommand.Previous -> player.seekToPrevious()
        }
      }
    }
    session.setVolume(phoneVolume(context))
    main.post {
      reflush()
      sink?.requested = next
      startVolume(context, session)
      // No local audio keeps the phone awake now: hold the CPU and Wi-Fi while playing.
      player?.setWakeMode(androidx.media3.common.C.WAKE_MODE_NETWORK)
    }
    if (previous != null) runCatching { previous.session.close() }
    _state.value = AirPlayState.On(device)
    main.post { sendNowPlaying() }
  }

  // Now Playing on the receiver -------------------------------------------------------------
  // An Apple TV (or a Mac's menu bar) shows what's playing only if the sender says so: title,
  // artist and album, the cover, and where the progress bar stands.

  private val nowPlaying =
    object : Player.Listener {
      override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = sendSoon(everything = true)

      override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) = sendSoon(everything = true)

      override fun onIsPlayingChanged(isPlaying: Boolean) = sendSoon(everything = isPlaying)

      override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) = sendSoon(everything = false)

      override fun onPlaybackStateChanged(playbackState: Int) {
        if (playbackState == Player.STATE_READY) sendSoon(everything = false)
      }
    }

  @Volatile private var everything = false
  private var artwork: Pair<String, Pair<ByteArray, String>>? = null

  /**
   * Receivers only take these while audio is arriving, in this order: progress, then the
   * details, then the cover. The send waits two seconds after any change: the receiver plays a
   * buffer's length (1.5 s) behind what's sent, and only once that has settled does the player's
   * position match it.
   */
  private val send = Runnable {
    val session = link?.session ?: return@Runnable
    val player = player ?: return@Runnable
    val duration = player.duration.takeIf { it > 0 } ?: return@Runnable
    val position = player.currentPosition
    val measuredAt = System.currentTimeMillis()
    val playing = player.isPlaying
    val full = everything && playing
    if (full) everything = false
    val metadata = player.mediaMetadata
    val id = player.currentMediaItem?.mediaId.orEmpty()
    val title = metadata.title?.toString().orEmpty()
    val artist = metadata.artist?.toString().orEmpty()
    val album = metadata.albumTitle?.toString().orEmpty()
    val cover = metadata.artworkUri?.toString()
    network.execute {
      val image = cover?.let { url -> artwork?.takeIf { it.first == url }?.second ?: fetchArtwork(url)?.also { artwork = url to it } }
      val bounds =
        image?.let { (bytes, _) ->
          android.graphics.BitmapFactory.Options().apply {
            inJustDecodeBounds = true
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, this)
          }
        }
      if (link?.session !== session) return@execute
      // Apple TVs read this (the Media Remote channel); the DMAP below is for older receivers.
      session.publish(
        com.sh1vvy.daylight.airplay.NowPlaying(
          id = id.ifEmpty { "$title|$artist" },
          title = title,
          artist = artist,
          album = album,
          durationMs = duration,
          positionMs = position,
          measuredAtMs = measuredAt,
          playing = playing,
          artwork = image?.first,
          artworkType = image?.second ?: "image/jpeg",
          artworkWidth = bounds?.outWidth ?: 0,
          artworkHeight = bounds?.outHeight ?: 0,
        )
      )
      if (!playing) return@execute
      session.setProgress(position, duration)
      if (!full) return@execute
      session.setNowPlaying(title, artist, album, duration)
      image?.let { (bytes, type) -> session.setArtwork(bytes, type) }
    }
  }

  private fun sendSoon(everything: Boolean) {
    if (link == null) return
    if (everything) this.everything = true
    main.removeCallbacks(send)
    main.postDelayed(send, 2_000)
  }

  private fun sendNowPlaying() = sendSoon(everything = true)

  private fun fetchArtwork(url: String): Pair<ByteArray, String>? =
    runCatching {
        val connection = java.net.URL(com.sh1vvy.daylight.next.artworkAt(url, 600)).openConnection() as java.net.HttpURLConnection
        connection.connectTimeout = 5_000
        connection.readTimeout = 8_000
        try {
          if (connection.responseCode != 200) return@runCatching null
          val type = connection.contentType?.substringBefore(';')?.takeIf { it.startsWith("image/") } ?: "image/jpeg"
          connection.inputStream.use { it.readBytes() } to type
        } finally {
          connection.disconnect()
        }
      }
      .onFailure { Log.w(TAG, "artwork failed: ${it.message}") }
      .getOrNull()

  private fun askForCode(device: AirPlayDevice, wrong: Boolean) {
    try {
      pending = device to AirPlaySession.startPairing(device.host, device.port)
      _state.value = AirPlayState.NeedsCode(device, wrong)
    } catch (e: Exception) {
      Log.w(TAG, "${device.name} wouldn't start pairing", e)
      _state.value = AirPlayState.Failed(device, "${device.name} didn't offer a code")
    }
  }

  /**
   * The sink switches at its next buffer and drops what the old output still held; once it
   * has, seek back to what was audible at the switch so no music is skipped. (A seek to the
   * current position alone would be ignored by the player.)
   */
  private fun reflush() {
    val player = player ?: return
    val sink = sink ?: return
    if (player.mediaItemCount == 0) return
    val index = player.currentMediaItemIndex
    val heard = player.currentPosition
    val at = android.os.SystemClock.elapsedRealtime()
    val playing = player.isPlaying
    sink.onSwitched = {
      sink.onSwitched = null
      main.post {
        if (player.currentMediaItemIndex == index) {
          val drift = if (playing) android.os.SystemClock.elapsedRealtime() - at else 0
          player.seekTo(index, heard + drift)
        }
      }
    }
  }

  // The phone's volume buttons keep working: the phone itself goes quiet, and its media volume
  // becomes the receiver's.
  private fun startVolume(context: Context, session: AirPlaySession) {
    stopVolume()
    val observer =
      object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) {
          val level = phoneVolume(context)
          network.execute { session.setVolume(level) }
        }
      }
    context.contentResolver.registerContentObserver(Settings.System.CONTENT_URI, true, observer)
    volumeObserver = observer
  }

  private fun stopVolume() {
    volumeObserver?.let { context?.contentResolver?.unregisterContentObserver(it) }
    volumeObserver = null
  }

  private fun phoneVolume(context: Context): Float {
    val audio = context.getSystemService(AudioManager::class.java)
    val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
    return audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / max
  }

  private fun prefs(context: Context) = context.getSharedPreferences("airplay", Context.MODE_PRIVATE)

  private fun senderName(context: Context) =
    Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)?.ifBlank { null } ?: Build.MODEL

  private fun sender(context: Context): SenderInfo {
    val prefs = prefs(context)
    // A stable, locally administered address so receivers recognise this phone between sessions.
    val id =
      prefs.getString("device-id", null)
        ?: (listOf(0x02) + List(5) { kotlin.random.Random.nextInt(256) })
          .joinToString(":") { "%02X".format(it) }
          .also { prefs.edit().putString("device-id", it).apply() }
    return SenderInfo(name = senderName(context), model = Build.MODEL, osVersion = Build.VERSION.RELEASE, deviceId = id)
  }

  // Discovery -------------------------------------------------------------------------------

  private var discovering = 0
  private var discovery: NsdManager.DiscoveryListener? = null
  private val found = LinkedHashMap<String, AirPlayDevice>()
  private val resolveQueue = ArrayDeque<NsdServiceInfo>()
  private var resolving = false

  /** Looks for receivers while something on screen wants them; call [stopDiscovery] after. */
  fun startDiscovery(context: Context) {
    main.post {
      if (discovering++ > 0) return@post
      val nsd = context.getSystemService(NsdManager::class.java) ?: return@post
      val listener =
        object : NsdManager.DiscoveryListener {
          override fun onServiceFound(info: NsdServiceInfo) {
            main.post {
              resolveQueue.addLast(info)
              resolveNext(nsd)
            }
          }

          override fun onServiceLost(info: NsdServiceInfo) {
            main.post {
              found.remove(info.serviceName)
              publish()
            }
          }

          override fun onDiscoveryStarted(serviceType: String) {}

          override fun onDiscoveryStopped(serviceType: String) {}

          override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
            Log.w(TAG, "discovery failed: $errorCode")
          }

          override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
        }
      discovery = listener
      runCatching { nsd.discoverServices("_airplay._tcp", NsdManager.PROTOCOL_DNS_SD, listener) }
    }
  }

  fun stopDiscovery(context: Context) {
    main.post {
      if (--discovering > 0) return@post
      discovering = 0
      val nsd = context.getSystemService(NsdManager::class.java)
      discovery?.let { runCatching { nsd?.stopServiceDiscovery(it) } }
      discovery = null
      resolveQueue.clear()
    }
  }

  @Suppress("DEPRECATION")
  private fun resolveNext(nsd: NsdManager) {
    if (resolving) return
    val next = resolveQueue.removeFirstOrNull() ?: return
    resolving = true
    nsd.resolveService(
      next,
      object : NsdManager.ResolveListener {
        override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
          main.post {
            resolving = false
            resolveNext(nsd)
          }
        }

        override fun onServiceResolved(info: NsdServiceInfo) {
          main.post {
            resolving = false
            device(info)?.let {
              found[info.serviceName] = it
              publish()
            }
            resolveNext(nsd)
          }
        }
      },
    )
  }

  @Suppress("DEPRECATION")
  private fun device(info: NsdServiceInfo): AirPlayDevice? {
    val text = info.attributes.mapValues { (_, v) -> v?.let { String(it) }.orEmpty() }
    val features =
      text["features"].orEmpty().split(",").map { it.trim().removePrefix("0x").toLongOrNull(16) ?: 0L }
        .let { (it.getOrNull(0) ?: 0L) or ((it.getOrNull(1) ?: 0L) shl 32) }
    val audio = features and (1L shl 9) != 0L
    // HomeKit pairing (46) or transient pairing (48): the AirPlay 2 receivers this sender speaks to.
    val pairs = features and (1L shl 46) != 0L || features and (1L shl 48) != 0L
    if (!audio || !pairs) return null
    val host =
      (if (Build.VERSION.SDK_INT >= 34) info.hostAddresses.firstOrNull { it is Inet4Address } ?: info.hostAddresses.firstOrNull() else info.host)
        ?.hostAddress ?: return null
    return AirPlayDevice(
      id = text["deviceid"]?.ifBlank { null } ?: info.serviceName,
      name = info.serviceName.unescapeDns(),
      host = host,
      port = info.port,
      model = text["model"].orEmpty(),
    )
  }

  private fun publish() {
    _devices.value = found.values.sortedBy { it.name.lowercase() }
  }

  /** Bonjour names can arrive with decimal escapes ("Mac\032mini"). */
  private fun String.unescapeDns() = Regex("""\\(\d{3})""").replace(this) { it.groupValues[1].toInt().toChar().toString() }
}
