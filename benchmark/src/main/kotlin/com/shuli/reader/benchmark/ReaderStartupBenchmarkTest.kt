package com.shuli.reader.benchmark

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.os.Trace
import android.util.Log
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.TraceSectionMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Locale
import kotlin.math.ceil

/**
 * A06 v2 baselines for the real app (`com.shuli.reader`).
 *
 * The measured sample is self-authored synthetic text deployed by `tools/run_benchmark.py` into the
 * app's own cache directory; no real book, book title or body text is put on the command line,
 * in trace sections, in log messages or in result files. Only fixed section labels, timings,
 * counts and the synthetic selector constant (needed to tap the shelf item) exist in this file.
 *
 * Cache states (docs/02 section 4):
 *  - no cache: [coldImportToFirstReadablePage] - currently mirrored with cleared app data by the
 *    runner and re-imported from the synthetic file on every cold launch;
 *  - content present, no in-memory layout cache: [firstInteractiveFrameIsMeasured] - cold process
 *    launches to the shelf, then taps the already-imported synthetic book;
 *  - hot open: [hotResumeFirstReadablePage] - process and reader activity are still alive.
 *
 * v2 has no persistent pagination cache; "no layout cache" therefore means a cold process.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalMetricApi::class)
class ReaderStartupBenchmarkTest {
    @get:Rule
    val benchmarkRule = MacrobenchmarkRule()

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val benchmarkContext get() = instrumentation.context
    private val device: UiDevice get() = UiDevice.getInstance(instrumentation)

    private fun argInt(name: String, default: Int): Int =
        InstrumentationRegistry.getArguments().getString(name)?.toIntOrNull()?.coerceAtLeast(1) ?: default

    private val iterations: Int get() = argInt("shuli.iterations", 30)
    private val probeTimeoutMs: Long get() = argInt("shuli.probeTimeoutMs", 30_000).toLong()

    private fun appDataDir(): String =
        benchmarkContext.packageManager.getApplicationInfo(TARGET_PACKAGE, 0).dataDir

    private fun sampleFile(): File = File(appDataDir(), "cache/$SAMPLE_FILE_NAME")

    /** Intent that makes the v2 app import the synthetic file and open it as a book. */
    private fun sampleIntent(): Intent =
        Intent(Intent.ACTION_VIEW)
            .setDataAndType(Uri.fromFile(sampleFile()), "text/plain")
            .setClassName(TARGET_PACKAGE, "$TARGET_PACKAGE.MainActivity")

    private fun launcherIntent(): Intent =
        benchmarkContext.packageManager.getLaunchIntentForPackage(TARGET_PACKAGE)
            ?: throw AssertionError("Target package $TARGET_PACKAGE is not installed")

    /**
     * Returns the readable reader-page description only. A loading placeholder, the shelf or any
     * other node is rejected by the shared contract, so the probe keeps polling.
     */
    private fun findReaderPageDescription(): CharSequence? {
        val nodes = device.findObjects(By.descContains(ReadablePageContract.CONTENT_MARKER))
        for (node in nodes) {
            val description = node.contentDescription
            if (ReadablePageContract.isReadable(description)) return description
        }
        return null
    }

    private fun awaitReadable(timeoutMs: Long = probeTimeoutMs): MeasuredReadablePage =
        FirstReadableFrameProbe(timeoutMs = timeoutMs)
            .awaitFirstReadable { findReaderPageDescription() }

    /**
     * Wait for a swipe to commit a different reader page. A fast swipe loop can otherwise
     * overlap the previous page-turn animation and be ignored, which would make the "500 page
     * turns" baseline actually measure far fewer committed pages.
     */
    private fun awaitNextReaderPage(previous: CharSequence?, timeoutMs: Long = 8_000): CharSequence {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            val current = findReaderPageDescription()
            if (current != null && current != previous) return current
            Thread.sleep(5)
        }
        throw AssertionError(
            "Page turn did not commit a readable page with a new source range within ${timeoutMs}ms",
        )
    }

    /**
     * Waits for the shelf's "continue reading" entry. This is a fixed UI action label, not a book
     * title: file-URI imports have no display name in v2, so the shelf title is "未命名" and a
     * title selector would both be fragile and leak a book name. The runner clears app data before
     * the cold-import scenario, so the most recent book here is the synthetic sample.
     */
    private fun awaitContinueReading(timeoutMs: Long = SHELF_TIMEOUT_MS): UiObject2 {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            device.findObject(By.descContains(CONTINUE_READING_LABEL))?.let { return it }
            device.findObject(By.textContains(CONTINUE_READING_LABEL))?.let { return it }
            Thread.sleep(50)
        }
        throw AssertionError(
            "Shelf did not show its continue-reading entry within ${timeoutMs}ms; " +
                "a cover/placeholder-only screen must not start the reader clock.",
        )
    }

    /**
     * Non-measured setup: force-stops the app, imports the synthetic file through the real
     * VIEW intent, and waits for the committed readable page. The timeout failure means setup did
     * not reach a readable page, which is exactly what the probe must reject.
     */
    private fun importSampleAndOpenReader(timeoutMs: Long = SETUP_TIMEOUT_MS): MeasuredReadablePage {
        val samplePath = sampleFile().absolutePath
        // Separate shell calls: UiAutomation executes a single command, so do not chain with ';'.
        device.executeShellCommand("am force-stop $TARGET_PACKAGE")
        val launch = device.executeShellCommand(
            "am start -W -f 0x10000000 -a android.intent.action.VIEW -t text/plain " +
                "-d file://$samplePath -n $TARGET_PACKAGE/com.shuli.reader.MainActivity --user 0",
        )
        check(launch.contains("Status: ok") || launch.contains("Activity:")) {
            "Synthetic sample launch did not reach MainActivity (status check only): " +
                launch.take(600)
        }
        return awaitReadable(timeoutMs)
    }

    /**
     * Unmeasured preparation inside a benchmark phase. Macrobenchmark kills the app before a test
     * starts, so opening the reader once before [benchmarkRule.measureRepeated] is not enough for
     * HOT or non-startup phases: they need the reader open again in their own setup block.
     *
     * The app may be dead (launch lands on the shelf), alive on the shelf, or alive in the reader
     * (resume). Only the first two cases tap the content-free "继续阅读" shelf entry and then wait
     * for a committed readable page.
     */
    private fun MacrobenchmarkScope.ensureReaderOpen() {
        if (findReaderPageDescription() != null) return
        startActivityAndWait(launcherIntent())
        val probeDeadline = SystemClock.uptimeMillis() + 2_000
        while (SystemClock.uptimeMillis() < probeDeadline) {
            if (findReaderPageDescription() != null) return
            Thread.sleep(50)
        }
        val entry = awaitContinueReading()
        entry.click()
        awaitReadable()
    }

    // ---------------------------------------------------------------------------------------------
    // Scenario A - no cache: cold process, fresh import of the synthetic file, reader first page.
    // ---------------------------------------------------------------------------------------------
    @Test
    fun coldImportToFirstReadablePage() {
        val readings = mutableListOf<Double>()
        var nonEmptySourceRanges = 0
        var minSourceChars = Long.MAX_VALUE
        benchmarkRule.measureRepeated(
            packageName = TARGET_PACKAGE,
            metrics = listOf(StartupTimingMetric(), FrameTimingMetric()),
            compilationMode = CompilationMode.DEFAULT,
            startupMode = StartupMode.COLD,
            iterations = iterations,
        ) {
            val startedNs = System.nanoTime()
            startActivityAndWait(sampleIntent())
            val measured = awaitReadable()
            readings += (System.nanoTime() - startedNs) / 1_000_000.0
            val sourceChars = measured.page.endOffset - measured.page.startOffset
            if (sourceChars > 0) nonEmptySourceRanges += 1
            minSourceChars = minOf(minSourceChars, sourceChars)
            assertTrue(
                "First readable page must have a non-empty source range",
                measured.page.endOffset > measured.page.startOffset,
            )
        }
        writeReadings(
            "coldImportToFirstReadablePage",
            readings,
            iterations,
            "no-cache/cold+import",
            nonEmptySourceRanges,
            minSourceChars,
        )
    }

    // ---------------------------------------------------------------------------------------------
    // Scenario B - content present, cold process: app starts to the shelf, tap the synthetic book,
    // stop the clock only when a committed page with visible text and a source range is exposed.
    // ---------------------------------------------------------------------------------------------
    @Test
    fun firstInteractiveFrameIsMeasured() {
        // Setup imports once so the cold launches below land on a shelf that already has the book.
        val setup = importSampleAndOpenReader()
        assertTrue(
            "Setup must wait for a readable page, saw ${setup.page}",
            setup.page.endOffset > setup.page.startOffset,
        )

        val readings = mutableListOf<Double>()
        var nonEmptySourceRanges = 0
        var minSourceChars = Long.MAX_VALUE
        benchmarkRule.measureRepeated(
            packageName = TARGET_PACKAGE,
            metrics = listOf(
                StartupTimingMetric(),
                FrameTimingMetric(),
                TraceSectionMetric(
                    sectionName = OPEN_TO_READABLE_SECTION,
                    mode = TraceSectionMetric.Mode.First,
                    targetPackageOnly = false,
                ),
            ),
            compilationMode = CompilationMode.DEFAULT,
            startupMode = StartupMode.COLD,
            iterations = iterations,
        ) {
            startActivityAndWait(launcherIntent())
            val entry = awaitContinueReading()
            Trace.beginSection(OPEN_TO_READABLE_SECTION)
            try {
                // The clock starts before the tap so touch dispatch is part of the measurement.
                val startedNs = System.nanoTime()
                entry.click()
                val measured = awaitReadable()
                readings += (System.nanoTime() - startedNs) / 1_000_000.0
                val sourceChars = measured.page.endOffset - measured.page.startOffset
                if (sourceChars > 0) nonEmptySourceRanges += 1
                minSourceChars = minOf(minSourceChars, sourceChars)
                assertTrue(
                    "The reader must commit a page with a source range after the tap",
                    measured.page.endOffset > measured.page.startOffset,
                )
            } finally {
                Trace.endSection()
            }
        }
        writeReadings(
            "firstInteractiveFrameIsMeasured",
            readings,
            iterations,
            "cold/no-layout-cache",
            nonEmptySourceRanges,
            minSourceChars,
        )
    }

    // ---------------------------------------------------------------------------------------------
    // Scenario C - hot open: process and reader activity are still alive; home then resume.
    // ---------------------------------------------------------------------------------------------
    @Test
    fun hotResumeFirstReadablePage() {
        importSampleAndOpenReader()

        val readings = mutableListOf<Double>()
        var nonEmptySourceRanges = 0
        var minSourceChars = Long.MAX_VALUE
        benchmarkRule.measureRepeated(
            packageName = TARGET_PACKAGE,
            metrics = listOf(StartupTimingMetric(), FrameTimingMetric()),
            compilationMode = CompilationMode.DEFAULT,
            startupMode = StartupMode.HOT,
            iterations = iterations,
            setupBlock = { ensureReaderOpen() },
        ) {
            pressHome()
            device.waitForIdle()
            // Do not start the clock until the reader window is actually in the background.
            val awayDeadline = SystemClock.uptimeMillis() + 3_000
            while (SystemClock.uptimeMillis() < awayDeadline && findReaderPageDescription() != null) {
                Thread.sleep(20)
            }
            startActivityAndWait(launcherIntent())
            val measured = awaitReadable()
            // HOT mode runs the measure block once unmeasured to warm the process (`iteration`
            // is null); only count the measured iterations towards the probe samples.
            if (iteration != null) {
                // For an already-running activity `startActivityAndWait` can fall back to a fixed
                // 2 s sleep because `am start -W` reports "Activity not started". Record the
                // probe-only time (readable already present right after resume) and use the
                // system timeToInitialDisplay metric for the hot launch latency itself.
                readings += measured.elapsedMs
                val sourceChars = measured.page.endOffset - measured.page.startOffset
                if (sourceChars > 0) nonEmptySourceRanges += 1
                minSourceChars = minOf(minSourceChars, sourceChars)
                assertTrue(
                    "Hot resume must expose a readable page with a source range",
                    measured.page.endOffset > measured.page.startOffset,
                )
            }
        }
        writeReadings(
            "hotResumeFirstReadablePage",
            readings,
            iterations,
            "hot/warm-resume",
            nonEmptySourceRanges,
            minSourceChars,
        )
    }

    // ---------------------------------------------------------------------------------------------
    // Scenario D - continuous page turns: per-frame CPU/overrun metrics plus committed-page count.
    // ---------------------------------------------------------------------------------------------
    @Test
    fun pageTurnFrameTimingBaseline() {
        importSampleAndOpenReader()

        val turnIterations = argInt("shuli.turnIterations", 1)
        val turnsPerIteration = argInt("shuli.turnsPerIteration", 500)
        benchmarkRule.measureRepeated(
            packageName = TARGET_PACKAGE,
            metrics = listOf(
                FrameTimingMetric(),
                TraceSectionMetric(
                    sectionName = "ShuliReader.Reader.PageCommit",
                    mode = TraceSectionMetric.Mode.Count,
                ),
            ),
            compilationMode = CompilationMode.DEFAULT,
            iterations = turnIterations,
            // Setup runs before the trace capture: open the reader unmeasured, then measure only
            // the swipe-driven frames of the already visible page.
            setupBlock = { ensureReaderOpen() },
        ) {
            val width = device.displayWidth
            val height = device.displayHeight
            val y = (height * 0.55f).toInt()
            var previous: CharSequence? = findReaderPageDescription()
            checkNotNull(previous) {
                "Reader page must be visible before the first measured swipe"
            }
            repeat(turnsPerIteration) {
                device.swipe(
                    (width * 0.85f).toInt(),
                    y,
                    (width * 0.15f).toInt(),
                    y,
                    SWIPE_STEPS,
                )
                previous = awaitNextReaderPage(previous)
            }
            device.waitForIdle()
            Log.i(
                TAG,
                "page turns requested=${turnsPerIteration} iterations=$turnIterations without logging content",
            )
        }
        writeReadings(
            "pageTurnFrameTimingBaseline",
            emptyList(),
            turnIterations,
            "page-turn/${turnsPerIteration} turns per iteration",
            nonEmptySourceRanges = 0,
            minSourceChars = null,
        )
    }

    // ---------------------------------------------------------------------------------------------
    // Result helpers: raw per-iteration milliseconds and nearest-rank percentiles; no content.
    // ---------------------------------------------------------------------------------------------
    private fun writeReadings(
        testName: String,
        readingsMs: List<Double>,
        measuredIterations: Int,
        stateLabel: String,
        nonEmptySourceRanges: Int,
        minSourceChars: Long?,
    ) {
        val sorted = readingsMs.sorted()
        val p50 = percentile(sorted, 0.50)
        val p95 = percentile(sorted, 0.95)
        val max = sorted.lastOrNull()
        val json = buildString {
            append("{\n")
            append("  \"test\": \"").append(testName).append("\",\n")
            append("  \"state\": \"").append(stateLabel).append("\",\n")
            append("  \"targetPackage\": \"").append(TARGET_PACKAGE).append("\",\n")
            append("  \"iterations\": ").append(measuredIterations).append(",\n")
            append("  \"probeSamples\": ").append(readingsMs.size).append(",\n")
            append("  \"readablePageReached\": true,\n")
            append("  \"nonEmptySourceRangeCount\": ").append(nonEmptySourceRanges).append(",\n")
            append("  \"minSourceChars\": ")
                .append(minSourceChars?.toString() ?: "null").append(",\n")
            append("  \"readingsMs\": [")
            append(readingsMs.joinToString(", ") { String.format(Locale.US, "%.3f", it) })
            append("],\n")
            append("  \"p50Ms\": ").append(p50?.let { String.format(Locale.US, "%.3f", it) } ?: "null").append(",\n")
            append("  \"p95Ms\": ").append(p95?.let { String.format(Locale.US, "%.3f", it) } ?: "null").append(",\n")
            append("  \"maxMs\": ").append(max?.let { String.format(Locale.US, "%.3f", it) } ?: "null").append(",\n")
            append("  \"device\": {\"model\": \"").append(Build.MODEL).append("\", \"sdk\": ")
                .append(Build.VERSION.SDK_INT).append("}\n")
            append("}\n")
        }
        val dir = benchmarkContext.getExternalFilesDir("a06") ?: benchmarkContext.filesDir
        val file = File(dir, "shuli-a06-$testName.json")
        file.writeText(json)
        Log.i(
            TAG,
            "A06 readings test=$testName count=${readingsMs.size} p50=$p50 p95=$p95 max=$max " +
                "file=${file.absolutePath}",
        )
    }

    private fun percentile(sorted: List<Double>, fraction: Double): Double? {
        if (sorted.isEmpty()) return null
        val rank = ceil(fraction * sorted.size).toInt().coerceIn(1, sorted.size)
        return sorted[rank - 1]
    }

    companion object {
        private const val TAG = "ShuliA06Benchmark"
        const val TARGET_PACKAGE = "com.shuli.reader"
        const val SAMPLE_FILE_NAME = "shuli-a06-synthetic.txt"
        const val CONTINUE_READING_LABEL = "继续阅读"
        const val OPEN_TO_READABLE_SECTION = "ShuliReader.Bench.TouchToReadable"
        private const val SHELF_TIMEOUT_MS = 30_000L
        private const val SETUP_TIMEOUT_MS = 60_000L
        private const val SWIPE_STEPS = 20
    }
}
