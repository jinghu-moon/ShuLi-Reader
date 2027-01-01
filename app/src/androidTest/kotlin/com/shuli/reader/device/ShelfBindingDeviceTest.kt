package com.shuli.reader.device

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.shuli.reader.data.ChapterSpec
import com.shuli.reader.data.ContentFileRegistration
import com.shuli.reader.data.ContentMetadataStore
import com.shuli.reader.data.ContentPieceSpec
import com.shuli.reader.data.ContentReadingPosition
import com.shuli.reader.data.ShelfBookMetadata
import com.shuli.reader.data.ShelfEntryState
import com.shuli.reader.data.ShelfImportTask
import com.shuli.reader.data.ShelfSessionBinding
import com.shuli.reader.data.ShelfSort
import com.shuli.reader.data.ShelfTaskState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import reader.layout.AnchorAffinity
import reader.layout.TextContentFiles
import java.io.File

/**
 * S06 real SQLite device test. The shelf is derived from committed version roots or explicit
 * import tasks only; failed/importing/unregistered books never appear as ready, continue-reading
 * is bound to the active revision, and locking or switching/hiding groups invalidates old sessions.
 */
@RunWith(AndroidJUnit4::class)
class ShelfBindingDeviceTest {
    private lateinit var dir: File
    private lateinit var dbFile: File
    private var store: ContentMetadataStore? = null
    private val texts = mutableMapOf<String, String>()
    private val files = mutableMapOf<String, File>()

    private val context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun digest(seed: Int): ByteArray = ByteArray(32) { ((seed * 17 + it) and 0xFF).toByte() }

    private fun openStore(): ContentMetadataStore = ContentMetadataStore.open(dbFile)

    private fun commitBook(s: ContentMetadataStore, bookId: String, text: String) {
        texts[bookId] = text
        val file = File(dir, "$bookId.slb3")
        files[bookId] = file
        val sourceDigest = digest(bookId.hashCode())
        TextContentFiles.write(file, text, sourceDigest)
        val bytes = file.length()
        val fileDigest = TextContentFiles.sha256(file.readBytes())
        assertTrue(s.createBook(bookId, sourceDigest, now = 1L))
        assertTrue(
            s.registerFile(
                ContentFileRegistration(
                    fileId = "f-$bookId",
                    bookId = bookId,
                    relativePath = "books/$bookId/$bookId.slb3",
                    kind = "base",
                    format = "utf16le",
                    committedBytes = bytes,
                    checksumStart = 0L,
                    checksumLength = bytes,
                    digest = fileDigest,
                    status = "committed",
                ),
            ),
        )
        assertTrue(
            s.publishRevision(
                revisionId = "$bookId-r1",
                bookId = bookId,
                parentRevision = null,
                length = text.length.toLong(),
                pieces = listOf(ContentPieceSpec(0L, "f-$bookId", 0L, text.length)),
            ),
        )
        assertTrue(
            s.publishStructure(
                structureId = "$bookId-s1",
                bookId = bookId,
                revisionId = "$bookId-r1",
                rulesDigest = digest(bookId.hashCode() + 1),
                chapters = listOf(
                    ChapterSpec(
                        chapterId = "$bookId-c1",
                        start = 0L,
                        end = text.length.toLong(),
                        headingStart = 0L,
                        headingEnd = 3L,
                        title = "第一章",
                        kind = "body",
                        ordinal = 0,
                    ),
                ),
            ),
        )
        assertTrue(s.publishRoot(bookId, expectedRevision = null, revisionId = "$bookId-r1", structureId = "$bookId-s1"))
    }

    @Before
    fun setUp() {
        dir = File(context.cacheDir, "s06-${System.nanoTime()}").apply { mkdirs() }
        dbFile = File(dir, "content.db")
        store = openStore()
    }

    @After
    fun tearDown() {
        store?.close()
        store = null
        dir.deleteRecursively()
    }

    private fun metadata(
        bookId: String,
        title: String,
        author: String,
        cover: String,
        group: String,
        manualOrder: Int,
        importedAt: Long,
        lastReadAt: Long,
        progress: Float,
        bytes: Long,
        pinned: Boolean = false,
    ) = ShelfBookMetadata(
        bookId = bookId,
        title = title,
        author = author,
        coverRef = cover,
        groupId = group,
        manualOrder = manualOrder,
        importedAt = importedAt,
        lastReadAt = lastReadAt,
        isPinned = pinned,
        progress = progress,
        byteSize = bytes,
    )

