package org.naslnoor

import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.naslnoor.core.*
import org.naslnoor.data.*
import org.naslnoor.ui.ParentYoutubeSearch
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(AndroidJUnit4::class)
class ParentYoutubeSearchTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun explicitSearchAndSelectionAreRequiredForEachType() {
        val searches = CopyOnWriteArrayList<SearchKind>()
        val added = CopyOnWriteArrayList<String>()
        val channel = "UC" + "a".repeat(22)
        val video = "firstVideo1"
        val state = LibraryState(Settings(privacyAccepted = true, childDirectedReported = true), Catalog(),
            ManagedContent(), hasApiKey = true, hasMore = false, watchTimeLeft = Long.MAX_VALUE)
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                MaterialTheme {
                    ParentYoutubeSearch(state, false, search = { _, kind, _ ->
                        searches.add(kind)
                        val id = if (kind == SearchKind.VIDEO) video else channel
                        YoutubeSearchPage(listOf(YoutubeHit(id, "Result", "Channel", "")), null)
                    }, addVideo = { added.add(it) }, addChannel = { added.add(it) }, preferences = {}, showFamily = {})
                }
            }
        }
        fun label(id: Int) = compose.activity.getString(id)
        compose.onNodeWithTag("youtube-search-query").performTextInput("moon")
        assertTrue(searches.isEmpty())
        compose.onNodeWithText(label(R.string.search)).performClick()
        compose.onNodeWithText("Result").assertExists()
        assertTrue(added.isEmpty())
        compose.onNodeWithText(label(R.string.add_result)).performClick()
        compose.onNodeWithText(label(R.string.channels)).performClick()
        compose.onNodeWithText("Result").assertDoesNotExist()
        compose.onNodeWithText(label(R.string.search)).performClick()
        compose.onNodeWithText(label(R.string.add_result)).performClick()
        assertEquals(listOf(video), added)
        compose.onNodeWithText(label(R.string.add_channel)).performClick()
        assertEquals(listOf(video, channel), added)
        assertEquals(listOf(SearchKind.VIDEO, SearchKind.CHANNEL), searches)
    }
}
