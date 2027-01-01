package com.shuli.reader.device

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.shuli.reader.ui.reader.ReaderNavigationTestHooks
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * N07 on-device journey: after moving to a non-first page, ten consecutive font-size bumps
 * form one relayout burst. The final layout must still contain the source offset captured by
 * the first change, and the font size must really have changed.
 */
@RunWith(AndroidJUnit4::class)
class ReaderRelayoutFocusDeviceTest {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    private lateinit var sample: File

    private val context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    private data class PageState(val chapter: Int, val start: Long, val end: Long)

    private fun clearTestLibrary() {
        val dataDir = context.filesDir.parentFile
        File(dataDir, "shared_prefs").listFiles()?.forEach { it.delete() }
        File(context.filesDir, "library").deleteRecursively()
        File(context.cacheDir, "reader-relayout-sample.txt").delete()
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
                append("\u3000\u3000山桥下的风从远处来，船灯照着江面，这是原创的换版式测试段落第${index}段。")
                append("兰".repeat(index % 31))
                append('\n')
            }
            append("第二章 长章\n")
            repeat(60) { index ->
                append("\u3000\u3000归途上的灯还亮着，这是原创的换版式收尾段落第${index}段。")
                append("兰".repeat(index % 31))
                append('\n')
            }
        }
        sample = File(context.cacheDir, "reader-relayout-sample.txt").apply {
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
            currentPage()?.let { it.chapter == 0 && it.start == 0L } == true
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

    private fun persistedFontSize(): Double {
        val prefs = context.getSharedPreferences("reader_settings_v6", Context.MODE_PRIVATE)
        val raw = prefs.getString("global_json", null) ?: return 18.0
        return JSONObject(raw).optDouble("fontSizeSp", 18.0)
    }

    @Test
    fun relayoutKeepsOriginalFocus() {
        launchReader()
        val firstPage = currentPage()!!
        // Move away from the first page so the focus offset is non-zero.
        composeRule.onNodeWithTag("reader-page", useUnmergedTree = true).performTouchInput {
            click(Offset(width * 0.86f, height * 0.5f))
        }
        composeRule.waitUntil(timeoutMillis = 10_000) {
            currentPage()?.let { it.chapter != firstPage.chapter || it.start != firstPage.start } == true
        }
        Thread.sleep(350)
        val focus = currentPage()!!
        assertTrue("focus page must start at a non-zero offset", focus.start > 0L || focus.chapter > 0)

        // Open controls and the "more" panel that exposes A+.
        composeRule.onNodeWithTag("reader-page", useUnmergedTree = true).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("reader-progress-slider", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithContentDescription("更多", useUnmergedTree = true).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("A+", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        val initialFontSize = persistedFontSize()

        repeat(10) {
            composeRule.onNodeWithText("A+", useUnmergedTree = true).performClick()
            Thread.sleep(35)
        }
        // Let the burst's 900 ms settle window finish.
        Thread.sleep(1_300)
        val finalFontSize = persistedFontSize()
        assertTrue(
            "ten font bumps must really change the font size: before=$initialFontSize after=$finalFontSize",
            finalFontSize > initialFontSize,
        )
        val finalPage = currentPage()!!
        assertEquals("relayout must keep the focus chapter", focus.chapter, finalPage.chapter)
        assertTrue(
            "relayout drifted away from the original focus offset: focus=${focus.start} final=[${finalPage.start},${finalPage.end})",
            finalPage.start <= focus.start && focus.start < finalPage.end,
        )
    }
}
