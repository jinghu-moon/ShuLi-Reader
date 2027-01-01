package com.shuli.reader.device

import android.content.Context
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * N04 on-device journey: one real progress-slider drag commits exactly once and creates one
 * return entry. Pressing "返回原句" resolves back to the original source position once, and a
 * reopened menu must no longer offer a return entry (no duplicate history from release).
 */
@RunWith(AndroidJUnit4::class)
class ReaderJumpPreviewDeviceTest {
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
        File(context.cacheDir, "reader-jump-preview-sample.txt").delete()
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
                append("\u3000\u3000山桥下的风从远处来，船灯照着江面，这是原创的跳转测试段落第${index}段。")
                append("兰".repeat(index % 31))
                append('\n')
            }
            append("第二章 长章\n")
            repeat(60) { index ->
                append("\u3000\u3000归途上的灯还亮着，这是原创的跳转收尾段落第${index}段。")
                append("兰".repeat(index % 31))
                append('\n')
            }
        }
        sample = File(context.cacheDir, "reader-jump-preview-sample.txt").apply {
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

    private fun openMenu() {
        composeRule.onNodeWithTag("reader-page", useUnmergedTree = true).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("reader-progress-slider", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun countTag(tag: String): Int =
        composeRule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().size

    @Test
    fun previewDoesNotChangeHistory() {
        launchReader()
        val initial = currentPage()!!
        openMenu()

        // One real drag on the progress slider: preview runs while moving and release commits.
        composeRule.onNodeWithTag("reader-progress-slider", useUnmergedTree = true)
            .performTouchInput {
                swipe(
                    start = Offset(width * 0.20f, centerY),
                    end = Offset(width * 0.78f, centerY),
                    durationMillis = 200,
                )
            }
        composeRule.waitUntil(timeoutMillis = 15_000) {
            currentPage()?.let {
                it.chapter != initial.chapter || it.start != initial.start
            } == true
        }
        val jumped = currentPage()!!
        assertNotNull(jumped)
        assertTrue("slider release must jump to a different source range", jumped.start != initial.start || jumped.chapter != initial.chapter)

        // One drag must leave exactly one return entry.
        composeRule.waitUntil(timeoutMillis = 5_000) { countTag("reader-jump-back") > 0 }
        assertEquals("one drag pushes exactly one history entry", 1, countTag("reader-jump-back"))

        composeRule.onNodeWithTag("reader-jump-back", useUnmergedTree = true).performClick()
        composeRule.waitUntil(timeoutMillis = 15_000) {
            currentPage()?.let { it.chapter == initial.chapter && it.start == initial.start } == true
        }
        val returned = currentPage()!!
        assertEquals("one-click return restores the original page", initial, returned)

        // History was popped once; reopening the menu must not offer a second stale return.
        Thread.sleep(500)
        openMenu()
        Thread.sleep(300)
        assertEquals("returning once must empty the single history entry", 0, countTag("reader-jump-back"))
    }
}
