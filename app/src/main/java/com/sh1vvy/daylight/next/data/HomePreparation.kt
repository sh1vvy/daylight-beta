// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.next.data

import com.sh1vvy.daylight.core.CatalogCard
import com.sh1vvy.daylight.core.HomeSection

/*
 * What Home shows, and in what order. Rebuilt from the Canary 21 behaviour:
 *
 * - Quick picks leads: twelve songs alternating one you've played recently with two you haven't,
 *   discoveries taken from YouTube's own Quick picks / Speed dial shelf first.
 * - Your listening history ("Recents") feeds Quick picks rather than showing as its own shelf;
 *   albums and playlists in it return at the end as "Back in rotation".
 * - YouTube's other shelves follow in YouTube's order ("Listen again" included: its play-count
 *   ranking is useful there, just not at the top).
 * - A song appears once on the whole page; a shelf keeps at most twelve items; a shelf that
 *   repeats another's items is dropped; at most twelve shelves.
 */

internal const val QUICK_PICKS = "Quick picks"
internal const val BACK_IN_ROTATION = "Back in rotation"
private const val QUICK_PICKS_SIZE = 12
private const val SHELF_ITEMS = 12
private const val SHELVES = 12
private const val TRACK_POOL = 24

internal fun HomeSection.isRecents(): Boolean =
  title.equals("Recents", true) || title.equals("Recently played", true)

internal fun HomeSection.isQuickPicks(): Boolean =
  title.contains("quick picks", true) || title.contains("speed dial", true)

/** Songs you've played, newest first. */
internal fun recentSongs(sections: List<HomeSection>): List<CatalogCard> =
  sections
    .filter { it.isRecents() }
    .flatMap { it.cards }
    .filter { it.track != null }
    .distinctBy { it.id }
    .take(TRACK_POOL)

/**
 * Songs you haven't played lately: [supplemental] first (radio from your own songs, your region's
 * songs), then YouTube's own quick picks, then any other shelf's, each passing [guard].
 */
internal fun discoverySongs(
  sections: List<HomeSection>,
  guard: MusicGuard = MusicGuard.Open,
  supplemental: List<CatalogCard> = emptyList(),
): List<CatalogCard> {
  val recent = recentSongs(sections).mapTo(HashSet()) { it.id }
  val others = sections.filterNot { it.isRecents() }
  val feed = (others.filter { it.isQuickPicks() } + others.filterNot { it.isQuickPicks() }).flatMap { it.cards }
  return (supplemental + feed.filter(guard::allows))
    .filter { it.track != null && it.id !in recent }
    .distinctBy { it.id }
    .take(TRACK_POOL)
}

/**
 * One song you know, then two you might like, until twelve. Familiar songs come from what you've
 * played and liked; the rest from suggestions built on your listening. With a [seed] (a new one
 * each time the app opens or Home is refreshed) both are drawn at random from their pools, so the
 * picks change from visit to visit instead of repeating one list.
 */
internal fun quickPicks(
  sections: List<HomeSection>,
  guard: MusicGuard = MusicGuard.Open,
  supplemental: List<CatalogCard> = emptyList(),
  listened: List<CatalogCard> = emptyList(),
  seed: Long? = null,
): List<CatalogCard> {
  val random = seed?.let { kotlin.random.Random(it) }
  val known = (recentSongs(sections) + listened).filter { it.track != null }.distinctBy { it.id }.take(TRACK_POOL * 2)
  val knownIds = known.mapTo(HashSet()) { it.id }
  val familiar = random?.let { known.shuffled(it) } ?: known
  val suggested = discoverySongs(sections, guard, supplemental).filter { it.id !in knownIds }
  val fresh = random?.let { suggested.shuffled(it) } ?: suggested
  val result = ArrayList<CatalogCard>(QUICK_PICKS_SIZE)
  // At most two songs per lead artist when drawing at random, so one artist's radio can't fill
  // the whole shelf.
  val perArtist = HashMap<String, Int>()
  fun fits(card: CatalogCard): Boolean {
    if (random == null) return true
    val lead = artistNames(card.track?.artist ?: card.subtitle).firstOrNull() ?: return true
    return (perArtist[lead] ?: 0) < 2
  }
  fun take(pool: List<CatalogCard>, from: Int): Int {
    var i = from
    while (i < pool.size && !fits(pool[i])) i++
    if (i < pool.size) {
      val card = pool[i]
      result += card
      artistNames(card.track?.artist ?: card.subtitle).firstOrNull()?.let { perArtist.merge(it, 1, Int::plus) }
    }
    return i + 1
  }
  var f = 0
  var d = 0
  while (result.size < QUICK_PICKS_SIZE && (f < familiar.size || d < fresh.size)) {
    if (f < familiar.size) f = take(familiar, f)
    repeat(2) { if (result.size < QUICK_PICKS_SIZE && d < fresh.size) d = take(fresh, d) }
  }
  return result
}

/** The page Home renders, in order. */
internal fun prepareHome(
  sections: List<HomeSection>,
  guard: MusicGuard = MusicGuard.Open,
  supplemental: List<CatalogCard> = emptyList(),
  listened: List<CatalogCard> = emptyList(),
  seed: Long? = null,
): List<HomeSection> {
  val recents = sections.filter { it.isRecents() }
  val dedicated = sections.filter { !it.isRecents() && it.isQuickPicks() }
  val picks = quickPicks(sections, guard, supplemental, listened, seed)
  val arranged =
    if (picks.isEmpty())
      sections.map { if (it.isRecents()) it.copy(id = "back-in-rotation", title = BACK_IN_ROTATION) else it }
    else {
      val collections =
        (recents + dedicated).flatMap { it.cards }.filter { it.track == null }.distinctBy { it.id }
      listOf(HomeSection("quick-picks", QUICK_PICKS, picks)) +
        sections.filterNot { it in recents || it in dedicated } +
        listOfNotNull(
          collections.takeIf { it.isNotEmpty() }?.let { HomeSection("back-in-rotation", BACK_IN_ROTATION, it) }
        )
    }
  val shownSongs = HashSet<String>()
  val signatures = HashSet<String>()
  return arranged
    .mapNotNull { section ->
      val cards =
        section.cards
          .distinctBy { it.id }
          .filter { it.track == null || it.id !in shownSongs }
          .take(SHELF_ITEMS)
      cards.filter { it.track != null }.mapTo(shownSongs) { it.id }
      if (cards.isEmpty()) return@mapNotNull null
      val signature = cards.map { it.id }.sorted().joinToString("|")
      if (!signatures.add(signature)) null else section.copy(cards = cards)
    }
    .take(SHELVES)
}
