package com.shuli.reader.device

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.shuli.reader.data.ChapterSpec
import com.shuli.reader.data.ContentFileRegistration
import com.shuli.reader.data.ContentMetadataException
import com.shuli.reader.data.ContentMetadataStore
import com.shuli.reader.data.ContentPieceSpec
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * S03 real SQLite device suite: schema/constraints, private relative paths, committed file
 * upper bounds, atomic root CAS publishing, reader-visible root/catalog consistency, index
 * predecessors, reopen and a v1->v2 schema upgrade.
 */
@RunWith(AndroidJUnit4::class)
class ContentMetadataDeviceTest {
    private lateinit var dir: File
    private lateinit var dbFile: File
    private var store: ContentMetadataStore? = null

    private val context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun openStore(file: File = dbFile): ContentMetadataStore =
        ContentMetadataStore.open(file)

    private fun digest(seed: Int): ByteArray = ByteArray(32) { ((seed * 31 + it) and 0xFF).toByte() }

    private fun registerFile(
        s: ContentMetadataStore,
        fileId: String,
        chars: Int,
        status: String = "committed",
        path: String = "books/b1/$fileId.slb3",
    ) {
        s.registerFile(
            ContentFileRegistration(
                fileId = fileId,
                bookId = "b1",
                relativePath = path,
                kind = "base",
                format = "utf16le",
                committedBytes = chars.toLong() * 2L,
                checksumStart = 0L,
                checksumLength = chars.toLong() * 2L,
                digest = digest(fileId.hashCode()),
                status = status,
            ),
        )
    }

    private fun chapter(
        id: String,
        start: Long,
        end: Long,
        ordinal: Int,
        headingStart: Long = start,
        headingEnd: Long = (start + 10).coerceAtMost(end),
    ) = ChapterSpec(id, start, end, headingStart, headingEnd, "第${ordinal + 1}章", "body", ordinal)

    @Before
    fun setUp() {
        dir = File(context.cacheDir, "s03-${System.nanoTime()}").apply { mkdirs() }
        dbFile = File(dir, "content.db")
        store = openStore()
    }

    @After
    fun tearDown() {
        store?.close()
        store = null
        dir.deleteRecursively()
    }

    @Test
    fun revisionRootPublishesOnce() {
        val s = store!!
        s.createBook("b1", digest(1))
        registerFile(s, "f1", 1000)
        registerFile(s, "f2", 500)
        registerFile(s, "f3", 300)
        assertFalse("a revision cannot reference an uncommitted file tail", runCatching {
            s.registerFile(
                ContentFileRegistration(
                    fileId = "f-sync", bookId = "b1", relativePath = "books/b1/sync.slb3",
                    kind = "base", format = "utf16le", committedBytes = 20L,
                    checksumStart = 0L, checksumLength = 10L, digest = digest(9), status = "syncing",
                ),
            )
            s.publishRevision(
                "r-sync", "b1", null, 20L,
                listOf(ContentPieceSpec(0L, "f-sync", 0L, 20)),
            )
        }.isSuccess)

        s.publishRevision("r1", "b1", null, 1000L, listOf(ContentPieceSpec(0L, "f1", 0L, 1000)))
        s.publishStructure("s1", "b1", "r1", digest(2), listOf(chapter("c1", 0L, 600L, 0), chapter("c2", 600L, 1000L, 1)))
        assertTrue(s.publishRoot("b1", expectedRevision = null, revisionId = "r1", structureId = "s1"))
        val first = s.readRoot("b1")!!
        assertEquals("r1", first.activeRevision)
        assertEquals("s1", first.activeStructure)
        assertEquals("r1", first.structure.revisionId)
        assertEquals(1000L, first.revision.length)
        assertEquals(listOf("c1", "c2"), first.chapters.map { it.chapterId })

        s.publishRevision("r2", "b1", "r1", 500L, listOf(ContentPieceSpec(0L, "f2", 0L, 500)))
        s.publishStructure("s2", "b1", "r2", digest(3), listOf(chapter("c1", 0L, 500L, 0)))
        assertTrue(s.publishRoot("b1", expectedRevision = "r1", revisionId = "r2", structureId = "s2"))
        val second = s.readRoot("b1")!!
        assertEquals("r2", second.activeRevision)
        assertEquals("s2", second.activeStructure)
        assertEquals(1, second.chapters.size)

        // Compare-and-set: an old parent cannot switch the root once another publisher won.
        assertFalse(s.publishRoot("b1", expectedRevision = "r1", revisionId = "r1", structureId = "s1"))
        // Mismatched structure/revision pair must never become the reader-visible root.
        assertThrows(ContentMetadataException::class.java) {
            s.publishRoot("b1", expectedRevision = "r2", revisionId = "r1", structureId = "s2")
        }
        assertEquals("r2", s.readRoot("b1")!!.activeRevision)

        // Concurrent publishers from the same parent: exactly one wins and the pair stays consistent.
        s.publishRevision("r3", "b1", "r2", 300L, listOf(ContentPieceSpec(0L, "f3", 0L, 300)))
        s.publishStructure("s3", "b1", "r3", digest(4), listOf(chapter("c1", 0L, 300L, 0)))
        s.publishRevision("r4", "b1", "r2", 500L, listOf(ContentPieceSpec(0L, "f2", 0L, 500)))
        s.publishStructure("s4", "b1", "r4", digest(5), listOf(chapter("c1", 0L, 500L, 0)))
        val other = openStore()
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        val wins = AtomicInteger(0)
        val f1 = pool.submit<Boolean> {
            start.await()
            s.publishRoot("b1", expectedRevision = "r2", revisionId = "r3", structureId = "s3")
        }
        val f2 = pool.submit<Boolean> {
            start.await()
            other.publishRoot("b1", expectedRevision = "r2", revisionId = "r4", structureId = "s4")
        }
        start.countDown()
        val results = listOf(f1.get(10, TimeUnit.SECONDS), f2.get(10, TimeUnit.SECONDS))
        pool.shutdownNow()
        other.close()
        if (results[0]) wins.incrementAndGet()
        if (results[1]) wins.incrementAndGet()
        assertEquals("exactly one concurrent publisher may win CAS", 1, wins.get())
        val finalRoot = s.readRoot("b1")!!
        assertTrue(
            "root revision/structure must switch together",
            (finalRoot.activeRevision == "r3" && finalRoot.activeStructure == "s3") ||
                (finalRoot.activeRevision == "r4" && finalRoot.activeStructure == "s4"),
        )
        assertEquals(finalRoot.activeRevision, finalRoot.structure.revisionId)
        assertEquals(finalRoot.revision.length, finalRoot.chapters.last().end)

        // Reopen sees the same committed root.
        s.close()
        store = openStore()
        assertEquals(finalRoot.activeRevision, store!!.readRoot("b1")!!.activeRevision)
    }

