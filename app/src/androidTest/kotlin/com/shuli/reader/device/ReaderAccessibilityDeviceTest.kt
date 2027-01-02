package com.shuli.reader.device

import android.os.ParcelFileDescriptor
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertIsDisplayed
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.shuli.reader.ui.reader.AccessibleReaderHost
import com.shuli.reader.ui.reader.AccessibleReaderHostState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.junit.runner.RunWith

/**
 * V05 D evidence (`onlyVisibleContentIsAnnounced`) on a real Activity + Compose semantics tree:
 * only the current page's visible nodes exist (prefetch/offscreen pages are absent), the
 * reading order is logical, day/night contrast stays >=4.5:1, all action targets are >=48dp,
 * actions stay on-screen under safe-drawing insets, and font scaling/reduce-motion/touch/haptic
 * switches keep the visible content accessible. Actual TalkBack audio is a separate manual H
 * check and is not claimed here.
 */
@RunWith(AndroidJUnit4::class)
class ReaderAccessibilityDeviceTest {
    @get:Rule(order = 0)
    val globalTimeout: Timeout = Timeout.seconds(120)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private var hostActivity: ComponentActivity? = null

    @After
    fun tearDown() {
        hostActivity?.let { a -> InstrumentationRegistry.getInstrumentation().runOnMainSync { a.finish() } }
        hostActivity = null
        runShell("input keyevent KEYCODE_HOME")
    }

    private fun runShell(command: String): String {
        val d = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(d).use { it.readBytes().toString(Charsets.UTF_8) }
    }

    private fun launchHostActivity(): ComponentActivity {
        val out = runShell("am start -W -f 0x10000000 -n ${context.packageName}/androidx.activity.ComponentActivity")
        assertTrue("shell launch failed: $out", out.contains("Status: ok") || out.contains("Activity:"))
        val deadline = System.nanoTime() + 10_000_000_000L
        var found: ComponentActivity? = null
        while (found == null && System.nanoTime() < deadline) {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                found = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .filterIsInstance<ComponentActivity>()
                    .firstOrNull { it.javaClass.name == "androidx.activity.ComponentActivity" }
            }
            if (found == null) Thread.sleep(100)
        }
        assertNotNull("host activity RESUMED", found)
        hostActivity = found
        return found!!
    }

    private fun statusText(): String {
        val n = composeRule.onNodeWithTag("accessible-status").fetchSemanticsNode()
        return (n.config.getOrNull(SemanticsProperties.Text) ?: emptyList()).joinToString("") { it.text }
    }

    private fun waitStatus(fragment: String, timeoutMs: Long = 8_000) {
        composeRule.waitUntil(timeoutMs) { statusText().contains(fragment) }
    }

    private fun nodeBounds(tag: String): Rect =
        composeRule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot

    private fun assertNodeAbsent(tag: String) {
        assertTrue("hidden node $tag must not be in the semantics tree",
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty())
    }

    private fun parseContrast(): Double {
        val m = Regex("contrast=([0-9.]+)").find(statusText())
        assertNotNull("contrast status missing: ${statusText()}", m)
        return m!!.groupValues[1].toDouble()
    }

    @Test
    fun onlyVisibleContentIsAnnounced() {
        val dm = context.resources.displayMetrics
        val state = AccessibleReaderHostState()
        val activity = launchHostActivity()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            activity.setContent { AccessibleReaderHost(state) }
        }
        composeRule.waitUntil(8_000) { composeRule.onAllNodesWithTag("accessible-status").fetchSemanticsNodes().isNotEmpty() }
        waitStatus("visibleNodes=2 hiddenRows=1")

        // Only current-page visible rows exist; prefetch/offscreen rows are not in the tree.
        composeRule.onNodeWithTag("accessible-node-visible-heading").assertIsDisplayed()
        composeRule.onNodeWithTag("accessible-node-visible-body-1").assertIsDisplayed()
        assertNodeAbsent("accessible-node-prefetch-next-page")
        val order = listOf("accessible-node-visible-heading", "accessible-node-visible-body-1").map {
            nodeBounds(it).top
        }
        assertTrue("reading order must be top-to-bottom: $order", order[0] < order[1])
        assertTrue("light contrast must be >=4.5: ${parseContrast()}", parseContrast() >= 4.5)

        val minTouch = 48f * dm.density - 1f
        val actionTags = listOf(
            "accessible-prev", "accessible-next", "accessible-menu",
            "accessible-toggle-theme", "accessible-toggle-font",
            "accessible-toggle-motion", "accessible-toggle-haptics",
        )
        fun assertActions() {
            for (tag in actionTags) {
                val b = nodeBounds(tag)
                assertTrue("$tag width ${b.width} >= 48dp(${48f * dm.density})", b.width >= minTouch)
                assertTrue("$tag height ${b.height} >= 48dp(${48f * dm.density})", b.height >= minTouch)
                assertTrue("$tag must be inside screen bounds: $b", b.left >= 0f && b.top >= 0f &&
                    b.right <= dm.widthPixels + 1f && b.bottom <= dm.heightPixels + 1f)
            }
        }
        assertActions()
        assertTrue("safe insets are reported: ${statusText()}", statusText().contains("safeInsets="))

        // Day/night switch: contrast remains >=4.5 and visible content stays announced.
        composeRule.onNodeWithTag("accessible-toggle-theme").performClick()
        composeRule.waitForIdle()
        waitStatus("dayNight=dark")
        assertTrue("night contrast must be >=4.5: ${parseContrast()}", parseContrast() >= 4.5)
        composeRule.onNodeWithTag("accessible-node-visible-body-1").assertIsDisplayed()

        // Font scaling 1.5x and 2x: nodes remain accessible and actions keep their 48dp floor.
        composeRule.onNodeWithTag("accessible-toggle-font").performClick()
        composeRule.waitForIdle()
        waitStatus("fontScale=1.5")
        assertActions()
        composeRule.onNodeWithTag("accessible-toggle-font").performClick()
        composeRule.waitForIdle()
        waitStatus("fontScale=2.0")
        assertActions()
        composeRule.onNodeWithTag("accessible-node-visible-heading").assertIsDisplayed()

        // Turn to the next page: old page nodes disappear, new visible nodes appear, prefetch
        // pages never enter the semantics tree.
        composeRule.onNodeWithTag("accessible-next").performClick()
        composeRule.waitForIdle()
        waitStatus("page=1")
        composeRule.onNodeWithTag("accessible-node-visible-body-2").assertIsDisplayed()
        assertNodeAbsent("accessible-node-visible-body-1")
        assertNodeAbsent("accessible-node-visible-heading")
        assertNodeAbsent("accessible-node-prefetch-prev-page")
        assertTrue(statusText().contains("visibleNodes=1 hiddenRows=1"))

        // Reduce motion / haptics / touch feedback switches are explicit and testable.
        composeRule.onNodeWithTag("accessible-toggle-motion").performClick()
        composeRule.onNodeWithTag("accessible-toggle-haptics").performClick()
        composeRule.onNodeWithTag("accessible-menu").performClick()
        composeRule.waitForIdle()
        waitStatus("reduceMotion=true")
        assertTrue("haptics switch: ${statusText()}", statusText().contains("haptics=false"))
        assertTrue("touch feedback switch: ${statusText()}", statusText().contains("touch=false"))
        composeRule.onNodeWithTag("accessible-node-visible-body-2").assertIsDisplayed()
        assertFalse("visible page must not be blank", statusText().isEmpty())
        println("[V05-device] ${statusText()} density=${dm.density} screen=${dm.widthPixels}x${dm.heightPixels}")
    }
}
