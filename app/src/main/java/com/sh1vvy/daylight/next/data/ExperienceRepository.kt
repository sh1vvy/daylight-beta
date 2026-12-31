// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import com.sh1vvy.daylight.core.*
import com.sh1vvy.daylight.home.HomeBatch
import com.sh1vvy.daylight.home.HomeRepository
import com.sh1vvy.daylight.home.HomeSnapshot
import com.sh1vvy.daylight.library.CacheBudget
import com.sh1vvy.daylight.library.CollectionBatch
import com.sh1vvy.daylight.library.CollectionListing
import com.sh1vvy.daylight.library.CollectionLoad
import com.sh1vvy.daylight.library.CollectionRepository
import com.sh1vvy.daylight.library.SnapshotCache
import com.sh1vvy.daylight.library.SnapshotKey
import com.sh1vvy.daylight.youtube.*
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

data class ExperienceState(
  val ready: Boolean = false,
  val welcome: Boolean = true,
  val profile: AccountProfile? = null,
  val loading: Boolean = false,
  /**
   * A pull to refresh is waiting on Home's and Discover's feeds. Ends as soon as they're in;
   * likes and playlists (the slow part, the whole library page by page) carry on behind it.
   */
  val feedLoading: Boolean = false,
  val signingIn: Boolean = false,
  val error: String? = null,
  val needsSignIn: Boolean = false,
  val updateReady: Boolean = false,
  val homeSource: HomeSource = HomeSource.DISCOVERY,
  val homeRevision: Long = 0,
  val home: HomeFeed = HomeFeed(),
  val discover: HomeFeed = HomeFeed(),
  val picks: List<Track> = emptyList(),
  val likes: List<Track> = emptyList(),
  val history: List<Track> = emptyList(),
  val recommendations: List<Track> = emptyList(),
  val playlists: List<CatalogCard> = emptyList(),
  val artists: List<LibraryArtist> = emptyList(),
  /** Chosen music region (ISO code), or null to let YouTube decide by network location. */
  val region: String? = null,
  val regionPool: RegionPool? = null,
  /** Swap a queued music video for its official audio before it plays. Off by default. */
  val preferMusicOnly: Boolean = false,
)

/**
 * One complete feed is published at a time. No network calls are triggered by vertical scrolling.
 * Home and Discover are owned by `:library-core` repositories and persisted per account scope.
 */
private const val APPLE_SCOPE = "apple"

