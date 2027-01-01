package com.shuli.reader.benchmark

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Locale

/**
 * A06 negative controls for the first-readable-frame measurement.
 *
 * These tests live in the Benchmark test APK so the exact same [FirstReadableFrameProbe] and
 * [ReadablePageContract] used by the Macrobenchmark are exercised on the device. They prove that:
 * - a shelf/cover or loading placeholder never stops the clock;
 * - only a page with non-empty visible text and a non-empty source range stops it;
 * - a blocking read on the measuring thread is included in the measured elapsed time.
 */
@RunWith(AndroidJUnit4::class)
class ReadablePageContractTest {
    private class FakeClock {
        var nowMs: Long = 0L
        val nowNs: () -> Long = { nowMs * 1_000_000 }
        val sleeper: (Long) -> Unit = { nowMs += it }
    }

    private fun placeholderPage(source: String = "[0,0)"): String =
        "chapter=0 source=$source text=正在加载…"

    @Test
    fun placeholderOnlyNeverStopsTheClock() {
        val clock = FakeClock()
        val probe = FirstReadableFrameProbe(500, 50, clock.nowNs, clock.sleeper)
        var polls = 0
        val failure = assertThrows(ReadableFrameTimeout::class.java) {
            probe.awaitFirstReadable {
                polls += 1
                placeholderPage()
            }
        }
        assertTrue("Probe must keep polling after a placeholder, polls=$polls", polls > 1)
        assertTrue("Timeout must explain the placeholder", failure.message!!.contains("placeholder"))
    }

    @Test
    fun coverOnlyNeverStopsTheClock() {
        val clock = FakeClock()
        val probe = FirstReadableFrameProbe(500, 50, clock.nowNs, clock.sleeper)
        var polls = 0
        assertThrows(ReadableFrameTimeout::class.java) {
            probe.awaitFirstReadable {
                polls += 1
                null // shelf / cover only: no reader page node exists
            }
        }
        assertTrue("Probe must keep polling without a page node, polls=$polls", polls > 1)
    }

    @Test
    fun untaggedPlaceholderIsNotReadable() {
        assertNull(ReadablePageContract.parse("正在加载…"))
        assertNull(ReadablePageContract.parse("加载中"))
        assertFalse(ReadablePageContract.isReadable("加载中..."))
    }

    @Test
    fun taggedPlaceholderIsNotReadableEvenWithSourceRange() {
        assertNull(ReadablePageContract.parse(placeholderPage()))
        assertNull(ReadablePageContract.parse("chapter=0 source=[0,9) text=正在加载…"))
        assertNull(ReadablePageContract.parse("chapter=0 source=[0,9) text=…"))
        assertNull(ReadablePageContract.parse("chapter=0 source=[0,9) text=   "))
    }

    @Test
    fun emptySourceRangeIsNotReadable() {
        assertNull(ReadablePageContract.parse("chapter=0 source=[7,7) text=江水平静"))
        assertNull(ReadablePageContract.parse("chapter=0 source=[9,7) text=江水平静"))
    }

    @Test
    fun readablePageStopsTheClockOnlyAfterValidNode() {
        val clock = FakeClock()
        val probe = FirstReadableFrameProbe(500, 50, clock.nowNs, clock.sleeper)
        val readings = ArrayDeque<CharSequence?>(
            listOf(
                null,
                "正在加载…",
                placeholderPage(),
                "chapter=1 source=[120,480) text=原创合成正文",
            ),
        )
        var polls = 0
        val measured = probe.awaitFirstReadable {
            polls += 1
            readings.removeFirst()
        }
        assertEquals(4, polls)
        assertEquals(150L, measured.elapsedMs.toLong()) // three 50 ms polls before the fourth read
        assertEquals(ReadablePage(chapterIndex = 1, startOffset = 120, endOffset = 480), measured.page)
        assertTrue(measured.page.hasSourceRange)
    }

    @Test
    fun firstReadablePageKeepsNoVisibleText() {
        val page = ReadablePageContract.parse("chapter=0 source=[0,12) text=私密正文不应外泄")
        assertNotNull(page)
        for (field in page!!.javaClass.declaredFields) {
            field.isAccessible = true
            assertFalse(
                "Parsed page must not retain visible text: ${field.name}",
                field.get(page).toString().contains("私密正文"),
            )
        }
    }

    @Test
    fun blockingFileReadOnMeasuringThreadIsIncludedInElapsed() {
        val file = File.createTempFile("shuli-a06-blocking-", ".bin").apply { deleteOnExit() }
        val chunk = "shuli synthetic benchmark line\n".repeat(4096)
        file.writeText(chunk.repeat(64), Charsets.UTF_8) // ~8 MiB of self-authored text

        // Warm the page cache once so the measured read is about CPU/copy time, not disk setup.
        file.readBytes()

        var readMs = 0.0
        val probe = FirstReadableFrameProbe(timeoutMs = 20_000, pollIntervalMs = 1)
        val measured = probe.awaitFirstReadable {
            val readStart = System.nanoTime()
            val bytes = file.readBytes()
            readMs = (System.nanoTime() - readStart) / 1_000_000.0
            check(bytes.isNotEmpty())
            "chapter=0 source=[0,64) text=synthetic"
        }
        val message = String.format(
            Locale.US,
            "elapsed=%.3fms must include blocking read=%.3fms",
            measured.elapsedMs,
            readMs,
        )
        assertTrue(message, measured.elapsedMs >= readMs)
        assertTrue("The blocking read should be measurable, readMs=$readMs", readMs > 0.0)
        assertTrue(measured.page.hasSourceRange)
    }
}
