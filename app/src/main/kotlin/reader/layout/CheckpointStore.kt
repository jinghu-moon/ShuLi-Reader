package reader.layout

import kotlin.math.abs

/** Trial budgets from 06 §5.3 (all defaults are the specification values). */
data class CheckpointStoreLimits(
    val checkpointInterval: Int = 16,
    val maxEntryBytes: Int = 1024,
    val perBookBytes: Long = 4L * 1024 * 1024,
    val globalBytes: Long = 32L * 1024 * 1024,
    /** Index/key bookkeeping charged in addition to the serialized checkpoint bytes. */
    val indexOverheadBytes: Int = 64,
    val hotRadiusPages: Int = 128,
)

sealed class CheckpointPutResult {
    data class Stored(val costBytes: Int, val evicted: Int) : CheckpointPutResult()
    /** The state does not fit 1 KiB; it is skipped and the previous safe point is returned. */
    data class OversizeSkipped(val encodedBytes: Int, val fallbackPage: Int?) : CheckpointPutResult()
    data class Rejected(val reason: String, val evicted: Int) : CheckpointPutResult()
}

sealed class CheckpointGetResult {
    data class Hit(val checkpoint: PageCheckpoint, val costBytes: Int) : CheckpointGetResult()
    data object Miss : CheckpointGetResult()
    /** Badly encoded/truncated entry removed; replay from the earlier safe page or chapter start (-1). */
    data class Corrupt(val reason: String, val chapterId: String, val replayFromPage: Int) : CheckpointGetResult()
    /** Wrong version/layout key: all points of the new key must start from chapter start (-1). */
    data class Stale(val reason: String, val chapterId: String, val replayFromPage: Int) : CheckpointGetResult()
}

data class CheckpointStoreStats(
    val entries: Int,
    val totalBytes: Long,
    val perBookBytes: Map<String, Long>,
    val largestEncodedBytes: Int,
    val hits: Long,
    val misses: Long,
    val stale: Long,
    val corrupt: Long,
    val oversized: Long,
    val evictions: Long,
    val replayLines: Long,
) {
    val hitRate: Double
        get() {
            val total = hits + misses + stale + corrupt
            return if (total <= 0L) 0.0 else hits.toDouble() / total.toDouble()
        }
}

/**
 * P05 bounded checkpoint store (06 §5.3): per-entry <=1 KiB, per book 4 MiB, global 32 MiB,
 * charged on serialized bytes + index overhead. Oversized states are never truncated; they are
 * skipped with the previous safe page as fallback. Remote points are thinned by a retention
 * interval that doubles as the distance from the current page grows (16/32/64/128/256/512), while
 * chapter tails and hot points are preferred. Corrupt or wrong-key entries are removed and
 * report whether to replay from an earlier checkpoint or the chapter start (-1).
 */
