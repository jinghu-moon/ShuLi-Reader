package com.shuli.reader.device

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.click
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
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * N06 on-device journey:
 * - a single-page book shows 0.0% and is not finished on first display; only turning past its
 *   final page sets the explicit finished flag while the displayed percent stays below 1;
 * - jumping from the first page to near the end of a long book never sets finished, and the
 *   recorded reading characters cover only visibly drawn pages, not the skipped gap.
 */
@RunWith(AndroidJUnit4::class)
class ReaderReadingAccountingDeviceTest {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    private lateinit var singleFile: File
    private lateinit var longFile: File
    private var longTotalChars = 0

    private val context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    private data class PageState(val chapter: Int, val start: Long, val end: Long)

    private fun clearTestLibrary() {
        val dataDir = context.filesDir.parentFile
        File(dataDir, "shared_prefs").listFiles()?.forEach { it.delete() }
        File(context.filesDir, "library").deleteRecursively()
        File(context.cacheDir, "reader-single-page.txt").delete()
        File(context.cacheDir, "reader-long-book.txt").delete()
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
            .clear()
            .commit()
        singleFile = File(context.cacheDir, "reader-single-page.txt").apply {
            writeText("第一章 单页\n\u3000\u3000渡口的灯刚亮，船就靠岸了。\n", Charsets.UTF_8)
        }
        val longText = buildString {
            append("第一章 长章\n")
            repeat(60) { index ->
                append("\u3000\u3000山桥下的风从远处来，船灯照着江面，这是原创的阅读量测试段落第${index}段。")
                append("兰".repeat(index % 31))
                append('\n')
            }
            append("第二章 长章\n")
            repeat(60) { index ->
                append("\u3000\u3000归途上的灯还亮着，这是原创的阅读量收尾段落第${index}段。")
                append("兰".repeat(index % 31))
                append('\n')
            }
        }
        longTotalChars = longText.length
        longFile = File(context.cacheDir, "reader-long-book.txt").apply {
            writeText(longText, Charsets.UTF_8)
        }
    }

    @After
    fun tearDown() {
        ReaderNavigationTestHooks.beforeChapterLoad = null
        runShell("input keyevent KEYCODE_BACK")
        runShell("input keyevent KEYCODE_HOME")
        Thread.sleep(1_500)
        clearTestLibrary()
    }

    private fun launchReader(file: File, expectChapter: Int = 0) {
        val uri = Uri.fromFile(file)
        val launch = runShell(
            "am start -W -f 0x10000000 -a android.intent.action.VIEW -t text/plain " +
                "-d $uri -n ${context.packageName}/com.shuli.reader.MainActivity --user 0",
        )
        assertTrue("Shell launch failed: $launch", launch.contains("Status: ok") || launch.contains("Activity:"))
        composeRule.waitUntil(timeoutMillis = 30_000) {
            currentPage()?.chapter == expectChapter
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
        )
    }

