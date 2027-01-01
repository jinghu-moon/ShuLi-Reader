package com.shuli.reader.device

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.shuli.reader.ui.reader.ReaderNavigationTestHooks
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
import java.util.concurrent.atomic.AtomicBoolean

/**
 * N03 on-device journey. A held neighbor chapter reproduces repeated taps while the next page
 * is not ready; a reversed drag and a HOME press mid-animation prove cancellation never moves
 * the committed page, and that one successful tap moves exactly one frozen page.
 */
@RunWith(AndroidJUnit4::class)
class ReaderPageTurnDeviceTest {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    private lateinit var sample: File
    private val firstChapterOneLoad = AtomicBoolean(true)
    private val neighborRequested = CountDownLatch(1)
    private val releaseNeighbor = CountDownLatch(1)

    private val context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    private data class PageState(val chapter: Int, val start: Long, val end: Long, val text: String)

    private fun clearTestLibrary() {
        val dataDir = context.filesDir.parentFile
        File(dataDir, "shared_prefs").listFiles()?.forEach { it.delete() }
        File(context.filesDir, "library").deleteRecursively()
        File(context.cacheDir, "reader-page-turn-sample.txt").delete()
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
        // Maximum turn duration widens the window in which HOME can interrupt an animation.
        context.getSharedPreferences("reader_settings_v6", Context.MODE_PRIVATE)
            .edit()
            .putString("global_json", "{\"pageTurnSpeed\":\"Slow\"}")
            .commit()
        val text = buildString {
            append("第一章 一页\n")
            append("\u3000\u3000渡口的灯刚亮，船就靠岸了。\n")
            append("第二章 长章\n")
            repeat(60) { index ->
                append("\u3000\u3000山桥下的风从远处来，船灯照着江面，这是原创的翻页测试段落第${index}段。")
                append("兰".repeat(index % 31))
                append('\n')
            }
        }
        sample = File(context.cacheDir, "reader-page-turn-sample.txt").apply {
            writeText(text, Charsets.UTF_8)
        }
        ReaderNavigationTestHooks.beforeChapterLoad = { chapterIndex ->
            if (chapterIndex == 1 && firstChapterOneLoad.compareAndSet(true, false)) {
                neighborRequested.countDown()
                releaseNeighbor.await(10, TimeUnit.SECONDS)
            }
        }
    }

    @After
    fun tearDown() {
        releaseNeighbor.countDown()
        Thread.sleep(250)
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
            currentPage()?.let { it.chapter == 0 } == true
        }
    }

    private fun currentPage(): PageState? {
        val nodes = composeRule.onAllNodesWithTag("reader-page", useUnmergedTree = true)
            .fetchSemanticsNodes()
        if (nodes.isEmpty()) return null
        val description = nodes.first().config
            .getOrElse(SemanticsProperties.ContentDescription) { emptyList() }
            .joinToString(" ")
        val match = Regex("chapter=(\\d+) source=\\[(\\d+),(\\d+)\\)").find(description)
            ?: return null
        return PageState(
            chapter = match.groupValues[1].toInt(),
            start = match.groupValues[2].toLong(),
            end = match.groupValues[3].toLong(),
            text = description,
        )
    }

    private fun tapRightZone() {
        composeRule.onNodeWithTag("reader-page", useUnmergedTree = true)
            .performTouchInput {
                click(Offset(width * 0.86f, height * 0.5f))
            }
    }

    private fun reversedDragGesture() {
        composeRule.onNodeWithTag("reader-page", useUnmergedTree = true)
            .performTouchInput {
                val y = height * 0.5f
                down(Offset(width * 0.85f, y))
                advanceEventTime(80)
                // Cross the half-page commit threshold towards the next page.
                moveTo(Offset(width * 0.20f, y))
                advanceEventTime(250)
                // Then reverse under the distance threshold and release slowly.
                moveTo(Offset(width * 0.65f, y))
                advanceEventTime(350)
                up()
            }
    }

    @Test
    fun interruptedTurnNeverCommitsTwice() {
        launchReader()
        assertTrue(
            "Prefetch of chapter 1 did not start",
            neighborRequested.await(10, TimeUnit.SECONDS),
        )
        val initial = currentPage()!!
        assertEquals("first chapter must stay a single page", 0, initial.chapter)

        // Two rapid forward taps while the neighbor is still loading: keep the screen and leave
        // exactly one pending direction. They must not advance two pages when the neighbor lands.
        tapRightZone()
        Thread.sleep(70)
        tapRightZone()
        Thread.sleep(250)
        assertEquals(
            "taps before the neighbor is ready must keep the committed page",
            initial.start to initial.end,
            currentPage()!!.let { it.start to it.end },
        )

        releaseNeighbor.countDown()
        composeRule.waitUntil(timeoutMillis = 15_000) {
            currentPage()?.chapter == 1
        }
        val firstChapterOnePage = currentPage()!!
        assertEquals("the first page of chapter 1 starts at source offset 0", 0L, firstChapterOnePage.start)
        Thread.sleep(900)
        assertEquals(
            "two collapsed taps must commit only one frozen page",
            firstChapterOnePage.start to firstChapterOnePage.end,
            currentPage()!!.let { it.start to it.end },
        )

        // Let the new page's own next-page prefetch finish, then drag past half and reverse.
        Thread.sleep(700)
        val beforeReversedDrag = currentPage()!!
        reversedDragGesture()
        Thread.sleep(500)
        val afterReversedDrag = currentPage()!!
        assertEquals(
            "a drag reversed under the threshold must not move the page",
            beforeReversedDrag.start to beforeReversedDrag.end,
            afterReversedDrag.start to afterReversedDrag.end,
        )

        // Start a real animation with a shell tap and immediately send HOME with the same
        // command, so the pause arrives while the Slow animation is still running.
        val beforeBackground = currentPage()!!
        val metrics = context.resources.displayMetrics
        val tapX = (metrics.widthPixels * 0.85f).toInt()
        val tapY = (metrics.heightPixels * 0.5f).toInt()
        runShell("input tap $tapX $tapY; input keyevent KEYCODE_HOME")
        Thread.sleep(900)
        val resume = runShell(
            "am start -W -n ${context.packageName}/com.shuli.reader.MainActivity --user 0",
        )
        assertTrue("Resume launch failed: $resume", resume.contains("Status: ok") || resume.contains("Activity:"))
        composeRule.waitUntil(timeoutMillis = 15_000) {
            currentPage() != null
        }
        val afterBackground = currentPage()!!
        assertEquals(
            "backgrounding mid-animation must cancel with zero page movement",
            beforeBackground.start to beforeBackground.end,
            afterBackground.start to afterBackground.end,
        )
        Thread.sleep(700)
        assertEquals(
            "a cancelled animation callback must never commit late",
            beforeBackground.start to beforeBackground.end,
            currentPage()!!.let { it.start to it.end },
        )

        // The same tap path still works afterwards: one successful tap moves one page only.
        tapRightZone()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            currentPage()?.let { it.start != beforeBackground.start || it.chapter != beforeBackground.chapter } == true
        }
        val afterSingleTurn = currentPage()!!
        Thread.sleep(900)
        assertEquals(
            "one successful tap must commit exactly one frozen page",
            afterSingleTurn.chapter to (afterSingleTurn.start to afterSingleTurn.end),
            currentPage()!!.let { it.chapter to (it.start to it.end) },
        )
    }
}
