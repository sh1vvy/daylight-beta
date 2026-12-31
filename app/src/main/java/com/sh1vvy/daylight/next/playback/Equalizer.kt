// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.playback

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** A named sound: one of Daylight's own (fixed) or one you made. */
internal data class EqProfile(val id: String, val name: String, val curve: EqCurve, val builtIn: Boolean = false)

internal data class EqState(
  val enabled: Boolean = false,
  val profiles: List<EqProfile> = EqProfiles.builtIn,
  val selectedId: String = EqProfiles.FLAT,
  /** Advanced shows each band's frequency and Q; Simple is gains only. */
  val advanced: Boolean = false,
  val canUndo: Boolean = false,
  val canRedo: Boolean = false,
) {
  val selected: EqProfile
    get() = profiles.firstOrNull { it.id == selectedId } ?: profiles.first()
}

/**
 * Daylight's built-in sounds. Each is a gentle, plain-spoken move (no "Rock", "Jazz" or "3D"):
 * what it does is what it says, and none lifts anything more than 5 dB.
 */
internal object EqProfiles {
  const val FLAT = "flat"

  private fun curve(vararg gains: Float) = EqCurve(Eq.defaultBands.mapIndexed { i, b -> b.copy(gainDb = gains[i]) })

  val builtIn =
    listOf(
      EqProfile(FLAT, "Flat", Eq.Flat, builtIn = true),
      EqProfile("more-bass", "More bass", curve(4f, 3f, .5f, 0f, 0f, 0f, 0f, 0f), builtIn = true),
      EqProfile("less-bass", "Less bass", curve(-4f, -2f, 0f, 0f, 0f, 0f, 0f, 0f), builtIn = true),
      EqProfile("clear-voices", "Clear voices", curve(-1.5f, -1f, -.5f, 1f, 2.5f, 2f, 0f, 0f), builtIn = true),
      EqProfile("brighter", "Brighter", curve(0f, 0f, 0f, 0f, .5f, 1.5f, 2.5f, 3.5f), builtIn = true),
      EqProfile("warmer", "Warmer", curve(2f, 1.5f, .5f, 0f, -.5f, -1.5f, -2f, -2.5f), builtIn = true),
      // Ears hear less of the lows and highs at low volume (equal-loudness): this puts some back.
      EqProfile("quiet-listening", "Quiet listening", curve(5f, 2f, 0f, 0f, 0f, .5f, 1.5f, 3f), builtIn = true),
    )
}

/**
 * The equalizer's settings and the one live sound both players read ([live]).
 *
 * Editing one of the built-in sounds makes it yours: a new "Custom n" starts from it, so the
 * built-ins always stay as they are. Undo and redo cover the session's edits to the sound shown.
 */
internal class Equalizer(context: Context) {
  private val prefs = context.getSharedPreferences("equalizer", Context.MODE_PRIVATE)
  val live = EqLive()
  private val mutable = MutableStateFlow(load())
  val state: StateFlow<EqState> = mutable.asStateFlow()
  private val undo = ArrayDeque<Pair<String, EqCurve>>()
  private val redo = ArrayDeque<Pair<String, EqCurve>>()
  /** The curve shown before a drag began, so the whole drag undoes in one step. */
  private var dragFrom: Pair<String, EqCurve>? = null

  init {
    publish(mutable.value)
  }

  fun setEnabled(on: Boolean) = update(save = true) { it.copy(enabled = on) }

  fun setAdvanced(on: Boolean) = update(save = true) { it.copy(advanced = on) }

  fun select(id: String) {
    if (state.value.profiles.none { it.id == id }) return
    update(save = true) { it.copy(selectedId = id, enabled = true) }
  }

  /**
   * The shown sound becomes [curve]. While [done] is false (a finger still dragging) it only plays;
   * [done] records it for undo and saves it.
   */
  fun edit(curve: EqCurve, done: Boolean = true) {
    val before = state.value
    val chosen = before.selected
    if (chosen.builtIn) {
      if (curve == chosen.curve) return
      // A built-in is never changed: the edit becomes a new sound of yours.
      val profile = EqProfile(newId(), nextName(before.profiles), curve)
      if (!done) dragFrom = profile.id to chosen.curve
      else remember(profile.id, chosen.curve)
      update(save = done) { it.copy(profiles = it.profiles + profile, selectedId = profile.id, enabled = true) }
      return
    }
    if (!done) {
      if (curve == chosen.curve) return
      if (dragFrom?.first != chosen.id) dragFrom = chosen.id to chosen.curve
    } else {
      val from = dragFrom?.takeIf { it.first == chosen.id }?.second ?: chosen.curve
      dragFrom = null
      if (from != curve) remember(chosen.id, from)
    }
    update(save = done) { s -> s.copy(enabled = true, profiles = s.profiles.map { if (it.id == chosen.id) it.copy(curve = curve) else it }) }
  }

  /** The shown sound back to flat, at the default frequencies. */
  fun reset() = edit(Eq.Flat)

  fun undo() = travel(undo, redo)

  fun redo() = travel(redo, undo)

