package org.naslnoor

import org.junit.Assert.*
import org.junit.Test
import org.naslnoor.core.*
import org.naslnoor.player.confirmsPlayerStartup

class LinksAndPolicyTest {
    private val video = "Abcdef123_-"
    private val channel = "UC" + "q".repeat(22)

    @Test fun acceptsCanonicalLinksIdsAndAndroidShareText() {
        listOf(video, "https://youtu.be/$video?si=share", "https://www.youtube.com/watch?v=$video",
            "https://m.youtube.com/shorts/$video", "https://youtube.com/live/$video",
            "نمونه https://youtu.be/$video، برای تماشا").forEach { assertEquals(video, YoutubeLinks.video(it)) }
        assertEquals(ChannelRef.Id(channel), YoutubeLinks.channel("https://www.youtube.com/channel/$channel/videos"))
        assertEquals(ChannelRef.Handle("نسل"), YoutubeLinks.channel("https://youtube.com/@%D9%86%D8%B3%D9%84"))
        assertEquals(ChannelRef.Username("OldName"), YoutubeLinks.channel("https://youtube.com/user/OldName/about"))
    }

    @Test fun rejectsImpostorsAmbiguityAndLinksWithoutAVideo() {
        listOf("https://www.youtube.com.invalid/watch?v=$video", "https://youtube.com@invalid.test/watch?v=$video",
            "https://invalid.test/?v=$video", "https://youtube.com/playlist?list=$video",
            "https://youtube.com/watch?v=$video&v=second12345",
            "https://youtu.be/$video https://youtu.be/second12345", "https://youtu.be/$video/other",
            "https://youtube.com:444/watch?v=$video",
            "file:///anything", "https://youtu.be/abc").forEach { assertNull(it, YoutubeLinks.video(it)) }
        assertNull(YoutubeLinks.channel("https://youtube.com/c/LegacySlug"))
        assertNull(YoutubeLinks.channel("https://invalid.test/@nur"))
    }

    @Test fun playerMustProveItIsOnTheSameCurrentlyApprovedVideo() {
        assertTrue(Allowlist.matchesPlayback(video, "https://youtube.com/watch?v=$video", true))
        assertFalse(Allowlist.matchesPlayback(video, "https://youtube.com/watch?v=$video", false))
        assertFalse(Allowlist.matchesPlayback(video, "https://youtube.com/watch?v=second12345", true))
        assertFalse(Allowlist.matchesPlayback(video, null, true))
    }

    @Test fun startupRequiresTheSelectedVideoEvenWhenThePlayerIsCued() {
        assertFalse(PlayerSignal(null, -1, 0.0, 0.0).confirmsPlayerStartup(video))
        assertFalse(PlayerSignal(null, 1, 0.0, 0.0).confirmsPlayerStartup(video))
        assertFalse(PlayerSignal("https://youtu.be/second12345", 5, 0.0, 0.0).confirmsPlayerStartup(video))
        assertFalse(PlayerSignal(null, 5, 0.0, 0.0).confirmsPlayerStartup(video))
        assertTrue(PlayerSignal("https://www.youtube.com/watch?v=$video", -1, 0.0, 0.0).confirmsPlayerStartup(video))
    }

    @Test fun dailyBudgetNeverReturnsNegativeAndRespectsLocalMidnight() {
        assertEquals(10_000, WatchBudget.left(1, 50_000))
        assertEquals(0, WatchBudget.left(1, 90_000))
        assertEquals(Long.MAX_VALUE, WatchBudget.left(0, 90_000))
        val time = java.time.Instant.parse("2026-12-09T22:00:00Z").toEpochMilli()
        assertEquals("2026-12-10", WatchBudget.day(time, java.time.ZoneId.of("Asia/Tehran")))
    }
}