    @Test
    fun invalidPathsBoundsAndConstraintsAreRejectedAtomically() {
        val s = store!!
        s.createBook("b1", digest(1))
        registerFile(s, "f1", 1000)

        // Private relative path only.
        for (bad in listOf("/abs/file.slb3", "../escape.slb3", "books/../escape.slb3", "books\\b1\\f.slb3")) {
            assertThrows(ContentMetadataException::class.java) {
                registerFile(s, "bad-${bad.hashCode()}", 10, path = bad)
            }
        }
        // Duplicate file id and book id violate constraints.
        assertThrows(ContentMetadataException::class.java) { s.createBook("b1", digest(1)) }
        assertThrows(ContentMetadataException::class.java) { registerFile(s, "f1", 1000) }

        // Piece range beyond committed UTF-16 chars must not leave a partial revision/pieces.
        assertThrows(ContentMetadataException::class.java) {
            s.publishRevision("r-over", "b1", null, 1001L, listOf(ContentPieceSpec(0L, "f1", 0L, 1001)))
        }
        assertThrows(ContentMetadataException::class.java) {
            s.publishRevision(
                "r-gap", "b1", null, 1000L,
                listOf(ContentPieceSpec(0L, "f1", 0L, 500), ContentPieceSpec(600L, "f1", 0L, 400)),
            )
        }
        s.publishRevision("r1", "b1", null, 1000L, listOf(ContentPieceSpec(0L, "f1", 0L, 1000)))
        s.publishStructure("s1", "b1", "r1", digest(2), listOf(chapter("c1", 0L, 1000L, 0)))
        assertTrue(s.publishRoot("b1", null, "r1", "s1"))
        // No partial metadata from rejected revisions is visible.
        assertEquals("r1", s.readRoot("b1")!!.activeRevision)
        assertEquals(1, s.readRoot("b1")!!.pieces.size)
    }

    @Test
    fun indexesCoverPredecessorsAndSchemaUpgradePreservesData() {
        val s = store!!
        s.createBook("b1", digest(1))
        registerFile(s, "f1", 100)
        s.publishRevision("r1", "b1", null, 100L, listOf(ContentPieceSpec(0L, "f1", 0L, 100)))
        s.publishStructure("s1", "b1", "r1", digest(2), listOf(chapter("c1", 0L, 100L, 0)))
        assertTrue(s.publishRoot("b1", null, "r1", "s1"))

        val raw = SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READONLY)
        try {
            val piecePlan = raw.rawQuery(
                "EXPLAIN QUERY PLAN SELECT file_id, file_char_start, char_count FROM content_pieces WHERE piece_root = ? ORDER BY logical_start",
                arrayOf("r1"),
            ).use { c ->
                buildString { while (c.moveToNext()) append(c.getString(c.columnCount - 1)).append('\n') }
            }
            assertTrue(
                "piece predecessor query must use idx_content_pieces_root_start: $piecePlan",
                piecePlan.lowercase().contains("idx_content_pieces_root_start"),
            )
            val chapterPlan = raw.rawQuery(
                "EXPLAIN QUERY PLAN SELECT chapter_id FROM chapters WHERE structure_id = ? ORDER BY start",
                arrayOf("s1"),
            ).use { c ->
                buildString { while (c.moveToNext()) append(c.getString(c.columnCount - 1)).append('\n') }
            }
            assertTrue(
                "chapter predecessor query must use idx_chapters_structure_start: $chapterPlan",
                chapterPlan.lowercase().contains("idx_chapters_structure_start"),
            )
            assertTrue(raw.rawQuery("SELECT name FROM sqlite_master WHERE type='table' AND name='reading_sessions'", null).use { it.moveToFirst() })
        } finally {
            raw.close()
        }

        // v1 database upgraded to v2 adds reading_sessions while preserving existing metadata.
        val upgradeFile = File(dir, "upgrade.db")
        val legacy = ContentMetadataStore.openForTest(upgradeFile, 1)
        legacy.createBook("legacy", digest(7))
        assertEquals(1, legacy.schemaVersion())
        legacy.close()
        val upgraded = openStore(upgradeFile)
        assertEquals(4, upgraded.schemaVersion())
        assertTrue(upgraded.tableExists("import_drafts"))
        assertTrue(upgraded.tableExists("structure_drafts"))
        assertTrue(upgraded.tableExists("reading_sessions"))
        assertNotNull(upgraded.readBookSummary("legacy"))
        upgraded.close()
    }
}