    private fun buildBinding(s: ContentMetadataStore): ShelfSessionBinding {
        val meta = mapOf(
            "a" to metadata("a", "A 甲书", "作者甲", "covers/a.png", "g1", 2, 100L, 400L, 0.4f, 1000L),
            "b" to metadata("b", "B 乙书", "作者乙", "covers/b.png", "g2", 1, 300L, 500L, 0.8f, 2000L, pinned = true),
            "c" to metadata("c", "C 原始", "作者", "covers/c-secret.png", "g1", 0, 200L, 900L, 0f, 500L),
            "d" to metadata("d", "D 不应出现", "作者", "covers/d.png", "g1", 0, 250L, 950L, 0f, 700L),
            "e" to metadata("e", "E 原始", "作者", "covers/e.png", "g2", 3, 260L, 100L, 0f, 600L),
        )
        val tasks = listOf(
            ShelfImportTask("c", "C 导入中", ShelfTaskState.Importing),
            ShelfImportTask("e", "E 导入失败", ShelfTaskState.Failed),
        )
        return ShelfSessionBinding(s, meta, tasks)
    }

    @Test
    fun shelfReflectsCommittedVersionOnly() {
        val s = store!!
        commitBook(s, "a", "甲书一。\n甲书二。\n")
        commitBook(s, "b", "乙书一。\n乙书二。\n")
        assertTrue(s.createBook("c", digest(3), now = 1L)) // importing, no root
        assertTrue(s.createBook("d", digest(4), now = 1L)) // importing, no explicit task
        assertTrue(s.createBook("e", digest(5), now = 1L)) // importing, explicit failed task

        val anchor = texts["a"]!!.indexOf("甲书二。").toLong()
        val saved = ContentReadingPosition(
            bookId = "a",
            revisionId = "a-r1",
            utf16 = anchor,
            affinity = AnchorAffinity.After,
            context = "甲书二。",
            writeSequence = 5L,
            updatedAt = 777L,
        )
        assertTrue(s.saveReadingPosition(saved))

        val binding = buildBinding(s)
        val all = binding.snapshot(sort = ShelfSort.RecentRead, pinFirst = false)
        assertFalse(all.locked)
        // d has metadata but neither a committed root nor an explicit task: it must not appear.
        assertEquals(listOf("c", "b", "a", "e"), all.entries.map { it.bookId })
        val a = all.entries.first { it.bookId == "a" }
        assertEquals(ShelfEntryState.Ready, a.state)
        assertEquals("a-r1", a.revisionId)
        assertEquals(saved, a.position)
        assertEquals("A 甲书", a.title)
        assertEquals("作者甲", a.author)
        assertEquals("covers/a.png", a.coverRef)
        assertEquals("g1", a.groupId)
        assertEquals(400L, a.lastReadAt)
        assertEquals("B 乙书", all.entries.first { it.bookId == "b" }.title)
        assertEquals("b-r1", all.entries.first { it.bookId == "b" }.revisionId)

        val c = all.entries.first { it.bookId == "c" }
        assertEquals(ShelfEntryState.Importing, c.state)
        assertNull(c.revisionId)
        assertNull(c.position)
        assertEquals("C 导入中", c.title)
        val e = all.entries.first { it.bookId == "e" }
        assertEquals(ShelfEntryState.Failed, e.state)
        assertNull(e.revisionId)
        assertNull(e.position)
        assertEquals("E 导入失败", e.title)
        assertFalse("failed import must never appear as ready", e.state == ShelfEntryState.Ready)

        // Sorting binds to shelf metadata; pinned book stays first when pinFirst is requested.
        assertEquals(listOf("c", "b", "a", "e"), binding.snapshot(sort = ShelfSort.Manual, pinFirst = false).entries.map { it.bookId })
        assertEquals(listOf("b", "a", "c", "e"), binding.snapshot(sort = ShelfSort.Title, ascending = true).entries.map { it.bookId })
        assertEquals(listOf("b", "c", "a", "e"), binding.snapshot(sort = ShelfSort.RecentRead, pinFirst = true).entries.map { it.bookId })
        assertEquals(listOf("a", "b", "c", "e"), binding.snapshot(sort = ShelfSort.Title, ascending = true, pinFirst = false).entries.map { it.bookId })

        // Group selection and hidden groups filter rows; hidden groups still win over selection.
        binding.selectGroup("g1")
        assertEquals(listOf("c", "a"), binding.snapshot().entries.map { it.bookId })
        assertEquals(listOf("a", "c"), binding.snapshot(sort = ShelfSort.Title).entries.map { it.bookId })
        binding.setHiddenGroups(setOf("g1"))
        assertTrue(binding.snapshot().entries.isEmpty())
        binding.selectGroup(null)
        assertEquals(listOf("b", "e"), binding.snapshot().entries.map { it.bookId })
        binding.setHiddenGroups(emptySet())
        assertEquals(listOf("b", "c", "a", "e"), binding.snapshot().entries.map { it.bookId })

        // Session opens only for a committed, visible book and carries its revision-bound anchor.
        binding.setLocked(false)
        val sessionA = binding.openSession("a")
        assertNotNull(sessionA)
        assertEquals("a", sessionA!!.bookId)
        assertEquals("a-r1", sessionA.revisionId)
        assertEquals(saved, sessionA.position)
        assertEquals(400L, sessionA.lastReadAt)
        assertTrue(binding.isSessionValid(sessionA))
        assertEquals(sessionA, binding.sessionSnapshot(sessionA))
        assertNull(binding.openSession("c"))
        assertNull(binding.openSession("d"))
        assertNull(binding.openSession("e"))

        // Locking empties the shelf and invalidates the old session: no preview/history leaks.
        binding.setLocked(true)
        val locked = binding.snapshot()
        assertTrue(locked.locked)
        assertTrue(locked.entries.isEmpty())
        assertFalse(binding.isSessionValid(sessionA))
        assertNull(binding.sessionSnapshot(sessionA))
        assertNull(binding.openSession("a"))
        binding.setLocked(false)
        // Unlocking does not resurrect a session created before the lock.
        assertFalse(binding.isSessionValid(sessionA))
        assertNull(binding.sessionSnapshot(sessionA))
        val freshA = binding.openSession("a")!!
        assertTrue(binding.isSessionValid(freshA))

        // Switching group invalidates the current session and blocks books outside the group.
        binding.selectGroup("g2")
        assertFalse(binding.isSessionValid(freshA))
        assertNull(binding.sessionSnapshot(freshA))
        assertNull(binding.openSession("a"))
        val sessionB = binding.openSession("b")!!
        assertEquals("b-r1", sessionB.revisionId)
        assertTrue(binding.isSessionValid(sessionB))

        // Hiding that group invalidates the session and removes its rows entirely.
        binding.setHiddenGroups(setOf("g2"))
        assertFalse(binding.isSessionValid(sessionB))
        assertNull(binding.sessionSnapshot(sessionB))
        assertNull(binding.openSession("b"))
        binding.selectGroup(null)
        assertEquals(listOf("a", "c"), binding.snapshot(sort = ShelfSort.Title, ascending = true).entries.map { it.bookId })

        binding.setHiddenGroups(emptySet())
        val beforeRootChange = binding.openSession("a")!!
        assertTrue(binding.isSessionValid(beforeRootChange))

        // A new committed content revision makes the old session stale and detaches the old
        // revision's reading position from continue-reading.
        assertTrue(
            s.publishRevision(
                revisionId = "a-r2",
                bookId = "a",
                parentRevision = "a-r1",
                length = texts["a"]!!.length.toLong(),
                pieces = listOf(ContentPieceSpec(0L, "f-a", 0L, texts["a"]!!.length)),
            ),
        )
        assertTrue(
            s.publishStructure(
                structureId = "a-s2",
                bookId = "a",
                revisionId = "a-r2",
                rulesDigest = digest(99),
                chapters = listOf(
                    ChapterSpec(
                        chapterId = "a-c1", start = 0L, end = texts["a"]!!.length.toLong(),
                        headingStart = 0L, headingEnd = 3L, title = "第一章", kind = "body", ordinal = 0,
                    ),
                ),
            ),
        )
        assertTrue(s.publishRoot("a", expectedRevision = "a-r1", revisionId = "a-r2", structureId = "a-s2"))
        assertFalse(binding.isSessionValid(beforeRootChange))
        assertNull(binding.sessionSnapshot(beforeRootChange))
        val aAfter = binding.snapshot().entries.first { it.bookId == "a" }
        assertEquals("a-r2", aAfter.revisionId)
        assertNull("position bound to old revision must not be shown as current", aAfter.position)
        val newSession = binding.openSession("a")!!
        assertEquals("a-r2", newSession.revisionId)
        assertNull(newSession.position)
        assertTrue(binding.isSessionValid(newSession))
        binding.closeSession(newSession)
        assertFalse(binding.isSessionValid(newSession))
        assertNull(binding.sessionSnapshot(newSession))
        // Exiting reading never cancels an already confirmed write.
        assertEquals(saved, s.readReadingPosition("a"))
    }
}
