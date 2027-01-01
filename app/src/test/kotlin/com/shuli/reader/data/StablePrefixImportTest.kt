package com.shuli.reader.data

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import reader.layout.TextSnapshot
import java.io.File
import java.nio.file.Files

/**
 * I05 JVM contract: a file-backed open prefix is published as immutable leased snapshots.
 * The first window is readable before chapter end/title confirmation; a slow source suspends
 * the consumer (never spins); empty book, EOF and decoding failure are distinct final states;
 * previously confirmed prefix code units never change after new appends or a new snapshot.
 */
class StablePrefixImportTest {
    private val firstWindow = "第一章 长夜\n风从山口来，灯火"
    private val secondChunk = "在长街尽头亮起。\n第二段继续。"

    private fun readAll(snapshot: TextSnapshot): String = runBlocking {
        val out = StringBuilder()
        val buffer = CharArray(5)
        while (true) {
            val n = snapshot.readInto(out.length.toLong(), buffer, 0, buffer.size)
            if (n <= 0) break
            out.append(buffer, 0, n)
        }
        out.toString()
    }

    private fun tempFile(name: String): Pair<File, File> {
        val dir = Files.createTempDirectory("shuli-i05").toFile()
        return dir to File(dir, name)
    }

    @Test
    fun firstWindowDoesNotWaitForChapterEnd() = runBlocking {
        val (dir, file) = tempFile("prefix.bin")
        val session = PrefixImportSession(file)
        try {
            val s0 = session.state
            assertEquals(0L, s0.generation)
            assertEquals(0L, s0.sourceBytes)
            assertEquals(0L, s0.readableCodeUnits)
            assertEquals(0, s0.confirmedTitles)
            assertFalse(s0.sealed)
            assertNull(s0.failure)

            // The first window arrives while the chapter's last character and title
            // confirmation are still missing: it is readable immediately.
            session.append(firstWindow, sourceBytesAdded = firstWindow.length + 3L, confirmedTitles = 0)
            val s1 = session.state
            assertEquals(1L, s1.generation)
            assertEquals((firstWindow.length + 3).toLong(), s1.sourceBytes)
            assertEquals(firstWindow.length.toLong(), s1.readableCodeUnits)
            assertEquals(0, s1.confirmedTitles)
            assertFalse(s1.sealed)
            assertNull(s1.failure)
            assertEquals(s1, session.awaitChange(0L))

            val lease1 = session.lease()
            val snap1 = lease1.snapshot
            assertEquals("prefix-1", snap1.revisionId)
            assertEquals(firstWindow.length.toLong(), snap1.readableEnd)
            assertFalse(snap1.sealed)
            assertEquals(firstWindow, readAll(snap1))
            val endBuf = CharArray(2)
            assertEquals(0, snap1.readInto(snap1.readableEnd, endBuf, 0, 1))

            // Slow source: the consumer's await must suspend, not return or spin.
            val waiting = async { session.awaitChange(s1.generation) }
            delay(120)
            assertFalse("awaitChange must suspend while the source is slow", waiting.isCompleted)
            assertNull(
                "no new prefix state exists during the slow pause",
                withTimeoutOrNull(80) { session.awaitChange(s1.generation) },
            )

            // The chapter tail arrives and a title is confirmed; the waiter wakes once with
            // the latest state only (no per-character notifications).
            session.append(secondChunk, sourceBytesAdded = secondChunk.length.toLong(), confirmedTitles = 1)
            val s2 = withTimeout(1_000) { waiting.await() }
            assertEquals(s1.generation + 1L, s2.generation)
            assertEquals(1, s2.confirmedTitles)
            assertEquals((firstWindow + secondChunk).length.toLong(), s2.readableCodeUnits)
            assertEquals((firstWindow.length + 3 + secondChunk.length).toLong(), s2.sourceBytes)
            assertFalse(s2.sealed)
            assertNull(s2.failure)
            val lease2 = session.lease()
            val snap2 = lease2.snapshot
            assertEquals("prefix-2", snap2.revisionId)
            assertTrue(snap2.readableEnd > snap1.readableEnd)
            assertEquals(firstWindow + secondChunk, readAll(snap2))
            // Previously confirmed prefix bytes/code units are unchanged in the old and new snapshot.
            assertEquals(firstWindow, readAll(snap1))
            assertEquals(0, snap1.readInto(snap1.readableEnd, endBuf, 0, 1))
            assertEquals(0, snap2.readInto(snap2.readableEnd, endBuf, 0, 1))
            assertEquals(
                firstWindow,
                readAll(snap2).substring(0, firstWindow.length),
            )

            // Sealing (EOF) makes the final snapshot report -1 at its end; old leases stay open.
            session.seal()
            val s3 = session.state
            assertTrue(s3.sealed)
            assertNull(s3.failure)
            assertEquals(s2.readableCodeUnits, s3.readableCodeUnits)
            assertEquals(s2.generation + 1L, s3.generation)
            assertEquals(s3, withTimeout(1_000) { session.awaitChange(s2.generation) })
            val lease3 = session.lease()
            val snap3 = lease3.snapshot
            assertTrue(snap3.sealed)
            assertEquals(-1, snap3.readInto(snap3.readableEnd, endBuf, 0, 1))
            assertEquals(firstWindow + secondChunk, readAll(snap3))
            assertEquals(firstWindow, readAll(snap1))
            assertEquals(0, snap1.readInto(snap1.readableEnd, endBuf, 0, 1))

            lease1.close()
            lease2.close()
            lease3.close()
        } finally {
            session.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun emptyBookAndFailureAreDistinctFromSlowSource() = runBlocking {
        val dir = Files.createTempDirectory("shuli-i05-states").toFile()
        try {
            // Empty book: sealing with zero readable code units must wake the consumer and
            // yield an empty sealed snapshot, not an endless wait or a slow-source state.
            val empty = PrefixImportSession(File(dir, "empty.bin"))
            try {
                val waitingEmpty = async { empty.awaitChange(0L) }
                delay(20)
                assertFalse(waitingEmpty.isCompleted)
                empty.seal()
                val emptyState = withTimeout(1_000) { waitingEmpty.await() }
                assertTrue(emptyState.sealed)
                assertNull(emptyState.failure)
                assertEquals(0L, emptyState.readableCodeUnits)
                assertEquals(0, emptyState.confirmedTitles)
                val emptyLease = empty.lease()
                val emptySnapshot = emptyLease.snapshot
                assertTrue(emptySnapshot.sealed)
                assertEquals(0L, emptySnapshot.readableEnd)
                assertEquals(-1, emptySnapshot.readInto(0L, CharArray(2), 0, 1))
                assertEquals("", readAll(emptySnapshot))
                emptyLease.close()
            } finally {
                empty.close()
            }

            // Decoding failure after a readable prefix: prefix text stays readable, sealed and
            // failure are both published, and a waiting consumer wakes with the error state.
            val failed = PrefixImportSession(File(dir, "failed.bin"))
            try {
                failed.append("已确认前缀", sourceBytesAdded = 6L)
                val beforeFailure = failed.state
                assertFalse(beforeFailure.sealed)
                assertNull(beforeFailure.failure)
                val oldLease = failed.lease()
                val waitingFailure = async { failed.awaitChange(beforeFailure.generation) }
                delay(20)
                assertFalse(waitingFailure.isCompleted)
                failed.fail("DECODE", "bad byte at 6")
                val errorState = withTimeout(1_000) { waitingFailure.await() }
                assertTrue(errorState.sealed)
                assertNotNull(errorState.failure)
                assertEquals("DECODE", errorState.failure!!.code)
                assertEquals("bad byte at 6", errorState.failure!!.message)
                assertEquals(beforeFailure.readableCodeUnits, errorState.readableCodeUnits)
                assertEquals(beforeFailure.generation + 1L, errorState.generation)
                val errorLease = failed.lease()
                val errorSnapshot = errorLease.snapshot
                assertTrue(errorSnapshot.sealed)
                assertEquals("已确认前缀", readAll(errorSnapshot))
                assertEquals(-1, errorSnapshot.readInto(errorSnapshot.readableEnd, CharArray(2), 0, 1))
                // The old snapshot remains at its open prefix boundary and keeps its text.
                assertEquals("已确认前缀", readAll(oldLease.snapshot))
                assertFalse(oldLease.snapshot.sealed)
                assertEquals(0, oldLease.snapshot.readInto(oldLease.snapshot.readableEnd, CharArray(2), 0, 1))
                errorLease.close()
                oldLease.close()
            } finally {
                failed.close()
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun batchPublishesOneCoalescedNotificationAndLatestState() = runBlocking {
        val (dir, file) = tempFile("batch.bin")
        val session = PrefixImportSession(file)
        try {
            val waiting = async { session.awaitChange(0L) }
            delay(20)
            assertFalse(waiting.isCompleted)
            session.appendBatch(
                chunks = listOf("甲", "乙", "丙丁"),
                sourceBytesAdded = 10L,
                confirmedTitles = 2,
            )
            val s1 = withTimeout(1_000) { waiting.await() }
            // One batch -> one generation/notification for all three chunks.
            assertEquals(1L, s1.generation)
            assertEquals(10L, s1.sourceBytes)
            assertEquals(4L, s1.readableCodeUnits)
            assertEquals(2, s1.confirmedTitles)
            assertFalse(s1.sealed)
            assertNull(s1.failure)
            val lease1 = session.lease()
            assertEquals("甲乙丙丁", readAll(lease1.snapshot))

            // While no consumer waits, several publishes collapse to the latest state.
            session.append("戊")
            session.append("己庚")
            assertEquals(2L, s1.generation + 1L)
            assertEquals(3L, session.state.generation)
            val latest = withTimeout(1_000) { session.awaitChange(s1.generation) }
            assertEquals(session.state, latest)
            assertEquals(3L, latest.generation)
            assertEquals(7L, latest.readableCodeUnits)
            val lease3 = session.lease()
            assertEquals("甲乙丙丁戊己庚", readAll(lease3.snapshot))
            assertEquals("甲乙丙丁", readAll(lease1.snapshot))

            session.setConfirmedTitles(4)
            assertEquals(4, session.state.confirmedTitles)
            assertEquals(4L, session.state.generation)
            lease1.close()
            lease3.close()
        } finally {
            session.close()
            dir.deleteRecursively()
        }
    }
}
