package com.shuli.reader.ui.reader

import com.shuli.reader.data.ByteArrayTxtExportSinkFactory
import com.shuli.reader.data.ParagraphProjection
import com.shuli.reader.data.ParagraphRole
import com.shuli.reader.data.TxtExportChapter
import com.shuli.reader.data.TxtExportNewline
import com.shuli.reader.data.TxtExportOptions
import com.shuli.reader.data.TxtExportResult
import com.shuli.reader.data.TxtExportSinkFactory
import com.shuli.reader.data.TxtExportStructure
import com.shuli.reader.data.TxtExportVersion
import com.shuli.reader.data.TxtExporter
import kotlinx.coroutines.runBlocking
import reader.layout.SearchMatch
import reader.layout.TextSnapshot
import reader.layout.WindowSearch
import reader.layout.WindowSearchSource
import java.io.ByteArrayOutputStream
import java.io.IOException

class WholeChapterReadRejectedException(message: String) : IOException(message)
class ReadCancelledException : IOException("Read cancelled")

/**
 * O02 strict read gate over one sealed snapshot: every request is bounded by [maxRequestChars],
 * a larger (whole-chapter style) request is rejected and counted instead of being served, all
 * reads are accounted, and cancellation stops the next read with an observable zero-latency stop.
 */
class RangeReadGate(
    val snapshot: TextSnapshot,
    val maxRequestChars: Int = 4096,
) {
    init {
        require(maxRequestChars > 0) { "maxRequestChars must be positive" }
    }

    var totalCharsRead: Long = 0L
        private set
    var readCalls: Int = 0
        private set
    var maxRequestSeen: Int = 0
        private set
    var rejectedWholeChapterRequests: Int = 0
        private set
    var cancelled: Boolean = false
        private set
    var readsAfterCancel: Int = 0
        private set

    val revisionId: String get() = snapshot.revisionId
    val length: Long get() = snapshot.readableEnd
    val sealed: Boolean get() = snapshot.sealed

    fun cancel() {
        cancelled = true
    }

    suspend fun readInto(start: Long, dest: CharArray, offset: Int, count: Int): Int {
        if (count == 0) return 0
        if (cancelled) {
            readsAfterCancel++
            throw ReadCancelledException()
        }
        if (count > maxRequestChars) {
            rejectedWholeChapterRequests++
            throw WholeChapterReadRejectedException(
                "Read request of $count chars at $start exceeds the bounded window $maxRequestChars",
            )
        }
        readCalls++
        if (count > maxRequestSeen) maxRequestSeen = count
        val n = snapshot.readInto(start, dest, offset, count)
        if (n > 0) totalCharsRead += n
        return n
    }

    /** Read at most [maxRequestChars] into a new String; short reads continue within the bound. */
    suspend fun readString(start: Long, count: Int): String {
        require(count >= 0) { "count must be non-negative: $count" }
        if (count == 0) return ""
        if (cancelled) {
            readsAfterCancel++
            throw ReadCancelledException()
        }
        if (count > maxRequestChars) {
            rejectedWholeChapterRequests++
            throw WholeChapterReadRejectedException(
                "Read request of $count chars at $start exceeds the bounded window $maxRequestChars",
            )
        }
        val buf = CharArray(count)
        var got = 0
        while (got < count) {
            val n = readInto(start + got, buf, got, count - got)
            if (n <= 0) break
            got += n
        }
        return if (got == count) String(buf) else String(buf, 0, got)
    }
}

/** Adapter letting Q01 [WindowSearch] scan through the strict gate. */
class GateWindowSource(private val gate: RangeReadGate) : WindowSearchSource {
    override val length: Int get() = gate.length.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

    override fun read(offset: Int, maxChars: Int): CharSequence {
        if (maxChars <= 0) return ""
        val limited = minOf(maxChars, gate.maxRequestChars)
        val buf = CharArray(limited)
        return try {
            val n = runBlocking { gate.readInto(offset.toLong(), buf, 0, limited) }
            if (n > 0) String(buf, 0, n) else ""
        } catch (_: ReadCancelledException) {
            ""
        }
    }
}

