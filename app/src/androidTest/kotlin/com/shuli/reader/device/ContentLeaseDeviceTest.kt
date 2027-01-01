package com.shuli.reader.device

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import reader.layout.SnapshotLeaseManager
import reader.layout.TextContentFiles
import java.io.File

/** S04 on-device lease journey using real .slb3 snapshots and real file closing. */
@RunWith(AndroidJUnit4::class)
class ContentLeaseDeviceTest {
    private lateinit var dir: File

    private val context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun setUp() {
        dir = File(context.cacheDir, "s04-${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    @Test
    fun leasedReadersSurviveEviction() = runBlocking {
        val oldFile = File(dir, "rev1.slb3")
        val newFile = File(dir, "rev2.slb3")
        val oldText = "旧版本正文内容甲"
        val newText = "新版本正文内容乙"
        TextContentFiles.write(oldFile, oldText, TextContentFiles.sha256("source-old".toByteArray()), blockChars = 4)
        TextContentFiles.write(newFile, newText, TextContentFiles.sha256("source-new".toByteArray()), blockChars = 4)

        val manager = SnapshotLeaseManager<String, reader.layout.TextContentSnapshot>(maxIdleEntries = 1) { it.close() }
        val oldLease = manager.acquire("rev1") { TextContentFiles.open(oldFile, "rev1") }
        val duplicateOldLease = manager.acquire("rev1") { throw AssertionError("live snapshot must be reused") }
        val dest = CharArray(16)

        val oldSnapshot = oldLease.value
        assertEquals(oldText.length, oldSnapshot.readInto(0, dest, 0, oldText.length))
        assertArrayEquals(oldText.toCharArray(), dest.copyOfRange(0, oldText.length))

        // Root moved to rev2 and LRU pressure exists; the pinned rev1 handle must survive.
        val newLease = manager.acquire("rev2") { TextContentFiles.open(newFile, "rev2") }
        assertTrue(manager.liveCount() >= 1)
        assertFalse("pinned old reader cannot be deleted", manager.delete("rev1"))
        assertArrayEquals("old reader keeps its frozen snapshot", oldText.toCharArray(), dest.copyOfRange(0, oldText.length))
        assertEquals(oldText.length, oldSnapshot.readInto(0, dest, 0, oldText.length))
        assertEquals(oldText.length, newLease.value.readInto(0, dest, 0, newText.length))
        assertArrayEquals(newText.toCharArray(), dest.copyOfRange(0, newText.length))

        duplicateOldLease.close()
        duplicateOldLease.close()
        assertFalse("one duplicate release is not enough", manager.delete("rev1"))
        assertTrue("old snapshot still readable after duplicate release", oldLease.value.readInto(0, dest, 0, oldText.length) > 0)

        oldLease.close()
        oldLease.close()
        assertEquals(0, manager.activeCount("rev1"))
        assertTrue("last release allows eviction and close", manager.delete("rev1"))
        assertThrows(IllegalStateException::class.java) {
            runBlocking { oldSnapshot.readInto(0, dest, 0, 1) }
        }
        newLease.close()
        manager.close()
    }
}
