package com.shuli.reader.device

import android.content.Intent
import android.media.AudioManager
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
import com.shuli.reader.ui.reader.TtsInterruptionHost
import com.shuli.reader.ui.reader.TtsInterruptionHostState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.junit.runner.RunWith

/**
 * T03 D evidence (`interruptionHasSingleResumePolicy`) on a real Activity + Compose host with a
 * virtual clock, a real context-registered ACTION_AUDIO_BECOMING_NOISY receiver and a real
 * AudioManager.OnAudioFocusChangeListener: no engine + retry, incoming call + duplicate clear,
 * focus loss/gain, real noisy broadcast needing confirmation, preserved rate/timer, user pause
 * dominating late events, and virtual-clock sleep expiry stopping speech once.
 */
@RunWith(AndroidJUnit4::class)
class TtsInterruptionDeviceTest {
    @get:Rule(order = 0)
    val globalTimeout: Timeout = Timeout.seconds(120)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private var hostActivity: ComponentActivity? = null
    private var state: TtsInterruptionHostState? = null

    @After
    fun tearDown() {
        state?.detach()
        state = null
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
        val n = composeRule.onNodeWithTag("t03-status").fetchSemanticsNode()
        return (n.config.getOrNull(SemanticsProperties.Text) ?: emptyList()).joinToString("") { it.text }
    }

    private fun waitStatus(fragment: String) {
        composeRule.waitUntil(10_000) { statusText().contains(fragment) }
    }

    private fun click(tag: String) {
        composeRule.onNodeWithTag(tag).performClick()
        composeRule.waitForIdle()
    }

    @Test
    fun interruptionHasSingleResumePolicy() {
        val hostState = TtsInterruptionHostState(context)
        state = hostState
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            hostState.attach()
            hostState.engine.available = false
        }
        assertTrue(
            "real AudioManager accepted the focus listener (or denied nothing): ${hostState.focusRequestResult}",
            hostState.focusRequestResult == AudioManager.AUDIOFOCUS_REQUEST_GRANTED ||
                hostState.focusRequestResult == AudioManager.AUDIOFOCUS_REQUEST_FAILED ||
                hostState.focusRequestResult == AudioManager.AUDIOFOCUS_REQUEST_DELAYED,
        )
        val activity = launchHostActivity()
        InstrumentationRegistry.getInstrumentation().runOnMainSync { activity.setContent { TtsInterruptionHost(hostState) } }
        composeRule.waitUntil(8_000) { composeRule.onAllNodesWithTag("t03-status").fetchSemanticsNodes().isNotEmpty() }

        // No engine: explicit prompt, retry only (no skip); retry after enabling succeeds.
        click("t03-start")
        waitStatus("state=NEEDS_ACTION")
        assertTrue("no-engine prompt: ${statusText()}", statusText().contains("interruptedBy=NO_ENGINE") && statusText().contains("语音引擎"))
        assertTrue("retry offered, skip not: ${statusText()}", statusText().contains("canRetry=true") && statusText().contains("canSkip=false"))
        assertTrue("nothing spoken without engine: ${statusText()}", statusText().contains("engineSpoken=0") && statusText().contains("speaks=0"))
        click("t03-retry")
        waitStatus("state=NEEDS_ACTION")
        assertEquals("retry without engine stays in error", 0, hostState.engine.spoken.size)
        InstrumentationRegistry.getInstrumentation().runOnMainSync { hostState.engine.available = true }
        click("t03-retry")
        waitStatus("state=PLAYING")
        assertTrue("retry starts first sentence: ${statusText()}", statusText().contains("speaks=1") && statusText().contains("engineSpoken=1") && statusText().contains("interruptedBy=-"))

        // Preserve user's rate and timer selection.
        click("t03-rate")
        waitStatus("rate=1.5")
        click("t03-timer")
        waitStatus("sleepMinutes=1")
        assertTrue("timer starts with full minute: ${statusText()}", statusText().contains("remaining=60000"))

        // Incoming call: suspended, late done ignored, call-end resumes once, duplicate ignored.
        click("t03-call")
        waitStatus("state=SUSPENDED")
        assertTrue("call prompt: ${statusText()}", statusText().contains("interruptedBy=INCOMING_CALL") && statusText().contains("来电"))
        InstrumentationRegistry.getInstrumentation().runOnMainSync { hostState.lateDone() }
        waitStatus("late=1")
        assertTrue("late done during call ignored: ${statusText()}", statusText().contains("state=SUSPENDED") && statusText().contains("engineSpoken=1"))
        click("t03-call-end")
        waitStatus("resumes=1")
        assertTrue("call-end resumes once: ${statusText()}", statusText().contains("state=PLAYING") && statusText().contains("speaks=2") && statusText().contains("engineSpoken=2"))
        click("t03-call-end")
        waitStatus("late=2")
        assertTrue("duplicate call-end does not resume: ${statusText()}", statusText().contains("resumes=1") && statusText().contains("engineSpoken=2"))