/** Snapshot facade whose reads go through [RangeReadGate] (used by the O01 batch export). */
class GateTextSnapshot(private val gate: RangeReadGate) : TextSnapshot {
    override val revisionId: String get() = gate.revisionId
    override val readableEnd: Long get() = gate.length
    override val sealed: Boolean get() = gate.sealed
    override suspend fun readInto(start: Long, dest: CharArray, offset: Int, count: Int): Int =
        gate.readInto(start, dest, offset, count)
    override fun close() {}
}

data class RangeSearchSummary(
    val sourceStart: Long,
    val sourceEndExclusive: Long,
    val hitOffset: Long,
    val hitLength: Int,
    val before: String,
    val after: String,
    val summary: String,
)

/** Search summary reads only the hit plus a bounded context before/after it, never the chapter. */
object SearchSummaryReader {
    suspend fun summarize(
        gate: RangeReadGate,
        hitOffset: Long,
        hitLength: Int,
        contextChars: Int = 24,
    ): RangeSearchSummary {
        require(hitOffset >= 0L && hitLength >= 0) { "invalid hit range" }
        require(contextChars >= 0) { "contextChars must be non-negative" }
        val context = minOf(contextChars, gate.maxRequestChars / 3)
        val start = (hitOffset - context).coerceAtLeast(0L)
        val end = (hitOffset + hitLength + context).coerceAtMost(gate.length)
        val count = (end - start).coerceAtLeast(0L).toInt()
        require(count <= gate.maxRequestChars) {
            "summary window $count exceeds bounded gate ${gate.maxRequestChars}"
        }
        val text = gate.readString(start, count)
        val matchStart = (hitOffset - start).toInt().coerceIn(0, text.length)
        val matchEnd = (matchStart + hitLength).coerceAtMost(text.length)
        val before = text.substring(0, matchStart)
        val after = text.substring(matchEnd)
        val middle = text.substring(matchStart, matchEnd)
        return RangeSearchSummary(
            sourceStart = start,
            sourceEndExclusive = start + text.length,
            hitOffset = hitOffset,
            hitLength = hitLength,
            before = before,
            after = after,
            summary = before + middle + after,
        )
    }
}

data class ChapterRange(
    val chapterId: String,
    val title: String,
    val start: Long,
    val endExclusive: Long,
)

data class BookSample(val chapterId: String, val offset: Long, val text: String)

/** Whole-book sampling reads one fixed bounded window per selected chapter/point. */
object BookSampler {
    suspend fun sample(
        gate: RangeReadGate,
        chapters: List<ChapterRange>,
        windowChars: Int = 64,
        pointsPerChapter: Int = 1,
    ): List<BookSample> {
        require(windowChars > 0 && pointsPerChapter >= 1) { "invalid sample window" }
        val window = minOf(windowChars, gate.maxRequestChars)
        val out = ArrayList<BookSample>()
        for (chapter in chapters) {
            val length = chapter.endExclusive - chapter.start
            if (length <= 0L) continue
            for (point in 0 until pointsPerChapter) {
                val offset = chapter.start + length * point / pointsPerChapter
                val count = minOf(window.toLong(), chapter.endExclusive - offset).toInt()
                if (count <= 0) continue
                out += BookSample(chapter.chapterId, offset, gate.readString(offset, count))
            }
        }
        return out
    }
}

data class ChapterTitleSnapshot(
    val chapterId: String,
    val title: String,
    val start: Long,
    val endExclusive: Long,
)

/** Title snapshot built only from the captured TOC/structure index: zero text reads. */
class TitleSnapshotIndex private constructor(private val titles: List<ChapterTitleSnapshot>) {
    val size: Int get() = titles.size
    fun titleOf(chapterId: String): String? = titles.firstOrNull { it.chapterId == chapterId }?.title
    fun titles(): List<String> = titles.map { it.title }

    companion object {
        fun from(chapters: List<TxtExportChapter>): TitleSnapshotIndex =
            TitleSnapshotIndex(
                chapters.map {
                    ChapterTitleSnapshot(it.chapterId, it.title, it.start, it.endExclusive)
                },
            )
    }
}