    private fun openMenu() {
        composeRule.onNodeWithTag("reader-page", useUnmergedTree = true).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("reader-progress-slider", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun closeMenuByCenterTap() {
        composeRule.onNodeWithTag("reader-page", useUnmergedTree = true).performClick()
    }

    private fun tapRightZone() {
        composeRule.onNodeWithTag("reader-page", useUnmergedTree = true)
            .performTouchInput {
                click(Offset(width * 0.86f, height * 0.5f))
            }
    }

    private fun countTag(tag: String): Int =
        composeRule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().size

    private fun progressLabelText(): String =
        composeRule.onAllNodesWithTag("reader-progress-label", useUnmergedTree = true)
            .fetchSemanticsNodes()
            .firstOrNull()
            ?.config
            ?.getOrElse(SemanticsProperties.Text) { emptyList() }
            ?.joinToString("") { it.text }
            .orEmpty()

    private fun indexArray(): JSONArray {
        val index = File(File(context.filesDir, "library"), "index.json")
        assertTrue("library index missing", index.isFile)
        return JSONArray(index.readText(Charsets.UTF_8))
    }

    private fun bookById(id: String): JSONObject? {
        val array = indexArray()
        for (i in 0 until array.length()) {
            val obj = array.getJSONObject(i)
            if (obj.optString("id") == id) return obj
        }
        return null
    }

    private fun todayReadChars(): Long {
        val prefs = context.getSharedPreferences("reading_stats_v1", Context.MODE_PRIVATE)
        val raw = prefs.getString("days_json", null) ?: return 0L
        val days = runCatching { JSONObject(raw) }.getOrNull() ?: return 0L
        var total = 0L
        val keys = days.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            total += days.optJSONObject(key)?.optLong("ch", 0L) ?: 0L
        }
        return total
    }

    @Test
    fun jumpsDoNotInflateReading() {
        // --- Single-page book: first display is 0.0% and not finished. ---
        launchReader(singleFile)
        val singleId = indexArray().getJSONObject(0).getString("id")
        openMenu()
        composeRule.onNodeWithContentDescription("更多", useUnmergedTree = true).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { countTag("reader-progress-label") > 0 }
        val label = progressLabelText()
        assertTrue("single page first display must be 0.0%: $label", label.contains("0.0%"))
        assertFalse(
            "single page first display must not be finished",
            bookById(singleId)?.optBoolean("isFinished", false) == true,
        )

        closeMenuByCenterTap()
        Thread.sleep(200)
        // Turning forward past the final page is the explicit completion event.
        tapRightZone()
        Thread.sleep(1_000)
        val singleBookOrNull = bookById(singleId)
        assertTrue(
            "explicit finish must be persisted; book=$singleBookOrNull page=${currentPage()}",
            singleBookOrNull?.optBoolean("isFinished") == true,
        )
        val singleBook = singleBookOrNull!!
        assertTrue(
            "single page progress must remain below 100%: ${singleBook.optDouble("progress")}",
            singleBook.optDouble("progress", 0.0) < 1.0,
        )
        runShell("input keyevent KEYCODE_BACK")
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("reader-page", useUnmergedTree = true)
                .fetchSemanticsNodes().isEmpty()
        }

        // --- Long book: jump to near the end, no finish and no gap in reading characters. ---
        launchReader(longFile)
        val longId = indexArray().let { array ->
            (0 until array.length())
                .map { array.getJSONObject(it) }
                .first { it.getString("id") != singleId }
                .getString("id")
        }
        val firstPage = currentPage()!!
        openMenu()
        composeRule.onNodeWithTag("reader-progress-slider", useUnmergedTree = true)
            .performTouchInput {
                swipe(
                    start = Offset(width * 0.20f, centerY),
                    end = Offset(width * 0.85f, centerY),
                    durationMillis = 200,
                )
            }
        composeRule.waitUntil(timeoutMillis = 15_000) {
            currentPage()?.let { it.chapter != firstPage.chapter || it.start != firstPage.start } == true
        }
        Thread.sleep(800)
        val jumped = currentPage()!!
        assertTrue("slider jump must land far from the first page", jumped.start > firstPage.end || jumped.chapter > 0)
        assertFalse(
            "jumping to a late page must not finish the book",
            bookById(longId)?.optBoolean("isFinished", false) == true,
        )

        // Keep the reader in the foreground past the 3-second statistics threshold, then exit.
        Thread.sleep(3_200)
        runShell("input keyevent KEYCODE_BACK") // closes menu
        Thread.sleep(300)
        runShell("input keyevent KEYCODE_BACK") // leaves reader -> onDispose records stats
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("reader-page", useUnmergedTree = true)
                .fetchSemanticsNodes().isEmpty()
        }
        Thread.sleep(800)
        val charsRead = todayReadChars()
        assertTrue("visibly drawn pages must record at least some characters: $charsRead", charsRead > 0L)
        assertTrue(
            "a jump must not credit the skipped gap: read=$charsRead total=$longTotalChars",
            charsRead < longTotalChars / 2L,
        )
        assertFalse(
            "exiting the long book after a jump must not mark finished",
            bookById(longId)?.optBoolean("isFinished", false) == true,
        )
    }
}