class ExperienceRepository(
  private val store: LibraryStore,
  private val vault: AccountSessionStore,
  private val catalog: AccountCatalog,
  private val scope: CoroutineScope,
  private val authorize: suspend (AccountSession) -> CatalogAuth = { session ->
    when (session) {
      is AccountSession.LegacyCookie ->
        CatalogAuth.Cookie(session.value, session.authUser, session.channel)
      is AccountSession.Google -> throw AccountExpired()
    }
  },
  private val invalidateAuthorization: suspend (CatalogAuth) -> Unit = {},
  private val clearAuthorization: () -> Unit = {},
  private val catalogTrack: suspend (Track) -> Track? = { it.takeIf(Track::isCatalogAudio) },
  /** An artist's top songs, for building a region's song pool. */
  private val artistSongs: suspend (CatalogCard) -> List<Track> = { emptyList() },
  private val feedDirectory: File = store.snapshotDirectory,
  private val notice: (String) -> Unit,
) {
  private val mutable = MutableStateFlow(ExperienceState())
  val state = mutable.asStateFlow()
  @Volatile private var credentials: AccountCredentials? = null
  @Volatile private var generation = 0
  private val likesLock = Mutex()
  private val accountLock = Mutex()
  private var refreshJob: Job? = null
  @Volatile private var staged: Pair<HomeFeed, HomeFeed>? = null
  private var refreshAgain = false
  private var refreshAgainExplicit = false
  private var snapshotPublished = false
  private val validationAttempts = java.util.concurrent.ConcurrentHashMap<String, Long>()
  private val validationGate = Semaphore(3)
  private val artistJobs = hashSetOf<String>()
  private val feedSnapshots = SnapshotCache(feedDirectory, FeedSnapshotCodec)
  private val playlistShelves =
    SnapshotCache(
      File(feedDirectory.parentFile, "${feedDirectory.name}-playlists"),
      PlaylistShelfCodec,
      CacheBudget(diskBytes = 2L * 1024 * 1024, entryBytes = 1024 * 1024, memoryRows = 4_000, memoryEntries = 4, entriesPerAccount = 1, diskEntries = 8),
    )
  // Opened albums and playlists: kept on disk across launches (whole entries, bounded), shared by
  // every screen showing one, and fetched again only once older than COLLECTION_FRESH_MS.
  private val collectionSnapshots =
    SnapshotCache(
      File(feedDirectory.parentFile, "${feedDirectory.name}-collections"),
      CollectionSnapshotCodec,
      CacheBudget(diskBytes = 48L * 1024 * 1024, diskEntries = 160, entriesPerAccount = 160),
    )
  private val collectionRecords =
    CollectionRepository<CollectionKey, Unit, Track>(
      scope,
      // Page by page: a long playlist shows its first songs while the rest arrive.
      first = { key -> fetchCollectionPage(key, null) },
      next = { key, token -> fetchCollectionPage(key, token) },
      read = ::readCollection,
      save = { key, value, current -> collectionSnapshots.write(SnapshotKey(key.scope, key.id), value) { current() && key.scope == scopeId } },
      rowKey = { it.key },
      recordingKey = { it.key },
      freshnessMs = COLLECTION_FRESH_MS,
      maxWarmEntries = 16,
      maxWarmRows = 12_000,
    )
  @Volatile private var feedAuth: Pair<Int, CatalogAuth?>? = null
  private val feedFailures = java.util.concurrent.ConcurrentHashMap<String, Exception>()
  private val homeFeed = homeRepository()
  private val discoverFeed = feedRepository(DISCOVER)
  private val scopeId
    get() = credentials?.profile?.id?.let { "youtube:$it" } ?: "guest"

  val accountKey
    get() = scopeId

  @Volatile private var preferMusicOnly = false
  @Volatile private var regionCode: String? = null
  @Volatile private var regionPool: RegionPool? = null
  private var regionJob: Job? = null

  suspend fun initialize() {
    store.initialize()
    regionCode = store.setting(REGION_SETTING)?.takeIf { it in MUSIC_REGIONS }
    catalog.setRegion(regionCode)
    regionPool = regionCode?.let { readRegionPool(it) }
    preferMusicOnly = store.setting(PREFER_MUSIC_SETTING) == "true"
    try {
      credentials = vault.load()
    } catch (_: Exception) {
      notice("Your saved sign-in could not be opened. Please sign in again.")
    }
    loadScope(welcome = credentials == null && store.setting("welcome-completed") != "true")
    scope.launch {
      store.likes.collect { local ->
        if (credentials == null && mutable.value.ready)
          mutable.update {
            it.copy(likes = playableMusic(local), artists = guestArtists(playableMusic(local)))
          }
      }
    }
    scope.launch {
      // One job finds the portraits still missing (or a week old), whenever the artists change.
      state
        .map { scopeId to it.artists.map(LibraryArtist::id) }
        .distinctUntilChanged()
        .conflate()
        .collect { (id, ids) -> if (ids.isNotEmpty()) resolvePortraits(id) }
    }
    if (!mutable.value.welcome) refresh(automatic = true)
  }

  private suspend fun loadScope(welcome: Boolean) =
    withContext(Dispatchers.Default) {
      val id = scopeId
      fun <T> decode(raw: String?, fallback: T, read: (String) -> T) =
        if (raw == null) fallback else runCatching { read(raw) }.getOrDefault(fallback)
      val likes =
        if (credentials == null) LikedCollection(store.likes.value)
        else decode(musicCache(id, "likes"), LikedCollection(), CatalogJson::decodeLiked)
      val effective =
        if (credentials == null) likes.tracks else mergeLikes(likes.tracks, store.pendingLikes(id))
      val home = cachedFeed(id, HOME)
      val discover = cachedFeed(id, DISCOVER)
      val playlists =
        runCatching { playlistShelves.read(SnapshotKey(id, PLAYLISTS)) }.getOrNull()?.cards
          ?: decode(store.cache(id, "playlists"), emptyList(), CatalogJson::decodeCards)
      val history = store.history(id)
      val recommendations =
        decode(musicCache(id, "radio-picks"), emptyList(), CatalogJson::decodeTracks)
      val savedMetadata =
        decode(
          store.cache(id, musicKey("validated-tracks")),
          emptyList(),
          CatalogJson::decodeTracks,
        )
      val upgraded = savedMetadata.filter(Track::isCatalogAudio).associateBy(Track::key)
      fun upgrade(tracks: List<Track>) =
        tracks.map { if (it.isCatalogAudio) it else upgraded[it.key] ?: it }
      val snapshot =
        homeListeningSnapshot(
          credentials?.session is AccountSession.LegacyCookie,
          upgrade(effective),
          upgrade(history),
          recommendations,
          home,
          discover,
        )
      snapshotPublished = snapshot.home.sections.isNotEmpty() || snapshot.picks.isNotEmpty()
      // Portraits are part of the saved artist list: every one we know is on the first frame.
      val artists =
        withSavedPortraits(id) {
          if (credentials == null) guestArtists(snapshot.likes)
          else libraryArtists(likes.artists, snapshot.likes)
        }
      mutable.value =
        ExperienceState(
          ready = true,
          welcome = welcome,
          profile = credentials?.profile,
          homeSource = snapshot.source,
          home = snapshot.home,
          discover = snapshot.discover,
          likes = snapshot.likes,
          history = snapshot.history,
          playlists = playlists,
          recommendations = snapshot.recommendations,
          picks = snapshot.picks,
          artists = artists,
          region = regionCode,
          regionPool = regionPool,
          preferMusicOnly = preferMusicOnly,
        )
    }

  suspend fun setPreferMusicOnly(enabled: Boolean) {
    store.setting(PREFER_MUSIC_SETTING, enabled.toString())
    preferMusicOnly = enabled
    mutable.update { it.copy(preferMusicOnly = enabled) }
  }

  /** Choose the country recommendations follow, or null for YouTube's own choice. */
  suspend fun setRegion(code: String?) {
    val region = code?.takeIf { it in MUSIC_REGIONS }
    store.setting(REGION_SETTING, region.orEmpty())
    regionCode = region
    catalog.setRegion(region)
    regionPool = region?.let { readRegionPool(it) }
    mutable.update { it.copy(region = region, regionPool = regionPool) }
    refreshRegion()
    // Discover's charts follow the region; refresh now rather than on the next visit.
    refresh()
  }

  /** Rebuild the region's artists and songs at most once a day; failures keep the last pool. */
  private fun refreshRegion(force: Boolean = false) {
    val code = regionCode ?: return
    val cached = regionPool
    if (!force && cached?.code == code && System.currentTimeMillis() - cached.checkedAt in 0 until REGION_FRESH_MS) return
    if (regionJob?.isActive == true) return
    regionJob =
      scope.launch {
        try {
          val artists = catalog.regionArtists(code)
          if (artists.isEmpty()) return@launch
          val gate = Semaphore(3)
          val songs = coroutineScope {
            artists.take(REGION_SEED_ARTISTS).map { artist ->
              async {
                gate.withPermit {
                  try {
                    catalogAudio(artistSongs(artist)).take(3)
                  } catch (cancelled: CancellationException) {
                    throw cancelled
                  } catch (_: Exception) {
                    emptyList()
                  }
                }
              }
            }.awaitAll()
          }
          // Interleave artists so the pool isn't one artist's songs back to back.
          val mixed = (0 until 3).flatMap { i -> songs.mapNotNull { it.getOrNull(i) } }.distinctBy(Track::key)
          val pool = RegionPool(code, artists, mixed, System.currentTimeMillis())
          if (regionCode != code) return@launch
          regionPool = pool
          store.cache(
            REGION_SCOPE,
            "region:$code",
            "${pool.checkedAt}\n${CatalogJson.encodeCards(pool.artists)}\n${CatalogJson.encodeTracks(pool.songs)}",
          )
          mutable.update { it.copy(regionPool = pool) }
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: Exception) {
          /* Charts unreachable: recommendations keep the last pool, or stay unguarded. */
        }
      }
  }

  private suspend fun readRegionPool(code: String): RegionPool? =
    try {
      store.cache(REGION_SCOPE, "region:$code")?.split('\n', limit = 3)?.takeIf { it.size == 3 }?.let { (at, cards, tracks) ->
        RegionPool(code, CatalogJson.decodeCards(cards), CatalogJson.decodeTracks(tracks), at.toLong())
      }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      null
    }

  suspend fun guest() {
    store.setting("welcome-completed", "true")
    mutable.update { it.copy(welcome = false) }
    refresh(automatic = true)
  }

  suspend fun signIn(cookie: String, version: String?): Boolean =
    signIn(AccountSession.LegacyCookie(cookie), CatalogAuth.Cookie(cookie), version)

  suspend fun signIn(session: AccountSession, auth: CatalogAuth, version: String? = null): Boolean {
    mutable.update { it.copy(signingIn = true, error = null) }
    return try {
      catalog.updateClientVersion(version)
      val profile = catalog.verify(auth)
      val next = AccountCredentials(profile, session)
      accountLock.withLock {
        // Verification and waiting for old work stay cancellable. Once the local file is
        // committed, finish activating that same identity even if the activity closes.
        refreshJob?.cancelAndJoin()
        currentCoroutineContext().ensureActive()
        withContext(NonCancellable) {
          vault.save(next)
          activateAccount(next)
        }
      }
      currentCoroutineContext().ensureActive()
      true
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: AccountExpired) {
      mutable.update {
        it.copy(
          signingIn = false,
          error = "YouTube Music could not verify this authorization. Please try again.",
        )
      }
      false
    } catch (_: Exception) {
      mutable.update {
        it.copy(
          signingIn = false,
          error = "Couldn’t connect your account. Check the connection and try again.",
        )
      }
      false
    } finally {
      // Release busy state both before a commit and after cancellation-safe activation.
      mutable.update { it.copy(signingIn = false) }
    }
  }

  suspend fun signOut() {
    accountLock.withLock {
      refreshJob?.cancelAndJoin()
      currentCoroutineContext().ensureActive()
      // This block contains only local identity/storage work. No Google token request,
      // consent or HTTP work is allowed in the sign-out callback.
      withContext(NonCancellable) {
        vault.clear()
        activateAccount(null)
        clearAuthorization()
      }
    }
    currentCoroutineContext().ensureActive()
  }

  private suspend fun activateAccount(next: AccountCredentials?) {
    generation++
    // A connectivity callback may have started another old-account refresh during disk I/O.
    refreshJob?.cancel()
    refreshJob = null
    homeFeed.clear()
    discoverFeed.clear()
    feedAuth = null
    credentials = next
    staged = null
    artistJobs.clear()
    collectionRecords.clear()
    validationAttempts.clear()
    snapshotPublished = false
    refreshAgain = false
    refreshAgainExplicit = false
    // Publish the committed identity immediately, never the previous account's music.
    mutable.value = ExperienceState(ready = true, welcome = false, profile = next?.profile)
    try {
      if (next != null) store.setting("welcome-completed", "true")
      loadScope(false)
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      mutable.update {
        it.copy(error = "Your account was updated. The saved library couldn’t be opened yet.")
      }
    }
    // Network refresh belongs to the application scope, outside the local commit's context.
    scope.launch { refresh(automatic = true, syncLibrary = true) }
  }

  private var pullJob: Job? = null

  private fun pullFeeds() {
    if (pullJob?.isActive == true) return
    val identity = credentials
    val id = scopeId
    val epoch = generation
    pullJob =
      scope.launch {
        mutable.update { it.copy(feedLoading = true) }
        try {
          val (h, d) =
            withContext(Dispatchers.Default) {
              coroutineScope {
                // Joins the running refresh's feed loads rather than restarting (and cancelling) them.
                val restart = refreshJob?.isActive != true
                val home = async { feed(homeFeed, HOME, FeedKey(id, epoch), restart, identity != null) }
                val discover = async { feed(discoverFeed, DISCOVER, FeedKey(id, epoch), restart) }
                home.await() to discover.await()
              }
            }
          if (epoch != generation) return@launch
          mutable.update { old ->
            val snapshot =
              homeListeningSnapshot(
                identity?.session is AccountSession.LegacyCookie,
                old.likes,
                old.history,
                old.recommendations,
                h.getOrDefault(old.home),
                d.getOrDefault(old.discover),
              )
            old.copy(
              home = snapshot.home,
              discover = snapshot.discover,
              picks = snapshot.picks,
              homeSource = snapshot.source,
              homeRevision = old.homeRevision + 1,
            )
          }
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: Exception) {
          /* The running refresh still finishes; this only shortens the wait. */
        } finally {
          mutable.update { it.copy(feedLoading = false) }
        }
      }
  }

  /**
   * [syncLibrary] forces the likes and playlists download on an automatic refresh; a pull always
   * downloads them. Otherwise an automatic refresh leaves a library synced in the last
   * [LIBRARY_FRESH_MS] alone: it rarely changes, and the saved copy is already on screen.
   */
  fun refresh(automatic: Boolean = false, syncLibrary: Boolean = false) {
    refreshRegion()
    if (!automatic)
      staged?.let { (home, discover) ->
        mutable.update {
          it.copy(
            home = home,
            discover = discover,
            homeRevision = it.homeRevision + 1,
            homeSource = homeSource(home, it.likes, it.history, it.recommendations),
            picks =
              homeListeningSnapshot(
                  credentials?.session is AccountSession.LegacyCookie,
                  it.likes,
                  it.history,
                  it.recommendations,
                  home,
                  discover,
                )
                .picks,
            updateReady = false,
          )
        }
        staged = null
      }
    if (refreshJob?.isActive == true) {
      // A pull received while the previous job is finishing must not be lost.
      if (!automatic) {
        refreshAgain = true
        refreshAgainExplicit = true
        // A pull doesn't queue behind the running job (whose library sync can take many seconds):
        // Home's and Discover's feeds are fetched now, on their own, and shown as soon as they land.
        pullFeeds()
      }
      return
    }
    val identity = credentials
    val id = scopeId
    val epoch = generation
    refreshJob =
      scope.launch {
        var activeAuth: CatalogAuth? = null
        mutable.update { it.copy(loading = true, feedLoading = !automatic, error = null) }
        try {
          withContext(Dispatchers.Default) {
            suspend fun <T> attempt(block: suspend () -> T): Result<T> =
              try {
                Result.success(block())
              } catch (cancelled: CancellationException) {
                throw cancelled
              } catch (error: Exception) {
                Result.failure(error)
              }
            val auth = identity?.let { authorize(it.session) }
            activeAuth = auth
            feedAuth = epoch to auth
            if (identity != null && auth != null) {
              for (change in store.pendingLikes(id)) {
                // Legacy metadata is not permission to mutate an unrelated video. Keep the
                // edit durable until this exact identity has catalog proof.
                if (!change.track.isPlayableMusic) continue
                catalog.setLike(change.track, change.liked, auth)
                // Keep an acknowledged edit in the local baseline before removing it from the
                // outbox.
                val base =
                  musicCache(id, "likes")?.let(CatalogJson::decodeLiked) ?: LikedCollection()
                store.cache(
                  id,
                  musicKey("likes"),
                  CatalogJson.encodeLiked(
                    base.copy(tracks = mergeLikes(base.tracks, listOf(change)))
                  ),
                )
                store.acknowledgeLike(id, change)
              }
            }
            val syncedAt = store.cache(id, LIBRARY_SYNCED)?.toLongOrNull()
            val libraryDue =
              identity != null &&
                (!automatic || syncLibrary || syncedAt == null ||
                  System.currentTimeMillis() - syncedAt !in 0 until LIBRARY_FRESH_MS)
            val results = coroutineScope {
              val home = async { feed(homeFeed, HOME, FeedKey(id, epoch), !automatic, identity != null) }
              val discover = async { feed(discoverFeed, DISCOVER, FeedKey(id, epoch), !automatic) }
              val likes = async {
                if (identity == null) Result.success(LikedCollection(store.likes.value))
                else if (!libraryDue) Result.failure(LibraryFresh)
                else attempt { catalog.liked(auth!!) }
              }
              val playlists = async {
                if (identity == null) Result.success(emptyList())
                else if (!libraryDue) Result.failure(LibraryFresh)
                else
                  attempt {
                    val saved = runCatching { playlistShelves.read(SnapshotKey(id, PLAYLISTS)) }.getOrNull()
                    arrangePlaylists(saved?.cards, catalog.playlists(auth!!)).keepingArtwork(mutable.value.playlists)
                  }
              }
              // A pull shows the new Home as soon as its feeds are in, without waiting on the library.
              if (!automatic)
                launch {
                  val h = home.await()
                  val d = discover.await()
                  if (epoch != generation) return@launch
                  mutable.update { old ->
                    val snapshot =
                      homeListeningSnapshot(
                        identity?.session is AccountSession.LegacyCookie,
                        old.likes,
                        old.history,
                        old.recommendations,
                        h.getOrDefault(old.home),
                        d.getOrDefault(old.discover),
                      )
                    old.copy(
                      feedLoading = false,
                      home = snapshot.home,
                      discover = snapshot.discover,
                      picks = snapshot.picks,
                      homeSource = snapshot.source,
                      homeRevision = old.homeRevision + 1,
                    )
                  }
                }
              Quad(home.await(), discover.await(), likes.await(), playlists.await())
            }
            if (epoch != generation) return@withContext
            val rawLikes =
              if (identity == null) store.likes.value
              else
                results.likes.getOrNull()?.tracks
                  ?: musicCache(id, "likes")?.let(CatalogJson::decodeLiked)?.tracks.orEmpty()
            val rawHistory = store.history(id)
            val pendingBeforeValidation =
              if (identity != null) store.pendingLikes(id) else emptyList()
            val upgraded =
              validateSavedMusic(
                id,
                epoch,
                pendingBeforeValidation.map { it.track } + rawLikes + rawHistory,
              )
            if (
              pendingBeforeValidation.any { !it.track.isCatalogAudio && it.track.key in upgraded }
            )
              refreshAgain = true
            if (epoch != generation) return@withContext
            fun upgrade(tracks: List<Track>) =
              tracks.map { if (it.isCatalogAudio) it else upgraded[it.key] ?: it }
            results.likes.getOrNull()?.let {
              if (identity != null)
                store.cache(
                  id,
                  musicKey("likes"),
                  CatalogJson.encodeLiked(it.copy(tracks = upgrade(it.tracks))),
                )
            }
            results.playlists.getOrNull()?.let {
              if (playlistShelves.write(SnapshotKey(id, PLAYLISTS), PlaylistShelf(it, System.currentTimeMillis())) { epoch == generation })
                store.dropCache(id, "playlists")
            }
            if (identity != null && results.likes.isSuccess && results.playlists.isSuccess)
              store.cache(id, LIBRARY_SYNCED, System.currentTimeMillis().toString())
            if (
              auth != null &&
                listOf(
                    results.home.exceptionOrNull(),
                    results.discover.exceptionOrNull(),
                    results.likes.exceptionOrNull(),
                    results.playlists.exceptionOrNull(),
                  )
                  .any { it is AccountExpired }
            )
              invalidateAuthorization(auth)
            likesLock.withLock {
              val pending = if (identity != null) store.pendingLikes(id) else emptyList()
              mutable.update { old ->
                val likes =
                  upgrade(
                    if (identity == null) store.likes.value else mergeLikes(rawLikes, pending)
                  )
                val snapshot =
                  homeListeningSnapshot(
                    identity?.session is AccountSession.LegacyCookie,
                    likes,
                    upgrade(rawHistory),
                    old.recommendations,
                    results.home.getOrDefault(old.home),
                    results.discover.getOrDefault(old.discover),
                  )
                // An automatic refresh never moves what's on screen. A changed feed waits for a
                // pull; one that came back identical (or wasn't due yet) is simply kept.
                val hold =
                  automatic &&
                    snapshotPublished &&
                    (old.picks.isNotEmpty() || old.home.sections.isNotEmpty())
                val stage =
                  hold && (snapshot.home != old.home || snapshot.discover != old.discover)
                when {
                  stage -> staged = snapshot.home to snapshot.discover
                  hold -> staged = null
                  else -> snapshotPublished = true
                }
                val failures =
                  listOf(
                      results.home.exceptionOrNull(),
                      results.discover.exceptionOrNull(),
                      results.likes.exceptionOrNull(),
                      results.playlists.exceptionOrNull(),
                    )
                    .filterNotNull()
                    .filter { it !== LibraryFresh }
                old.copy(
                  loading = false,
                  feedLoading = false,
                  likes = snapshot.likes,
                  history = snapshot.history,
                  recommendations = snapshot.recommendations,
                  homeSource = if (hold) old.homeSource else snapshot.source,
                  homeRevision = if (hold) old.homeRevision else old.homeRevision + 1,
                  home = if (hold) old.home else snapshot.home,
                  discover = if (hold) old.discover else snapshot.discover,
                  picks = if (hold) old.picks else snapshot.picks,
                  artists =
                    if (identity == null) guestArtists(snapshot.likes)
                    else
                      libraryArtists(
                        results.likes.getOrNull()?.artists ?: old.artists,
                        snapshot.likes,
                      ),
                  playlists = results.playlists.getOrDefault(old.playlists),
                  updateReady = stage,
                  needsSignIn = failures.any { it is AccountExpired },
                  // Only a pull you made, that really failed, says so: a load superseded by a newer
                  // one isn't a failure, and a background refresh that misses simply tries again later.
                  error =
                    if (automatic || failures.none { it !is CancellationException }) null
                    else "Couldn’t refresh everything. Your saved music is still available.",
                )
              }
            }
          }
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (error: Exception) {
          if (error is AccountExpired) activeAuth?.let { invalidateAuthorization(it) }
          if (epoch == generation)
            mutable.update {
              it.copy(
                loading = false,
                feedLoading = false,
                needsSignIn = error is AccountExpired,
                error =
                  if (error is AccountExpired) "Sign in again to reconnect YouTube Music."
                  else "Couldn’t sync. Your saved music and pending likes are safe.",
              )
            }
        } finally {
          if (epoch == generation && refreshAgain) {
            val automaticRetry = !refreshAgainExplicit
            refreshAgain = false
            refreshAgainExplicit = false
            refreshJob = null
            refresh(automatic = automaticRetry)
          }
        }
      }
  }

  suspend fun toggleLike(track: Track) =
    likesLock.withLock {
      if (!track.isPlayableMusic) {
        notice("This item isn’t verified YouTube Music music.")
        return@withLock
      }
      val id = scopeId
      if (credentials == null) {
        store.toggleLike(track)
        return@withLock
      }
      val liked = mutable.value.likes.none { it.key == track.key }
      store.pendingLike(id, track, liked)
      if (id == scopeId)
        mutable.update {
          val likes =
            playableMusic(mergeLikes(it.likes, listOf(LikeChange(track, liked, "pending"))))
          it.copy(likes = likes, artists = libraryArtists(it.artists, likes))
        }
      if (refreshJob?.isActive == true) refreshAgain = true else refresh(automatic = true)
    }

  private val links =
    object : LinkedHashMap<String, SongLinks>(32, .75f, true) {
      override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SongLinks>?) = size > 128
    }

  /** [track]'s album and artists as the catalogue links them, remembered per song. */
  suspend fun songLinks(track: Track): SongLinks {
    synchronized(links) { links[track.key] }?.let { return it }
    val found = withAuthorization(credentials) { catalog.songLinks(track, it) }
    synchronized(links) { links[track.key] = found }
    return found
  }

  /**
   * Adds [track] to the account playlist [playlist]. The playlist's saved copy is refreshed so its
   * page shows the song the next time it opens. Throws when signed out or when YouTube refuses.
   */
  suspend fun addToPlaylist(playlist: CatalogCard, track: Track) {
    val identity = credentials ?: throw IllegalStateException("Sign in to add to playlists")
    val id = playlist.browseId ?: playlist.id
    withAuthorization(identity) { catalog.addToPlaylist(id, track, it ?: throw AccountExpired()) }
    openCollection(id, force = true)
  }

  /** Makes a private playlist called [title], holding [track] if given; it leads your playlists at once. */
  suspend fun createPlaylist(title: String, track: Track?): CatalogCard {
    val identity = credentials ?: throw IllegalStateException("Sign in to make playlists")
    val card = withAuthorization(identity) { catalog.createPlaylist(title, track, it ?: throw AccountExpired()) }
    mutable.update { it.copy(playlists = listOf(card) + it.playlists.filter { old -> old.id != card.id }) }
    savePlaylistShelf()
    return card
  }

  /** Library playlists as shown, saved so a relaunch before the next sync shows the same list. */
  private suspend fun savePlaylistShelf() {
    val id = scopeId
    runCatching { playlistShelves.write(SnapshotKey(id, PLAYLISTS), PlaylistShelf(mutable.value.playlists, System.currentTimeMillis())) { id == scopeId } }
  }

  /** Whether the signed-in account made playlist [id] (and so may edit it). */
  suspend fun ownsPlaylist(id: String): Boolean {
    val identity = credentials ?: return false
    return withAuthorization(identity) { catalog.collectionExtras(id, it ?: throw AccountExpired()).editable }
  }

  /** Your playlist [id] as it is on the account now, with each row's edit ids; null when it isn't yours. */
  suspend fun editablePlaylist(id: String): EditablePlaylist? {
    val identity = credentials ?: throw IllegalStateException("Sign in to edit playlists")
    return withAuthorization(identity) { catalog.editablePlaylist(id, it ?: throw AccountExpired()) }
  }

  /**
   * Saves an edit of [playlist] made from [before]: the new [title] and rows [after]. Its card and
   * saved copy take the result at once; the copy is fetched again so it matches the account.
   */
  suspend fun savePlaylist(playlist: CatalogCard, before: EditablePlaylist, title: String, after: List<CollectionItem>) {
    val identity = credentials ?: throw IllegalStateException("Sign in to edit playlists")
    val id = playlist.browseId ?: playlist.id
    val edits = planPlaylistEdits(before.title, before.items, title, after)
    if (edits.isEmpty()) return
    withAuthorization(identity) { catalog.editPlaylist(id, edits, it ?: throw AccountExpired()) }
    edits.filterIsInstance<PlaylistEdit.Rename>().lastOrNull()?.let { rename ->
      mutable.update { state -> state.copy(playlists = state.playlists.map { if (it.id == playlist.id) it.copy(title = rename.title) else it }) }
      savePlaylistShelf()
    }
    val rows = after.map(CollectionItem::track)
    collectionRecords.edit({ it.scope == scopeId && it.id == id }) { it.copy(rows = rows) }
    openCollection(id, force = true)
  }

  /**
   * Removes the [occurrence]th copy (0-based) of [track] from your playlist [playlist], by its row
   * id from a fresh listing; the saved copy drops it at once.
   */
  suspend fun removeFromPlaylist(playlist: CatalogCard, track: Track, occurrence: Int) {
    val identity = credentials ?: throw IllegalStateException("Sign in to edit playlists")
    val id = playlist.browseId ?: playlist.id
    withAuthorization(identity) { auth ->
      val signed = auth ?: throw AccountExpired()
      val rows = catalog.editablePlaylist(id, signed)?.items ?: throw IllegalStateException("Not your playlist")
      val row = rows.filter { it.track.key == track.key }.let { it.getOrNull(occurrence) ?: it.firstOrNull() } ?: return@withAuthorization
      catalog.editPlaylist(id, listOf(PlaylistEdit.Remove(row)), signed)
    }
    collectionRecords.edit({ it.scope == scopeId && it.id == id }) { listing ->
      var seen = -1
      val at = listing.rows.indexOfFirst { it.key == track.key && ++seen == occurrence }
      if (at < 0) listing else listing.copy(rows = listing.rows.filterIndexed { i, _ -> i != at })
    }
  }

  /**
   * Songs to suggest for your playlist [id] holding [rows]: YouTube Music's own when it has them,
   * otherwise the radio of one of its songs ([refresh] "radio:n" walks back through them). Songs
   * already in the playlist never come back.
   */
  suspend fun playlistSuggestions(id: String, rows: List<Track>, refresh: String?): PlaylistSuggestions? {
    val identity = credentials ?: return null
    val have = rows.mapTo(HashSet(), Track::key)
    if (refresh == null || !refresh.startsWith("radio:")) {
      val own = runCatching { withAuthorization(identity) { catalog.playlistSuggestions(id, refresh, it ?: throw AccountExpired()) } }.getOrNull()
      own?.copy(tracks = own.tracks.filter { it.key !in have })?.takeIf { it.tracks.isNotEmpty() }?.let { return it }
    }
    if (rows.isEmpty()) return null
    val step = refresh?.removePrefix("radio:")?.toIntOrNull() ?: 0
    val seed = rows[(rows.size - 1 - step).mod(rows.size)]
    val tracks = radio(seed).filter { it.key !in have && it.key != seed.key }.distinctBy(Track::key).take(10)
    return if (tracks.isEmpty()) null
    else PlaylistSuggestions(tracks, "radio:${step + 1}".takeIf { rows.size > 1 })
  }

  private val imports by lazy { com.sh1vvy.daylight.youtube.PlaylistImports() }

  /** A public Spotify or Apple Music playlist, as its page shares it. */
  suspend fun readImport(link: ImportLink): ImportedPlaylist = imports.read(link)

  /**
   * The same recording on YouTube Music: official audio first, then a music video (the only
   * version some songs have), both through [TrackMatch]'s strict test. Null when neither passes.
   */
  suspend fun matchImported(song: ImportedTrack, index: Int): Track? {
    val target = song.asTarget(index)
    for (query in TrackMatch.queries(target)) {
      val songs = runCatching { catalogAudio(catalog.searchSongs(query)) }.getOrDefault(emptyList())
      TrackMatch.best(target, songs)?.let { return it }
    }
    val query = TrackMatch.queries(target).firstOrNull() ?: return null
    return TrackMatch.best(target, runCatching { catalog.searchVideos(query) }.getOrDefault(emptyList()).filter(Track::isPlayableMusic))
  }

  /** Adds [tracks] to your playlist [playlist] in as few requests as YouTube allows; its saved copy is fetched again. */
  suspend fun addAllToPlaylist(playlist: CatalogCard, tracks: List<Track>) {
    val identity = credentials ?: throw IllegalStateException("Sign in to import playlists")
    val id = playlist.browseId ?: playlist.id
    if (tracks.isNotEmpty()) withAuthorization(identity) { catalog.addAllToPlaylist(id, tracks, it ?: throw AccountExpired()) }
    openCollection(id, force = true)
  }

  /** Catalogue songs for [query], to add to a playlist. */
  suspend fun findSongs(query: String): List<Track> = catalogAudio(catalog.searchSongs(query)).distinctBy(Track::key)

  /** Deletes your playlist [playlist] from the account; it leaves the Library at once. */
  suspend fun deletePlaylist(playlist: CatalogCard) {
    val identity = credentials ?: throw IllegalStateException("Sign in to delete playlists")
    val id = playlist.browseId ?: playlist.id
    withAuthorization(identity) { catalog.deletePlaylist(id, it ?: throw AccountExpired()) }
    mutable.update { state -> state.copy(playlists = state.playlists.filter { it.id != playlist.id }) }
    savePlaylistShelf()
    collectionRecords.invalidate { it.id == id }
    runCatching { collectionSnapshots.remove(SnapshotKey(scopeId, id)) }
  }

  /** When you've listened to what, newest first (see [LibraryStore.listens]). */
  suspend fun listens(): List<com.sh1vvy.daylight.core.Listen> = store.listens(scopeId)

  private val historyImporting = Mutex()
  @Volatile private var historyAsked: Pair<String, Long>? = null
  private val importedPlaysMutable = MutableStateFlow(0)
  /** Moves on whenever YouTube Music history brought plays into the log, for it to be read again. */
  val importedPlays = importedPlaysMutable.asStateFlow()

  /**
   * Brings the signed-in account's YouTube Music history into the play log ([YouTubeHistory]): all
   * of it the first time, then only what's newer than the last run that finished. At most every
   * [HISTORY_REST_MS]; a run cut short is finished by the next one (what's in is never doubled).
   */
  fun importYouTubeHistory() {
    val now = System.currentTimeMillis()
    val id = scopeId
    if (credentials == null || historyAsked?.let { it.first == id && now - it.second < HISTORY_REST_MS } == true) return
    historyAsked = id to now
    scope.launch {
      try {
        historyImporting.withLock { runHistoryImport() }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (error: Exception) {
        historyAsked = null
        android.util.Log.w("History", "YouTube Music history: $error")
      }
    }
  }

  private suspend fun runHistoryImport() {
    val identity = credentials ?: return
    val id = scopeId
    val zone = java.time.ZoneId.systemDefault()
    val now = java.time.ZonedDateTime.now(zone)
    val doneKey = "youtube-history-done:$id"
    val seenBefore = YouTubeHistory.seenBefore(store.setting(doneKey)?.toLongOrNull(), zone)
    val pages = mutableListOf<List<HistorySection>>()
    var token: String? = null
    var complete = false
    withAuthorization(identity) { auth ->
      val cookie = auth ?: throw AccountExpired()
      for (n in 0 until HISTORY_PAGES) {
        if (n > 0) delay(400)
        val page = catalog.historyPage(cookie, token)
        pages += page.sections
        token = page.continuation
        if (token == null || YouTubeHistory.reachedSeen(page.sections, now, seenBefore)) {
          complete = true
          break
        }
      }
    }
    if (scopeId != id) return
    val sections = YouTubeHistory.join(pages)
    val plays = YouTubeHistory.plays(sections, now, seenBefore)
    val added = store.importPlays(id, plays)
    if (complete) store.setting(doneKey, now.toInstant().toEpochMilli().toString())
    android.util.Log.i(
      "History",
      "YouTube Music history: ${pages.size} pages, ${sections.joinToString { "${it.title} ${it.tracks.size}" }}; $added new plays of ${plays.size}${if (complete) "" else " (not finished)"}",
    )
    if (added > 0) importedPlaysMutable.value++
  }

  /** Logs [track] as starting to play; returns the listen for [heardFor]. */
  suspend fun heard(track: Track): Long {
    val id = scopeId
    val play = store.recordListen(id, track)
    val history = catalogAudio(store.history(id))
    if (id == scopeId)
      mutable.update {
        // Listening updates the library immediately, but never shifts the visible carousel.
        it.copy(history = history)
      }
    return play
  }

  suspend fun heardFor(play: Long, ms: Long) = store.heardFor(play, ms)

  /** An album or playlist, from memory or disk at once; fetched again only when [COLLECTION_FRESH_MS] old or [force]d. */
  fun openCollection(id: String, force: Boolean = false): StateFlow<CollectionLoad<Unit, Track>> =
    collectionRecords.open(CollectionKey(scopeId, id), force)

  /** Its songs once settled: the saved copy if fresh, otherwise after the fetch. */
  suspend fun collection(id: String): List<Track> {
    val load = openCollection(id).first { !it.loading }
    return load.listing?.rows ?: throw (load.failure ?: IOException("Collection unavailable"))
  }

  suspend fun cachedCollection(id: String): List<Track>? =
    readCollection(CollectionKey(scopeId, id))?.rows

  private suspend fun readCollection(key: CollectionKey): CollectionListing<Unit, Track>? =
    withContext(Dispatchers.Default) {
      val saved =
        runCatching { collectionSnapshots.read(SnapshotKey(key.scope, key.id)) }.getOrNull()
          ?: run {
            // Copies saved before the snapshot cache: shown once, then fetched again.
            val raw = musicCache(key.scope, "collection:${key.id}") ?: return@run null
            val json = if (raw.first().isDigit()) raw.substringAfter('\n') else raw
            runCatching { CollectionListing(Unit, CatalogJson.decodeTracks(json), complete = true, checkedAt = 0L) }.getOrNull()
          }
      saved?.copy(rows = catalogAudio(saved.rows))
    }

  private suspend fun fetchCollectionPage(key: CollectionKey, token: String?): CollectionBatch<Unit, Track> =
    withContext(Dispatchers.Default) {
      val identity = credentials
      val page = withAuthorization(identity) { catalog.collectionPage(key.id, token, it) }
      if (page.next == null) store.dropCache(key.scope, musicKey("collection:${key.id}"), "collection:${key.id}")
      // Albums and playlists keep their music videos; they play their own audio.
      CollectionBatch(Unit, playableMusic(page.tracks), page.next)
    }

  /**
   * Saves, one at a time in the background, every playlist that has no saved copy yet, so the
   * first open of any of them is instant too, and hands each one's songs to [covers] so their
   * artwork is fetched ahead. Already-saved lists are left to refresh when opened.
   */
  fun warmCollections(ids: List<String>, covers: suspend (List<Track>) -> Unit = {}) {
    val scopeAtStart = scopeId
    warmJob?.cancel()
    warmJob =
      scope.launch(Dispatchers.Default) {
        for (id in ids) {
          if (scopeId != scopeAtStart) return@launch
          val key = CollectionKey(scopeAtStart, id)
          val saved = runCatching { collectionSnapshots.read(SnapshotKey(key.scope, key.id)) }.getOrNull()
          val rows = saved?.rows ?: runCatching { collectionRecords.open(key).first { !it.loading }.listing?.rows }.getOrNull()
          // And the covers the page shows first, so they're on disk before it opens.
          rows?.let { runCatching { covers(it) } }
          if (saved == null) delay(WARM_GAP_MS)
        }
      }
  }

  private var warmJob: Job? = null

  suspend fun cachedCategory(card: CatalogCard): HomeFeed? =
    withContext(Dispatchers.Default) {
      musicCache(scopeId, "category:${card.id}")
        ?.let(CatalogJson::decodeHome)
        ?.let(::catalogMusicFeed)
    }

  suspend fun category(card: CatalogCard): HomeFeed =
    withContext(Dispatchers.Default) {
      val id = scopeId
      val feed =
        catalogMusicFeed(
          withAuthorization(credentials) { catalog.category(card.browseId!!, card.params, it) }
        )
      store.cache(id, musicKey("category:${card.id}"), CatalogJson.encodeHome(feed))
      feed
    }

  private val covers =
    object : LinkedHashMap<String, String>(32, .75f, true) {
      override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 200
    }

  /**
   * Artwork for Daylight's own cover of a mix or playlist: its first song's album art. Remembered
   * on disk per account so Home draws it immediately next time. Null when it can't be read.
   */
  suspend fun coverArt(id: String): String? {
    if (!(id.startsWith("VL") || id.startsWith("MPRE"))) return null
    val scope = scopeId
    synchronized(covers) { covers["$scope:$id"] }?.let { return it }
    store.cache(scope, "cover:$id")?.let { saved ->
      synchronized(covers) { covers["$scope:$id"] = saved }
      return saved
    }
    val art =
      try {
        withAuthorization(credentials) { catalog.firstTrack(id, it) }?.artwork
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        null
      } ?: return null
    synchronized(covers) { covers["$scope:$id"] = art }
    try {
      store.cache(scope, "cover:$id", art)
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      /* The cover still shows; it is just fetched again next launch. */
    }
    return art
  }

  @Volatile private var chartsCache: Pair<Long, Pair<String?, com.sh1vvy.daylight.core.WeeklyCharts>>? = null

  /** This week's charts for the chosen region, kept for an hour. */
  suspend fun weeklyCharts(force: Boolean = false): com.sh1vvy.daylight.core.WeeklyCharts {
    val code = regionCode
    val now = System.currentTimeMillis()
    chartsCache?.let { (at, entry) -> if (!force && entry.first == code && now - at in 0 until 60 * 60 * 1000L) return entry.second }
    val charts = withContext(Dispatchers.Default) { withAuthorization(credentials) { catalog.weeklyCharts(code, it) } }
    if (charts.top.isNotEmpty() || charts.rising.isNotEmpty()) chartsCache = now to (code to charts)
    return charts
  }

  // Daylight FM's catalogue pools by source, with when they were fetched.
  private val stationPools = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, List<Track>>>()

  /**
   * The catalogue's songs for a Daylight FM station's [source]: the region's charts, a genre's
   * featured playlists, or each decade's hits with the world's chart. Kept half a day (on the
   * device, for every account); a failed fetch keeps the last pool, and none at all means the
   * station isn't offered.
   */
  suspend fun stationPool(
    source: StationSource,
    fast: Boolean = false,
    mood: com.sh1vvy.daylight.core.ShowMood = com.sh1vvy.daylight.core.ShowMood.BALANCED,
  ): List<Track> {
    val baseKey =
      when (source) {
        StationSource.Yours -> return emptyList()
        StationSource.Region -> "region:${regionCode ?: "auto"}"
        StationSource.Classics -> "classics"
        is StationSource.Genre -> "genre:${source.name}"
      }
    val gentle = mood == com.sh1vvy.daylight.core.ShowMood.GENTLE && source != StationSource.Genre("chill")
    val key = if (gentle) "$baseKey:gentle-v2" else baseKey
    if (fast) {
      val cached = cachedStationTracks("station-pool:$key", fastOnly = true) { emptyList() }
      if (cached.isNotEmpty()) return cached
    }
    return cachedStationTracks("station-pool:$key", fastOnly = false) { fetchStationPool(source, fast, mood) }
  }

  /**
   * New releases for a station with news, newest first: songs in the genre among Apple Music's
   * 100 most played in your storefront that came out in the last two weeks, each matched to the
   * same recording here. Their release dates are kept for the host ([releaseDate]). Empty for any
   * other station, or when nothing new is being played.
   */
  suspend fun stationFresh(source: StationSource, fast: Boolean = false): List<Track> {
    if (source is StationSource.Yours) {
      if (fast) {
        scope.launch { runCatching { stationFresh(source, fast = false) } }
        return (stationFresh(StationSource.Genre("pop", news = true), fast = true) +
            stationFresh(StationSource.Genre("hiphop", news = true), fast = true))
          .distinctBy(Track::key)
          .take(12)
      }
      // Daylight Live: fresh trending releases from pop and hip-hop
      return (stationFresh(StationSource.Genre("pop", news = true)) + stationFresh(StationSource.Genre("hiphop", news = true)))
        .distinctBy(Track::key)
        .take(12)
    }
    if (source !is StationSource.Genre || !source.news) return emptyList()
    val country = appleCountry().lowercase(Locale.ROOT)
    val cacheKey = "station-fresh:${source.name}:$country"
    if (fast) {
      val cached = cachedStationTracks(cacheKey, fastOnly = true) { emptyList() }
      if (cached.isEmpty()) scope.launch { runCatching { stationFresh(source, fast = false) } }
      return cached
    }
    val tracks =
      cachedStationTracks(cacheKey) {
        coroutineScope {
          val since = java.time.LocalDate.now().minusDays(FRESH_DAYS)
          val matchesGenre: (String) -> Boolean =
            if (source.name == "hiphop") { g ->
              val clean = g.lowercase(Locale.ROOT).filter(Char::isLetter)
              clean.startsWith("hiphop") || clean.startsWith("rap")
            } else { g ->
              g.lowercase(Locale.ROOT).filter(Char::isLetter).startsWith(source.name)
            }
          appleMostPlayed(country)
            .filter { it.genres.any(matchesGenre) && it.released >= since }
            .sortedByDescending { it.released }
            .take(12)
            .map { song ->
              async {
                val target = Track("apple", song.id, song.title, song.artist)
                runCatching { TrackMatch.queries(target).firstNotNullOfOrNull { TrackMatch.best(target, catalog.searchSongs(it)) } }.getOrNull()
                  ?.also { releaseDates[it.key] = song.released }
              }
            }
            .awaitAll()
            .filterNotNull()
        }
      }
    if (tracks.isNotEmpty())
      runCatching { store.cache(REGION_SCOPE, "station-fresh-dates") }.getOrNull()?.lines()?.forEach { line ->
        val (key, date) = line.split(' ', limit = 2).takeIf { it.size == 2 } ?: return@forEach
        runCatching { releaseDates.putIfAbsent(key, java.time.LocalDate.parse(date)) }
      }
    runCatching { store.cache(REGION_SCOPE, "station-fresh-dates", releaseDates.entries.joinToString("\n") { "${it.key} ${it.value}" }) }
    return tracks
  }

  /** When a station's new release came out, if it's one ([stationFresh]). */
  fun releaseDate(track: Track): java.time.LocalDate? = releaseDates[track.key]

  private val releaseDates = java.util.concurrent.ConcurrentHashMap<String, java.time.LocalDate>()

  private data class AppleSong(val id: String, val title: String, val artist: String, val released: java.time.LocalDate, val genres: List<String>)

  data class MusicNewsHeadline(
    val title: String,
    val summary: String,
    val source: String,
    /** The article, for opening it. */
    val link: String = "",
    /** The article's own picture, when the feed carries one. */
    val image: String = "",
    /** Feed focus: "general", "pop", "hiphop", or "new". */
    val category: String = "general",
  )

  private data class NewsFeedSource(val name: String, val url: String, val category: String)

  private var cachedHeadlines: Pair<Long, List<MusicNewsHeadline>>? = null

  /** Real-time music journalism headlines across general, pop, hip-hop, and new-release RSS feeds, cached for 2 hours. */
  suspend fun musicHeadlines(): List<MusicNewsHeadline> =
    withContext(Dispatchers.IO) {
      val now = System.currentTimeMillis()
      cachedHeadlines?.takeIf { now - it.first < 2 * 3600_000L }?.let { return@withContext it.second }

      val feeds =
        listOf(
          NewsFeedSource("Pitchfork", "https://pitchfork.com/feed/feed-news/rss", "general"),
          NewsFeedSource("Billboard", "https://www.billboard.com/music/music-news/feed/", "general"),
          NewsFeedSource("Rolling Stone", "https://www.rollingstone.com/music/music-news/feed/", "general"),
          NewsFeedSource("NME", "https://www.nme.com/news/music/feed", "general"),
          NewsFeedSource("Consequence", "https://consequence.net/category/music/feed/", "general"),
          NewsFeedSource("Billboard", "https://www.billboard.com/music/pop/feed/", "pop"),
          NewsFeedSource("Billboard", "https://www.billboard.com/music/rb-hip-hop/feed/", "hiphop"),
          NewsFeedSource("XXL", "https://www.xxlmag.com/feed/", "hiphop"),
          NewsFeedSource("Rap-Up", "https://www.rap-up.com/feed/", "hiphop"),
          NewsFeedSource("Stereogum", "https://www.stereogum.com/feed/", "new"),
          NewsFeedSource("Pitchfork", "https://pitchfork.com/feed/feed-album-reviews/rss", "new"),
        )
      val headlines =
        coroutineScope {
          feeds
            .map { feed ->
              async {
                val items = mutableListOf<MusicNewsHeadline>()
                runCatching {
                  val conn =
                    (java.net.URL(feed.url).openConnection() as java.net.HttpURLConnection).apply {
                      connectTimeout = 5_000
                      readTimeout = 7_000
                      setRequestProperty("User-Agent", "Mozilla/5.0 DaylightFM/1.0")
                    }
                  try {
                    conn.inputStream.use { input ->
                      val parser = android.util.Xml.newPullParser()
                      parser.setInput(input, null)
                      var eventType = parser.eventType
                      var inItem = false
                      var curTitle: String? = null
                      var curDesc: String? = null
                      var curLink: String? = null
                      var curImage: String? = null
                      var kept = 0
                      val imgRegex = Regex("<img[^>]+src=[\"'](https://[^\"']+)[\"']", RegexOption.IGNORE_CASE)
                      while (eventType != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                        val tag = parser.name
                        when (eventType) {
                          org.xmlpull.v1.XmlPullParser.START_TAG -> {
                            if (tag.equals("item", ignoreCase = true)) {
                              inItem = true
                              curTitle = null
                              curDesc = null
                              curLink = null
                              curImage = null
                            } else if (inItem && tag.equals("title", ignoreCase = true)) {
                              curTitle = parser.nextText()
                            } else if (inItem && tag.equals("description", ignoreCase = true)) {
                              val rawDesc = parser.nextText()
                              if (curImage == null) {
                                curImage = imgRegex.find(rawDesc)?.groupValues?.getOrNull(1)
                              }
                              curDesc = rawDesc
                            } else if (inItem && tag.equals("encoded", ignoreCase = true) && curImage == null) {
                              val rawContent = runCatching { parser.nextText() }.getOrNull().orEmpty()
                              curImage = imgRegex.find(rawContent)?.groupValues?.getOrNull(1)
                            } else if (inItem && tag.equals("link", ignoreCase = true) && parser.namespace.isNullOrEmpty()) {
                              curLink = runCatching { parser.nextText() }.getOrNull()?.trim()
                            } else if (
                              inItem &&
                                curImage == null &&
                                (tag.equals("enclosure", true) ||
                                  ((tag.equals("thumbnail", true) || tag.equals("content", true)) && "mrss" in parser.namespace.orEmpty()) ||
                                  tag.startsWith("media:"))
                            ) {
                              val url = parser.getAttributeValue(null, "url")?.trim()
                              val type = parser.getAttributeValue(null, "type").orEmpty() + parser.getAttributeValue(null, "medium").orEmpty()
                              if (url != null && url.startsWith("https://") && (type.isEmpty() || "image" in type)) curImage = url
                            }
                          }
                          org.xmlpull.v1.XmlPullParser.END_TAG -> {
                            if (tag.equals("item", ignoreCase = true)) {
                              inItem = false
                              fun plain(text: String?) =
                                text
                                  ?.let { android.text.Html.fromHtml(android.text.Html.fromHtml(it, 0).toString(), 0).toString() }
                                  ?.replace(Regex("\\s+"), " ")
                                  ?.trim()
                              val cleanTitle = plain(curTitle)
                              val cleanDesc = plain(curDesc)?.removePrefix("The post ")?.substringBefore(" appeared first on ")?.trim()
                              if (
                                !cleanTitle.isNullOrBlank() &&
                                  cleanTitle.length in 10..180 &&
                                  kept < 10 &&
                                  !isPoliticalOrNonMusicHeadline(cleanTitle, cleanDesc.orEmpty())
                              ) {
                                items.add(
                                  MusicNewsHeadline(
                                    cleanTitle,
                                    cleanDesc.orEmpty().take(240),
                                    feed.name,
                                    curLink.orEmpty().takeIf { it.startsWith("https://") }.orEmpty(),
                                    curImage.orEmpty(),
                                    feed.category,
                                  )
                                )
                                kept++
                              }
                            }
                          }
                        }
                        eventType = parser.next()
                      }
                    }
                  } finally {
                    conn.disconnect()
                  }
                }.onFailure { android.util.Log.w("Experience", "Music news feed ${feed.name} (${feed.category}) failed: $it") }
                items
              }
            }
            .awaitAll()
            .flatten()
        }
      if (headlines.isNotEmpty()) cachedHeadlines = now to headlines
      headlines
    }

  private val blockedNewsTerms =
    listOf(
      "trump",
      "biden",
      "harris",
      "obama",
      "president",
      "white house",
      "congress",
      "senate",
      "parliament",
      "election",
      "campaign",
      "republican",
      "democrat",
      "gop",
      "maga",
      "politician",
      "political",
      "politics",
      "government",
      "supreme court",
      "governor",
      "mayor",
      "endorse",
      "endorsement",
      "rally",
      "protest",
      "israel",
      "gaza",
      "ukraine",
      "russia",
      "palestine",
      "tariff",
      "deport",
      "arrested",
      "lawsuit",
      "sued",
      "sues",
      "trial",
      "prison",
      "jail",
      "sexual assault",
      "abuse",
      "dead at",
      "dies at",
      "died at",
      "obituary",
      "funeral",
      "shooting",
      "murder",
      "manslaughter",
      "indicted",
      "pleads guilty",
    )

  private fun isPoliticalOrNonMusicHeadline(title: String, summary: String): Boolean {
    val text = " ${title.lowercase(Locale.ROOT)} ${summary.lowercase(Locale.ROOT)} "
    return blockedNewsTerms.any { term ->
      val idx = text.indexOf(term)
      if (idx < 0) false
      else {
        val before = text.getOrNull(idx - 1) ?: ' '
        val after = text.getOrNull(idx + term.length) ?: ' '
        !before.isLetterOrDigit() && !after.isLetterOrDigit()
      }
    }
  }

  /**
   * Resolves the playable track (or up to 2 album tracks) referenced in a music news headline so a
   * station can intentionally spin the song or album it just talked about on air.
   */
  suspend fun resolveNewsTracks(
    query: String,
    kind: String,
    mood: com.sh1vvy.daylight.core.ShowMood,
    avoid: Set<String> = emptySet(),
  ): List<Track> =
    withContext(Dispatchers.IO) {
      val cleanQuery = query.trim()
      if (cleanQuery.length < 3) return@withContext emptyList()
      fun eligible(t: Track) = t.isCatalogAudio && t.key !in avoid
      if (kind.equals("album", ignoreCase = true)) {
        val albumTracks =
          runCatching {
              val card = withAuthorization(credentials) { catalog.search(cleanQuery, SearchKind.ALBUMS).cards }.firstOrNull { it.browseId != null }
              if (card?.browseId != null) {
                withAuthorization(credentials) { catalog.collectionPage(card.browseId!!, null, it) }.tracks
              } else emptyList()
            }
            .getOrDefault(emptyList())
            .filter(::eligible)
        val moodFit = albumTracks.filter { com.sh1vvy.daylight.core.fitsMood(it, mood) }
        val pickedAlbum = (moodFit.ifEmpty { albumTracks }).distinctBy(Track::key).take(2)
        if (pickedAlbum.isNotEmpty()) return@withContext pickedAlbum
      }
      val songs =
        runCatching { catalog.searchSongs(cleanQuery) }
          .getOrDefault(emptyList())
          .filter(::eligible)
      val moodSongs = songs.filter { com.sh1vvy.daylight.core.fitsMood(it, mood) }
      val maxCount = if (kind.equals("album", ignoreCase = true)) 2 else 1
      (moodSongs.ifEmpty { songs }).distinctBy(Track::key).take(maxCount)
    }

  /** Apple Music's 100 most played songs in [country]'s storefront, from its public RSS feed. */
  private suspend fun appleMostPlayed(country: String): List<AppleSong> =
    withContext(Dispatchers.IO) {
      val connection = java.net.URL("https://rss.marketingtools.apple.com/api/v2/$country/music/most-played/100/songs.json").openConnection() as java.net.HttpURLConnection
      connection.connectTimeout = 8_000
      connection.readTimeout = 12_000
      try {
        val results = org.json.JSONObject(connection.inputStream.bufferedReader().use { it.readText() }).getJSONObject("feed").getJSONArray("results")
        (0 until results.length()).mapNotNull { i ->
          val r = results.getJSONObject(i)
          runCatching {
              val genres = r.optJSONArray("genres")?.let { g -> (0 until g.length()).map { g.getJSONObject(it).getString("name") } }.orEmpty()
              AppleSong(r.getString("id"), r.getString("name"), r.getString("artistName"), java.time.LocalDate.parse(r.getString("releaseDate")), genres)
            }
            .getOrNull()
        }
      } finally {
        connection.disconnect()
      }
    }

  /** Tracks kept half a day (on the device, for every account) under [key]; a failed fetch keeps the last. */
  private suspend fun cachedStationTracks(key: String, fastOnly: Boolean = false, fetch: suspend () -> List<Track>): List<Track> =
    withContext(Dispatchers.Default) {
      val now = System.currentTimeMillis()
      stationPools[key]?.let { (at, tracks) -> if (now - at in 0 until POOL_MS) return@withContext tracks }
      val saved =
        runCatching { store.cache(REGION_SCOPE, key) }.getOrNull()?.split('\n', limit = 2)?.takeIf { it.size == 2 }?.let { (at, raw) ->
          runCatching { at.toLong() to CatalogJson.decodeTracks(raw) }.getOrNull()
        }
      if (saved != null && now - saved.first in 0 until POOL_MS) return@withContext saved.second.also { stationPools[key] = saved }
      if (fastOnly) return@withContext saved?.second.orEmpty()
      val fresh =
        try {
          catalogAudio(fetch()).distinctBy(Track::key)
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (error: Exception) {
          android.util.Log.w("Station", "$key failed: $error")
          emptyList()
        }
      android.util.Log.d("Station", "$key: ${fresh.size} songs")
      if (fresh.isEmpty()) return@withContext saved?.second.orEmpty()
      stationPools[key] = now to fresh
      runCatching { store.cache(REGION_SCOPE, key, "$now\n${CatalogJson.encodeTracks(fresh)}") }
      fresh
    }

  /** The country Local Radio plays, by name ("India"); null when it's left to the network. */
  fun stationRegionName(): String? = regionName(regionCode ?: Locale.getDefault().country)

  /** The music region a shared station is heard in (its two-letter country code). */
  fun stationRegion(): String = appleCountry().uppercase()

  private suspend fun fetchStationPool(
    source: StationSource,
    fast: Boolean = false,
    mood: com.sh1vvy.daylight.core.ShowMood = com.sh1vvy.daylight.core.ShowMood.BALANCED,
  ): List<Track> = coroutineScope {
    val gentle = mood == com.sh1vvy.daylight.core.ShowMood.GENTLE
    val tracks =
      when (source) {
        StationSource.Yours -> emptyList()
        StationSource.Region -> {
          val charts = async { weeklyCharts().let { it.top + it.rising } + regionPool?.songs.orEmpty() }
          if (gentle) {
            val chill = async { runCatching { genrePlaylists("chill", if (fast) 1 else 2) { title -> STATION_GENTLE_WORDS.any { it in title } } }.getOrDefault(emptyList()) }
            com.sh1vvy.daylight.core.orderByMood(charts.await().filter { com.sh1vvy.daylight.core.fitsMood(it, mood) } + chill.await(), mood)
          } else {
            charts.await()
          }
        }
        // Mostly the decades' hits; the world's chart brings in what's biggest now (except during gentle overnight shows).
        StationSource.Classics -> {
          if (gentle) {
            val softClassics = async { searchPlaylists(listOf("soft rock classics", "late night classics"), if (fast) 1 else 2) }
            val decades = genrePlaylists("decades", if (fast) 1 else 3) { title -> STATION_GENTLE_WORDS.any { it in title } || title.startsWith("the hits") }
            com.sh1vvy.daylight.core.orderByMood((softClassics.await() + decades).filter { com.sh1vvy.daylight.core.fitsMood(it, mood) }, mood)
          } else {
            val world = async { runCatching { withAuthorization(credentials) { catalog.weeklyCharts(GLOBAL_CHARTS, it) }.top }.getOrDefault(emptyList()) }
            val decades = genrePlaylists("decades", if (fast) 2 else 6) { it.startsWith("the hits") }
            decades + world.await()
          }
        }
        is StationSource.Genre -> {
          if (gentle && source.name != "chill") {
            val queries =
              when (source.name) {
                "pop" -> listOf("chill pop", "soft pop hits", "late night pop")
                "hiphop" -> listOf("chill hip hop", "melodic rap chill", "late night hip hop")
                else -> listOf("chill ${source.name}", "soft ${source.name}")
              }
            val gentleLists = async { searchPlaylists(queries, if (fast) 1 else 2) }
            val balancedGenre = async { genrePlaylists(source.name, 1) { title -> STATION_GENTLE_WORDS.any { it in title } || STATION_HIT_WORDS.any { it in title } } }
            val combined = gentleLists.await() + balancedGenre.await()
            com.sh1vvy.daylight.core.orderByMood(combined.filter { com.sh1vvy.daylight.core.fitsMood(it, mood) }.ifEmpty { combined }, mood)
          } else {
            val picked = genrePlaylists(source.name, if (fast) 2 else 4) { title -> STATION_HIT_WORDS.any { it in title } }
            picked
          }
        }
      }
    com.sh1vvy.daylight.core.orderByMood(tracks.filter { com.sh1vvy.daylight.core.fitsMood(it, mood) }.ifEmpty { tracks }, mood)
  }

  /** Searches YouTube Music for curated playlists matching [queries] and fetches up to [perQuery] playlists per query. */
  private suspend fun searchPlaylists(queries: List<String>, perQuery: Int): List<Track> = coroutineScope {
    val cards =
      queries
        .map { q ->
          async {
            runCatching { withAuthorization(credentials) { catalog.search(q, SearchKind.PLAYLISTS).cards } }
              .getOrDefault(emptyList())
              .filter { it.browseId?.startsWith("VL") == true }
              .take(perQuery)
          }
        }
        .awaitAll()
        .flatten()
        .distinctBy { it.browseId }
    cards
      .map { card ->
        async {
          runCatching { withAuthorization(credentials) { catalog.collectionPage(card.browseId!!, null, it) }.tracks }
            .getOrDefault(emptyList())
        }
      }
      .awaitAll()
      .flatten()
  }

  /**
   * The first page of up to [count] featured playlists on the catalogue's genre or mood page named
   * [name] (letters only), [preferred] ones first ([only]: nothing else). "Presenting <artist>" lists are one artist each,
   * so they're left out.
   */
  private suspend fun genrePlaylists(name: String, count: Int, only: Boolean = false, preferred: (String) -> Boolean): List<Track> = coroutineScope {
    fun letters(text: String) = text.lowercase(Locale.ROOT).filter(Char::isLetter)
    val card = withAuthorization(credentials) { catalog.categories(it) }.firstOrNull { letters(it.title).startsWith(name) } ?: return@coroutineScope emptyList()
    val lists =
      category(card).sections.flatMap { it.cards }.filter { it.browseId?.startsWith("VL") == true && !letters(it.title).startsWith("presenting") }.distinctBy { it.browseId }
    val (first, rest) = lists.partition { preferred(it.title.lowercase(Locale.ROOT)) }
    android.util.Log.d("Station", "$name: ${lists.size} lists, picked ${(if (only) first else first + rest).take(count).map { it.title }}")
    (if (only) first else first + rest)
      .take(count)
      .map { list -> async { runCatching { withAuthorization(credentials) { catalog.collectionPage(list.browseId!!, null, it) }.tracks }.getOrDefault(emptyList()) } }
      .awaitAll()
      .flatten()
  }

  /** The page's artist, shelves and credited artists for an album or playlist. */
  /** What sits below an album's or playlist's songs, as last shown, and when it was fetched. */
  data class SavedExtras(val moreBy: HomeSection?, val similar: HomeSection?, val featured: List<CatalogCard>, val checkedAt: Long)

  suspend fun savedExtras(id: String): SavedExtras? =
    withContext(Dispatchers.Default) {
      val raw = musicCache(scopeId, "collection:more:$id") ?: return@withContext null
      runCatching {
          val (stamp, shelves, featured) = raw.split('\n', limit = 3)
          val sections = CatalogJson.decodeHome(shelves).sections
          SavedExtras(sections.find { it.id == "more-by" }, sections.find { it.id == "similar" }, CatalogJson.decodeCards(featured), stamp.toLong())
        }
        .getOrNull()
    }

  suspend fun saveExtras(id: String, moreBy: HomeSection?, similar: HomeSection?, featured: List<CatalogCard>) =
    withContext(Dispatchers.Default) {
      val shelves = CatalogJson.encodeHome(HomeFeed(listOfNotNull(moreBy, similar)))
      store.cache(scopeId, musicKey("collection:more:$id"), "${System.currentTimeMillis()}\n$shelves\n${CatalogJson.encodeCards(featured)}")
    }

  suspend fun collectionExtras(id: String): com.sh1vvy.daylight.core.CollectionExtras =
    withContext(Dispatchers.Default) { withAuthorization(credentials) { catalog.collectionExtras(id, it) } }

  private val portraits =
    object : LinkedHashMap<String, String?>(64, .75f, true) {
      override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String?>?) = size > 128
    }

  /** An artist's portrait by their id, looked up once and kept. */
  suspend fun artistPortrait(id: String): String? {
    synchronized(portraits) { if (id in portraits) return portraits[id] }
    val scope = scopeId
    // Kept on disk too: a portrait found once is there on the first frame next launch.
    val url =
      store.cache(scope, "portrait:$id")
        ?: runCatching { withAuthorization(credentials) { catalog.artistImage(id, it) } }.getOrNull()?.also { store.cache(scope, "portrait:$id", it) }
    synchronized(portraits) { portraits[id] = url }
    return url
  }


  private val versions =
    object : LinkedHashMap<String, Track?>(64, .75f, true) {
      override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Track?>?) = size > 256
    }

  /**
   * The same recording's other version: a music video's official audio, or a song's music video.
   * Strictly matched; null is a normal answer and is remembered, like a match.
   */
  suspend fun otherVersion(track: Track): Track? {
    if (!track.isPlayableMusic) return null
    synchronized(versions) { if (track.key in versions) return versions[track.key] }
    val found =
      try {
        TrackMatch.queries(track).firstNotNullOfOrNull { query ->
          val candidates =
            if (track.isMusicVideo) catalog.searchSongs(query) else catalog.searchVideos(query)
          TrackMatch.best(track, candidates, videoDrift = true)
        }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        return null // Unreachable: don't remember a failure as "no other version".
      }
    synchronized(versions) { versions[track.key] = found }
    return found
  }

  private val apple = com.sh1vvy.daylight.youtube.AppleCatalog()

  /** Apple's storefront: the chosen music region, else the phone's country. */
  private fun appleCountry(): String =
    regionCode ?: java.util.Locale.getDefault().country.takeIf { it.length == 2 } ?: "US"


  /** Saved genres by artist ("" when Apple has none), for Replay's top genres. */
  suspend fun savedGenre(name: String): String? = store.cache(scopeId, "genre:${com.sh1vvy.daylight.core.SearchMatcher.normalize(name)}")

  /** Asks Apple for [name]'s genre and saves the answer, found or not. Null if the request failed. */
  suspend fun fetchGenre(name: String): String? {
    val id = scopeId
    val genre = runCatching { apple.artistGenre(name, appleCountry()) }.getOrElse { return null }.orEmpty()
    store.cache(id, "genre:${com.sh1vvy.daylight.core.SearchMatcher.normalize(name)}", genre)
    return genre
  }

  private val albumMotion = com.sh1vvy.daylight.youtube.AppleAlbumMotion()
  private val motions =
    object : LinkedHashMap<String, String?>(32, .75f, true) {
      override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String?>?) = size > 128
    }

  /**
   * Apple Music's looping motion cover for [track]'s album, when it has one; null otherwise. The
   * answer per album, found or not, is remembered (on disk too) so each album is looked up once.
   */
  suspend fun motionArtwork(track: Track): String? {
    val album = track.albumTitle?.takeIf(String::isNotBlank)
    // Per album when known; per song otherwise (the song is how its album gets found).
    val key = if (album != null) "${album.lowercase()}|${track.artist.lowercase()}" else "song:${track.key}"
    synchronized(motions) { if (key in motions) return motions[key] }
    store.cache(APPLE_SCOPE, "motion:$key")?.let { saved ->
      val url = saved.takeIf(String::isNotEmpty)
      synchronized(motions) { motions[key] = url }
      return url
    }
    val found =
      try {
        albumMotion.find(track.title, track.artist, album, track.durationMs, appleCountry())
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        return null // Unreachable: ask again next time.
      }
    synchronized(motions) { motions[key] = found }
    try {
      store.cache(APPLE_SCOPE, "motion:$key", found.orEmpty())
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      /* Looked up again next launch. */
    }
    return found
  }

  private val recordings =
    object : LinkedHashMap<String, Track?>(64, .75f, true) {
      override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Track?>?) = size > 512
    }

  /**
   * The YouTube Music recording of an Apple song or a song from Last.fm history, strictly matched
   * (same song, same version, a shared artist, runtime within 30 s when known). An Apple song
   * carries Apple's larger artwork over. Null when YouTube Music doesn't have it; a found match is
   * remembered on disk. A YouTube track is returned as it is.
   */
  suspend fun recording(track: Track): Track? {
    val fromApple = track.provider == com.sh1vvy.daylight.youtube.AppleCatalog.PROVIDER
    if (!fromApple && track.provider != com.sh1vvy.daylight.core.OUTSIDE_PROVIDER) return track
    synchronized(recordings) { if (track.key in recordings) return recordings[track.key] }
    val key = if (fromApple) "apple-recording:${track.sourceId}" else "listened-recording:${track.sourceId}"
    store.cache(APPLE_SCOPE, key)?.let { raw ->
      CatalogJson.decodeTracks(raw).firstOrNull()?.let { saved ->
        synchronized(recordings) { recordings[track.key] = saved }
        return saved
      }
    }
    val found =
      try {
        TrackMatch.queries(track).firstNotNullOfOrNull { query -> TrackMatch.best(track, catalog.searchSongs(query)) }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        return null // Unreachable: don't remember a failure as "not on YouTube Music".
      }?.let { if (fromApple) it.copy(artwork = track.artwork ?: it.artwork) else it }
    synchronized(recordings) { recordings[track.key] = found }
    if (found != null)
      try {
        store.cache(APPLE_SCOPE, key, CatalogJson.encodeTracks(listOf(found)))
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        /* Matched again next time. */
      }
    return found
  }

  /**
   * The YouTube Music album for an Apple album card: same title (Apple's "- Single"/"- EP"
   * already dropped) by the same lead artist. Keeps Apple's artwork. Null when there isn't one.
   */
  suspend fun youtubeAlbum(card: CatalogCard, artist: String): CatalogCard? {
    val fold = { text: String -> com.sh1vvy.daylight.core.SearchMatcher.normalize(text).replace(" ", "") }
    val title = fold(TrackMatch.parse(card.title, artist).core.ifBlank { card.title })
    val lead = TrackMatch.artists(artist).firstOrNull() ?: return null
    val cards = catalog.search("$artist ${card.title}", SearchKind.ALBUMS).cards
    return cards
      .firstOrNull { candidate ->
        candidate.browseId != null &&
          fold(TrackMatch.parse(candidate.title, artist).core.ifBlank { candidate.title }) == title &&
          lead in fold(candidate.subtitle)
      }
      ?.copy(artwork = card.artwork)
  }

  suspend fun radio(track: Track): List<Track> {
    if (!track.isCatalogAudio) return emptyList()
    val id = scopeId
    val tracks = catalogAudio(withAuthorization(credentials) { catalog.radio(track, it) })
    try {
      store.cache(id, musicKey("radio-picks"), CatalogJson.encodeTracks(tracks.take(50)))
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      /* Fresh radio must remain playable if the optional cache is full. */
    }
    if (id == scopeId) mutable.update { old -> old.copy(recommendations = tracks.take(50)) }
    return tracks
  }

  /**
   * The catalogue's radio for a Daylight FM station's seed. Unlike [radio] it leaves your
   * recommendations alone: a station writing its hour isn't something you asked to hear.
   */
  suspend fun stationRadio(track: Track): List<Track> =
    if (!track.isCatalogAudio) emptyList() else catalogAudio(withAuthorization(credentials) { catalog.radio(track, it) })

  /** An artist's portrait found by name alone (cached), for artists known only from what you play. */
  suspend fun portraitByName(name: String): String? {
    val id = scopeId
    val key = "artist-name:${com.sh1vvy.daylight.core.SearchMatcher.normalize(name)}"
    return store.cache(id, key) ?: runCatching { catalog.findArtistImage(name) }.getOrNull()?.also { store.cache(id, key, it) }
  }

  /** A saved portrait: [url] null means we looked and found none. Looked at again after [freshFor]. */
  private data class Portrait(val url: String?, val checkedAt: Long, val freshFor: Long) {
    fun fresh(now: Long) = now - checkedAt in 0 until freshFor
  }

  /** The account's portraits by artist id, saved as one entry beside the library. */
  @Volatile private var portraitBook: Pair<String, Map<String, Portrait>> = "" to emptyMap()
  private val portraitLock = Mutex()
  private val portraitGate = Semaphore(3)

  private fun savedPortrait(personId: String) =
    portraitBook.takeIf { it.first == scopeId }?.second?.get(personId)?.url

  /**
   * Reads the account's saved portraits (one row) before [artists] is built, so it is built with
   * them. Portraits saved one per row by older builds are folded in once.
   */
  private suspend fun withSavedPortraits(
    id: String,
    artists: () -> List<LibraryArtist>,
  ): List<LibraryArtist> =
    portraitLock.withLock {
      val book =
        store.cache(id, PORTRAITS_KEY)?.let { runCatching { decodePortraits(it) }.getOrNull() }
          ?: emptyMap()
      portraitBook = id to book
      val list = artists()
      val now = System.currentTimeMillis()
      val legacy =
        list
          .filter { it.artwork == null && it.id !in book }
          .mapNotNull { person ->
            store.cache(id, "artist:${person.id}")?.let { person.id to Portrait(it, now, PORTRAIT_FOUND) }
          }
          .toMap()
      if (legacy.isEmpty()) return@withLock list
      val merged = book + legacy
      portraitBook = id to merged
      store.cache(id, PORTRAITS_KEY, encodePortraits(merged))
      list.map { person -> legacy[person.id]?.url?.let { person.copy(artwork = it) } ?: person }
    }

  /**
   * Finds portraits for artists without one (or whose portrait is a week old), a few at a time,
   * saving and publishing each batch with one state update.
   */
  private suspend fun resolvePortraits(id: String) {
    if (id != scopeId) return
    val now = System.currentTimeMillis()
    val book = portraitBook.takeIf { it.first == id }?.second ?: return
    // Artwork the catalog sent with the artist needs no lookup; artwork from an old check does.
    val due =
      mutable.value.artists.filter { person ->
        val saved = book[person.id]
        saved?.fresh(now) != true && (person.artwork == null || saved != null)
      }
    for (batch in due.chunked(PORTRAIT_BATCH)) {
      if (id != scopeId) return
      val found =
        coroutineScope {
          batch
            .map { person ->
              async { person.id to portraitGate.withPermit { lookUpPortrait(person, book[person.id]) } }
            }
            .awaitAll()
            .toMap()
        }
      publishPortraits(id, found)
    }
  }

  private suspend fun lookUpPortrait(person: LibraryArtist, saved: Portrait?): Portrait {
    val result =
      withTimeoutOrNull(8_000) {
        try {
          Result.success(
            if (person.id.startsWith("UC"))
              withAuthorization(credentials) { catalog.artistImage(person.id, it) }
            else catalog.findArtistImage(person.name)
          )
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (error: Exception) {
          Result.failure(error)
        }
      }
    val url = result?.getOrNull()?.takeIf(String::isNotBlank) ?: saved?.url
    val freshFor =
      when {
        result?.isSuccess != true -> PORTRAIT_FAILED
        url == null -> PORTRAIT_MISSING
        else -> PORTRAIT_FOUND
      }
    return Portrait(url, System.currentTimeMillis(), freshFor)
  }

  private suspend fun publishPortraits(id: String, found: Map<String, Portrait>) {
    if (found.isEmpty()) return
    portraitLock.withLock {
      if (id != scopeId || portraitBook.first != id) return
      val merged =
        (portraitBook.second + found)
          .entries
          .sortedByDescending { it.value.checkedAt }
          .take(PORTRAIT_LIMIT)
          .associate { it.key to it.value }
      portraitBook = id to merged
      store.cache(id, PORTRAITS_KEY, encodePortraits(merged))
    }
    val changed = found.filterValues { it.url != null }
    if (changed.isEmpty() || id != scopeId) return
    mutable.update { old ->
      if (old.artists.none { person -> changed[person.id]?.let { it.url != person.artwork } == true })
        old
      else
        old.copy(
          artists =
            old.artists.map { person ->
              val url = changed[person.id]?.url
              if (url != null && url != person.artwork) person.copy(artwork = url) else person
            }
        )
    }
  }

  private fun encodePortraits(book: Map<String, Portrait>) =
    org.json.JSONObject()
      .apply {
        book.forEach { (key, portrait) ->
          put(
            key,
            org.json.JSONObject()
              .put("url", portrait.url ?: org.json.JSONObject.NULL)
              .put("checkedAt", portrait.checkedAt)
              .put("freshFor", portrait.freshFor),
          )
        }
      }
      .toString()

  private fun decodePortraits(raw: String): Map<String, Portrait> {
    val json = org.json.JSONObject(raw)
    return json.keys().asSequence().associateWith { key ->
      val entry = json.getJSONObject(key)
      Portrait(
        entry.optString("url").takeIf { !entry.isNull("url") && it.isNotBlank() },
        entry.optLong("checkedAt"),
        entry.optLong("freshFor"),
      )
    }
  }

  /** One artist's portrait, for a screen showing that artist alone (search). */
  suspend fun artistImage(person: LibraryArtist) {
    if (person.artwork != null) return
    val id = scopeId
    val key = "$id:${person.id}"
    if (!artistJobs.add(key)) return
    try {
      val saved = portraitBook.takeIf { it.first == id }?.second?.get(person.id)
      val portrait =
        saved?.takeIf { it.fresh(System.currentTimeMillis()) } ?: lookUpPortrait(person, saved)
      publishPortraits(id, mapOf(person.id to portrait))
    } finally {
      artistJobs.remove(key)
    }
  }

  private suspend fun <T> withAuthorization(
    identity: AccountCredentials?,
    block: suspend (CatalogAuth?) -> T,
  ): T {
    var auth: CatalogAuth? = null
    return try {
      auth = identity?.let { authorize(it.session) }
      block(auth)
    } catch (error: AccountExpired) {
      auth?.let { invalidateAuthorization(it) }
      if (identity === credentials) mutable.update { it.copy(needsSignIn = true) }
      throw error
    }
  }

  private fun guestArtists(
    tracks: List<Track>,
    shown: Map<String, LibraryArtist> = mutable.value.artists.associateBy(LibraryArtist::id),
  ): List<LibraryArtist> =
    tracks
      .groupBy { it.artist.lowercase(Locale.ROOT).filter(Char::isLetterOrDigit) }
      .filterKeys { it.isNotBlank() }
      .map { (id, songs) ->
        LibraryArtist(
          "local:$id",
          songs.first().artist,
          shown["local:$id"]?.artwork ?: savedPortrait("local:$id"),
          songs.map(Track::key),
        )
      }
      .sortedBy { it.name.lowercase(Locale.ROOT) }

  private fun libraryArtists(
    artists: List<LibraryArtist>,
    likes: List<Track>,
  ): List<LibraryArtist> {
    val keys = likes.map(Track::key).toSet()
    val shown = mutable.value.artists.associateBy(LibraryArtist::id)
    val remote =
      artists
        .map { person ->
          person.copy(
            artwork = person.artwork ?: shown[person.id]?.artwork ?: savedPortrait(person.id),
            trackKeys = person.trackKeys.filter { it in keys },
          )
        }
        .filter { it.trackKeys.isNotEmpty() && it.name.isNotBlank() }
    val covered = remote.flatMapTo(hashSetOf()) { it.trackKeys }
    val derived = guestArtists(likes.filter { it.key !in covered }, shown)
    fun merge(group: List<LibraryArtist>) =
      group
        .first()
        .copy(
          artwork = group.firstNotNullOfOrNull { it.artwork },
          trackKeys = group.flatMap { it.trackKeys }.distinct(),
        )
    return (remote + derived)
      .groupBy(LibraryArtist::id)
      .values
      .map(::merge)
      .groupBy { person ->
        person.name.lowercase(Locale.ROOT).filter(Char::isLetterOrDigit).ifBlank { person.id }
      }
      .values
      .map(::merge)
      .sortedBy { it.name.lowercase(Locale.ROOT) }
  }

  /**
   * Home, as the canary built it: the account's own feed plus two prepared continuation pages
   * (2.5 s budget), the account's listening history as "Recents" (signed in only), and new
   * releases as a lower-priority supplement after the prepared pages. Fresh for five minutes.
   */
  private fun homeRepository() =
    HomeRepository<FeedKey, HomeSection>(
      scope,
      primary = { key ->
        val page = feedCall(key, HOME) { auth -> catalog.homePage(auth) }
        HomeBatch(catalogMusicFeed(HomeFeed(page.sections)).sections, page.continuation)
      },
      recent = { key ->
        val auth = feedAuthFor(key) ?: return@HomeRepository null
        val songs = catalogAudio(catalog.history(auth)).take(RECENTS_LIMIT)
        if (songs.isEmpty()) null
        else
          HomeSection(
            "recents",
            RECENTS_TITLE,
            songs.map { CatalogCard(it.key, it.title, it.artist, it.artwork, track = it, kind = "song") },
          )
      },
      extras =
        listOf({ key: FeedKey ->
          catalogMusicFeed(catalog.newReleases(feedAuthFor(key))).sections
        }),
      more = { key, token ->
        val page = feedCall(key, HOME) { auth -> catalog.homePage(auth, token) }
        HomeBatch(catalogMusicFeed(HomeFeed(page.sections)).sections, page.continuation)
      },
      read = { key -> cachedSnapshot(key.scope, HOME) },
      save = { key, snapshot, current ->
        try {
          feedSnapshots.write(SnapshotKey(key.scope, HOME), snapshot, current)
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: Exception) {
          /* A full disk keeps the previous snapshot; the fresh feed is still shown. */
        }
      },
      title = HomeSection::title,
      browseIds = { section -> section.cards.mapTo(HashSet()) { it.id } },
      itemCount = { it.cards.size },
      isRecent = { it.title.equals(RECENTS_TITLE, true) || it.title.equals("Recently played", true) },
      preparedPages = 2,
      preparationTimeoutMillis = 2_500,
      freshForMillis = 5 * 60_000,
      preparedBeforeExtras = true,
    )

  /** The signed-in web session for stream lookups; null when signed out or signed in only with Google. */
  suspend fun playbackAuth(): CatalogAuth.Cookie? {
    val epoch = generation
    val auth =
      feedAuth?.takeIf { it.first == epoch }?.second
        ?: try {
          credentials?.let { authorize(it.session) }
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: Exception) {
          null
        }
    return auth as? CatalogAuth.Cookie
  }

  private suspend fun feedAuthFor(key: FeedKey): CatalogAuth? {
    if (key.epoch != generation) throw CancellationException("Account changed")
    return feedAuth?.takeIf { it.first == key.epoch }?.second
      ?: credentials?.let { authorize(it.session) }
  }

  private suspend fun <T> feedCall(key: FeedKey, kind: String, call: suspend (CatalogAuth?) -> T): T =
    try {
      call(feedAuthFor(key))
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (error: Exception) {
      // A request cut short because a newer load of the same feed took over isn't a failure.
      if (superseded(error)) throw CancellationException("Feed load superseded")
      feedFailures[kind] = error
      throw error
    }

  private suspend fun superseded(error: Exception) =
    error is java.io.InterruptedIOException || !currentCoroutineContext().isActive

  private fun feedRepository(kind: String) =
    HomeRepository<FeedKey, HomeSection>(
      scope,
      primary = { key -> HomeBatch(fetchFeed(key, kind).sections, null) },
      recent = { null },
      extras = emptyList(),
      more = { _, _ -> HomeBatch(emptyList(), null) },
      read = { key -> cachedSnapshot(key.scope, kind) },
      save = { key, snapshot, current ->
        try {
          feedSnapshots.write(SnapshotKey(key.scope, kind), snapshot, current)
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: Exception) {
          /* A full disk keeps the previous snapshot; the fresh feed is still shown. */
        }
      },
      title = HomeSection::title,
      browseIds = { emptySet() },
      itemCount = { it.cards.size },
      isRecent = { false },
    )

  private suspend fun fetchFeed(key: FeedKey, kind: String): HomeFeed {
    try {
      if (key.epoch != generation) throw CancellationException("Account changed")
      val auth =
        feedAuth?.takeIf { it.first == key.epoch }?.second
          ?: credentials?.let { authorize(it.session) }
      return catalogMusicFeed(catalog.home(auth, kind == DISCOVER))
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (error: Exception) {
      if (superseded(error)) throw CancellationException("Feed load superseded")
      feedFailures[kind] = error
      throw error
    }
  }

  /** Joins this account's feed load; a failure keeps the repository's last good sections. */
  private suspend fun feed(
    feeds: HomeRepository<FeedKey, HomeSection>,
    kind: String,
    key: FeedKey,
    force: Boolean,
    signedIn: Boolean = false,
  ): Result<HomeFeed> {
    feedFailures.remove(kind)
    feeds.load(key, signedIn = signedIn, force = force).join()
    val state = feeds.state.value
    feedFailures[kind]?.let {
      return Result.failure(it)
    }
    return if (state.key == key) Result.success(HomeFeed(state.sections))
    else Result.failure(CancellationException("Feed superseded"))
  }

  private suspend fun cachedFeed(id: String, kind: String): HomeFeed =
    cachedSnapshot(id, kind)?.let { HomeFeed(FeedSnapshotCodec.sections(it)) } ?: HomeFeed()

  private suspend fun cachedSnapshot(id: String, kind: String): HomeSnapshot<HomeSection>? {
    val key = SnapshotKey(id, kind)
    try {
      feedSnapshots.read(key)?.let {
        return it
      }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      /* An unreadable snapshot falls back to the network like an empty one. */
    }
    // Feeds used to live as JSON in catalog_cache. Move them over once, marked as never
    // confirmed online, so they show instantly and are refreshed on the next pass.
    val raw = musicCache(id, kind) ?: return null
    val legacy =
      runCatching { catalogMusicFeed(CatalogJson.decodeHome(raw)) }.getOrDefault(HomeFeed())
    val snapshot = HomeSnapshot(legacy.sections, null, emptyList(), 0)
    try {
      if (feedSnapshots.write(key, snapshot)) store.dropCache(id, musicKey(kind), kind)
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      /* Leave the old row in place and try again on the next launch. */
    }
    return snapshot.takeIf { legacy.sections.isNotEmpty() }
  }

  private fun musicKey(name: String) = "music-v1:$name"

  /** Read old caches defensively without deleting the only copy of a saved library. */
  private suspend fun musicCache(id: String, name: String): String? =
    store.cache(id, musicKey(name)) ?: store.cache(id, name)

  private fun homeSource(
    home: HomeFeed,
    likes: List<Track>,
    history: List<Track>,
    recommendations: List<Track>,
  ) =
    when {
      credentials?.session is AccountSession.LegacyCookie && home.sections.isNotEmpty() ->
        HomeSource.PERSONALIZED
      likes.isNotEmpty() || history.isNotEmpty() || recommendations.isNotEmpty() -> HomeSource.LOCAL
      else -> HomeSource.DISCOVERY
    }

  /** Only the original catalog identity may upgrade a saved like/history/queue reference. */
  private suspend fun validateSavedMusic(
    id: String,
    epoch: Int,
    tracks: List<Track>,
  ): Map<String, Track> {
    val saved =
      try {
        store.cache(id, musicKey("validated-tracks"))?.let(CatalogJson::decodeTracks).orEmpty()
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        emptyList()
      }
    val previous = saved.filter(Track::isCatalogAudio).associateByTo(linkedMapOf(), Track::key)
    val now = System.currentTimeMillis()
    val candidates =
      tracks
        .distinctBy(Track::key)
        .filter {
          !it.isCatalogAudio &&
            it.key !in previous &&
            now - (validationAttempts[it.key] ?: 0L) >= 30 * 60_000
        }
        .take(12)
    val completed = java.util.concurrent.ConcurrentLinkedQueue<Track>()
    // Revalidating an upgrade is optional background metadata work, with a total budget.
    withTimeoutOrNull(2_500) {
      candidates
        .map { track ->
          async {
            validationGate.withPermit {
              if (epoch != generation) return@withPermit null
              validationAttempts[track.key] = now
              try {
                catalogTrack(track)
                  ?.takeIf { it.isCatalogAudio && it.key == track.key }
                  ?.also(completed::add)
              } catch (cancelled: CancellationException) {
                validationAttempts[track.key] = now - 29 * 60_000
                throw cancelled
              } catch (_: Exception) {
                // A connection failure isn't negative catalog proof. Retry it sooner.
                validationAttempts[track.key] = now - 29 * 60_000
                null
              }
            }
          }
        }
        .awaitAll()
    }
    if (epoch != generation) return emptyMap()
    val verified = completed.toList()
    verified.forEach { track ->
      store.updateTrackMetadata(track)
      previous[track.key] = track
    }
    if (verified.isNotEmpty())
      store.cache(
        id,
        musicKey("validated-tracks"),
        CatalogJson.encodeTracks(previous.values.toList().takeLast(256)),
      )
    return previous
  }

  private data class FeedKey(val scope: String, val epoch: Int)

  private companion object {
    const val HOME = "home"
    const val DISCOVER = "discover"
    const val RECENTS_TITLE = "Recents"
    const val REGION_SETTING = "music-region"
    const val PORTRAITS_KEY = "artist-portraits"
    const val PORTRAIT_BATCH = 8
    const val PORTRAIT_LIMIT = 1024
    const val PORTRAIT_FOUND = 7 * 24 * 60 * 60_000L
    const val PORTRAIT_MISSING = 24 * 60 * 60_000L
    const val PORTRAIT_FAILED = 60_000L
    const val PREFER_MUSIC_SETTING = "prefer-music-only"
    const val REGION_SCOPE = "device"
    private const val POOL_MS = 12 * 60 * 60 * 1000L
    /** How recent a song must be to count as a new release on a station with news. */
    private const val FRESH_DAYS = 14L
    /** A genre's playlists that are its hits rather than a corner of it. */
    private val STATION_HIT_WORDS = listOf("hits", "essentials", "hotlist", "biggest", "classics", "certified", "best of")
    /** Softer, late-night playlists within a genre for gentle overnight shows. */
    private val STATION_GENTLE_WORDS = listOf("chill", "soft", "late", "night", "acoustic", "mellow", "slow", "ballad", "smooth", "lofi", "lo-fi", "r&b", "soul", "easy", "relax", "sleep")
    const val REGION_FRESH_MS = 24 * 60 * 60_000L
    const val LIBRARY_FRESH_MS = 15 * 60_000L
    const val LIBRARY_SYNCED = "library-synced-at"
    const val PLAYLISTS = "playlists"
    const val WARM_GAP_MS = 400L
    const val REGION_SEED_ARTISTS = 8
    const val RECENTS_LIMIT = 20
    // YouTube Music history: how often it's read again, and how many pages one run reads at most.
    const val HISTORY_REST_MS = 30 * 60_000L
    const val HISTORY_PAGES = 60
  }

  private data class Quad(
    val home: Result<HomeFeed>,
    val discover: Result<HomeFeed>,
    val likes: Result<LikedCollection>,
    val playlists: Result<List<CatalogCard>>,
  )
}

/** An automatic refresh that left a freshly synced library alone; not a failure. */
private object LibraryFresh : Exception("library is fresh", null, false, false) {
  private fun readResolve(): Any = LibraryFresh
}

private val artworkSize = Regex("(?<=[=-])([wh])[0-9]+")

/**
 * Keeps a playlist's current cover URL when the new one is the same image at another size, so the
 * cover isn't fetched again under a new key.
 */
private fun List<CatalogCard>.keepingArtwork(previous: List<CatalogCard>): List<CatalogCard> {
  val known = previous.associateBy(CatalogCard::id)
  return map { card ->
    val old = known[card.id]?.artwork
    val new = card.artwork
    if (old != null && new != null && old != new && old.replace(artworkSize, "") == new.replace(artworkSize, ""))
      card.copy(artwork = old)
    else card
  }
}

internal data class CollectionKey(val scope: String, val id: String)

/** An album or playlist fetched this recently is shown as saved, without asking YouTube again. */
internal const val COLLECTION_FRESH_MS = 15 * 60_000L
