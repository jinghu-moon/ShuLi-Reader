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
import com.shuli.reader.ui.reader.AutoReadEnd
import com.shuli.reader.ui.reader.AutoReadHost
import com.shuli.reader.ui.reader.AutoReadHostState
import com.shuli.reader.ui.reader.AutoReadMode
import com.shuli.reader.ui.reader.AutoReadState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.junit.runner.RunWith

/**
 * T04 D evidence (`autoReadWaitsForVisibleCommit`) on a real Activity + Compose host driven by
 * deterministic frame timestamps: slow prefetch queues one paged turn only, the countdown
 * restarts at the visible commit, 60 Hz/120 Hz frame pacing does not change the paged interval,
 * speed 2 halves it, pause/menu/speech/selection cancel or pause the clock, a mode switch
 * cancels the pending paged turn, scroll displaces by frame time, and unsealed/sealed book ends
 * wait or finish without looping.
 */
@RunWith(AndroidJUnit4::class)
class AutoReadClockDeviceTest {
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
        val n = composeRule.onNodeWithTag("t04-status").fetchSemanticsNode()
        return (n.config.getOrNull(SemanticsProperties.Text) ?: emptyList()).joinToString("") { it.text }
    }

    private fun waitStatus(fragment: String) {
        composeRule.waitUntil(8_000) { statusText().contains(fragment) }
    }

    private fun click(tag: String) {
        composeRule.onNodeWithTag(tag).performClick()
        composeRule.waitForIdle()
    }

    private fun main(block: () -> Unit) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(block)
    }

    @Test
    fun autoReadWaitsForVisibleCommit() {
        val state = AutoReadHostState()
        val activity = launchHostActivity()
        InstrumentationRegistry.getInstrumentation().runOnMainSync { activity.setContent { AutoReadHost(state) } }
        composeRule.waitUntil(8_000) { composeRule.onAllNodesWithTag("t04-status").fetchSemanticsNodes().isNotEmpty() }

        // Start: 499 frames at 16 ms do not reach the 8,000 ms interval; frame 500 does.
        click("t04-start")
        waitStatus("state=RUNNING")
        main { state.ticks(499, 16L) }
        composeRule.waitForIdle()
        waitStatus("now=7984")
        assertTrue("no turn before the interval: ${statusText()}", statusText().contains("turnReq=0"))
        click("t04-step16")
        waitStatus("state=WAITING_COMMIT")
        assertTrue("exactly one paged turn queued: ${statusText()}",
            statusText().contains("turnReq=1") && statusText().contains("outstanding=1") && statusText().contains("now=8000"))

        // Slow prefetch: 500 more frames (8,000 ms) while the turn is uncommitted queue nothing.
        main { state.ticks(500, 16L) }
        composeRule.waitForIdle()
        waitStatus("now=16000")
        assertTrue("slow prefetch never queues extra turns: ${statusText()}",
            statusText().contains("state=WAITING_COMMIT") && statusText().contains("turnReq=1") && statusText().contains("turns=0"))

        // Visible commit at 16,000 ms: countdown restarts from the commit timestamp.
        click("t04-commit")
        waitStatus("turns=1")
        assertTrue("commit starts a fresh countdown: ${statusText()}",
            statusText().contains("state=RUNNING") && statusText().contains("outstanding=-"))

        // 120 Hz pacing (999 x 8 ms = 7,992 ms) does not fire early; the 8 ms frame at 24,000 does.
        main { state.ticks(999, 8L) }
        composeRule.waitForIdle()
        waitStatus("now=23992")
        assertTrue("120 Hz pacing not early: ${statusText()}", statusText().contains("turnReq=1"))
        main { state.tick(8L) }
        composeRule.waitForIdle()
        waitStatus("state=WAITING_COMMIT")
        assertTrue("turn at commit + 8,000 ms under 120 Hz: ${statusText()}",
            statusText().contains("turnReq=2") && statusText().contains("now=24000"))
        click("t04-commit")
        waitStatus("turns=2")

        // Speed 2 halves the paged interval: 4,000 ms after the commit.
        click("t04-speed2")
        waitStatus("speed=2.0")
        main { state.ticks(249, 16L) }
        composeRule.waitForIdle()
        waitStatus("now=27984")
        assertTrue("2x interval not early: ${statusText()}", statusText().contains("turnReq=2"))
        click("t04-step16")
        waitStatus("state=WAITING_COMMIT")
        assertTrue("2x interval fires at 4,000 ms: ${statusText()}", statusText().contains("turnReq=3") && statusText().contains("now=28000"))
        click("t04-commit")
        waitStatus("turns=3")

        // Pause: frames cannot turn; resume waits a fresh interval instead of the old commit.
        click("t04-pause")
        waitStatus("state=PAUSED_BY_USER")
        main { state.ticks(1_000, 16L) }
        composeRule.waitForIdle()
        waitStatus("now=44000")
        assertTrue("user pause blocks turns: ${statusText()}", statusText().contains("turnReq=3") && statusText().contains("turns=3"))
        click("t04-resume")
        waitStatus("state=RUNNING")
        click("t04-step16")
        waitStatus("now=44016")
        main { state.ticks(249, 16L) }
        composeRule.waitForIdle()
        waitStatus("now=48000")
        assertTrue("resume waits a fresh interval: ${statusText()}", statusText().contains("turnReq=3"))
        click("t04-step16")
        waitStatus("state=WAITING_COMMIT")
        assertTrue("fresh interval completes at 4,000 ms: ${statusText()}", statusText().contains("turnReq=4"))
        click("t04-commit")
        waitStatus("turns=4")

        // Menu interrupts, speech takes priority and auto-read never drives while speech follows.
        click("t04-menu-on")
        waitStatus("state=PAUSED_BY_INTERACTION")
        main { state.ticks(500, 16L) }
        composeRule.waitForIdle()
        waitStatus("now=56016")
        assertTrue("menu pauses turns: ${statusText()}", statusText().contains("turnReq=4"))
        click("t04-speech-on")
        waitStatus("state=PAUSED_BY_SPEECH")
        main { state.ticks(500, 16L) }
        composeRule.waitForIdle()
        waitStatus("now=64016")
        assertTrue("speech following blocks auto-read: ${statusText()}", statusText().contains("turnReq=4"))
        click("t04-speech-off")
        waitStatus("state=PAUSED_BY_INTERACTION")
        click("t04-menu-off")
        waitStatus("state=RUNNING")

        // Queue a paged turn, then switch to SCROLL: the pending turn is cancelled and its late
        // commit is ignored; scroll frames drive the viewport instead.
        click("t04-step16")
        waitStatus("now=64032")
        main { state.ticks(249, 16L) }
        composeRule.waitForIdle()
        waitStatus("now=68016")
        assertTrue("pending interval not reached yet: ${statusText()}", statusText().contains("turnReq=4"))
        click("t04-step16")
        waitStatus("state=WAITING_COMMIT")
        assertTrue("pending turn 5: ${statusText()}", statusText().contains("turnReq=5") && statusText().contains("outstanding=5"))
        click("t04-scroll")
        waitStatus("mode=SCROLL")
        assertTrue("mode switch cancels the pending paged turn: ${statusText()}",
            statusText().contains("state=RUNNING") && statusText().contains("outstanding=-"))
        click("t04-commit")
        composeRule.waitForIdle()
        assertTrue("late paged commit after mode switch is ignored: ${statusText()}",
            statusText().contains("turnReq=5") && statusText().contains("turns=4") && !statusText().contains("late=0"))

        // Scroll: first frame after the switch only sets the frame time; 61 x 16 ms at the
        // still-selected 2x speed = 195 px (61 * 16 * 100 * 2 / 1000 = 195.2).
        click("t04-step16")
        main { state.ticks(61, 16L) }
        composeRule.waitForIdle()
        waitStatus("scrollReq=61")
        assertEquals(AutoReadMode.SCROLL, state.snapshot.mode)
        assertEquals(195f, state.snapshot.totalScrolledPx, 0.001f)
        assertEquals(0, state.snapshot.totalTurns - 4)

        // Selecting pauses scrolling; releasing re-times the first frame without displacement.
        val scrollsBeforeSelection = state.viewport.scrolls.size
        val pxBeforeSelection = state.snapshot.totalScrolledPx
        click("t04-select-on")
        waitStatus("state=PAUSED_BY_INTERACTION")
        main { state.ticks(100, 16L) }
        composeRule.waitForIdle()
        assertTrue("selection pauses scrolling: ${statusText()}", state.viewport.scrolls.size == scrollsBeforeSelection)
        click("t04-select-off")
        waitStatus("state=RUNNING")
        click("t04-step16")
        assertEquals("first frame after release only re-times", scrollsBeforeSelection, state.viewport.scrolls.size)
        click("t04-step16")
        assertEquals(scrollsBeforeSelection + 1, state.viewport.scrolls.size)
        assertEquals("2x speed: 16 ms => 3 whole px", pxBeforeSelection + 3f, state.snapshot.totalScrolledPx, 0.001f)

        // Unsealed scroll end waits without looping; new content resumes; sealed end finishes.
        main { state.setEnd(AutoReadEnd.END_UNSEALED) }
        click("t04-step16")
        waitStatus("state=WAITING_FOR_END")
        val scrollsAtEnd = state.viewport.scrolls.size
        main { state.ticks(100, 16L) }
        composeRule.waitForIdle()
        assertTrue("unsealed end never loops: ${statusText()}", state.viewport.scrolls.size == scrollsAtEnd)
        click("t04-content")
        waitStatus("state=RUNNING")
        click("t04-step16")
        click("t04-step16")
        assertTrue("scroll resumes after content arrives", state.viewport.scrolls.size > scrollsAtEnd)
        main { state.setEnd(AutoReadEnd.END_SEALED) }
        click("t04-step16")
        waitStatus("state=FINISHED")
        val scrollsAtFinish = state.viewport.scrolls.size
        main { state.ticks(100, 16L) }
        composeRule.waitForIdle()
        assertTrue("finished clock never drives the viewport again: ${statusText()}", state.viewport.scrolls.size == scrollsAtFinish)
        assertEquals(AutoReadState.FINISHED, state.snapshot.state)

        println(
            "[T04-device] ${statusText()} pagedTurns=${state.snapshot.totalTurns} " +
                "scrollFrames=${state.viewport.scrolls.size} scrollPx=${state.snapshot.totalScrolledPx} " +
                "scrollsAtEnd=$scrollsAtEnd scrollsAtFinish=$scrollsAtFinish",
        )
    }
}
