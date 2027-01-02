package com.shuli.reader.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import reader.layout.WindowSearchSource

/**
 * Q03 JVM contract (`cancelledSearchCannotPublish`): a bounded incremental stream publishes the
 * first hit immediately and later hits in batches, reports progress from actually scanned chars,
 * cancels without any further window reads/publications, and never lets a late advance publish
 * after a 2M chapter's word/revision changes, a book switch, a privacy lock or a hidden-group
 * change. Scope is limited to the current chapter, the current book, or all visible books (ready
 * revisions only); every hit carries book/revision/chapter/source ranges and a stable ordinal.
 * Clicking hits and returning reuses N04's `ReaderJumpHistory` source-offset records.
 */
class SearchStreamTest {
    private class CountingSource(private val text: String) : WindowSearchSource {
        var readCalls = 0
        var maxRequest = 0
        var charsRead = 0L
        override val length: Int get() = text.length
        override fun read(offset: Int, maxChars: Int): CharSequence {
            readCalls++
            if (maxChars > maxRequest) maxRequest = maxChars
            val n = minOf(maxChars, text.length - offset)
            if (n <= 0) return ""
            charsRead += n
            return text.subSequence(offset, offset + n)
        }
    }

    private class FakeGate(initialBooks: List<SearchBookRef>) : SearchAccessGate {
        var generation = 0L
        var locked = false
        var hidden: Set<String> = emptySet()
        var visible: MutableList<SearchBookRef> = initialBooks.toMutableList()
        override var currentBookId: String? = null
        override var currentRevisionId: String? = null
        override fun locked(): Boolean = locked
        override fun generation(): Long = generation
        override fun visibleBooks(): List<SearchBookRef> =
            if (locked) emptyList() else visible.filter { it.groupId !in hidden }

        fun lock() { locked = true; generation++ }
        fun hide(group: String) { hidden = hidden + group; generation++ }
        fun changeRevision(bookId: String, newRevision: String) {
            visible = visible.map { if (it.bookId == bookId) it.copy(revisionId = newRevision) else it }.toMutableList()
        }
        fun switchTo(bookId: String?, revisionId: String?) {
            currentBookId = bookId
            currentRevisionId = revisionId
        }
    }

    private class FakeCatalog : SearchChapterCatalog {
        private val chaptersByRevision = HashMap<String, List<SearchChapterRef>>()
        private val sources = HashMap<String, CountingSource>()

        private fun key(bookId: String, revisionId: String, chapterId: String) = "$bookId|$revisionId|$chapterId"

        fun addBook(ref: SearchBookRef, chapters: List<Pair<String, String>>) {
            var cursor = 0L
            val list = chapters.mapIndexed { i, (id, text) ->
                val chapter = SearchChapterRef(
                    bookId = ref.bookId, bookTitle = ref.title, revisionId = ref.revisionId,
                    chapterId = id, title = "${ref.title}第${i + 1}章",
                    startUtf16 = cursor, endExclusive = cursor + text.length,
                )
                sources[key(ref.bookId, ref.revisionId, id)] = CountingSource(text)
                cursor += text.length + 1
                chapter
            }
            chaptersByRevision["${ref.bookId}|${ref.revisionId}"] = list
        }

        override fun chapters(book: SearchBookRef): List<SearchChapterRef> =
            chaptersByRevision["${book.bookId}|${book.revisionId}"] ?: emptyList()

        override fun source(chapter: SearchChapterRef): WindowSearchSource =
            sources[key(chapter.bookId, chapter.revisionId, chapter.chapterId)] ?: error("missing source ${chapter.chapterId}")

        fun reads(bookId: String, revisionId: String, chapterId: String): Int =
            sources[key(bookId, revisionId, chapterId)]?.readCalls ?: 0

        fun totalReads(): Int = sources.values.sumOf { it.readCalls }

        fun totalMaxRequest(): Int = sources.values.maxOfOrNull { it.maxRequest } ?: 0
    }

    private fun bigChapter(target: String): String {
        val sb = StringBuilder(2_000_000 + target.length)
        repeat(1_000_000) { sb.append('甲') }
        sb.append(target)
        repeat(1_000_000) { sb.append('乙') }
        return sb.toString()
    }

