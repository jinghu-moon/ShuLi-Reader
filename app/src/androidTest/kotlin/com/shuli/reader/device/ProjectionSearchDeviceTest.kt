package com.shuli.reader.device

import android.os.ParcelFileDescriptor
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.shuli.reader.ui.reader.ProjectionSearchHost
import com.shuli.reader.ui.reader.ProjectionSearchHostFixtures
import com.shuli.reader.ui.reader.ProjectionSearchHostState
import com.shuli.reader.ui.reader.SearchScope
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
 * Q02 D evidence (`displayedAndSourceSearchDifferPredictably`) on a real Activity + Compose host:
 * the visible scope label, DISPLAY mapping through hidden indentation, SOURCE hidden-hit warning,
 * snapshot staleness after edit + re-query, and page-spanning highlight segments are exercised
 * through the rendered host, not only the JVM model.
 */
@RunWith(AndroidJUnit4::class)
class ProjectionSearchDeviceTest {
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

    private fun nodeText(tag: String): String {
        val n = composeRule.onNodeWithTag(tag).fetchSemanticsNode()
        return (n.config.getOrNull(SemanticsProperties.Text) ?: emptyList()).joinToString("") { it.text }
    }

    private fun waitForTag(tag: String) {
        composeRule.waitUntil(8_000) { composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun displayedAndSourceSearchDifferPredictably() {
        val docs = ProjectionSearchHostFixtures.documents()
        val state = ProjectionSearchHostState(docs.first, docs.second, docs.third)
        val activity = launchHostActivity()
        InstrumentationRegistry.getInstrumentation().runOnMainSync { activity.setContent { ProjectionSearchHost(state) } }
        waitForTag("q02-status")

        // Default scope is DISPLAY and the scope label is explicit on screen.
        composeRule.onNodeWithTag("q02-display-target").performClick()
        composeRule.waitForIdle()
        waitForTag("q02-scope")
        val scopeText = nodeText("q02-scope")
        assertTrue("scope label shows display text: $scopeText", scopeText.contains("显示文本") && scopeText.contains("DISPLAY"))
        assertTrue("display result maps source [6,8): ${nodeText("q02-result-0")}",
            nodeText("q02-result-0").contains("原文[6,8)") && nodeText("q02-result-0").contains("显示[4,6)"))
        assertTrue("display match has no hidden warning", nodeText("q02-result-0").contains("隐藏=0") && nodeText("q02-result-0").contains("警告=无"))
        assertEquals(SearchScope.DISPLAY, state.result?.scope)

        // SOURCE scope finds hidden text and shows the hidden-area warning before editing.
        composeRule.onNodeWithTag("q02-source-hidden").performClick()
        composeRule.waitForIdle()
        composeRule.waitUntil(8_000) { nodeText("q02-scope").contains("SOURCE") }
        assertTrue("source scope label: ${nodeText("q02-scope")}", nodeText("q02-scope").contains("原文"))
        val hiddenResult = nodeText("q02-result-0")
        assertTrue("hidden hit warning visible: $hiddenResult", hiddenResult.contains("隐藏=1") && hiddenResult.contains("警告=") &&
            !hiddenResult.contains("警告=无"))
        composeRule.waitUntil(8_000) { state.result?.count == 2 }
        assertTrue("both hidden hits carry warnings",
            state.result?.items?.all { it.hiddenSourceChars == 1 && it.warning != null } == true)
        composeRule.onNodeWithTag("q02-result-1").assertExists()

        // DISPLAY does not return the hidden-only query.
        composeRule.onNodeWithTag("q02-display-hidden").performClick()
        composeRule.waitForIdle()
        composeRule.waitUntil(8_000) { state.result?.count == 0 }
        assertTrue("display hides hidden-only match: ${nodeText("q02-status")}", nodeText("q02-status").contains("results=0"))

        // Re-run a display query, edit the document, and see the stale banner + re-query.
        composeRule.onNodeWithTag("q02-display-target").performClick()
        composeRule.waitForIdle()
        composeRule.waitUntil(8_000) { state.result?.count == 1 }
        composeRule.onNodeWithTag("q02-edit").performClick()
        composeRule.waitForIdle()
        waitForTag("q02-stale")
        assertTrue("edit marks the old hit stale", state.stale && nodeText("q02-status").contains("stale=true"))
        assertTrue("stale banner is visible", nodeText("q02-stale").contains("重新搜索"))
        composeRule.onNodeWithTag("q02-requery").performClick()
        composeRule.waitForIdle()
        composeRule.waitUntil(8_000) { state.result?.snapshotKey == "device-v2" }
        assertFalse("re-query clears the stale flag", state.stale)
        assertTrue("new snapshot shown: ${nodeText("q02-scope")}", nodeText("q02-scope").contains("device-v2"))
        assertTrue("edited doc still maps source [6,8): ${nodeText("q02-result-0")}", nodeText("q02-result-0").contains("原文[6,8)"))

        // A single match spanning two pages is highlighted in both page fragments.
        composeRule.onNodeWithTag("q02-pages").performClick()
        composeRule.waitForIdle()
        waitForTag("q02-highlights")
        val highlights = nodeText("q02-highlights")
        assertTrue("two page fragments: $highlights",
            highlights.contains("页pg0[8,10)") && highlights.contains("页pg1[0,2)"))
        assertTrue("highlight source ranges cover [8,12): $highlights",
            highlights.contains("源[8,10)") && highlights.contains("源[10,12)"))
        assertEquals(2, state.highlights.size)
        assertEquals(4L, state.highlights.sumOf { (it.sourceRange.endExclusive - it.sourceRange.start).toInt() }.toLong())

        println(
            "[Q02-device] scope=${state.result?.scope} version=${state.result?.snapshotKey} " +
                "results=${state.result?.count} highlights=${state.highlights.size} status=${nodeText("q02-status")}",
        )
    }
}
