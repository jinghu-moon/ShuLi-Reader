package com.shuli.reader.device

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.shuli.reader.ui.reader.ReaderNavigationTestHooks
import kotlinx.coroutines.delay
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * N02 on-device journey for the continuous-scroll reader. Both absolute jumps stay in the
 * same chapter; the first read is held in flight so only the newer low target may be shown.
 */
@RunWith(AndroidJUnit4::class)
class ReaderNavigationVerticalDeviceTest {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    private lateinit var sample: File
    private var sampleText = ""
    private val chapterZeroCalls = AtomicInteger(0)
    private val hookChapters = AtomicReference("")
    private val firstLoadStarted = CountDownLatch(1)

    private val context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun clearTestLibrary() {
        val dataDir = context.filesDir.parentFile
        File(dataDir, "shared_prefs").listFiles()?.forEach { it.delete() }
        File(context.filesDir, "library").deleteRecursively()
        File(context.cacheDir, "reader-navigation-vertical.txt").delete()
    }

    private fun runShell(command: String): String {
        val descriptor = InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(descriptor)
            .use { it.readBytes().toString(Charsets.UTF_8) }
    }

    @Before
    fun setUp() {
        clearTestLibrary()
        ReaderNavigationTestHooks.beforeChapterLoad = null
        context.getSharedPreferences("reader_settings_v6", Context.MODE_PRIVATE)
            .edit()
            .putString("global_json", "{\"pageMode\":\"ScrollVertical\"}")
            .commit()
        sampleText = buildString {
            append("第一章 长章\n")
            // Under 25k chars so 80% and 20% both land in chapter 0.
            repeat(80) { index ->
                append("\u3000\u3000山桥下的风从远处来，船灯照着江面，这是我们原创的测试段落第${index}段。")
                // Vary line width so wrap-width analysis does not merge these paragraphs.
                append("兰".repeat(index % 31))
                append('\n')
            }
            append("第二章 短章\n")
            repeat(10) { index ->
                append("\u3000\u3000归途上的灯还亮着，这是原创的收尾段落第${index}段。")
                append('\n')
            }
        }
        sample = File(context.cacheDir, "reader-navigation-vertical.txt").apply {
            writeText(sampleText, Charsets.UTF_8)
        }
    }

    @After
    fun tearDown() {
        ReaderNavigationTestHooks.beforeChapterLoad = null
        runShell("input keyevent KEYCODE_HOME")
        Thread.sleep(1_500)
        clearTestLibrary()
    }

    private fun launchReader() {
        val uri = Uri.fromFile(sample)
        val launch = runShell(
            "am start -W -f 0x10000000 -a android.intent.action.VIEW -t text/plain " +
                "-d $uri -n ${context.packageName}/com.shuli.reader.MainActivity --user 0",
        )
        assertTrue("Shell launch failed: $launch", launch.contains("Status: ok") || launch.contains("Activity:"))
        composeRule.waitUntil(timeoutMillis = 30_000) {
            composeRule.onAllNodesWithTag("reader-vertical", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun progressText(): String =
        composeRule.onAllNodesWithTag("reader-progress-label", useUnmergedTree = true)
            .fetchSemanticsNodes()
            .firstOrNull()
            ?.config
            ?.getOrElse(SemanticsProperties.Text) { emptyList() }
            ?.joinToString("") { it.text }
            .orEmpty()

    private fun progressPercent(): Double =
        Regex("(\\d+(?:\\.\\d+)?)%").find(progressText())?.groupValues?.get(1)?.toDoubleOrNull() ?: -1.0

    private fun nodeCount(tag: String): Int =
        composeRule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().size

    private fun overlayDiagnostics(): String {
        val labelNodes = composeRule.onAllNodesWithTag("reader-progress-label", useUnmergedTree = true)
            .fetchSemanticsNodes()
        val labelValues = labelNodes.map { node ->
            node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.joinToString("") { it.text } +
                " desc=" + node.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }.joinToString(" ")
        }
        return "vertical=${nodeCount("reader-vertical")} slider=${nodeCount("reader-progress-slider")} " +
            "labels=${labelNodes.size} values=$labelValues text=${progressText()}"
    }

    private fun seekTo(sliderRatio: Float, endRatio: Float) {
        composeRule.onNodeWithTag("reader-progress-slider", useUnmergedTree = true)
            .performTouchInput {
                swipe(
                    start = Offset(width * sliderRatio, centerY),
                    end = Offset(width * endRatio, centerY),
                    durationMillis = 80,
                )
            }
    }

    @Test
    fun latestSameChapterRequestWinsInVerticalReader() {
        launchReader()
        Thread.sleep(500)
        composeRule.onNodeWithTag("reader-vertical", useUnmergedTree = true).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("reader-progress-slider", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        ReaderNavigationTestHooks.beforeChapterLoad = { chapterIndex ->
            hookChapters.updateAndGet { "$it$chapterIndex," }
            if (chapterIndex == 0) {
                val call = chapterZeroCalls.incrementAndGet()
                if (call == 1) {
                    firstLoadStarted.countDown()
                    // First ~80% target returns after the newer ~20% target.
                    delay(1_800)
                } else {
                    delay(120)
                }
            } else {
                delay(50)
            }
        }

        seekTo(0.35f, 0.80f)
        assertTrue(
            "First vertical chapter read was not started; progress=${progressText()}",
            firstLoadStarted.await(5, TimeUnit.SECONDS),
        )
        seekTo(0.35f, 0.20f)

        // Both the delayed first target (1.8s) and the second target must have finished before
        // the overlay is expanded; this keeps overlay animation out of the scroll relayout.
        Thread.sleep(3_000)
        composeRule.onNodeWithContentDescription("更多", useUnmergedTree = true).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { nodeCount("reader-progress-label") > 0 }
        Thread.sleep(600)

        // Raw touch coordinates are slightly inside the thumb-inset slider value; the newer
        // low target is around 17%, still far from the initial 0% and stale ~83% target.
        val percent = progressPercent()
        assertTrue(
            "Vertical reader did not land on the newer low target: percent=$percent " +
                "hooks=${hookChapters.get()} ${overlayDiagnostics()}",
            percent in 10.0..35.0,
        )

        val afterStale = progressPercent()
        assertTrue(
            "Late first request overwrote the newer vertical target: percent=$afterStale " +
                "hooks=${hookChapters.get()} ${overlayDiagnostics()}",
            afterStale in 10.0..35.0,
        )
    }
}
