// Copyright (C) 2026 sh1vvy.
package com.sh1vvy.daylight.next

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sh1vvy.daylight.core.*
import com.sh1vvy.daylight.next.data.*
import java.io.File
import java.io.IOException
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExperienceTest {
  private class Catalog : AccountCatalog {
    var offline = false
    var revision = 1
    var verificationGate: CompletableDeferred<Unit>? = null
    var library =
      listOf(
        Track(
          "youtube",
          "abcdefghijk",
          "Account song",
          "One artist",
          provenance = TrackProvenance.MUSIC_CATALOG_AUDIO,
        )
      )
    val mutations = mutableListOf<Boolean>()
    var radioCalls = 0
    var people: List<LibraryArtist>? = null

    private fun online() {
      if (offline) throw IOException("Offline fixture")
    }

    override fun updateClientVersion(value: String?) {}

    override suspend fun verify(auth: CatalogAuth): AccountProfile {
      verificationGate?.await()
      online()
      return AccountProfile(
        when (auth) {
          is CatalogAuth.Cookie -> auth.value
          is CatalogAuth.OAuthBearer -> auth.subject
        },
        "Account",
        null,
      )
    }

    override suspend fun home(auth: CatalogAuth?, discover: Boolean): HomeFeed {
      online()
      return HomeFeed(
        listOf(
          HomeSection(
            "feed-$revision",
            "Feed $revision",
            library.map { CatalogCard(it.key, it.title, track = it) },
          )
        )
      )
    }

    override suspend fun liked(auth: CatalogAuth): LikedCollection {
      online()
      return LikedCollection(
        library,
        people ?: listOf(LibraryArtist("UCone", "One artist", null, library.map(Track::key))),
      )
    }

    override suspend fun playlists(auth: CatalogAuth): List<CatalogCard> {
      online()
      return listOf(CatalogCard("VLone", "One playlist", browseId = "VLone"))
    }

    override suspend fun collection(id: String, auth: CatalogAuth?): List<Track> {
      online()
      return library
    }

    override suspend fun radio(track: Track, auth: CatalogAuth?): List<Track> {
      radioCalls++
      return library
    }

    override suspend fun setLike(track: Track, liked: Boolean, auth: CatalogAuth) {
      online()
      mutations += liked
      library =
        library.filterNot { it.key == track.key } + if (liked) listOf(track) else emptyList()
    }

    override suspend fun artistImage(id: String, auth: CatalogAuth?) =
      "https://example.invalid/artist"

    override suspend fun findArtistImage(name: String) = "https://example.invalid/artist"
  }

  private class ControlledVault(private val delegate: AccountVault) : AccountSessionStore {
    var afterSave: suspend () -> Unit = {}
    var afterClear: suspend () -> Unit = {}

    override suspend fun load() = delegate.load()

    override suspend fun save(value: AccountCredentials) {
      delegate.save(value)
      afterSave()
    }

    override suspend fun clear() {
      delegate.clear()
      afterClear()
    }
  }

  private suspend fun settled(repo: ExperienceRepository) =
    withTimeout(10_000) {
      delay(100)
      while (repo.state.value.loading) delay(20)
    }

  @Test
  fun accountLibraryGuestDataOfflineLikesAndStagedFeedSurviveRestart() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val unique = "experience-${System.nanoTime()}"
    val store = LibraryStore(context, "$unique.db")
    val vault = AccountVault(context, "$unique.bin")
    val catalog = Catalog()
    var background = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    var repo = ExperienceRepository(store, vault, catalog, background) {}
    try {
      repo.initialize()
      assertTrue(repo.state.value.welcome)
      val local =
        Track(
          "youtube",
          "locallocall",
          "Guest song",
          "Guest artist",
          provenance = TrackProvenance.MUSIC_CATALOG_AUDIO,
        )
      repo.guest()
      repo.toggleLike(local)
      settled(repo)
      assertTrue(repo.state.value.likes.any { it.key == local.key })
      assertTrue(repo.signIn("account-a", null))
      settled(repo)
      assertEquals(listOf("Account song"), repo.state.value.likes.map { it.title })
      assertEquals(1, repo.state.value.playlists.size)
      val firstFeed = repo.state.value.home
      catalog.revision++
      repo.refresh(automatic = true)
      settled(repo)
      assertEquals(firstFeed, repo.state.value.home)
      assertTrue(repo.state.value.updateReady)
      repo.refresh()
      assertEquals("Feed 2", repo.state.value.home.sections.single().title)
      // A failed remote write is durable and optimistic; it must not revert the heart.
      catalog.offline = true
      repo.toggleLike(catalog.library.first())
      settled(repo)
      assertTrue(repo.state.value.likes.isEmpty())
      assertEquals(1, store.pendingLikes("youtube:account-a").size)
      background.cancel()
      background = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
      repo = ExperienceRepository(store, vault, catalog, background) {}
      repo.initialize()
      assertEquals("account-a", repo.state.value.profile?.id)
      assertTrue(repo.state.value.likes.isEmpty())
      assertEquals(1, repo.state.value.playlists.size)
      assertFalse(repo.state.value.welcome)
      settled(repo)
      // The raw session secret must never appear in the persisted vault file.
      val bytes = File(context.noBackupFilesDir, "$unique.bin").readBytes()
      assertFalse(String(bytes, Charsets.ISO_8859_1).contains("account-a"))
      catalog.offline = false
      repo.refresh()
      settled(repo)
      // Apply a staged feed if present, then request an actual sync.
      repo.refresh(automatic = true)
      settled(repo)
      assertTrue(store.pendingLikes("youtube:account-a").isEmpty())
      assertTrue(catalog.mutations.contains(false))
      repo.signOut()
      settled(repo)
      assertNull(repo.state.value.profile)
      assertEquals(listOf("Guest song"), repo.state.value.likes.map { it.title })
      assertTrue(repo.signIn("account-b", null))
      settled(repo)
      assertFalse(repo.state.value.likes.any { it.key == local.key })
    } finally {
      background.cancel()
      store.close()
      vault.clear()
      context.deleteDatabase("$unique.db")
    }
  }

  @Test
  fun cancellingAccountVerificationClearsBusyAndKeepsTheConnectedAccount() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val unique = "cancel-sign-in-${System.nanoTime()}"
    val store = LibraryStore(context, "$unique.db")
    val vault = AccountVault(context, "$unique.bin")
    val catalog = Catalog()
    val background = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val repo = ExperienceRepository(store, vault, catalog, background) {}
    try {
      repo.initialize()
      assertTrue(repo.signIn("account-a", null))
      settled(repo)
      catalog.verificationGate = CompletableDeferred()
      val switching = launch { repo.signIn("account-b", null) }
      withTimeout(5_000) { while (!repo.state.value.signingIn) yield() }
      switching.cancelAndJoin()
      assertFalse(repo.state.value.signingIn)
      assertEquals("account-a", repo.state.value.profile?.id)
      assertEquals("account-a", vault.load()?.profile?.id)
      assertEquals("Account song", repo.state.value.likes.single().title)
      assertNull(repo.state.value.error)
    } finally {
      background.cancel()
      store.close()
      vault.clear()
      context.deleteDatabase("$unique.db")
    }
  }

  @Test
  fun cancellationAfterDurableSignInStillActivatesThatCommittedIdentity() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val unique = "commit-sign-in-${System.nanoTime()}"
    val store = LibraryStore(context, "$unique.db")
    val disk = AccountVault(context, "$unique.bin")
    val vault = ControlledVault(disk)
    val background = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val repo = ExperienceRepository(store, vault, Catalog(), background) {}
    val allowReturn = CompletableDeferred<Unit>()
    var switching: Job? = null
    try {
      repo.initialize()
      assertTrue(repo.signIn("account-a", null))
      settled(repo)
      val saved = CompletableDeferred<Unit>()
      vault.afterSave = {
        saved.complete(Unit)
        allowReturn.await()
      }
      switching = launch { repo.signIn("account-b", null) }
      withTimeout(5_000) { saved.await() }
      assertEquals("account-b", disk.load()?.profile?.id)
      switching.cancel()
      allowReturn.complete(Unit)
      switching.join()
      assertTrue(switching.isCancelled)
      assertFalse(repo.state.value.signingIn)
      assertEquals("account-b", repo.state.value.profile?.id)
      assertEquals("account-b", disk.load()?.profile?.id)
      assertEquals("youtube:account-b", repo.accountKey)
      settled(repo)
    } finally {
      allowReturn.complete(Unit)
      withContext(NonCancellable) { switching?.cancelAndJoin() }
      background.cancel()
      store.close()
      disk.clear()
      context.deleteDatabase("$unique.db")
    }
  }

  @Test
  fun cancellationAfterDurableSignOutStillRestoresGuestAndClearsMemoryAuthorization() =
    runBlocking {
      val context = InstrumentationRegistry.getInstrumentation().targetContext
      val unique = "commit-sign-out-${System.nanoTime()}"
      val store = LibraryStore(context, "$unique.db")
      val disk = AccountVault(context, "$unique.bin")
      val vault = ControlledVault(disk)
      val background = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
      var authorizationCleared = false
      val repo =
        ExperienceRepository(
          store,
          vault,
          Catalog(),
          background,
          clearAuthorization = { authorizationCleared = true },
        ) {}
      val allowReturn = CompletableDeferred<Unit>()
      var signingOut: Job? = null
      try {
        repo.initialize()
        repo.guest()
        val guestSong =
          Track(
            "fixture",
            "guest",
            "Guest song",
            "Guest artist",
            provenance = TrackProvenance.MUSIC_CATALOG_AUDIO,
          )
        repo.toggleLike(guestSong)
        settled(repo)
        assertTrue(repo.signIn("account-a", null))
        settled(repo)
        val cleared = CompletableDeferred<Unit>()
        vault.afterClear = {
          cleared.complete(Unit)
          allowReturn.await()
        }
        signingOut = launch { repo.signOut() }
        withTimeout(5_000) { cleared.await() }
        assertNull(disk.load())
        signingOut.cancel()
        allowReturn.complete(Unit)
        signingOut.join()
        assertTrue(signingOut.isCancelled)
        assertTrue(authorizationCleared)
        assertNull(repo.state.value.profile)
        assertNull(disk.load())
        assertEquals("guest", repo.accountKey)
        assertEquals(listOf(guestSong), repo.state.value.likes)
      } finally {
        allowReturn.complete(Unit)
        withContext(NonCancellable) { signingOut?.cancelAndJoin() }
        background.cancel()
        store.close()
        disk.clear()
        context.deleteDatabase("$unique.db")
      }
    }

  @Test
  fun googleSessionRenewsThroughItsOwnAccountAndPreservesCachedLibraryWhenConsentExpires() =
    runBlocking {
      val context = InstrumentationRegistry.getInstrumentation().targetContext
      val unique = "google-session-${System.nanoTime()}"
      val store = LibraryStore(context, "$unique.db")
      val vault = AccountVault(context, "$unique.bin")
      val catalog = Catalog()
      var background = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
      val session = AccountSession.Google("stable-account", "listener@example.invalid")
      var allow = true
      var resolutions = 0
      val resolver: suspend (AccountSession) -> CatalogAuth = { saved ->
        assertEquals(session, saved)
        resolutions++
        if (!allow) throw com.sh1vvy.daylight.youtube.AccountExpired()
        CatalogAuth.OAuthBearer("fixture-short-lived-token", session.subject)
      }
      var repo = ExperienceRepository(store, vault, catalog, background, authorize = resolver) {}
      try {
        repo.initialize()
        assertTrue(
          repo.signIn(
            session,
            CatalogAuth.OAuthBearer("fixture-short-lived-token", session.subject),
          )
        )
        settled(repo)
        assertEquals(listOf("Account song"), repo.state.value.likes.map { it.title })
        assertTrue(resolutions > 0)
        background.cancel()
        allow = false
        background = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        repo = ExperienceRepository(store, vault, catalog, background, authorize = resolver) {}
        repo.initialize()
        assertEquals("stable-account", repo.state.value.profile?.id)
        assertEquals("Account song", repo.state.value.likes.single().title)
        settled(repo)
        assertTrue(repo.state.value.needsSignIn)
        assertEquals("Account song", repo.state.value.likes.single().title)
        repo.toggleLike(catalog.library.first())
        settled(repo)
        assertTrue(repo.state.value.likes.isEmpty())
        assertEquals(1, store.pendingLikes("youtube:stable-account").size)
      } finally {
        background.cancel()
        store.close()
        vault.clear()
        context.deleteDatabase("$unique.db")
      }
    }

  @Test
  fun pendingLikeAcknowledgementCannotDeleteANewerEditAndCacheEvictionKeepsHistory() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val name = "outbox-${System.nanoTime()}.db"
    val store = LibraryStore(context, name)
    try {
      store.initialize()
      val track = Track("youtube", "abcdefghijk", "Song", "Artist")
      store.pendingLike("a", track, true)
      val old = store.pendingLikes("a").single()
      store.pendingLike("a", track, false)
      store.acknowledgeLike("a", old)
      assertFalse(store.pendingLikes("a").single().liked)
      store.recordListen("a", track)
      store.toggleLike(track)
      store.cache("a", "likes", "saved-library")
      store.cache("a", "home", "saved-home")
      val prefixes = listOf("collection:", "music-v1:collection:")
      prefixes.forEach { prefix ->
        store.cache("b", "${prefix}other", "other-account")
        repeat(45) { store.cache("a", "$prefix$it", "collection-$it") }
        assertEquals(30, (0 until 45).count { store.cache("a", "$prefix$it") != null })
        assertNull(store.cache("a", "${prefix}14"))
        assertEquals("collection-15", store.cache("a", "${prefix}15"))
        assertEquals("collection-44", store.cache("a", "${prefix}44"))
        assertEquals("other-account", store.cache("b", "${prefix}other"))
      }
      repeat(45) { store.writeSearch("$it", emptyList()) }
      assertEquals(listOf(track), store.likes.value)
      assertEquals("saved-library", store.cache("a", "likes"))
      assertEquals("saved-home", store.cache("a", "home"))
      assertEquals(listOf(track), store.history("a"))
      assertTrue(store.history("b").isEmpty())
      assertTrue(store.pendingLikes("b").isEmpty())
    } finally {
      store.close()
      context.deleteDatabase(name)
    }
  }

  @Test
  fun foundationDatabaseMigratesWithoutResettingLikesQueueOrTheme() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val name = "migration-${System.nanoTime()}.db"
    val database = context.openOrCreateDatabase(name, 0, null)
    database.use { db ->
      db.execSQL("CREATE TABLE settings(key TEXT PRIMARY KEY,value TEXT NOT NULL)")
      db.execSQL(
        "CREATE TABLE tracks(key TEXT PRIMARY KEY,provider TEXT NOT NULL,source TEXT NOT NULL,title TEXT NOT NULL,artist TEXT NOT NULL,artwork TEXT,duration INTEGER NOT NULL)"
      )
      db.execSQL(
        "CREATE TABLE liked(track_key TEXT PRIMARY KEY REFERENCES tracks(key),added INTEGER NOT NULL)"
      )
      db.execSQL(
        "CREATE TABLE queue(id TEXT PRIMARY KEY,position INTEGER NOT NULL UNIQUE,track_key TEXT NOT NULL REFERENCES tracks(key))"
      )
      db.execSQL(
        "CREATE TABLE session(id INTEGER PRIMARY KEY,current_id TEXT,elapsed INTEGER NOT NULL)"
      )
      db.execSQL("CREATE TABLE searches(query TEXT PRIMARY KEY,updated INTEGER NOT NULL)")
      db.execSQL(
        "CREATE TABLE search_rows(query TEXT NOT NULL REFERENCES searches(query) ON DELETE CASCADE,position INTEGER NOT NULL,track_key TEXT NOT NULL REFERENCES tracks(key),PRIMARY KEY(query,position))"
      )
      db.execSQL("INSERT INTO settings VALUES('theme','pink')")
      db.execSQL(
        "INSERT INTO tracks VALUES('youtube:abcdefghijk','youtube','abcdefghijk','Song','Artist',NULL,90000)"
      )
      db.execSQL("INSERT INTO liked VALUES('youtube:abcdefghijk',1)")
      db.execSQL("INSERT INTO queue VALUES('occurrence',0,'youtube:abcdefghijk')")
      db.execSQL("INSERT INTO session VALUES(1,'occurrence',6789)")
      db.version = 1
    }
    val store = LibraryStore(context, name)
    try {
      store.initialize()
      assertEquals("pink", store.theme.value)
      assertEquals("Song", store.likes.value.single().title)
      assertFalse(store.likes.value.single().isCatalogAudio)
      assertEquals("occurrence", store.loadSession().currentId)
      assertEquals(6_789, store.loadSession().positionMs)
      store.recordListen("guest", store.likes.value.single())
      assertEquals(1, store.history("guest").size)
      val proven =
        store.likes.value
          .single()
          .copy(
            provenance = TrackProvenance.MUSIC_CATALOG_AUDIO,
            albumId = "MPREstudio",
            albumTitle = "Studio album",
          )
      store.updateTrackMetadata(proven)
      assertEquals(proven, store.likes.value.single())
      assertEquals(proven, store.loadSession().current?.track)
      assertEquals(proven, store.history("guest").single())
      // An older queued occurrence must not erase newly checked music metadata.
      store.recordListen("guest", proven.copy(provenance = TrackProvenance.UNVERIFIED))
      assertEquals(proven, store.history("guest").single())
    } finally {
      store.close()
      context.deleteDatabase(name)
    }
  }

  @Test
  fun pollutedMetadataIsQuarantinedAndExactMusicProofUpgradesWithoutResettingSavedData() =
    runBlocking {
      val context = InstrumentationRegistry.getInstrumentation().targetContext
      val unique = "music-upgrade-${System.nanoTime()}"
      val store = LibraryStore(context, "$unique.db")
      val vault = AccountVault(context, "$unique.bin")
      val background = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
      val album = Track("youtube", "studiostudi", "Stale title", "Stale uploader")
      val video = Track("youtube", "videovideo1", "Unrelated video", "Uploader")
      val verified =
        album.copy(
          title = "Studio song",
          artist = "Artist",
          artwork = "https://music.invalid/album",
          provenance = TrackProvenance.MUSIC_CATALOG_AUDIO,
        )
      val counterpart =
        video.copy(sourceId = "otheraudio1", provenance = TrackProvenance.MUSIC_CATALOG_AUDIO)
      val legacyFeed =
        com.sh1vvy.daylight.youtube.CatalogJson.encodeHome(
          HomeFeed(
            listOf(
              HomeSection(
                "old",
                "Old feed",
                listOf(CatalogCard(video.key, video.title, track = video)),
              )
            )
          )
        )
      try {
        store.initialize()
        store.toggleLike(album)
        store.toggleLike(video)
        store.recordListen("guest", video)
        store.recordListen("guest", album)
        val queue = ListeningSession().enqueue(album).enqueue(video).copy(positionMs = 1234)
        store.saveSession(queue)
        store.cache("guest", "home", legacyFeed)
        val repo =
          ExperienceRepository(
            store,
            vault,
            Catalog(),
            background,
            catalogTrack = { if (it.key == album.key) verified else counterpart },
          ) {}
        repo.initialize()
        assertTrue(repo.state.value.likes.isEmpty())
        assertTrue(repo.state.value.history.isEmpty())
        assertTrue(repo.state.value.picks.isEmpty())
        assertEquals(2, store.likes.value.size)
        repo.guest()
        settled(repo)
        assertEquals(listOf(verified), repo.state.value.likes)
        assertEquals(listOf(verified), repo.state.value.history)
        assertEquals(listOf(verified), repo.state.value.picks)
        assertEquals(HomeSource.LOCAL, repo.state.value.homeSource)
        assertTrue(repo.state.value.home.sections.isEmpty())
        assertEquals(setOf(album.key, video.key), store.likes.value.map(Track::key).toSet())
        val saved = store.loadSession()
        assertEquals(queue.entries.map(QueueEntry::id), saved.entries.map(QueueEntry::id))
        assertEquals(queue.currentId, saved.currentId)
        assertEquals(1234, saved.positionMs)
        assertEquals(verified, saved.entries.first().track)
        assertEquals(video, saved.entries.last().track)
        assertEquals(legacyFeed, store.cache("guest", "home"))
        assertTrue(
          repo.state.value.discover.sections
            .flatMap { it.cards }
            .all { it.track?.isCatalogAudio != false }
        )
      } finally {
        background.cancel()
        store.close()
        vault.clear()
        context.deleteDatabase("$unique.db")
      }
    }

  @Test
  fun localListeningAndBackgroundRefreshNeverReshuffleTheVisibleHome() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val unique = "stable-local-home-${System.nanoTime()}"
    val store = LibraryStore(context, "$unique.db")
    val vault = AccountVault(context, "$unique.bin")
    val background = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val catalog = Catalog()
    val liked = catalog.library.single().copy(sourceId = "localstudio", title = "Liked studio song")
    val recent = liked.copy(sourceId = "newrecent01", title = "Newly heard song")
    val repo = ExperienceRepository(store, vault, catalog, background) {}
    try {
      repo.initialize()
      repo.toggleLike(liked)
      repo.guest()
      settled(repo)
      val displayed = repo.state.value.picks
      val revision = repo.state.value.homeRevision
      assertEquals(listOf(liked), displayed)
      repo.heard(recent)
      repo.radio(recent)
      assertEquals(displayed, repo.state.value.picks)
      repo.refresh(automatic = true)
      settled(repo)
      assertEquals(displayed, repo.state.value.picks)
      assertEquals(revision, repo.state.value.homeRevision)
      assertTrue(repo.state.value.updateReady)
      repo.refresh()
      assertTrue(repo.state.value.homeRevision > revision)
      assertEquals(recent, repo.state.value.picks.first())
      assertTrue(repo.state.value.picks.contains(liked))
      assertTrue(repo.state.value.home.sections.isEmpty())
      settled(repo)
    } finally {
      background.cancel()
      store.close()
      vault.clear()
      context.deleteDatabase("$unique.db")
    }
  }

  @Test
  fun legacyValidationUsesABoundedBatchAndConcurrencyWithoutDroppingRawLikes() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val unique = "bounded-proof-${System.nanoTime()}"
    val store = LibraryStore(context, "$unique.db")
    val vault = AccountVault(context, "$unique.bin")
    val background = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val active = java.util.concurrent.atomic.AtomicInteger()
    val peak = java.util.concurrent.atomic.AtomicInteger()
    val calls = java.util.concurrent.atomic.AtomicInteger()
    val repo =
      ExperienceRepository(
        store,
        vault,
        Catalog(),
        background,
        catalogTrack = {
          val concurrent = active.incrementAndGet()
          peak.updateAndGet { previous -> maxOf(previous, concurrent) }
          calls.incrementAndGet()
          try {
            delay(25)
            null
          } finally {
            active.decrementAndGet()
          }
        },
      ) {}
    try {
      store.initialize()
      repeat(30) { store.toggleLike(Track("youtube", "old$it", "Unverified $it", "Uploader")) }
      repo.initialize()
      repo.guest()
      settled(repo)
      assertEquals(12, calls.get())
      assertTrue(peak.get() <= 3)
      assertEquals(30, store.likes.value.size)
      assertTrue(repo.state.value.likes.isEmpty())
      repo.refresh()
      settled(repo)
      assertEquals(24, calls.get())
      assertEquals(30, store.likes.value.size)
    } finally {
      background.cancel()
      store.close()
      vault.clear()
      context.deleteDatabase("$unique.db")
    }
  }

  @Test
  fun unverifiedPendingEditsCannotBlockLibrarySyncOrSeedRadioAndSafeEditsStillSync() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val unique = "pending-proof-${System.nanoTime()}"
    val store = LibraryStore(context, "$unique.db")
    val vault = AccountVault(context, "$unique.bin")
    val background = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val catalog = Catalog()
    val unverified = Track("youtube", "studiostudi", "Old song metadata", "Artist")
    val verified = unverified.copy(provenance = TrackProvenance.MUSIC_CATALOG_AUDIO)
    val video = unverified.copy(sourceId = "videovideo1", title = "Unrelated video")
    val repo =
      ExperienceRepository(
        store,
        vault,
        catalog,
        background,
        catalogTrack = { if (it.key == unverified.key) verified else null },
      ) {}
    try {
      store.initialize()
      store.pendingLike("youtube:account-a", unverified, true)
      store.pendingLike("youtube:account-a", video, true)
      repo.initialize()
      assertTrue(repo.signIn("account-a", null))
      settled(repo)
      assertNull(repo.state.value.error)
      assertEquals(listOf(true), catalog.mutations)
      assertEquals(listOf(video.key), store.pendingLikes("youtube:account-a").map { it.track.key })
      assertTrue(repo.state.value.likes.any { it.key == verified.key })
      assertTrue(repo.state.value.likes.none { it.key == video.key })
      assertTrue(repo.radio(video).isEmpty())
      assertEquals(0, catalog.radioCalls)
      repo.toggleLike(video)
      assertEquals(listOf(video.key), store.pendingLikes("youtube:account-a").map { it.track.key })
    } finally {
      background.cancel()
      store.close()
      vault.clear()
      context.deleteDatabase("$unique.db")
    }
  }

  @Test
  fun googleLikedArtistsUseCanonicalSongMetadataWhenRemoteArtistsAreMissingAndMergeDuplicates() =
    runBlocking {
      val context = InstrumentationRegistry.getInstrumentation().targetContext
      val unique = "liked-artist-fallback-${System.nanoTime()}"
      val store = LibraryStore(context, "$unique.db")
      val vault = AccountVault(context, "$unique.bin")
      val background = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
      val catalog = Catalog()
      val first = catalog.library.single().copy(artist = "A. R. Rahman")
      val second = first.copy(sourceId = "secondtrack", title = "Second song", artist = "AR Rahman")
      val other =
        first.copy(sourceId = "otherartist", title = "Other song", artist = "Other artist")
      catalog.library = listOf(first, second, other)
      catalog.people = emptyList()
      val saved = AccountSession.Google("fixture-account", "listener@example.invalid")
      val auth = CatalogAuth.OAuthBearer("fixture-token", saved.subject)
      val repo = ExperienceRepository(store, vault, catalog, background, authorize = { auth }) {}
      try {
        repo.initialize()
        assertTrue(repo.signIn(saved, auth))
        settled(repo)
        assertEquals(2, repo.state.value.artists.size)
        assertEquals(
          setOf(first.key, second.key),
          repo.state.value.artists.first { it.name.contains("Rahman") }.trackKeys.toSet(),
        )
        assertEquals(
          listOf(other.key),
          repo.state.value.artists.first { it.name == other.artist }.trackKeys,
        )
        catalog.people =
          listOf(
            LibraryArtist(
              "UCrahman",
              "A. R. Rahman",
              "https://music.invalid/artist",
              listOf(first.key),
            ),
            LibraryArtist("UCrahman", "AR Rahman", null, listOf(second.key)),
            LibraryArtist("UCduplicate", "A R Rahman", null, listOf(first.key)),
            LibraryArtist("UCforeign", "Foreign playlist artist", null, listOf("youtube:unliked")),
          )
        repo.refresh()
        settled(repo)
        assertEquals(2, repo.state.value.artists.size)
        val merged = repo.state.value.artists.first { it.name.contains("Rahman") }
        assertEquals("UCrahman", merged.id)
        assertEquals("https://music.invalid/artist", merged.artwork)
        assertEquals(setOf(first.key, second.key), merged.trackKeys.toSet())
        assertFalse(repo.state.value.artists.any { it.id == "UCforeign" })
      } finally {
        background.cancel()
        store.close()
        vault.clear()
        context.deleteDatabase("$unique.db")
      }
    }
}
