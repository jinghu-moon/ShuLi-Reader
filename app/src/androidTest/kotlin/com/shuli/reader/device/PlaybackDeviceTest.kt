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
import com.shuli.reader.ui.reader.TtsFollowHost
import com.shuli.reader.ui.reader.TtsFollowHostFixtures
import com.shuli.reader.ui.reader.TtsFollowStatus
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
 * T02 D evidence (`staleUtteranceCannotMoveViewport`) on a real Activity + Compose host: pause +
 * late callback, old session/version callbacks, manual page-turn blocking reveal, manual browse
 * + return to spoken position, chapter-2 prefix wait, replay, unsealed-end wait and seal finish
 * are exercised through the rendered host and its state.
 */
@RunWith(AndroidJUnit4::class)
class PlaybackDeviceTest {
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
        val n = composeRule.onNodeWithTag("t02-status").fetchSemanticsNode()
        return (n.config.getOrNull(SemanticsProperties.Text) ?: emptyList()).joinToString("") { it.text }
    }

    private fun waitStatus(fragment: String) {
        composeRule.waitUntil(8_000) { statusText().contains(fragment) }
    }

    @Test
    fun staleUtteranceCannotMoveViewport() {
        val state = TtsFollowHostFixtures.state()
        val activity = launchHostActivity()
        InstrumentationRegistry.getInstrumentation().runOnMainSync { activity.setContent { TtsFollowHost(state) } }
        composeRule.waitUntil(8_000) { composeRule.onAllNodesWithTag("t02-status").fetchSemanticsNodes().isNotEmpty() }

        // Start: first sentence is not visible, so it goes through unified navigation.
        composeRule.onNodeWithTag("t02-start").performClick()
        composeRule.waitForIdle()
        waitStatus("status=PLAYING")
        assertTrue("first sentence spoken: ${statusText()}", statusText().contains("cursor=第一句。"))
        assertTrue("revealed first sentence: ${statusText()}", statusText().contains("viewport=ch1[0,4)") && statusText().contains("reveals=1"))
        val firstToken = state.snapshot.currentUtteranceId!!
        assertTrue("token carries session/version/batch: $firstToken", firstToken.startsWith("shuli:7:3:"))

        // Old session / old content version callbacks are rejected without moving anything.
        val parts = firstToken.split(":")
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            assertFalse(state.session.onUtteranceDone("shuli:6:3:${parts[3]}:${parts[4]}"))
            assertFalse(state.session.onUtteranceDone("shuli:7:2:${parts[3]}:${parts[4]}"))
            state.refresh()
        }
        composeRule.waitForIdle()
        waitStatus("stale=2")
        assertTrue("stale callbacks did not advance: ${statusText()}", statusText().contains("cursor=第一句。") && statusText().contains("spoken=1"))

        composeRule.onNodeWithTag("t02-done").performClick()
        composeRule.waitForIdle()
        waitStatus("cursor=第二句。")
        composeRule.onNodeWithTag("t02-done").performClick()
        composeRule.waitForIdle()
        waitStatus("cursor=第三句。")
        assertEquals("第三句。", state.snapshot.playbackCursor?.text)
        val thirdToken = state.snapshot.currentUtteranceId!!

        // Pause then late callback of the in-flight utterance: no advance, no navigate.
        composeRule.onNodeWithTag("t02-pause").performClick()
        composeRule.waitForIdle()
        waitStatus("status=PAUSED")
        val revealsBefore = state.viewport.reveals
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            assertFalse("callback after pause is dropped", state.session.onUtteranceDone(thirdToken))
            state.refresh()
        }
        composeRule.waitForIdle()
        composeRule.waitForIdle()
        assertTrue("paused late callback keeps third sentence: ${statusText()}", statusText().contains("cursor=第三句。"))
        assertEquals("paused late callback does not speak", 3, state.engine.spoken.size)
        assertEquals("paused late callback does not navigate", revealsBefore, state.viewport.reveals)

        // Resume: new token, old token still stale; done waits for chapter 2 prefix.
        composeRule.onNodeWithTag("t02-resume").performClick()
        composeRule.waitForIdle()
        waitStatus("status=PLAYING")
        val resumedToken = state.snapshot.currentUtteranceId!!
        assertTrue("resume emits a new token", resumedToken != thirdToken)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            assertFalse("pre-pause token stays stale after resume", state.session.onUtteranceDone(thirdToken))
            state.refresh()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("t02-done").performClick()
        composeRule.waitForIdle()
        waitStatus("status=WAITING_FOR_PREFIX")
        assertTrue("waits for chapter 2 and is unfinished: ${statusText()}",
            statusText().contains("waiting=ch2") && statusText().contains("finished=false") && statusText().contains("cursor=第三句。"))
        val spokenWhileWaiting = state.engine.spoken.size

        // Chapter 2 prefix arrives: playback continues at its first sentence.
        composeRule.onNodeWithTag("t02-available").performClick()
        composeRule.waitForIdle()
        waitStatus("cursor=下一章第一句。")
        assertTrue("prefix resumed ch2: ${statusText()}", statusText().contains("waiting=-") && statusText().contains("status=PLAYING"))
        assertEquals(spokenWhileWaiting + 1, state.engine.spoken.size)
        composeRule.onNodeWithTag("t02-done").performClick()
        composeRule.waitForIdle()
        waitStatus("cursor=下一章第二句。")

        // User mid page-turn: reveal is blocked, speech continues and viewport is not fought.
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            state.viewport.revealBlocked = true
            state.viewport.userBrowse("ch2", 0L, 7L)
            state.replay()
        }
        composeRule.waitForIdle()
        waitStatus("cursor=下一章第二句。")
        assertTrue("deferred reveal recorded: ${statusText()}", statusText().contains("deferred=1"))
        assertTrue("viewport stays on user's page: ${statusText()}", statusText().contains("viewport=ch2[0,7)"))
        val narration = state.snapshot.playbackCursor

        // Manual browse does not change playback cursor; return reveals the spoken sentence again.
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            state.viewport.revealBlocked = false
        }
        composeRule.onNodeWithTag("t02-browse").performClick()
        composeRule.waitForIdle()
        waitStatus("viewport=ch1[10,12)")
        val afterBrowse = state.snapshot.playbackCursor
        assertEquals("manual browse keeps playback cursor", narration, afterBrowse)
        assertEquals("下一章第二句。", afterBrowse?.text)
        composeRule.onNodeWithTag("t02-return").performClick()
        composeRule.waitForIdle()
        waitStatus("viewport=ch2[7,14)")
        assertEquals("return keeps playback cursor", narration, state.snapshot.playbackCursor)
        assertTrue("still playing after return", statusText().contains("status=PLAYING"))

        // Unsealed book end waits; duplicate terminal callback cannot finish; seal then finishes.
        composeRule.onNodeWithTag("t02-done").performClick()
        composeRule.waitForIdle()
        waitStatus("status=WAITING_FOR_PREFIX")
        assertTrue("unsealed end not finished: ${statusText()}", statusText().contains("finished=false") && statusText().contains("waiting=-"))
        val finishedToken = state.snapshot.currentUtteranceId
        assertEquals("no live utterance at unsealed end", null, finishedToken)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            assertFalse("no callback can finish an unsealed book", state.session.onUtteranceDone(resumedToken))
            state.refresh()
        }
        composeRule.waitForIdle()
        assertTrue("still waiting after stale callback", statusText().contains("status=WAITING_FOR_PREFIX") && statusText().contains("finished=false"))
        composeRule.onNodeWithTag("t02-seal").performClick()
        composeRule.waitForIdle()
        waitStatus("status=FINISHED")
        assertTrue("sealed end is finished: ${statusText()}", statusText().contains("finished=true"))
        assertEquals(TtsFollowStatus.FINISHED, state.snapshot.status)

        println(
            "[T02-device] ${statusText()} firstToken=$firstToken resumedToken=$resumedToken " +
                "stale=${state.snapshot.staleCallbacksDropped} deferred=${state.snapshot.deferredReveals} " +
                "reveals=${state.viewport.reveals} spoken=${state.engine.spoken.size}",
        )
    }
}