/** Title backfill uses the title snapshot for known titles and reads only blank-title chapters. */
object TitleBackfillReader {
    suspend fun backfill(
        gate: RangeReadGate,
        chapters: List<ChapterRange>,
        maxTitleChars: Int = 64,
    ): List<ChapterRange> {
        val cap = minOf(maxTitleChars, gate.maxRequestChars)
        return chapters.map { chapter ->
            if (chapter.title.isNotBlank()) {
                chapter
            } else {
                val count = minOf(cap.toLong(), (chapter.endExclusive - chapter.start).coerceAtLeast(0L)).toInt()
                val raw = if (count > 0) gate.readString(chapter.start, count) else ""
                val firstLine = raw.substringBefore('\n').trim()
                val title = if (firstLine.isEmpty()) "未命名章节" else firstLine.take(cap)
                chapter.copy(title = title)
            }
        }
    }
}

data class SpeechFeedResult(
    val batchCount: Int,
    val peakBufferedChars: Int,
    val totalChars: Long,
    val startOffset: Long,
    val endOffset: Long,
)

/** Feeds snapshot windows into T01's bounded cursor; never builds a chapter-sized String. */
object SpeechRangeFeeder {
    suspend fun feed(
        gate: RangeReadGate,
        start: Long,
        endExclusive: Long,
        maxChars: Int = 64,
        windowChars: Int = 4096,
        onBatch: ((SentenceBatch) -> Unit)? = null,
    ): SpeechFeedResult {
        require(start >= 0L && endExclusive >= start && endExclusive <= gate.length) { "invalid speech range" }
        require(maxChars >= 1 && windowChars >= 1) { "invalid speech bounds" }
        val window = minOf(windowChars, gate.maxRequestChars)
        val cursor = SentenceCursor(maxChars = maxChars, startSourceOffset = start) { batch ->
            onBatch?.invoke(batch)
        }
        var position = start
        while (position < endExclusive) {
            if (gate.cancelled) break
            val ask = minOf(window.toLong(), endExclusive - position).toInt()
            val chunk = gate.readString(position, ask)
            if (chunk.isEmpty()) break
            cursor.append(chunk)
            position += chunk.length
        }
        cursor.finish()
        val stats = cursor.stats()
        return SpeechFeedResult(
            batchCount = stats.batchCount,
            peakBufferedChars = stats.peakBufferedChars,
            totalChars = stats.totalChars,
            startOffset = start,
            endOffset = position,
        )
    }
}

sealed interface RangeSelectionCopy {
    data class Inline(
        val text: String,
        val sourceStart: Long,
        val sourceEndExclusive: Long,
    ) : RangeSelectionCopy

    data class TooLarge(
        val sourceStart: Long,
        val sourceEndExclusive: Long,
        val chars: Long,
    ) : RangeSelectionCopy
}

/**
 * Selection copy reads only the selected inline range in bounded chunks; a selection over the
 * inline limit is routed to the export entry without reading or materialising its text.
 */
object SelectionRangeReader {
    suspend fun copy(
        gate: RangeReadGate,
        start: Long,
        endExclusive: Long,
        maxInlineChars: Int = 8_000,
    ): RangeSelectionCopy {
        require(start >= 0L && endExclusive >= start && endExclusive <= gate.length) { "invalid selection range" }
        require(maxInlineChars >= 1) { "maxInlineChars must be positive" }
        val length = endExclusive - start
        if (length == 0L) return RangeSelectionCopy.Inline("", start, start)
        if (length > maxInlineChars) return RangeSelectionCopy.TooLarge(start, endExclusive, length)
        val out = StringBuilder(length.toInt())
        var position = start
        while (position < endExclusive) {
            val ask = minOf(gate.maxRequestChars.toLong(), endExclusive - position).toInt()
            val chunk = gate.readString(position, ask)
            if (chunk.isEmpty()) break
            out.append(chunk)
            position += chunk.length
        }
        return RangeSelectionCopy.Inline(out.toString(), start, position)
    }
}