    @Test
    fun cancelledSearchCannotPublish() {
        val bookA = SearchBookRef("bookA", "甲书", "r1", groupId = "public")
        val bookB = SearchBookRef("bookB", "乙书", "r1", groupId = "private")
        val bookC = SearchBookRef("bookC", "丙书", "r1", groupId = "public")

        // ---- 1. Current chapter: 2M chapter, first hit at 1,000,000, progress from real reads,
        //         cancel propagates to the window source and late advances publish nothing.
        val gate1 = FakeGate(listOf(bookA, bookB)).apply { switchTo("bookA", "r1") }
        val catalog1 = FakeCatalog()
        catalog1.addBook(bookA, listOf("big" to bigChapter("目标")))
        catalog1.addBook(bookB, listOf("b1" to "另一本目标"))
        val chapterStream = SearchResultStream(
            searchId = 1L, scope = SearchScopeQ03.CHAPTER, query = "目标",
            gate = gate1, catalog = catalog1, currentChapterId = "big",
            windowChars = 4096, maxResults = 50, batchSize = 4,
        )
        var snap = chapterStream.advance(1)
        assertEquals(SearchStreamStage.SCANNING, snap.stage)
        assertEquals(4096L, snap.progress.charsScanned)
        assertEquals(1, catalog1.reads("bookA", "r1", "big"))
        assertEquals(4096, catalog1.totalMaxRequest())
        assertTrue("no hit in first window", snap.hits.isEmpty())
        assertEquals(2_000_002L, snap.progress.totalChars)
        assertEquals(1, snap.progress.chaptersTotal)
        assertEquals(1, snap.progress.windows)

        // Target at source 1,000,000 falls in window index 244 -> 245 windows from the start.
        snap = chapterStream.advance(244)
        val hit = snap.hits.single()
        assertEquals("first hit published immediately on the window that finds it", 1, snap.hits.size)
        assertEquals(245, snap.progress.windows)
        assertEquals(1_003_520L, snap.progress.charsScanned)
        assertEquals(1_003_520f / 2_000_002f, snap.progress.fraction, 1e-6f)
        assertEquals("bookA", hit.bookId)
        assertEquals("r1", hit.revisionId)
        assertEquals("big", hit.chapterId)
        assertEquals(1L, hit.searchId)
        assertEquals("目标", hit.query)
        assertEquals(0L, hit.chapterStartUtf16)
        assertEquals(2_000_002L, hit.chapterEndExclusive)
        assertEquals(1_000_000L, hit.startUtf16)
        assertEquals(1_000_002L, hit.endExclusive)
        assertEquals(0, hit.ordinal)
        assertEquals(1, snap.progress.matchesFound)
        assertEquals(0, snap.pendingHits)
        assertEquals(245, catalog1.reads("bookA", "r1", "big"))

        val readsAtCancel = catalog1.reads("bookA", "r1", "big")
        chapterStream.cancel()
        snap = chapterStream.snapshot()
        assertEquals(SearchStreamStage.CANCELLED, snap.stage)
        assertTrue(snap.cancelled)
        assertFalse(snap.complete)
        assertEquals(1, snap.hits.size)
        snap = chapterStream.advance(100)
        assertEquals("cancelled stream performs no further window reads", readsAtCancel, catalog1.reads("bookA", "r1", "big"))
        assertTrue("late advance after cancel is blocked", snap.lateAdvancesBlocked >= 1)
        assertEquals(SearchStreamStage.CANCELLED, snap.stage)
        assertEquals(1, snap.hits.size)
        assertEquals(1_003_520L, snap.progress.charsScanned)

        // ---- 2. Whole book: first hit immediate, later hits in a batch of 2, cap 3 truncates.
        val gate2 = FakeGate(listOf(bookC)).apply { switchTo("bookC", "r1") }
        val catalog2 = FakeCatalog()
        // One hit per 4-char window at 0, 4, 8 so the batching steps are deterministic.
        catalog2.addBook(bookC, listOf("c1" to "目标甲甲".repeat(4) + "目标", "c2" to "尾目标"))
        val bookStream = SearchResultStream(
            searchId = 2L, scope = SearchScopeQ03.BOOK, query = "目标",
            gate = gate2, catalog = catalog2, windowChars = 4, maxResults = 3, batchSize = 2,
        )
        snap = bookStream.advance(1)
        assertEquals(1, snap.hits.size)
        assertEquals(0L, snap.hits[0].startUtf16)
        assertEquals(0, snap.pendingHits)
        assertEquals(4L, snap.progress.charsScanned)
        snap = bookStream.advance(1)
        assertEquals("second hit waits for the batch", 1, snap.hits.size)
        assertEquals(1, snap.pendingHits)
        assertEquals(8L, snap.progress.charsScanned)
        snap = bookStream.advance(1)
        assertEquals("batch of two published together, capped at maxResults", 3, snap.hits.size)
        assertEquals(listOf(0L, 4L, 8L), snap.hits.map { it.startUtf16 })
        assertEquals(listOf(0, 1, 2), snap.hits.map { it.ordinal })
        assertEquals(listOf("c1", "c1", "c1"), snap.hits.map { it.chapterId })
        assertEquals(0, snap.pendingHits)
        assertTrue(snap.truncated)
        assertEquals(SearchStreamStage.COMPLETE, snap.stage)
        assertTrue(snap.complete)
        assertEquals(12L, snap.progress.charsScanned)
        assertEquals(21L, snap.progress.totalChars)
        assertEquals(12f / 21f, snap.progress.fraction, 1e-6f)
        assertEquals(3, snap.progress.matchesFound)
        assertEquals("c1 is only partially scanned at the cap", 0, snap.progress.chaptersScanned)
        assertEquals(2, snap.progress.chaptersTotal)
        assertEquals("no more reads after maxResults", 3, catalog2.reads("bookC", "r1", "c1"))

        val noMatch = SearchResultStream(
            searchId = 3L, scope = SearchScopeQ03.BOOK, query = "不存在",
            gate = gate2, catalog = catalog2, windowChars = 16, maxResults = 10, batchSize = 2,
        )
        snap = noMatch.advance(Int.MAX_VALUE)
        assertTrue(snap.hits.isEmpty())
        assertEquals(SearchStreamStage.COMPLETE, snap.stage)
        assertTrue(snap.complete)
        assertFalse(snap.truncated)
        assertEquals(21L, snap.progress.charsScanned)
        assertEquals(21L, snap.progress.totalChars)
        assertEquals(1f, snap.progress.fraction, 1e-6f)
        assertEquals(0, snap.pendingHits)
        assertEquals(2, snap.progress.chaptersScanned)

        // ---- 3. Cross-book scope: visible books in shelf order, then hidden group/lock changes
        //         invalidate late results.
        val gate3 = FakeGate(listOf(bookA, bookB)).apply { switchTo(null, null) }
        val catalog3 = FakeCatalog()
        catalog3.addBook(bookA, listOf("a1" to "目标甲"))
        catalog3.addBook(bookB, listOf("b1" to "乙目标"))
        val libraryStream = SearchResultStream(
            searchId = 4L, scope = SearchScopeQ03.LIBRARY, query = "目标",
            gate = gate3, catalog = catalog3, windowChars = 16, maxResults = 10, batchSize = 8,
        )
        snap = libraryStream.advance(Int.MAX_VALUE)
        assertEquals(listOf("bookA", "bookB"), snap.hits.map { it.bookId })
        assertEquals(listOf("r1", "r1"), snap.hits.map { it.revisionId })
        assertEquals("each hit's UTF-16 offset is relative to its own book", listOf(0L, 1L), snap.hits.map { it.startUtf16 })
        assertEquals(listOf(0, 1), snap.hits.map { it.ordinal })
        assertEquals(SearchStreamStage.COMPLETE, snap.stage)
        assertEquals(2L, snap.hits[0].endExclusive)
        assertEquals(1L, snap.hits[1].startUtf16)
        val libraryHits = snap.hits

        gate3.hide("private")
        val hiddenStream = SearchResultStream(
            searchId = 5L, scope = SearchScopeQ03.LIBRARY, query = "目标",
            gate = gate3, catalog = catalog3, windowChars = 16, maxResults = 10, batchSize = 8,
        )
        snap = hiddenStream.advance(Int.MAX_VALUE)
        assertEquals(listOf("bookA"), snap.hits.map { it.bookId })
        assertEquals(SearchStreamStage.COMPLETE, snap.stage)

        gate3.lock()
        val lockedBookStream = SearchResultStream(
            searchId = 6L, scope = SearchScopeQ03.LIBRARY, query = "目标",
            gate = gate3, catalog = catalog3, windowChars = 16, maxResults = 10, batchSize = 8,
        )
        snap = lockedBookStream.advance(5)
        assertTrue(snap.hits.isEmpty())
        assertEquals(SearchStreamStage.INVALIDATED, snap.stage)
        assertEquals(SearchInvalidReason.LOCKED, snap.invalidReason)
        assertFalse(snap.complete)

        // ---- 4. A 2M chapter is edited/re-versioned mid-scan: already-published old-revision
        //         hits are withdrawn, no further window is read, and a new stream binds r2.
        val gate4 = FakeGate(listOf(bookA)).apply { switchTo("bookA", "r1") }
        val catalog4 = FakeCatalog()
        catalog4.addBook(bookA, listOf("big" to bigChapter("目标"), "c2" to "尾目标"))
        val editedStream = SearchResultStream(
            searchId = 7L, scope = SearchScopeQ03.BOOK, query = "目标",
            gate = gate4, catalog = catalog4, windowChars = 4096, maxResults = 50, batchSize = 4,
        )
        snap = editedStream.advance(245)
        assertEquals(1, snap.hits.size)
        val readsBeforeRevision = catalog4.reads("bookA", "r1", "big")
        val revision2 = bookA.copy(revisionId = "r2")
        catalog4.addBook(revision2, listOf("big" to "改词后的新章目标", "c2" to "尾目标"))
        gate4.changeRevision("bookA", "r2")
        assertEquals("revision publish does not change shelf generation", 0L, gate4.generation())
        snap = editedStream.advance(1)
        assertEquals(SearchStreamStage.INVALIDATED, snap.stage)
        assertEquals(SearchInvalidReason.REVISION_CHANGED, snap.invalidReason)
        assertTrue("old-revision hits withdrawn", snap.hits.isEmpty())
        assertEquals(0, snap.pendingHits)
        assertEquals(readsBeforeRevision, catalog4.reads("bookA", "r1", "big"))
        assertTrue(snap.lateAdvancesBlocked == 0)
        gate4.switchTo("bookA", "r2")
        val afterRevision = SearchResultStream(
            searchId = 8L, scope = SearchScopeQ03.BOOK, query = "目标",
            gate = gate4, catalog = catalog4, windowChars = 4096, maxResults = 50, batchSize = 4,
        )
        snap = afterRevision.advance(Int.MAX_VALUE)
        assertEquals(listOf("r2", "r2"), snap.hits.map { it.revisionId })
        assertEquals(listOf(6L, 10L), snap.hits.map { it.startUtf16 })
        assertEquals(SearchStreamStage.COMPLETE, snap.stage)

        // ---- 5. Switching the open book invalidates an in-flight current-book search without reads.
        val gate5 = FakeGate(listOf(bookA, bookB)).apply { switchTo("bookA", "r1") }
        val catalog5 = FakeCatalog()
        catalog5.addBook(bookA, listOf("big" to bigChapter("目标")))
        catalog5.addBook(bookB, listOf("b1" to "乙书目标"))
        val switchStream = SearchResultStream(
            searchId = 9L, scope = SearchScopeQ03.CHAPTER, query = "目标",
            gate = gate5, catalog = catalog5, currentChapterId = "big",
            windowChars = 4096, maxResults = 50, batchSize = 4,
        )
        snap = switchStream.advance(1)
        assertEquals(1, catalog5.reads("bookA", "r1", "big"))
        gate5.switchTo("bookB", "r1")
        snap = switchStream.advance(10)
        assertEquals(SearchStreamStage.INVALIDATED, snap.stage)
        assertEquals(SearchInvalidReason.BOOK_SWITCHED, snap.invalidReason)
        assertTrue(snap.hits.isEmpty())
        assertEquals(1, catalog5.reads("bookA", "r1", "big"))
        val switchedNewStream = SearchResultStream(
            searchId = 10L, scope = SearchScopeQ03.CHAPTER, query = "目标",
            gate = gate5, catalog = catalog5, currentChapterId = "b1",
            windowChars = 4096, maxResults = 50, batchSize = 4,
        )
        snap = switchedNewStream.advance(Int.MAX_VALUE)
        assertEquals(listOf("bookB"), snap.hits.map { it.bookId })
        assertEquals(2L, snap.hits.single().startUtf16)

        val missingBook = SearchResultStream(
            searchId = 11L, scope = SearchScopeQ03.BOOK, query = "目标",
            gate = gate5, catalog = catalog5, currentBookId = "missing", currentRevisionId = "r1",
            windowChars = 16,
        )
        snap = missingBook.advance(1)
        assertEquals(SearchStreamStage.INVALIDATED, snap.stage)
        assertEquals(SearchInvalidReason.BOOK_NOT_VISIBLE, snap.invalidReason)
        assertTrue(snap.hits.isEmpty())

        // ---- 6. Opening hits and going back reuse N04's source-offset jump history.
        val jumper = SearchHitJumper()
        val origin = ReaderJumpTarget(chapterIndex = 0, charOffset = 5, globalOffset = 777L, chapterTitle = "起点")
        val first = jumper.open(libraryHits[0], origin, chapterIndex = 0)
        assertEquals(0L, first.globalOffset)
        assertEquals("clicking a hit records exactly one history entry", 1, jumper.size())
        val second = jumper.open(libraryHits[1], first, chapterIndex = 1)
        assertEquals(1L, second.globalOffset)
        assertEquals("second open appends", 2, jumper.size())
        assertEquals(first.globalOffset, jumper.back { it }?.globalOffset)
        assertEquals(origin.globalOffset, jumper.back { it }?.globalOffset)
        assertNull(jumper.back { it })
        assertEquals(0, jumper.size())

        println(
            "[Q03] chapterChars=${chapterStream.snapshot().progress.charsScanned} " +
                "cancelReads=${catalog1.reads("bookA", "r1", "big")} batchHits=${snap.hits.size} " +
                "libraryOrder=${libraryHits.map { it.bookId }} hiddenBooks=${hiddenStream.snapshot().hits.map { it.bookId }} " +
                "revision=${editedStream.snapshot().invalidReason} bookSwitch=${switchStream.snapshot().invalidReason} " +
                "historyAfterBack=${jumper.size()}",
        )
    }

}