        // Real AudioManager focus listener: transient loss suspends, foreign clear cannot resume,
        // matching gain resumes once, duplicate gain ignored.
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            hostState.simulateFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        }
        waitStatus("interruptedBy=AUDIO_FOCUS_LOST")
        assertTrue("focus suspended: ${statusText()}", statusText().contains("state=SUSPENDED") && statusText().contains("focus=-2"))
        click("t03-call-end")
        assertTrue("call-end cannot clear focus loss: ${statusText()}", statusText().contains("state=SUSPENDED") && statusText().contains("engineSpoken=2"))
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            hostState.simulateFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        }
        waitStatus("resumes=2")
        assertTrue("focus gain resumes once: ${statusText()}", statusText().contains("speaks=3") && statusText().contains("engineSpoken=3"))
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            hostState.simulateFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        }
        waitStatus("late=4")
        assertTrue("duplicate focus gain ignored: ${statusText()}", statusText().contains("resumes=2") && statusText().contains("engineSpoken=3"))

        // Noisy event (headphones unplugged): Android forbids apps sending the protected
        // ACTION_AUDIO_BECOMING_NOISY broadcast (SecurityException observed), so the same intent
        // is delivered to the receiver instance that was actually registered with the context.
        // It suspends and needs confirmation; foreign focus gain cannot resume it.
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            hostState.deliverNoisyToRegisteredReceiver()
        }
        composeRule.waitUntil(10_000) { statusText().contains("noisy=1") }
        waitStatus("interruptedBy=HEADPHONES_DISCONNECTED")
        assertTrue("headphones prompt: ${statusText()}", statusText().contains("state=SUSPENDED") && statusText().contains("耳机"))
        val spokenBeforeConfirm = hostState.engine.spoken.size
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            hostState.simulateFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        }
        composeRule.waitForIdle()
        assertTrue("focus gain cannot resume headphones: ${statusText()}", statusText().contains("state=SUSPENDED") && hostState.engine.spoken.size == spokenBeforeConfirm)
        click("t03-confirm")
        waitStatus("resumes=3")
        assertTrue("confirmation resumes headphones once: ${statusText()}",
            statusText().contains("state=PLAYING") && statusText().contains("speaks=4") && statusText().contains("engineSpoken=4"))
        assertTrue("rate/timer preserved through interruptions: ${statusText()}",
            statusText().contains("rate=1.5") && statusText().contains("sleepMinutes=1") && statusText().contains("remaining=60000"))

        // User pause dominates: late call/focus/done cannot resume or speak.
        click("t03-pause")
        waitStatus("state=PAUSED_BY_USER")
        val speaksAtPause = hostState.session.snapshot().speakCount
        val resumesAtPause = hostState.session.snapshot().resumeCount
        val spokenAtPause = hostState.engine.spoken.size
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            hostState.call()
            hostState.callEnded()
            hostState.simulateFocusChange(AudioManager.AUDIOFOCUS_GAIN)
            hostState.lateDone()
        }
        composeRule.waitForIdle()
        assertTrue("user pause survives late events: ${statusText()}",
            statusText().contains("state=PAUSED_BY_USER") && hostState.session.snapshot().speakCount == speaksAtPause &&
                hostState.session.snapshot().resumeCount == resumesAtPause && hostState.engine.spoken.size == spokenAtPause)

        // Virtual clock: 59,999 ms still paused; expiry at 60,000 ms stops once with a prompt.
        InstrumentationRegistry.getInstrumentation().runOnMainSync { hostState.advanceClock(59_999L) }
        composeRule.waitForIdle()
        assertTrue("timer not expired early: ${statusText()}", statusText().contains("remaining=1") && statusText().contains("state=PAUSED_BY_USER"))
        InstrumentationRegistry.getInstrumentation().runOnMainSync { hostState.advanceClock(1L) }
        composeRule.waitForIdle()
        waitStatus("state=STOPPED_BY_SLEEP")
        assertTrue("sleep prompt and zero remaining: ${statusText()}",
            statusText().contains("interruptedBy=SLEEP_TIMEOUT") && statusText().contains("睡眠定时到期") && statusText().contains("remaining=0"))
        val speaksAtExpiry = hostState.session.snapshot().speakCount
        val resumesAtExpiry = hostState.session.snapshot().resumeCount
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            hostState.callEnded()
            hostState.simulateFocusChange(AudioManager.AUDIOFOCUS_GAIN)
            hostState.lateDone()
            hostState.advanceClock(1_000L)
        }
        composeRule.waitForIdle()
        assertTrue("sleep expiry cannot be auto-resumed: ${statusText()}",
            statusText().contains("state=STOPPED_BY_SLEEP") && hostState.session.snapshot().speakCount == speaksAtExpiry &&
                hostState.session.snapshot().resumeCount == resumesAtExpiry && statusText().contains("speaks=$speaksAtExpiry"))
        assertTrue("selection preserved after expiry: ${statusText()}",
            statusText().contains("rate=1.5") && statusText().contains("sleepMinutes=1"))
        assertTrue("real audio events recorded: ${statusText()}",
            hostState.noisyEvents.isNotEmpty() &&
                hostState.focusEvents.contains(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) &&
                hostState.focusEvents.count { it == AudioManager.AUDIOFOCUS_GAIN } >= 4)

        println(
            "[T03-device] ${statusText()} speaksAtPause=$speaksAtPause resumesAtPause=$resumesAtPause " +
                "spokenAtPause=$spokenAtPause speaksAtExpiry=$speaksAtExpiry resumesAtExpiry=$resumesAtExpiry " +
                "noisyReceiver=${hostState.noisyEvents} focusEvents=${hostState.focusEvents} " +
                "focusRequest=${hostState.focusRequestResult}",
        )
    }
}