class CheckpointStore(
    val limits: CheckpointStoreLimits = CheckpointStoreLimits(),
) {
    private data class EntryId(val bookId: String, val chapterId: String, val pageIndex: Int)

    private data class Entry(
        val id: EntryId,
        val checkpoint: PageCheckpoint,
        var encoded: String,
        var encodedBytes: Int,
        var costBytes: Int,
        val isChapterTail: Boolean,
        var accessSeq: Long,
    )

    private val entries = HashMap<EntryId, Entry>()
    private val bookBytes = HashMap<String, Long>()
    private var currentPageByBook = HashMap<String, Int>()
    private var totalBytes = 0L
    private var accessSeq = 0L
    private var largestEncodedBytes = 0

    private var hits = 0L
    private var misses = 0L
    private var stale = 0L
    private var corrupt = 0L
    private var oversized = 0L
    private var evictions = 0L
    private var replayLines = 0L
    /** Books that have once exceeded their budget: further remote points must obey the spacing. */
    private val thinnedBooks = HashSet<String>()

    fun shouldCheckpoint(pageIndex: Int, currentPage: Int, isChapterTail: Boolean = false): Boolean {
        if (isChapterTail) return true
        if (pageIndex < 0) return false
        return pageIndex % retentionInterval(abs(pageIndex - currentPage)) == 0
    }

    /** Remote retention spacing doubles with distance from the reader's current page. */
    fun retentionInterval(distancePages: Int): Int {
        val base = limits.checkpointInterval
        val r = limits.hotRadiusPages
        val d = abs(distancePages)
        return when {
            d <= r -> base
            d <= r * 4 -> base * 2
            d <= r * 16 -> base * 4
            d <= r * 64 -> base * 8
            d <= r * 256 -> base * 16
            else -> base * 32
        }
    }

    fun put(
        bookId: String,
        checkpoint: PageCheckpoint,
        isChapterTail: Boolean = false,
        currentPage: Int = checkpoint.pageIndex,
    ): CheckpointPutResult {
        require(bookId.isNotBlank()) { "bookId must not be blank" }
        currentPageByBook[bookId] = currentPage
        val encoded = try {
            CheckpointCodec.encode(checkpoint)
        } catch (e: RuntimeException) {
            return CheckpointPutResult.Rejected("cannot encode checkpoint: ${e.message}", 0)
        }
        val encodedBytes = encoded.toByteArray(Charsets.UTF_8).size
        if (encodedBytes > largestEncodedBytes) largestEncodedBytes = encodedBytes
        if (encodedBytes > limits.maxEntryBytes) {
            oversized++
            val fallback = findPredecessor(
                bookId, checkpoint.key, checkpoint.chapterId, checkpoint.pageIndex,
            )
            return CheckpointPutResult.OversizeSkipped(encodedBytes, fallback)
        }
        val cost = encodedBytes + limits.indexOverheadBytes
        val id = EntryId(bookId, checkpoint.chapterId, checkpoint.pageIndex)
        var evictedNow = 0
        val existing = entries[id]
        if (existing == null && !isChapterTail && bookId in thinnedBooks) {
            val interval = retentionInterval(abs(checkpoint.pageIndex - currentPage))
            if (checkpoint.pageIndex % interval != 0) {
                return CheckpointPutResult.Rejected("remote point outside retention interval $interval", 0)
            }
        }
        if (existing != null) {
            removeEntry(existing)
        }
        val entry = Entry(
            id = id,
            checkpoint = checkpoint,
            encoded = encoded,
            encodedBytes = encodedBytes,
            costBytes = cost,
            isChapterTail = isChapterTail,
            accessSeq = ++accessSeq,
        )
        entries[id] = entry
        addBytes(bookId, cost.toLong())
        // Per-book budget: first thin all out-of-spacing remote non-tail points, then far
        // non-tail aligned points, then tails (only if still necessary).
        val bookEvicted = enforceBudget(bookId, newEntryId = id)
        evictedNow += bookEvicted
        if (bookEvicted > 0) thinnedBooks.add(bookId)
        // Global budget across books, preferring other (non-active) books and remote points.
        evictedNow += enforceGlobalBudget(newEntryId = id, activeBookId = bookId)
        evictions += evictedNow.toLong()
        if (!entries.containsKey(id)) {
            return CheckpointPutResult.Rejected("budget rejected the new checkpoint", evictedNow)
        }
        return CheckpointPutResult.Stored(cost, evictedNow)
    }

    fun get(
        bookId: String,
        key: ReplayLayoutKey,
        chapterId: String,
        pageIndex: Int,
    ): CheckpointGetResult {
        val id = EntryId(bookId, chapterId, pageIndex)
        val entry = entries[id]
        if (entry == null) {
            misses++
            return CheckpointGetResult.Miss
        }
        if (entry.checkpoint.key != key || entry.checkpoint.version != CheckpointCodec.FORMAT_VERSION) {
            stale++
            removeEntry(entry)
            return CheckpointGetResult.Stale("layout key or checkpoint version changed", chapterId, -1)
        }
        val decoded = try {
            CheckpointCodec.decode(entry.encoded)
        } catch (e: RuntimeException) {
            corrupt++
            removeEntry(entry)
            val fallback = findPredecessor(bookId, key, chapterId, pageIndex)
            return CheckpointGetResult.Corrupt(
                "checkpoint could not be decoded: ${e.message}", chapterId, fallback ?: -1,
            )
        }
        if (decoded != entry.checkpoint || decoded.version != CheckpointCodec.FORMAT_VERSION) {
            corrupt++
            removeEntry(entry)
            val fallback = findPredecessor(bookId, key, chapterId, pageIndex)
            return CheckpointGetResult.Corrupt(
                "decoded checkpoint does not match the stored index", chapterId, fallback ?: -1,
            )
        }
        hits++
        entry.accessSeq = ++accessSeq
        return CheckpointGetResult.Hit(decoded, entry.costBytes)
    }

    /** Test/diagnostic hook: replace the stored bytes with raw data to simulate a torn shard. */
    fun injectCorrupt(bookId: String, chapterId: String, pageIndex: Int, raw: String) {
        val entry = entries[EntryId(bookId, chapterId, pageIndex)] ?: return
        val newBytes = raw.toByteArray(Charsets.UTF_8).size
        val newCost = newBytes + limits.indexOverheadBytes
        addBytes(bookId, (newCost - entry.costBytes).toLong())
        entry.encoded = raw
        entry.encodedBytes = newBytes
        entry.costBytes = newCost
    }

    fun storedPages(bookId: String, chapterId: String): List<Int> =
        entries.values
            .filter { it.id.bookId == bookId && it.id.chapterId == chapterId }
            .map { it.id.pageIndex }
            .sorted()

    fun bytesForBook(bookId: String): Long = bookBytes[bookId] ?: 0L

    fun recordReplayLines(lines: Long) {
        if (lines > 0) replayLines += lines
    }

    fun evictBook(bookId: String): Int {
        val victims = entries.values.filter { it.id.bookId == bookId }
        for (v in victims) removeEntry(v)
        evictions += victims.size.toLong()
        return victims.size
    }

    fun clear() {
        entries.clear()
        bookBytes.clear()
        currentPageByBook.clear()
        thinnedBooks.clear()
        totalBytes = 0L
    }

    fun stats(): CheckpointStoreStats = CheckpointStoreStats(
        entries = entries.size,
        totalBytes = totalBytes,
        perBookBytes = bookBytes.toMap(),
        largestEncodedBytes = largestEncodedBytes,
        hits = hits,
        misses = misses,
        stale = stale,
        corrupt = corrupt,
        oversized = oversized,
        evictions = evictions,
        replayLines = replayLines,
    )

    /** Earlier valid checkpoint in the same chapter/layout, or null (replay from chapter start). */
    private fun findPredecessor(
        bookId: String,
        key: ReplayLayoutKey,
        chapterId: String,
        beforePage: Int,
    ): Int? {
        val candidates = entries.values
            .filter {
                it.id.bookId == bookId && it.id.chapterId == chapterId &&
                    it.id.pageIndex < beforePage && it.checkpoint.key == key
            }
            .sortedByDescending { it.id.pageIndex }
        for (c in candidates) {
            try {
                val decoded = CheckpointCodec.decode(c.encoded)
                if (decoded == c.checkpoint && decoded.key == key &&
                    decoded.version == CheckpointCodec.FORMAT_VERSION
                ) {
                    return c.id.pageIndex
                }
            } catch (_: RuntimeException) {
                // Skip another broken point while searching for a safe predecessor.
            }
        }
        return null
    }

    private fun enforceBudget(bookId: String, newEntryId: EntryId): Int {
        var evicted = 0
        val current = currentPageByBook[bookId] ?: 0
        if ((bookBytes[bookId] ?: 0L) <= limits.perBookBytes) return 0
        // Phase 1: thin every remote non-tail point that is out of its retention spacing.
        val misaligned = entries.values
            .filter {
                it.id.bookId == bookId && !it.isChapterTail &&
                    it.id.pageIndex % retentionInterval(abs(it.id.pageIndex - current)) != 0
            }
        for (v in misaligned) {
            removeEntry(v)
            evicted++
        }
        // Phase 2: farthest non-tail aligned entries (excluding the just-stored point when possible).
        // Leave a small headroom batch so consecutive puts do not rescan the whole book.
        val entryCost = (entries[newEntryId]?.costBytes ?: (limits.maxEntryBytes + limits.indexOverheadBytes)).toLong()
        val target = limits.perBookBytes - minOf(entryCost * 32L, limits.perBookBytes / 2L)
        while ((bookBytes[bookId] ?: 0L) > target) {
            val victim = entries.values
                .filter { it.id.bookId == bookId && !it.isChapterTail && it.id != newEntryId }
                .maxWithOrNull(
                    compareBy<Entry> { abs(it.id.pageIndex - current) }
                        .thenBy { -it.accessSeq },
                )
                ?: entries.values
                    .filter { it.id.bookId == bookId && it.id != newEntryId }
                    .maxWithOrNull(
                        compareBy<Entry> { abs(it.id.pageIndex - current) }
                            .thenBy { -it.accessSeq },
                    )
            if (victim == null) break
            removeEntry(victim)
            evicted++
        }
        return evicted
    }

    private fun enforceGlobalBudget(newEntryId: EntryId, activeBookId: String): Int {
        var evicted = 0
        val entryCost = (entries[newEntryId]?.costBytes ?: (limits.maxEntryBytes + limits.indexOverheadBytes)).toLong()
        val target = limits.globalBytes - minOf(entryCost * 32L, limits.globalBytes / 4L)
        fun distance(e: Entry): Int {
            val current = currentPageByBook[e.id.bookId] ?: 0
            return abs(e.id.pageIndex - current)
        }
        // Prefer freeing space in the fullest non-active book, then choose a single victim in
        // one scan: non-tail first, out-of-spacing first, farthest first, oldest first.
        while (totalBytes > target) {
            var book = bookBytes.entries
                .filter { it.value > 0 && it.key != activeBookId }
                .maxByOrNull { it.value }?.key
            if (book == null) {
                book = bookBytes.entries.filter { it.value > 0 }.maxByOrNull { it.value }?.key
            }
            if (book == null) break
            val chosenBook = book
            val other = entries.values.filter { it.id.bookId == chosenBook && it.id != newEntryId }
            val victimPool = other.ifEmpty { entries.values.filter { it.id.bookId == chosenBook } }
            if (victimPool.isEmpty()) break
            val victim = victimPool.maxWithOrNull(
                compareBy<Entry> { if (it.isChapterTail) 0 else 1 }
                    .thenBy {
                        val current = currentPageByBook[it.id.bookId] ?: 0
                        if (it.id.pageIndex % retentionInterval(abs(it.id.pageIndex - current)) == 0) 0 else 1
                    }
                    .thenBy { distance(it) }
                    .thenBy { -it.accessSeq },
            ) ?: break
            removeEntry(victim)
            evicted++
        }
        return evicted
    }

    private fun addBytes(bookId: String, delta: Long) {
        totalBytes += delta
        bookBytes[bookId] = (bookBytes[bookId] ?: 0L) + delta
    }

    private fun removeEntry(entry: Entry) {
        if (entries.remove(entry.id) == null) return
        addBytes(entry.id.bookId, -entry.costBytes.toLong())
    }
}