  /** A new sound of yours, starting from the one shown. Returns its id. */
  fun create(name: String? = null): String {
    val s = state.value
    val profile = EqProfile(newId(), name?.trim()?.takeIf(String::isNotEmpty) ?: nextName(s.profiles), s.selected.curve)
    update(save = true) { it.copy(profiles = it.profiles + profile, selectedId = profile.id, enabled = true) }
    return profile.id
  }

  fun rename(id: String, name: String) {
    val clean = name.trim().take(40).takeIf(String::isNotEmpty) ?: return
    update(save = true) { s -> s.copy(profiles = s.profiles.map { if (it.id == id && !it.builtIn) it.copy(name = clean) else it }) }
  }

  fun delete(id: String) {
    val s = state.value
    val profile = s.profiles.firstOrNull { it.id == id } ?: return
    if (profile.builtIn) return
    undo.removeAll { it.first == id }
    redo.removeAll { it.first == id }
    update(save = true) { it.copy(profiles = it.profiles - profile, selectedId = if (it.selectedId == id) EqProfiles.FLAT else it.selectedId) }
  }

  private fun remember(id: String, curve: EqCurve) {
    undo.addLast(id to curve)
    while (undo.size > HISTORY) undo.removeFirst()
    redo.clear()
  }

  private fun travel(from: ArrayDeque<Pair<String, EqCurve>>, to: ArrayDeque<Pair<String, EqCurve>>) {
    val s = state.value
    // Steps belong to the sound shown; another sound's steps wait until it is shown again.
    val index = from.indexOfLast { it.first == s.selectedId }
    if (index < 0) return
    val (id, curve) = from.removeAt(index)
    to.addLast(id to s.selected.curve)
    update(save = true) { st -> st.copy(enabled = true, profiles = st.profiles.map { if (it.id == id) it.copy(curve = curve) else it }) }
  }

  private inline fun update(save: Boolean, change: (EqState) -> EqState) {
    val next = change(mutable.value).let { n -> n.copy(canUndo = undo.any { it.first == n.selectedId }, canRedo = redo.any { it.first == n.selectedId }) }
    mutable.value = next
    publish(next)
    if (save) save(next)
  }

  private fun publish(s: EqState) {
    val curve = s.selected.curve
    live.sound = if (!s.enabled || curve.flat) null else EqSound(curve, curve.outputDb())
  }

  private fun nextName(profiles: List<EqProfile>): String {
    var n = 1
    while (profiles.any { it.name == "Custom $n" }) n++
    return "Custom $n"
  }

  private fun newId() = "custom-" + System.currentTimeMillis().toString(36) + "-" + (0..999).random()

  private fun load(): EqState {
    val stored = prefs.getString(KEY, null) ?: return EqState()
    return runCatching { decode(JSONObject(stored)) }.getOrDefault(EqState())
  }

  private fun save(s: EqState) {
    prefs.edit().putString(KEY, encode(s).toString()).apply()
  }

  companion object {
    private const val KEY = "state"
    private const val HISTORY = 64

    fun encode(s: EqState): JSONObject =
      JSONObject()
        .put("enabled", s.enabled)
        .put("selected", s.selectedId)
        .put("advanced", s.advanced)
        .put("profiles", JSONArray().apply { s.profiles.filterNot { it.builtIn }.forEach { put(encode(it)) } })

    fun decode(json: JSONObject): EqState {
      val mine = json.optJSONArray("profiles")?.let { a -> (0 until a.length()).mapNotNull { runCatching { decodeProfile(a.getJSONObject(it)) }.getOrNull() } }.orEmpty()
      val profiles = EqProfiles.builtIn + mine
      val selected = json.optString("selected", EqProfiles.FLAT).takeIf { id -> profiles.any { it.id == id } } ?: EqProfiles.FLAT
      return EqState(enabled = json.optBoolean("enabled"), profiles = profiles, selectedId = selected, advanced = json.optBoolean("advanced"))
    }

    private fun encode(p: EqProfile): JSONObject =
      JSONObject()
        .put("id", p.id)
        .put("name", p.name)
        .put("preamp", p.curve.preampDb.toDouble())
        .put(
          "bands",
          JSONArray().apply {
            p.curve.bands.forEach { b -> put(JSONObject().put("shape", b.shape.name).put("hz", b.hz.toDouble()).put("gain", b.gainDb.toDouble()).put("q", b.q.toDouble())) }
          },
        )

    private fun decodeProfile(o: JSONObject): EqProfile {
      val a = o.getJSONArray("bands")
      val bands =
        (0 until minOf(a.length(), Eq.MAX_BANDS)).map {
          val b = a.getJSONObject(it)
          EqBand(BandShape.valueOf(b.getString("shape")), b.getDouble("hz").toFloat(), b.getDouble("gain").toFloat(), b.getDouble("q").toFloat()).clamped()
        }
      return EqProfile(o.getString("id"), o.getString("name"), EqCurve(bands, o.optDouble("preamp", 0.0).toFloat().coerceIn(-Eq.MAX_PREAMP_DB, Eq.MAX_PREAMP_DB)))
    }
  }
}
