package com.shuli.reader.device

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.shuli.reader.data.PrefixImportSession
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import reader.layout.TextSnapshot
import java.io.File

/**
 * I05 device evidence on a real cache file: the first readable window is handed over before
 * the chapter tail/title arrives, a slow source suspends the consumer, later prefixes keep
 * the previously confirmed text unchanged, and only sealing makes the snapshot end report -1.
 */
@RunWith(AndroidJUnit4::class)
class StablePrefixImportDeviceTest {
    private lateinit var dir: File
    private val firstWindow = "第一章 长夜\n风从山口来，灯火"
    private val secondChunk = "在长街尽头亮起。\n第二段继续。"

    private val context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun setUp() {
        dir = File(context.cacheDir, "i05-${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private suspend fun readAll(snapshot: TextSnapshot): String {
        val out = StringBuilder()
        val buffer = CharArray(5)
        while (true) {
            val n = snapshot.readInto(out.length.toLong(), buffer, 0, buffer.size)
            if (n <= 0) break
            out.append(buffer, 0, n)
        }
        return out.toString()
    }

    @Test
    fun firstWindowDoesNotWaitForChapterEnd() = runBlocking {
        val session = PrefixImportSession(File(dir, "prefix.bin"))
        try {
            session.append(firstWindow, sourceBytesAdded = firstWindow.length + 3L, confirmedTitles = 0)
            val s1 = session.state
            assertEquals(firstWindow.length.toLong(), s1.readableCodeUnits)
            assertEquals(0, s1.confirmedTitles)
            assertFalse(s1.sealed)
            assertNull(s1.failure)

            val lease1 = session.lease()
            val snap1 = lease1.snapshot
            assertEquals("prefix-1", snap1.revisionId)
            assertEquals(firstWindow.length.toLong(), snap1.readableEnd)
            assertFalse(snap1.sealed)
            assertEquals(firstWindow, readAll(snap1))
            assertEquals(0, snap1.readInto(snap1.readableEnd, CharArray(2), 0, 1))

            val waiting = async { session.awaitChange(s1.generation) }
            delay(120)
            assertFalse("awaitChange must suspend on a slow source", waiting.isCompleted)

            session.append(secondChunk, sourceBytesAdded = secondChunk.length.toLong(), confirmedTitles = 1)
            val s2 = withTimeout(1_000) { waiting.await() }
            assertTrue(s2.generation > s1.generation)
            assertEquals(1, s2.confirmedTitles)
            assertFalse(s2.sealed)
            val lease2 = session.lease()
            val snap2 = lease2.snapshot
            assertEquals(firstWindow + secondChunk, readAll(snap2))
            assertEquals(firstWindow, readAll(snap1))
            assertEquals(0, snap1.readInto(snap1.readableEnd, CharArray(2), 0, 1))
            assertEquals(0, snap2.readInto(snap2.readableEnd, CharArray(2), 0, 1))

            session.seal()
            val s3 = session.state
            assertTrue(s3.sealed)
            assertNull(s3.failure)
            val lease3 = session.lease()
            val snap3 = lease3.snapshot
            assertTrue(snap3.sealed)
            assertEquals(-1, snap3.readInto(snap3.readableEnd, CharArray(2), 0, 1))
            assertEquals(firstWindow + secondChunk, readAll(snap3))
            assertEquals(firstWindow, readAll(snap1))

            lease1.close()
            lease2.close()
            lease3.close()
        } finally {
            session.close()
        }
    }
}
