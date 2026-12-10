package org.naslnoor

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.naslnoor.core.*
import org.naslnoor.data.NoorDatabase
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LocalCatalogTest {
    private val now = 1_800_000_000_000L
    private val a = Channel("UC" + "a".repeat(22), "آموزش", cachedAt = now)
    private val b = Channel("UC" + "b".repeat(22), "طبیعت", cachedAt = now)
    private val public = Video("publicVid01", a.id, a.title, "باغ", cachedAt = now)
    private val hidden = Video("hiddenVid01", a.id, a.title, "پنهان", publiclyListed = false, cachedAt = now)
    private val independent = Video("indepVide01", b.id, b.title, "آب", cachedAt = now)
    private val foreign = Video("foreignVid1", b.id, b.title, "غیرمجاز", cachedAt = now)
    private lateinit var context: Application
    private lateinit var db: NoorDatabase
    private val name = "catalog-test.db"

    @Before fun open() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(name)
        db = NoorDatabase(context, name)
    }
    @After fun close() { db.close(); context.deleteDatabase(name) }

    @Test fun blocksOverrideBothApprovalsInEveryCatalogView() {
        db.approveChannel(a, now)
        db.updateVideos(listOf(public.id, hidden.id, foreign.id), listOf(public, hidden, foreign), now)
        db.approveVideo(independent, now)
        assertEquals(setOf(public.id, independent.id), db.catalog(now).videos.map(Video::id).toSet())
        assertNull(db.allowed(hidden.id, now))
        assertTrue(db.catalog(now).search("غیرمجاز").second.isEmpty())

        val custom = db.createPlaylist("گنجینه")
        db.toggleFavorite(public.id, now)
        db.togglePlaylist(1, public.id, now)
        db.togglePlaylist(custom, public.id, now)
        db.saveHistory(public.id, 4.2, false, now)
        db.approveVideo(public, now)
        db.block(public.id, now)
        val snapshot = db.catalog(now)
        assertNull(db.allowed(public.id, now))
        assertTrue(snapshot.search("باغ").second.isEmpty())
        assertTrue(snapshot.favorites.isEmpty())
        assertTrue(snapshot.history.isEmpty())
        assertTrue(snapshot.playlist(1).isEmpty())
        assertTrue(snapshot.playlist(custom).isEmpty())
        assertTrue(snapshot.related(independent).isEmpty())
        assertNotNull(db.allowed(independent.id, now))
        db.unblock(public.id)
        assertNotNull(db.allowed(public.id, now))
    }

    @Test fun disablingAndRemovingChannelKeepOnlyExplicitApprovals() {
        db.approveChannel(a, now)
        db.updateVideos(listOf(public.id), listOf(public), now)
        db.approveVideo(hidden, now)
        db.setChannelEnabled(a.id, false)
        assertEquals(listOf(hidden.id), db.catalog(now).videos.map(Video::id))
        assertTrue(db.catalog(now).channels.isEmpty())
        db.setChannelEnabled(a.id, true)
        assertNotNull(db.allowed(public.id, now))
        db.removeChannel(a.id)
        assertEquals(listOf(hidden.id), db.catalog(now).videos.map(Video::id))
        assertTrue(db.management(now).channels.isEmpty())
    }

    @Test fun persistsApprovalsLibraryAndSettingsAcrossDatabaseReopen() {
        db.approveChannel(a, now)
        db.approveVideo(independent, now)
        db.saveHistory(independent.id, 18.5, false, now)
        db.togglePlaylist(1, independent.id, now)
        db.saveSettings(Settings(dailyMinutes = 30, theme = ThemeMode.DARK, language = "ckb"))
        db.close()
        db = NoorDatabase(context, name)
        val state = db.catalog(now)
        assertEquals(a.id, state.channels.single().id)
        assertEquals(independent.id, state.playlist(1).single().id)
        assertEquals(18.5, state.history.getValue(independent.id).position, 0.0)
        assertEquals(ThemeMode.DARK, db.settings().theme)
        assertEquals("ckb", db.settings().language)
    }

    @Test fun expiryAndCacheClearKeepUserOwnedListsButFailClosed() {
        db.approveChannel(a, now)
        db.approveVideo(public, now)
        db.block(independent.id, now)
        val future = now + CACHE_LIFETIME_MS + 1
        assertNull(db.allowed(public.id, future))
        db.purge(future, "2025-01-01")
        db.clearCache()
        val saved = db.management(future)
        assertEquals(a.id, saved.channels.single().first.id)
        assertEquals(public.id, saved.approved.single().first)
        assertEquals(independent.id, saved.blocked.single().first)
        assertTrue(db.catalog(future).videos.isEmpty())
    }

    @Test fun backupTransfersListsStateAndPreferencesButNoSecretsOrApiData() {
        db.approveChannel(a, now)
        db.setChannelEnabled(a.id, false)
        db.approveVideo(public, now)
        db.block(independent.id, now)
        db.saveSettings(Settings(autoplay = true, dailyMinutes = 45, theme = ThemeMode.LIGHT, language = "tr",
            childDirectedReported = true))
        db.set("pin_fails", "4")
        val json = BackupCodec.encode(db.backup())
        assertFalse(json.contains("pin", ignoreCase = true))
        assertFalse(json.contains("child_directed", ignoreCase = true))
        assertFalse(json.contains(public.title))
        assertFalse(json.contains("cache"))
        val parsed = BackupCodec.decode(json, now)
        db.approveChannel(b, now)
        db.restore(parsed, now)
        assertEquals(a.id, db.management(now).channels.single().first.id)
        assertFalse(db.management(now).channels.single().first.enabled)
        assertEquals(45, db.settings().dailyMinutes)
        assertEquals("tr", db.settings().language)
        assertEquals("4", db.setting("pin_fails"))
        assertTrue(db.catalog(now).videos.isEmpty())
        assertThrows(NoorFailure::class.java) { BackupCodec.decode(json.replace(public.id, "bad"), now) }
        assertThrows(NoorFailure::class.java) { BackupCodec.decode(json.replace("\"version\": 1", "\"version\": 2"), now) }
    }
}