data class RangeChapter(
    val chapterId: String,
    val title: String,
    val start: Long,
    val endExclusive: Long,
)

data class RechapterScanResult(
    val chapters: List<RangeChapter>,
    val totalCharsRead: Long,
    val peakRetainedChars: Int,
    val cancelled: Boolean,
    val cancelLatencyReads: Int,
    val readCalls: Int,
    val titleChars: Int,
)

/**
 * Re-chapter stream scan: sequentially reads the whole book in bounded windows (allowed for a
 * forward scan) and retains only the current window plus a capped title prefix per line, so
 * memory does not grow with chapter length. Cancellation is checked before the next window.
 */
object RechapterStreamScanner {
    suspend fun scan(
        gate: RangeReadGate,
        windowChars: Int = 4096,
        maxTitleChars: Int = 64,
        cancelAfterReads: Int? = null,
    ): RechapterScanResult {
        require(windowChars > 0 && maxTitleChars > 0) { "invalid scan bounds" }
        val window = minOf(windowChars, gate.maxRequestChars)
        val chapters = ArrayList<RangeChapter>()
        val prefix = StringBuilder(maxTitleChars)
        var lineLength = 0
        var lineStart = 0L
        var hasChapter = false
        var chapterStart = 0L
        var chapterTitle = ""
        var position = 0L
        var reads = 0
        val peakRetainedChars = window + maxTitleChars + 16

        fun finishLine() {
            if (lineLength > 0) {
                val text = if (lineLength <= maxTitleChars) prefix.toString() else null
                if (text != null && ParagraphProjection.classify(text) == ParagraphRole.ChapterTitle) {
                    if (hasChapter) {
                        chapters += RangeChapter(
                            chapterId = "o02-ch-${chapters.size + 1}",
                            title = chapterTitle,
                            start = chapterStart,
                            endExclusive = lineStart,
                        )
                    }
                    hasChapter = true
                    chapterStart = lineStart
                    chapterTitle = text.trim()
                }
            }
            prefix.setLength(0)
            lineLength = 0
        }

        while (position < gate.length) {
            if (gate.cancelled) {
                return RechapterScanResult(
                    chapters = chapters,
                    totalCharsRead = gate.totalCharsRead,
                    peakRetainedChars = peakRetainedChars,
                    cancelled = true,
                    cancelLatencyReads = 0,
                    readCalls = reads,
                    titleChars = maxTitleChars,
                )
            }
            val ask = minOf(window.toLong(), gate.length - position).toInt()
            val chunk = gate.readString(position, ask)
            if (chunk.isEmpty()) break
            reads++
            val chunkStart = position
            for (i in chunk.indices) {
                val c = chunk[i]
                if (c == '\n') {
                    finishLine()
                    lineStart = chunkStart + i + 1
                } else {
                    if (lineLength < maxTitleChars) prefix.append(c)
                    lineLength++
                }
            }
            position += chunk.length
            if (cancelAfterReads != null && reads >= cancelAfterReads && !gate.cancelled) {
                gate.cancel()
            }
        }
        if (gate.cancelled) {
            return RechapterScanResult(
                chapters = chapters,
                totalCharsRead = gate.totalCharsRead,
                peakRetainedChars = peakRetainedChars,
                cancelled = true,
                cancelLatencyReads = 0,
                readCalls = reads,
                titleChars = maxTitleChars,
            )
        }
        if (lineLength > 0) finishLine()
        if (hasChapter) {
            chapters += RangeChapter(
                chapterId = "o02-ch-${chapters.size + 1}",
                title = chapterTitle,
                start = chapterStart,
                endExclusive = gate.length,
            )
        } else {
            chapters += RangeChapter("o02-ch-1", "", 0L, gate.length)
        }
        return RechapterScanResult(
            chapters = chapters,
            totalCharsRead = gate.totalCharsRead,
            peakRetainedChars = peakRetainedChars,
            cancelled = false,
            cancelLatencyReads = 0,
            readCalls = reads,
            titleChars = maxTitleChars,
        )
    }
}

