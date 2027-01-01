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
import com.shuli.reader.data.BookRepository
import com.shuli.reader.ui.reader.ReaderNavigationTestHooks
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * N05 on-device journey: a visibly committed page turn is flushed to the real library index
 * when the app goes to the background. A fresh BookRepository loads that generation from disk
 * (restart proxy) and rejects a late save carrying an older sequence.
 */
@RunWith(AndroidJUnit4::class)
class ReaderProgressPersistenceDeviceTest {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    private lateinit var sample: File

    private val context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    private data class PageState(val chapter: Int, val start: Long, val end: Long)

    private data class PersistedProgress(
        val id: String,
        val chapter: Int,
        val charOffset: Int,
        val sequence: Long,
    )

    private fun clearTestLibrary() {
        val dataDir = context.filesDir.parentFile
        File(dataDir, "shared_prefs").listFiles()?.forEach { it.delete() }
        File(context.filesDir, "library").deleteRecursively()
        File(context.cacheDir, "reader-progress-sample.txt").delete()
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
        val text = buildString {
            append("第一章 长章\n")
            repeat(60) { index ->
                append("\u3000\u3000山桥下的风从远处来，船灯照着江面，这是原创的进度测试段落第${index}段。")
                append("兰".repeat(index % 31))
                append('\n')
            }
            append("第二章 长章\n")
            repeat(60) { index ->
                append("\u3000\u3000归途上的灯还亮着，这是原创的进度收尾段落第${index}段。")
                append("兰".repeat(index % 31))
                append('\n')
            }
        }
        sample = File(context.cacheDir, "reader-progress-sample.txt").apply {
            writeText(text, Charsets.UTF_8)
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
            currentPage()?.chapter == 0 && currentPage()?.start == 0L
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

    private fun tapRightZone() {
        composeRule.onNodeWithTag("reader-page", useUnmergedTree = true)
            .performTouchInput {
                click(Offset(width * 0.86f, height * 0.5f))
            }
    }

    private fun readPersistedProgress(): PersistedProgress {
        val index = File(File(context.filesDir, "library"), "index.json")
        assertTrue("library index was not written: $index", index.isFile)
        val array = JSONArray(index.readText(Charsets.UTF_8))
        assertTrue("library index should contain the single test book", array.length() >= 1)
        val book = array.getJSONObject(0)
        return PersistedProgress(
            id = book.getString("id"),
            chapter = book.optInt("lastChapter"),
            charOffset = book.optInt("lastCharOffset"),
            sequence = book.optLong("lastReadSeq", 0L),
        )
    }

    @Test
    fun lastVisibleWinsAfterRestart() {
        launchReader()
        val firstPage = currentPage()!!
        var expected = firstPage
        repeat(2) {
            tapRightZone()
            composeRule.waitUntil(timeoutMillis = 10_000) {
                currentPage()?.let { it.chapter != expected.chapter || it.start != expected.start } == true
            }
            Thread.sleep(150)
            expected = currentPage()!!
        }
        assertTrue("two real turns must reach a later page", expected.chapter != 0 || expected.start > firstPage.start)
        // 300 ms is inside the 600 ms save debounce: the newest page must still be pending in
        // memory when HOME arrives, so the background flush is what makes it durable.
        Thread.sleep(300)
        val beforeBackground = readPersistedProgress()
        assertTrue(
            "the debounced save should still be pending before backgrounding",
            beforeBackground.charOffset != expected.start.toInt(),
        )

        // Immediately leave the app: ON_PAUSE must flush the newest visible anchor.
        runShell("input keyevent KEYCODE_HOME")
        Thread.sleep(1_400)

        val persisted = readPersistedProgress()
        assertEquals("persisted chapter must be the last visible chapter", expected.chapter, persisted.chapter)
        assertEquals("persisted offset must be the last visible page start", expected.start.toInt(), persisted.charOffset)
        assertTrue("persisted generation must be a real sequence: ${persisted.sequence}", persisted.sequence >= 1L)

        // A fresh repository reads the persisted generation from disk, as after process restart.
        val fresh = BookRepository(context)
        runBlocking { fresh.load() }
        val freshBook = fresh.books.value.firstOrNull { it.id == persisted.id }
        assertTrue("fresh repository did not load the persisted book", freshBook != null)
        assertEquals(expected.chapter, freshBook!!.lastChapter)
        assertEquals(expected.start.toInt(), freshBook.lastCharOffset)
        assertEquals(persisted.sequence, freshBook.lastReadSeq)

        // A late save from an older generation must be rejected and must not change the disk.
        val staleSequence = (persisted.sequence - 1L).coerceAtLeast(0L)
        runBlocking {
            fresh.updateProgress(
                bookId = persisted.id,
                chapterIndex = 0,
                charOffset = 0,
                progress = 0f,
                sequence = staleSequence,
            )
        }
        assertEquals(
            "stale save must not change the in-memory repository state",
            expected.start.toLong(),
            fresh.books.value.first { it.id == persisted.id }.lastCharOffset.toLong(),
        )
        val reloaded = BookRepository(context)
        runBlocking { reloaded.load() }
        val reloadedBook = reloaded.books.value.first { it.id == persisted.id }
        assertEquals("stale save must not change the persisted index", expected.start.toInt(), reloadedBook.lastCharOffset)
        assertEquals(persisted.sequence, reloadedBook.lastReadSeq)

        // Resume the real app; the reader must still show the last visible page, not the old one.
        val resume = runShell(
            "am start -W -n ${context.packageName}/com.shuli.reader.MainActivity --user 0",
        )
        assertTrue("Resume launch failed: $resume", resume.contains("Status: ok") || resume.contains("Activity:"))
        composeRule.waitUntil(timeoutMillis = 15_000) {
            currentPage() != null
        }
        assertEquals(expected, currentPage())
    }
}
