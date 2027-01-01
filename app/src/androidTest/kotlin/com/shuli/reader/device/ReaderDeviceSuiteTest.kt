package com.shuli.reader.device

import android.net.Uri
import android.os.ParcelFileDescriptor
import android.graphics.Bitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream

/**
 * A05 device suite: runs on a real API 24+ device, starts the installed app,
 * imports a synthetic TXT into an isolated library, and asserts the visible
 * reader control exposes both text and a non-empty source range.
 */
@RunWith(AndroidJUnit4::class)
class ReaderDeviceSuiteTest {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    private lateinit var sample: File

    private val context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun clearTestLibrary() {
        val dataDir = context.filesDir.parentFile
        File(dataDir, "shared_prefs").listFiles()?.forEach { it.delete() }
        File(context.filesDir, "library").deleteRecursively()
        File(context.cacheDir, "device-suite-sample.txt").delete()
    }

    /**
     * MIUI blocks background activity starts from the app uid. The shell uid has
     * START_ANY_ACTIVITY, so launch through UiAutomation and keep the same app process.
     */
    private fun runShell(command: String): String {
        val descriptor = InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(descriptor)
            .use { it.readBytes().toString(Charsets.UTF_8) }
    }

    @Before
    fun setUp() {
        clearTestLibrary()
        sample = File(context.cacheDir, "device-suite-sample.txt").apply {
            writeText(
                buildString {
                    append("第一章 渡口\n")
                    append("星桥下的秘密就在渡口。江水平静，船灯初上。\n")
                    append("“你听，钟响了。”她低声说。\n")
                    append("第二章 归途\n")
                    append("山路很长，风从远处来。\n")
                },
                Charsets.UTF_8,
            )
        }
    }

    @After
    fun tearDown() {
        runShell("input keyevent KEYCODE_HOME")
        clearTestLibrary()
    }

    @Test
    fun deviceSuiteActuallyRuns() {
        val uri = Uri.fromFile(sample)
        val launch = runShell(
            "am start -W -f 0x10000000 -a android.intent.action.VIEW -t text/plain " +
                "-d $uri -n ${context.packageName}/com.shuli.reader.MainActivity --user 0",
        )
        assertTrue("Shell launch failed: $launch", launch.contains("Status: ok") || launch.contains("Activity:"))
        try {
            composeRule.waitUntil(timeoutMillis = 30_000) {
                composeRule.onAllNodesWithTag("reader-page", useUnmergedTree = true)
                    .fetchSemanticsNodes().isNotEmpty()
            }
        } catch (error: Throwable) {
            val roots = composeRule.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes()
            val top = runShell("dumpsys activity activities | grep -E 'topResumedActivity|mResumedActivity' | head -3")
            println("[A05-DIAG] roots=${roots.size} launch=${launch.replace('\n', ' ')} top=$top")
            val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
            if (bitmap != null) {
                FileOutputStream(File(context.filesDir, "a05-fail.png")).use {
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
            }
            throw AssertionError("[A05-DIAG] reader-page missing; roots=${roots.size} top=$top", error)
        }
        val node = composeRule.onNodeWithTag("reader-page", useUnmergedTree = true).fetchSemanticsNode()
        val description = node.config[SemanticsProperties.ContentDescription].joinToString(" ")
        val match = Regex("chapter=(\\d+) source=\\[(\\d+),(\\d+)\\) text=(.+)")
            .matchEntire(description)
        assertTrue("Missing reader semantics: $description", match != null)
        assertEquals("0", match!!.groupValues[1])
        val start = match.groupValues[2].toInt()
        val end = match.groupValues[3].toInt()
        assertTrue("Source range must be non-empty: [$start,$end)", end > start)
        assertTrue("Visible text must expose the imported marker: $description", description.contains("星桥下的秘密"))
    }
}