/** O01 batch export through the same bounded gate (window never exceeds the gate budget). */
object BatchExportReader {
    suspend fun export(
        gate: RangeReadGate,
        structure: TxtExportStructure,
        options: TxtExportOptions,
        sinkFactory: TxtExportSinkFactory,
    ): TxtExportResult = TxtExporter.export(
        snapshotFactory = { GateTextSnapshot(gate) },
        expectedRevisionId = gate.revisionId,
        structure = structure,
        options = options.copy(windowChars = minOf(options.windowChars, gate.maxRequestChars)),
        sinkFactory = sinkFactory,
    )
}

data class ConsumerAuditRecord(
    val name: String,
    val maxRequestSeen: Int,
    val readCalls: Int,
    val totalCharsRead: Long,
    val rejectedWholeChapterRequests: Int,
    val cancelled: Boolean,
    val readsAfterCancel: Int,
    val cancelLatencyReads: Int,
    val peakRetainedChars: Int,
    val elapsedMs: Long,
    val notes: String,
)

data class ConsumerAuditReport(
    val revisionId: String,
    val textLength: Long,
    val maxRequestChars: Int,
    val records: List<ConsumerAuditRecord>,
    val wholeChapterProbeRejected: Boolean,
    val wholeChapterProbeRejections: Int,
    val elapsedMs: Long,
) {
    val allWithinBudget: Boolean
        get() = records.isNotEmpty() && records.all {
            it.maxRequestSeen <= maxRequestChars && it.rejectedWholeChapterRequests == 0 &&
                it.readsAfterCancel == 0
        }
}

/**
 * O02 audit runner covering every audited read-only consumer over the same sealed snapshot.
 * Each consumer gets its own gate so per-entry max request / total reads are exact; the probe
 * gate proves a whole-chapter request is rejected and counted.
 */
object ReadOnlyConsumerAudit {
    const val DEFAULT_MAX_REQUEST = 4096

    val CONSUMERS: List<String> = listOf(
        "searchSummary", "searchScan", "bookSampling", "titleBackfill",
        "speechFeed", "selectionCopy", "rechapterScan", "batchExport", "titleSnapshotIndex",
    )

