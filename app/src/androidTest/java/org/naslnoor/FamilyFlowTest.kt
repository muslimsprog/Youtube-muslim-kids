package org.naslnoor

import android.content.Intent
import android.view.View
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters

@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class FamilyFlowTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @OptIn(ExperimentalTestApi::class)
    @Test fun a_demoHomeIsRtlAndCanPlayAndSearchLocally() {
        val sampleTitle = "طلوع در حیاط مسجد"
        compose.waitUntilAtLeastOneExists(hasText(sampleTitle), 30_000)
        compose.activityRule.scenario.onActivity { activity ->
            assertEquals(View.LAYOUT_DIRECTION_RTL, activity.resources.configuration.layoutDirection)
        }
        compose.onNodeWithText(sampleTitle).performClick()
        compose.waitUntilAtLeastOneExists(hasText("پخش نمونه") and isEnabled(), 30_000)
        compose.onNodeWithText("پخش نمونه").performClick()
        compose.waitUntilAtLeastOneExists(hasText("مکث"), 15_000)
        compose.onNodeWithContentDescription("بازگشت").performClick()

        compose.onNodeWithText("جست‌وجو").performClick()
        compose.onNodeWithTag("catalog-search").performTextInput("چیزناشناخته")
        compose.waitUntilAtLeastOneExists(hasText("ویدئویی یافت نشد"), 15_000)
        compose.onNodeWithText(sampleTitle).assertDoesNotExist()
        compose.onNodeWithTag("catalog-search").performTextClearance()
        compose.onNodeWithTag("catalog-search").performTextInput("طلوع")
        compose.waitUntilAtLeastOneExists(hasText(sampleTitle), 15_000)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun b_sharedLinksRequirePinAndParentsCanChangeThemeAndLanguage() {
        compose.activityRule.scenario.onActivity { activity ->
            activity.startActivity(Intent(activity, MainActivity::class.java)
                .setAction(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, "https://youtu.be/M7lc1UVf-VE")
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
        compose.waitUntilAtLeastOneExists(hasTestTag("pin-screen"), 20_000)
        compose.onNodeWithText("درخواست افزودن ویدئوی اشتراک‌گذاری‌شده").assertExists()
        compose.onNodeWithTag("parent-content").assertDoesNotExist()
        val newPin = compose.onAllNodes(hasTestTag("pin-confirm")).fetchSemanticsNodes().isNotEmpty()
        compose.onNodeWithTag("pin-input").performTextInput("5829")
        if (newPin) compose.onNodeWithTag("pin-confirm").performTextInput("5829")
        compose.onNodeWithTag("pin-submit").performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("parent-content"), 30_000)
        compose.onNodeWithText("بررسی و افزودن").performClick()
        compose.onNodeWithText("M7lc1UVf-VE", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("لغو").performClick()
        compose.onNodeWithTag("parent-preferences").performClick()
        compose.onNodeWithTag("parent-content").performScrollToNode(hasText("ظاهر برنامه"))
        compose.onNodeWithText("ظاهر برنامه").performClick()
        compose.onNodeWithText("تاریک").performClick()
        compose.waitUntilDoesNotExist(hasText("مطابق دستگاه"), 15_000)
        val colors = compose.onRoot().captureToImage().toPixelMap()
        val pixel = colors[3, colors.height / 2]
        assertTrue(pixel.red < .4f && pixel.green < .4f && pixel.blue < .4f)

        compose.onNodeWithTag("parent-content").performScrollToNode(hasText("زبان برنامه"))
        compose.onNodeWithText("زبان برنامه").performClick()
        compose.onNodeWithText("English").performClick()
        compose.waitUntilAtLeastOneExists(hasText("Family videos"), 30_000)
        compose.activityRule.scenario.onActivity { activity ->
            assertEquals(View.LAYOUT_DIRECTION_LTR, activity.resources.configuration.layoutDirection)
        }
    }
}
