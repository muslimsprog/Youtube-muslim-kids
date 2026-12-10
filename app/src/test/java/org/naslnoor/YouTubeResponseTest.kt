package org.naslnoor

import android.app.Application
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.naslnoor.core.Problem
import org.naslnoor.data.failure
import org.naslnoor.data.parseVideo
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class YouTubeResponseTest {
    private fun response() = JSONObject("""{
      "id":"firstVideo1",
      "snippet":{"title":"Example","channelTitle":"Example channel","channelId":"UC${"a".repeat(22)}","publishedAt":"2026-10-01T00:00:00Z"},
      "contentDetails":{"duration":"PT1M5S"},
      "status":{"privacyStatus":"public","madeForKids":true,"embeddable":true,"uploadStatus":"processed"},
      "statistics":{"viewCount":"842"}
    }""")

    @Test fun requiresExplicitMadeForKidsAndEmbeddability() {
        val sample = response()
        assertTrue(parseVideo(sample, 1, null)!!.madeForKids)
        assertEquals(65L, parseVideo(sample, 1, null)?.durationSeconds)
        assertEquals(842L, parseVideo(sample, 1, null)?.views)
        sample.getJSONObject("status").remove("madeForKids")
        assertNull(parseVideo(sample, 1, null))
        val blocked = response()
        blocked.getJSONObject("status").put("embeddable", false)
        assertNull(parseVideo(blocked, 1, null))
    }

    @Test fun filtersPrivateAgeRestrictedAndUnknownRegion() {
        val private = response()
        private.getJSONObject("status").put("privacyStatus", "private")
        assertNull(parseVideo(private, 1, "TR"))
        val restricted = response()
        restricted.getJSONObject("contentDetails").put("regionRestriction", JSONObject("""{"allowed":["TR"]}"""))
        assertNull(parseVideo(restricted, 1, null))
        assertNotNull(parseVideo(restricted, 1, "TR"))
        restricted.getJSONObject("contentDetails").put("contentRating", JSONObject("""{"ytRating":"ytAgeRestricted"}"""))
        assertNull(parseVideo(restricted, 1, "TR"))
    }

    @Test fun distinguishesQuotaRateNetworkAndKeyErrors() {
        val now = 1_800_000_000_000L
        val quota = failure(403, """{"error":{"errors":[{"reason":"quotaExceeded"}]}}""", null, now)
        assertEquals(Problem.QUOTA, quota.problem)
        assertTrue(quota.retryAt > now)
        assertEquals(now + 120_000, failure(429, "", "120", now).retryAt)
        assertEquals(Problem.OFFLINE, failure(503, "", null, now).problem)
        assertEquals(Problem.KEY, failure(400, """{"error":{"message":"API_KEY_INVALID"}}""", null, now).problem)
    }
}
