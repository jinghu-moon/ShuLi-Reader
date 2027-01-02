package com.shuli.reader.device

import android.os.ParcelFileDescriptor
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.semantics.getOrNull
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.shuli.reader.ui.reader.DisplayEnvironmentHost
import com.shuli.reader.ui.reader.DisplayEnvironmentHostState
import com.shuli.reader.ui.reader.DisplayGeometry
import com.shuli.reader.ui.reader.DisplaySystemController
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.junit.runner.RunWith
import android.view.WindowManager

/**
 * V04 D evidence (`settingsReflowOnlyOnGeometryChanges`) on a real Android Activity/Window:
 * day/night, texture/image and title changes exercise the Miuix-button host and its reflow
 * counters; width/height/system font-scale changes reflow only the expected stages; brightness,
 * keep-screen-on and system bar state are applied and restored from the real window attributes.
 */
@RunWith(AndroidJUnit4::class)
class DisplayEnvironmentDeviceTest {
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
        val n = composeRule.onNodeWithTag("display-status").fetchSemanticsNode()
        return (n.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text) ?: emptyList())
            .joinToString("") { it.text }
    }

    private fun waitStatus(fragment: String, timeoutMs: Long = 8_000) {
        composeRule.waitUntil(timeoutMs) { statusText().contains(fragment) }
    }

    @Test
    fun settingsReflowOnlyOnGeometryChanges() {
        val dm = context.resources.displayMetrics
        val state = DisplayEnvironmentHostState(
            initialAppearance = com.shuli.reader.ui.reader.DisplayAppearance(),
            initialGeometry = DisplayGeometry(
                widthPx = dm.widthPixels,
                heightPx = dm.heightPixels,
                density = dm.density,
            ),
        )
        val activity = launchHostActivity()
        val controller = DisplaySystemController(activity.window)
        val originalBrightness = activity.window.attributes.screenBrightness
        val originalKeepOn = (activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0
        val originalStatus = activity.window.statusBarColor
        val originalNav = activity.window.navigationBarColor
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            activity.setContent { DisplayEnvironmentHost(state, controller) }
        }
        composeRule.waitUntil(8_000) { composeRule.onAllNodesWithTag("display-status").fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithTag("display-body").assertIsDisplayed()
        waitStatus("body=0 title=0 repag=0 redraw=0")

        // Day/night + texture/image: redraw only.
        composeRule.onNodeWithTag("display-toggle-night").performClick()
        composeRule.waitForIdle()
        waitStatus("theme=Night")
        assertTrue("day/night redraw only: ${statusText()}", statusText().contains("body=0 title=0 repag=0 redraw=1"))
        composeRule.onNodeWithTag("display-toggle-texture").performClick()
        composeRule.waitForIdle()
        waitStatus("texture=Image")
        assertTrue("texture/image redraw only: ${statusText()}", statusText().contains("body=0 title=0 repag=0 redraw=2"))
        composeRule.onNodeWithTag("display-body").assertIsDisplayed()

        // Title-only change: title reflows, body remains zero.
        composeRule.onNodeWithTag("display-toggle-title").performClick()
        composeRule.waitForIdle()
        waitStatus("title=1 repag=1")
        assertTrue("title-only must not reflow body: ${statusText()}", statusText().contains("body=0 title=1 repag=1"))

        // Width changes body+title; height-only repaginates only; font scale reflows both.
        composeRule.onNodeWithTag("display-toggle-width").performClick()
        composeRule.waitForIdle()
        waitStatus("body=1 title=2 repag=2")
        composeRule.onNodeWithTag("display-toggle-height").performClick()
        composeRule.waitForIdle()
        waitStatus("body=1 title=2 repag=3")
        composeRule.onNodeWithTag("display-toggle-fontscale").performClick()
        composeRule.waitForIdle()
        waitStatus("body=2 title=3 repag=4")
        assertTrue("font scale recorded: ${statusText()}", statusText().contains("scale=1.3"))

        // Real system attributes: apply and restore the Activity window state.
        composeRule.onNodeWithTag("display-apply-system").performClick()
        composeRule.waitForIdle()
        composeRule.waitUntil(8_000) { statusText().contains("systemApplied=true") }
        composeRule.waitUntil(8_000) { activity.window.attributes.screenBrightness == 0.4f }
        assertTrue("keep screen on applied", (activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0)
        assertTrue("bars hidden recorded: ${statusText()}", statusText().contains("bars=false"))
        assertTrue("brightness recorded: ${statusText()}", statusText().contains("bright=0.4"))
        composeRule.onNodeWithTag("display-restore-system").performClick()
        composeRule.waitForIdle()
        composeRule.waitUntil(8_000) { statusText().contains("systemRestored=true") }
        composeRule.waitUntil(8_000) {
            activity.window.attributes.screenBrightness == originalBrightness &&
                ((activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0) == originalKeepOn
        }
        assertEquals("status bar colour restored", originalStatus, activity.window.statusBarColor)
        assertEquals("navigation bar colour restored", originalNav, activity.window.navigationBarColor)
        composeRule.waitUntil(8_000) {
            ViewCompat.getRootWindowInsets(activity.window.decorView)
                ?.isVisible(WindowInsetsCompat.Type.statusBars()) == true
        }
        assertFalse("controller no longer holds applied state", controller.hasAppliedState)
        assertEquals(
            "keep screen on restored",
            originalKeepOn,
            (activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0,
        )
        println("[V04-device] ${statusText()} originalBrightness=$originalBrightness originalKeepOn=$originalKeepOn")
    }
}
