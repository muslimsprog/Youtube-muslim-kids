package org.naslnoor

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.naslnoor.core.*
import org.naslnoor.data.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SyncAndPinTest {
    private var now = 1_800_000_000_000L
    private var elapsed = 5_000L
    private lateinit var context: Application
    private lateinit var real: NoorDatabase
    private lateinit var demo: NoorDatabase
    private lateinit var api: FakeYoutube
    private lateinit var gate: ParentAccess
    private lateinit var repository: CatalogRepository

    @Before fun open() {
        context = ApplicationProvider.getApplicationContext()
        real = NoorDatabase(context, "test-real.db")
        demo = NoorDatabase(context, "test-demo.db")
        val vault = FakeVault()
        gate = ParentAccess(vault, real, { elapsed }, { now })
        api = FakeYoutube()
        repository = CatalogRepository(real, demo, vault, gate, api, { now })
    }

    @After fun close() {
        real.close(); demo.close()
        context.deleteDatabase("test-real.db")
        context.deleteDatabase("test-demo.db")
    }

    @Test fun sharedVideoCannotMutateCatalogWithoutPinOrChildDirectedSetup() = runBlocking {
        expect(Problem.PIN) { repository.addVideo("Shared https://youtu.be/${api.first}") }
        assertTrue(gate.setup("1084", "1084").accepted)
        expect(Problem.CHILD_NOTICE) { repository.addVideo(api.first) }
        repository.storeKey("personal-test-key-value")
        repository.setSettings { it.copy(childDirectedReported = true, privacyAccepted = true, demo = false) }
        gate.lock()
        expect(Problem.PIN) { repository.addVideo(api.first) }
        assertTrue(gate.unlock("1084").accepted)
        api.available = setOf(api.first, api.second)
        repository.addVideo("Shared https://youtu.be/${api.first}")
        assertEquals(listOf(api.first), repository.snapshot().catalog.videos.map(Video::id))
        assertNull(repository.currentVideo(api.second))
        expect(Problem.UNAVAILABLE) { repository.preparePlayback(api.second) }
    }

    @Test fun findsNewUploadsAndPagesAndDeduplicatesRescans() = runBlocking {
        configure()
        api.available = setOf(api.first, api.second, api.third)
        api.head = listOf(api.first)
        api.old = listOf(api.second)
        repository.addChannel("@TestHandle")
        assertEquals(listOf(api.first), repository.snapshot().catalog.videos.map(Video::id))
        repository.refresh(force = true)
        assertEquals(setOf(api.first, api.second), repository.snapshot().catalog.videos.map(Video::id).toSet())
        api.head = listOf(api.third, api.first)
        now += SYNC_INTERVAL_MS + 100
        repository.refresh()
        assertEquals(setOf(api.first, api.second, api.third), repository.snapshot().catalog.videos.map(Video::id).toSet())
        assertEquals(3, repository.snapshot().catalog.videos.size)
        repository.block(api.third)
        expect(Problem.UNAVAILABLE) { repository.preparePlayback(api.third) }
        repository.removeChannel(api.channelId)
        assertTrue(repository.snapshot().catalog.videos.isEmpty())
    }

    @Test fun offlineAndQuotaKeepBrowsingButPlaybackRequiresCurrentValidation() = runBlocking {
        configure()
        api.available = setOf(api.first)
        repository.addVideo(api.first)
        assertEquals(api.first, repository.preparePlayback(api.first).id)

        api.fail = NoorFailure(Problem.OFFLINE)
        expect(Problem.OFFLINE) { repository.preparePlayback(api.first) }
        assertEquals(api.first, repository.currentVideo(api.first)?.id)

        api.fail = NoorFailure(Problem.QUOTA, now + 5_000)
        expect(Problem.QUOTA) { repository.preparePlayback(api.first) }
        val requests = api.videoRequests
        api.fail = null
        expect(Problem.QUOTA) { repository.preparePlayback(api.first) }
        assertEquals(requests, api.videoRequests)
        now += 5_001
        api.available = emptySet()
        expect(Problem.UNAVAILABLE) { repository.preparePlayback(api.first) }
        assertNull(repository.currentVideo(api.first))
        assertEquals(api.first, repository.snapshot().management.approved.single().first)
    }

    @Test fun pinRateLimitSurvivesLockAndOldPinStopsWorkingAfterChange() {
        assertFalse(gate.setup("123", "123").accepted)
        assertTrue(gate.setup("2468", "2468").accepted)
        gate.lock()
        repeat(4) { assertEquals(0L, gate.unlock("0000").retrySeconds) }
        assertEquals(30L, gate.unlock("0000").retrySeconds)
        assertFalse(gate.unlock("2468").accepted)
        now += 30_100
        assertTrue(gate.unlock("2468").accepted)
        assertTrue(gate.change("2468", "7534", "7534").accepted)
        gate.lock()
        assertFalse(gate.unlock("2468").accepted)
        assertTrue(gate.unlock("7534").accepted)
        elapsed += 600_001
        assertFalse(gate.authorized)
    }

    @Test fun onlyParentsCanSearchAndOnlySelectedResultsEnterTheCatalog() = runBlocking {
        expect(Problem.PIN) { repository.searchForParent("science", SearchKind.VIDEO) }
        assertEquals(0, api.searchRequests)
        configure()
        val search = repository.searchForParent(" science ", SearchKind.VIDEO)
        assertEquals("science", api.lastTerm)
        assertEquals(api.first, search.hits.single().id)
        assertEquals(api.second, repository.searchForParent("science", SearchKind.VIDEO, search.next).hits.single().id)
        val channel = repository.searchForParent("teacher", SearchKind.CHANNEL).hits.single()
        assertTrue(repository.snapshot().management.channels.isEmpty())
        assertTrue(repository.snapshot().catalog.search("science").second.isEmpty())
        assertNull(repository.currentVideo(api.first))
        expect(Problem.UNAVAILABLE) { repository.preparePlayback(api.first) }
        expect(Problem.UNAVAILABLE) { repository.addVideo(api.first) } // disappeared since the search
        api.available = setOf(api.first, api.second)
        repository.addVideo(search.hits.single().id)
        assertEquals(listOf(api.first), repository.snapshot().catalog.videos.map(Video::id))
        api.head = listOf(api.second)
        repository.block(api.second)
        repository.addChannel(channel.id)
        assertEquals(channel.id, repository.snapshot().catalog.channels.single().id)
        assertNull(repository.currentVideo(api.second))
        gate.lock()
        expect(Problem.PIN) { repository.addVideo(api.second) }
    }

    @Test fun lockedSessionCannotReceiveAnInFlightSearchAndQuotaStopsMoreRequests() = runBlocking {
        configure()
        api.onSearch = gate::lock
        expect(Problem.PIN) { repository.searchForParent("cloud", SearchKind.CHANNEL) }
        assertTrue(gate.unlock("1084").accepted)
        api.onSearch = {}
        api.fail = NoorFailure(Problem.QUOTA, now + 5_000)
        expect(Problem.QUOTA) { repository.searchForParent("cloud", SearchKind.CHANNEL) }
        api.fail = null
        expect(Problem.QUOTA) { repository.searchForParent("cloud", SearchKind.VIDEO) }
        assertEquals(2, api.searchRequests)
        now += 5_001
        assertEquals(1, repository.searchForParent("cloud", SearchKind.VIDEO).hits.size)
        assertTrue(repository.snapshot().catalog.videos.isEmpty())
    }

    @Test fun parentsPreviewPublicUploadsWithoutApprovingThem() = runBlocking {
        configure()
        api.available = setOf(api.first, api.second)
        api.head = listOf(api.first)
        api.old = listOf(api.second)
        val channel = repository.previewChannel(api.channelId, null)
        assertEquals(listOf(api.first), channel.videos.map(Video::id))
        assertEquals(listOf(api.second), repository.previewChannel(api.channelId, channel.next).videos.map(Video::id))
        assertEquals(api.first, repository.previewVideo(api.first).id)
        assertTrue(repository.snapshot().management.channels.isEmpty())
        assertTrue(repository.snapshot().management.approved.isEmpty())
        assertNull(repository.currentVideo(api.first))
        gate.lock()
        expect(Problem.PIN) { repository.previewVideo(api.first) }
        expect(Problem.PIN) { repository.previewChannel(api.channelId, null) }
    }

    @Test fun bundledKeyIsReadyWithoutManualEntryAndCanBeDisabled() = runBlocking {
        assertTrue(gate.setup("1084", "1084").accepted)
        val personal = CatalogRepository(real, demo, FakeVault(), gate, api, { now }, bundledKey = "bundled-example-key")
        assertTrue(personal.snapshot().hasApiKey)
        personal.setSettings { it.copy(childDirectedReported = true, privacyAccepted = true, demo = false) }
        assertEquals(api.first, personal.searchForParent("science", SearchKind.VIDEO).hits.single().id)
        personal.deleteKey()
        assertFalse(personal.snapshot().hasApiKey)
        expect(Problem.KEY_REQUIRED) { personal.searchForParent("science", SearchKind.VIDEO) }
    }

    @Test fun importsAllPlaylistPagesInOrderWithoutAddingBlockedItemsOrDuplicates() = runBlocking {
        configure()
        api.head = listOf(api.second, api.first)
        api.old = listOf(api.first, api.third)
        api.available = setOf(api.first, api.second, api.third)
        repository.block(api.first)
        assertEquals(listOf(api.second, api.first), repository.previewPlaylist(api.playlistId, null).videos.map(Video::id))
        assertTrue(repository.snapshot().management.approved.isEmpty())
        assertEquals(2, repository.importPlaylist(api.playlistId))
        assertEquals(2, repository.importPlaylist(api.playlistId))
        val catalog = repository.snapshot().catalog
        val imported = catalog.playlists.single { it.id != 1L }
        assertEquals(listOf(api.second, api.third), catalog.items[imported.id])
        assertNull(repository.currentVideo(api.first))
        gate.lock()
        expect(Problem.PIN) { repository.importPlaylist(api.playlistId) }
    }

    @Test fun failedPlaylistPageDoesNotCommitPartialApprovals() = runBlocking {
        configure()
        api.head = listOf(api.first)
        api.old = listOf(api.second)
        api.available = setOf(api.first, api.second)
        api.failOlderPage = true
        expect(Problem.OFFLINE) { repository.importPlaylist(api.playlistId) }
        assertTrue(repository.snapshot().management.approved.isEmpty())
        assertEquals(listOf(1L), repository.snapshot().catalog.playlists.map(Playlist::id))
    }

    @Test fun databaseUpgradePreservesAnExistingLocalPlaylist() {
        val filename = "legacy-playlists.db"
        val path = context.getDatabasePath(filename)
        path.parentFile?.mkdirs()
        try {
            android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(path, null).use { legacy ->
                legacy.execSQL("CREATE TABLE playlists (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL)")
                legacy.execSQL("INSERT INTO playlists(id,name) VALUES(7,'Existing list')")
                legacy.version = 1
            }
            NoorDatabase(context, filename).use { upgraded ->
                upgraded.readableDatabase.rawQuery("SELECT name,youtube_id FROM playlists WHERE id=7", null).use { rows ->
                    assertTrue(rows.moveToFirst())
                    assertEquals("Existing list", rows.getString(0))
                    assertTrue(rows.isNull(1))
                }
            }
        } finally {
            context.deleteDatabase(filename)
        }
    }

    private suspend fun configure() {
        assertTrue(gate.setup("1084", "1084").accepted)
        repository.storeKey("personal-test-key-value")
        repository.setSettings { it.copy(childDirectedReported = true, privacyAccepted = true, demo = false) }
    }

    private suspend fun expect(problem: Problem, block: suspend () -> Unit) {
        try {
            block()
            fail("Expected $problem")
        } catch (e: NoorFailure) {
            assertEquals(problem, e.problem)
        }
    }
}

