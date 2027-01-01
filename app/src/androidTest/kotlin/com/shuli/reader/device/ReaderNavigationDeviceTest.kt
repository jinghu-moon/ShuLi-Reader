package com.shuli.reader.device

import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.shuli.reader.ui.reader.ReaderNavigationTestHooks
import kotlinx.coroutines.delay
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * N02 on-device journey: two absolute jumps inside the same chapter are issued while the
 * first chapter read is deliberately held in flight. Only the last target may reach the page.
 */
@RunWith(AndroidJUnit4::class)
class ReaderNavigationDeviceTest {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    private lateinit var sample: File
    private var sampleText = ""
    private val hookCalls = AtomicInteger(0)
    private val chapterZeroCalls = AtomicInteger(0)
    private val firstLoadStarted = CountDownLatch(1)

    private val context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun clearTestLibrary() {
        val dataDir = context.filesDir.parentFile
        File(dataDir, "shared_prefs").listFiles()?.forEach { it.delete() }
        File(context.filesDir, "library").deleteRecursively()
        File(context.cacheDir, "reader-navigation-sample.txt").delete()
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
        sampleText = buildString {
            append("第一章 长章\n")
            // Under 25k chars so the importer keeps one physical chapter: both 80% and 20%
            // land in chapter 0 and exercise the same-chapter request race.
            repeat(400) { index ->
                append("\u3000\u3000山桥下的风从远处来，船灯照着江面，这是我们原创的测试段落第${index}段。")
                // Vary line width so wrap-width analysis does not merge these paragraphs.
                append("兰".repeat(index % 31))
                append('\n')
            }
            append("第二章 短章\n")
            repeat(20) { index ->
                append("\u3000\u3000归途上的灯还亮着，这是原创的收尾段落第${index}段。")
                append('\n')
            }
        }
        sample = File(context.cacheDir, "reader-navigation-sample.txt").apply {
            writeText(sampleText, Charsets.UTF_8)
        }
    }

    @After
    fun tearDown() {
        ReaderNavigationTestHooks.beforeChapterLoad = null
        runShell("input keyevent KEYCODE_HOME")
        // Let the reader's debounced progress flush finish before removing the library;
        // deleting it underneath a flush would make the app's IO coroutine throw ENOENT.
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
            val descriptions = pageDescriptions()
            descriptions.any { it.contains("山桥下的风") && it.contains("chapter=0") }
        }
    }

    private fun pageDescriptions(): List<String> =
        composeRule.onAllNodesWithTag("reader-page", useUnmergedTree = true)
            .fetchSemanticsNodes()
            .map { node ->
                node.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }.joinToString(" ")
            }

    private fun currentPageDescription(): String =
        composeRule.onNodeWithTag("reader-page", useUnmergedTree = true)
            .fetchSemanticsNode()
            .config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }
            .joinToString(" ")

    private fun pageStart(description: String): Long {
        val match = Regex("chapter=(\\d+) source=\\[(\\d+),(\\d+)\\)")
            .find(description)
        assertTrue("Missing reader source range: $description", match != null)
        assertEquals("Expected to remain in the dominant first chapter", "0", match!!.groupValues[1])
        val start = match.groupValues[2].toLong()
        val end = match.groupValues[3].toLong()
        assertTrue("Source range must be non-empty: [$start,$end)", end > start)
        return start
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
    fun latestSameChapterRequestWins() {
        launchReader()
        // Center tap opens the reader controls; the progress slider commits only on drag end.
        composeRule.onNodeWithTag("reader-page", useUnmergedTree = true).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("reader-progress-slider", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }

        ReaderNavigationTestHooks.beforeChapterLoad = { chapterIndex ->
            hookCalls.incrementAndGet()
            if (chapterIndex == 0) {
                val call = chapterZeroCalls.incrementAndGet()
                if (call == 1) {
                    firstLoadStarted.countDown()
                    // Hold the first target past the second target's completion, so a missing
                    // latest-wins check would let the stale 80% page overwrite the 20% page.
                    delay(1_800)
                } else {
                    delay(120)
                }
            } else {
                delay(50)
            }
        }

        // Same chapter: first target ~80%, immediately followed by the newer ~20% target.
        seekTo(0.35f, 0.80f)
        assertTrue(
            "First chapter read was not started before the second jump " +
                "hookCalls=${hookCalls.get()} " +
                "page=${pageDescriptions()}",
            firstLoadStarted.await(5, TimeUnit.SECONDS),
        )
        seekTo(0.35f, 0.20f)

        // The test injects raw slider coordinates; the 18dp thumb inset means 20% of the
        // node width maps to a slightly lower control value. Both bounds still distinguish
        // the newer low target from the initial page (0%) and the stale high target (~80%).
        val low = (sampleText.length * 0.10).toLong()
        val high = (sampleText.length * 0.35).toLong()
        val deadline = android.os.SystemClock.uptimeMillis() + 10_000
        var latest = ""
        var latestStart = -1L
        while (android.os.SystemClock.uptimeMillis() < deadline) {
            latest = pageDescriptions().firstOrNull().orEmpty()
            val parsed = Regex("chapter=(\\d+) source=\\[(\\d+),(\\d+)\\)").find(latest)
            if (parsed != null && parsed.groupValues[1] == "0") {
                latestStart = parsed.groupValues[2].toLong()
                if (latestStart in low..high) break
            }
            Thread.sleep(100)
        }
        assertTrue(
            "Latest low target did not land near its source offset: expected $low..$high " +
                "sampleLen=${sampleText.length} start=$latestStart $latest",
            latestStart in low..high,
        )

        // Let the deliberately delayed first request finish. It must not repaint at ~80%.
        Thread.sleep(2_200)
        val afterStaleReturn = currentPageDescription()
        val afterStart = pageStart(afterStaleReturn)
        assertTrue(
            "Late first request overwrote the latest target: expected $low..$high start=$afterStart $afterStaleReturn",
            afterStart in low..high,
        )
    }
}