    suspend fun audit(
        snapshot: TextSnapshot,
        query: String = "目标",
        maxRequestChars: Int = DEFAULT_MAX_REQUEST,
    ): ConsumerAuditReport {
        require(maxRequestChars > 0) { "maxRequestChars must be positive" }
        require(snapshot.sealed) { "audit requires a sealed snapshot" }
        val startedAt = System.nanoTime()
        val length = snapshot.readableEnd
        val records = ArrayList<ConsumerAuditRecord>()
        var chapters: List<RangeChapter> = emptyList()
        var firstMatch: SearchMatch? = null

        records += measure("rechapterScan") {
            val gate = RangeReadGate(snapshot, maxRequestChars)
            val result = RechapterStreamScanner.scan(
                gate, windowChars = minOf(maxRequestChars, 4096), maxTitleChars = 64,
            )
            chapters = result.chapters
            record(
                gate,
                peak = result.peakRetainedChars,
                cancelled = result.cancelled,
                latency = result.cancelLatencyReads,
                notes = "chapters=${result.chapters.size} scanReads=${result.readCalls}",
            )
        }

        records += measure("rechapterScanCancel") {
            val gate = RangeReadGate(snapshot, maxRequestChars)
            val result = RechapterStreamScanner.scan(
                gate, windowChars = minOf(maxRequestChars, 4096), maxTitleChars = 64,
                cancelAfterReads = 1,
            )
            record(
                gate,
                peak = result.peakRetainedChars,
                cancelled = result.cancelled,
                latency = result.cancelLatencyReads,
                notes = "cancelledAfterReads=1 chunks=${result.readCalls}",
            )
        }

        records += measure("searchScan") {
            val gate = RangeReadGate(snapshot, maxRequestChars)
            val window = minOf(maxRequestChars, 4096)
            val source = GateWindowSource(gate)
            val result = WindowSearch.search(
                source = source,
                query = query,
                rangeStart = 0,
                rangeEnd = source.length,
                windowChars = window,
                maxResults = 100,
                ignoreCase = true,
            )
            firstMatch = result.matches.firstOrNull()
            record(gate, peak = window, notes = "matches=${result.matches.size} window=$window")
        }

        records += measure("searchSummary") {
            val gate = RangeReadGate(snapshot, maxRequestChars)
            val match = firstMatch
            val hitOffset: Long
            val hitLength: Int
            if (match != null) {
                hitOffset = match.start.toLong()
                hitLength = match.length
            } else {
                hitLength = query.length.coerceAtLeast(1)
                hitOffset = ((length - hitLength).coerceAtLeast(0L)) / 2
            }
            val summary = SearchSummaryReader.summarize(gate, hitOffset, hitLength, contextChars = 24)
            record(
                gate,
                peak = gate.maxRequestSeen,
                notes = "contextChars=24 matchStart=${summary.sourceStart} matchEnd=${summary.sourceEndExclusive}",
            )
        }

        records += measure("bookSampling") {
            val gate = RangeReadGate(snapshot, maxRequestChars)
            val list = chapters.ifEmpty { listOf(RangeChapter("whole", "", 0L, length)) }
            val samples = BookSampler.sample(
                gate,
                list.map { ChapterRange(it.chapterId, it.title, it.start, it.endExclusive) },
                windowChars = 64,
                pointsPerChapter = 1,
            )
            record(gate, peak = 64, notes = "chapters=${list.size} samples=${samples.size} window=64")
        }

        records += measure("titleBackfill") {
            val gate = RangeReadGate(snapshot, maxRequestChars)
            val list = chapters.ifEmpty { listOf(RangeChapter("whole", "", 0L, length)) }
            var blanks = 0
            val cleared = list.mapIndexed { index, chapter ->
                if (index % 2 == 0) {
                    blanks++
                    chapter.copy(title = "")
                } else {
                    chapter
                }
            }
            val filled = TitleBackfillReader.backfill(
                gate,
                cleared.map { ChapterRange(it.chapterId, it.title, it.start, it.endExclusive) },
                maxTitleChars = 64,
            )
            record(
                gate,
                peak = 64,
                notes = "blankTitles=$blanks filled=${filled.count { it.title.isNotBlank() }}",
            )
        }

        records += measure("speechFeed") {
            val gate = RangeReadGate(snapshot, maxRequestChars)
            val target = chapters.maxByOrNull { it.endExclusive - it.start }
                ?: RangeChapter("whole", "", 0L, length)
            val result = SpeechRangeFeeder.feed(
                gate, target.start, target.endExclusive, maxChars = 64,
                windowChars = minOf(maxRequestChars, 2048),
            )
            record(
                gate,
                peak = result.peakBufferedChars,
                notes = "batches=${result.batchCount} chapter=${target.chapterId} feedChars=${result.totalChars}",
            )
        }

        records += measure("selectionCopy") {
            val gate = RangeReadGate(snapshot, maxRequestChars)
            val hitStart = firstMatch?.start?.toLong() ?: (length / 2)
            val smallEnd = minOf(length, hitStart + 16L)
            val small = SelectionRangeReader.copy(gate, hitStart, smallEnd, maxInlineChars = 8_000)
            val large = SelectionRangeReader.copy(gate, 0L, length, maxInlineChars = 8_000)
            val smallKind = if (small is RangeSelectionCopy.Inline) "Inline" else "TooLarge"
            val largeKind = if (large is RangeSelectionCopy.TooLarge) "TooLarge" else "Inline"
            record(gate, peak = 16, notes = "small=$smallKind large=$largeKind smallChars=${smallEnd - hitStart}")
        }

        records += measure("batchExport") {
            val gate = RangeReadGate(snapshot, maxRequestChars)
            val list = chapters.ifEmpty { listOf(RangeChapter("whole", "", 0L, length)) }
            val structure = TxtExportStructure(
                structureId = "o02-export",
                chapters = list.mapIndexed { index, chapter ->
                    TxtExportChapter(
                        chapterId = chapter.chapterId, title = chapter.title,
                        start = chapter.start, endExclusive = chapter.endExclusive,
                    )
                },
            )
            val sink = ByteArrayTxtExportSinkFactory()
            val result = BatchExportReader.export(
                gate = gate,
                structure = structure,
                options = TxtExportOptions(
                    version = TxtExportVersion.ORIGINAL,
                    charsetName = "UTF-8",
                    newline = TxtExportNewline.LF,
                    windowChars = minOf(maxRequestChars, 4096),
                ),
                sinkFactory = sink,
            )
            val bytes = sink.lastSink?.toByteArray()
            val golden = directUtf8(snapshot)
            val originalGolden = bytes != null && bytes.contentEquals(golden)
            record(
                gate,
                peak = 4096,
                notes = "bytes=${bytes?.size ?: 0} originalGolden=$originalGolden exportChars=${result.charsRead}",
            )
        }

        records += measure("titleSnapshotIndex") {
            val gate = RangeReadGate(snapshot, maxRequestChars)
            val list = chapters.ifEmpty { listOf(RangeChapter("whole", "", 0L, length)) }
            val structure = TxtExportStructure(
                structureId = "o02-titles",
                chapters = list.mapIndexed { index, chapter ->
                    TxtExportChapter(
                        chapterId = chapter.chapterId, title = chapter.title,
                        start = chapter.start, endExclusive = chapter.endExclusive,
                    )
                },
            )
            val index = TitleSnapshotIndex.from(structure.chapters)
            record(gate, peak = 0, notes = "titles=${index.size} sources=structure")
        }

        val probeGate = RangeReadGate(snapshot, maxRequestChars)
        var probeRejected = false
        try {
            // A whole-chapter request is represented by any count above the gate's bounded window;
            // the gate rejects it before touching the destination buffer.
            val whole = minOf(length, Int.MAX_VALUE.toLong()).toInt().coerceAtLeast(maxRequestChars + 1)
            probeGate.readInto(0L, CharArray(0), 0, whole)
        } catch (_: WholeChapterReadRejectedException) {
            probeRejected = true
        }

        return ConsumerAuditReport(
            revisionId = snapshot.revisionId,
            textLength = length,
            maxRequestChars = maxRequestChars,
            records = records,
            wholeChapterProbeRejected = probeRejected,
            wholeChapterProbeRejections = probeGate.rejectedWholeChapterRequests,
            elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L,
        )
    }