private class FakeVault : SecretVault {
    private val values = mutableMapOf<String, ByteArray>()
    override fun contains(name: String) = name in values
    override fun read(name: String) = values[name]?.clone()
    override fun write(name: String, value: ByteArray?) {
        if (value == null) values.remove(name) else values[name] = value.clone()
    }
}

private class FakeYoutube : YoutubeApi {
    val channelId = "UC" + "x".repeat(22)
    val first = "firstVideo1"
    val second = "nextVideo02"
    val third = "newerVideo3"
    var available = emptySet<String>()
    var head = emptyList<String>()
    var old = emptyList<String>()
    var fail: NoorFailure? = null
    var videoRequests = 0
    var searchRequests = 0
    var lastTerm = ""
    var onSearch: () -> Unit = {}

    override fun search(query: String, kind: SearchKind, page: String?, key: String): YoutubeSearchPage {
        searchRequests++
        lastTerm = query
        onSearch()
        fail?.let { throw it }
        val id = if (kind == SearchKind.CHANNEL) channelId else if (page == null) first else second
        return YoutubeSearchPage(listOf(YoutubeHit(id, query, "Channel", "")), if (page == null) "next" else null)
    }

    override fun resolve(ref: ChannelRef, key: String, now: Long) = channel(now)
    override fun channels(ids: List<String>, key: String, now: Long) = ids.filter { it == channelId }.map { channel(now) }
    val playlistId = "PLtestPlaylistA"
    override fun playlist(id: String, key: String) =
        if (id == playlistId) YoutubePlaylist(id, "Imported playlist", "", "") else null

    var failOlderPage = false
    override fun uploads(playlist: String, page: String?, key: String): CursorPage {
        if (page != null && failOlderPage) throw NoorFailure(Problem.OFFLINE)
        return if (page == null) CursorPage(head, if (old.isEmpty()) null else "older") else CursorPage(old, null)
    }
    override fun videos(ids: List<String>, key: String, now: Long): List<Video> {
        videoRequests++
        fail?.let { throw it }
        return ids.filter { it in available }.map { Video(it, channelId, "Channel", it, published = now, cachedAt = now) }
    }

    private fun channel(now: Long) = Channel(channelId, "Channel", uploads = "uploads", cachedAt = now)
}