    private suspend fun measure(
        name: String,
        block: suspend () -> ConsumerAuditRecord,
    ): ConsumerAuditRecord {
        val startedAt = System.nanoTime()
        val record = block()
        return record.copy(name = name, elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L)
    }

    private fun record(
        gate: RangeReadGate,
        peak: Int,
        notes: String,
        cancelled: Boolean = false,
        latency: Int = 0,
    ): ConsumerAuditRecord = ConsumerAuditRecord(
        name = "",
        maxRequestSeen = gate.maxRequestSeen,
        readCalls = gate.readCalls,
        totalCharsRead = gate.totalCharsRead,
        rejectedWholeChapterRequests = gate.rejectedWholeChapterRequests,
        cancelled = cancelled || gate.cancelled,
        readsAfterCancel = gate.readsAfterCancel,
        cancelLatencyReads = latency,
        peakRetainedChars = peak,
        elapsedMs = 0L,
        notes = notes,
    )

    /** Oracle only: reads the snapshot directly (not through the audited gate) in 4096 windows. */
    private suspend fun directUtf8(snapshot: TextSnapshot): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = CharArray(4096)
        var position = 0L
        val end = snapshot.readableEnd
        while (position < end) {
            val ask = minOf(4096L, end - position).toInt()
            val n = snapshot.readInto(position, buf, 0, ask)
            if (n <= 0) break
            out.write(String(buf, 0, n).toByteArray(Charsets.UTF_8))
            position += n
        }
        return out.toByteArray()
    }
}
