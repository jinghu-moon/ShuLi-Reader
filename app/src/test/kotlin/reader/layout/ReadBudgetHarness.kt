package reader.layout

/** Test-only read-budget harness for A04; later production snapshots use the same counters. */
enum class ReadLane { FOREGROUND, PREFETCH, WHOLE_BOOK }

data class ReadBudgetLimits(
    val maxRequestChars: Int = 16_384,
    val maxLiveWindows: Int = 4,
    val maxLineObjects: Int = 256,
    val maxPageObjects: Int = 16,
)

data class ReadViolation(val kind: String, val detail: String)

data class ReadBudgetSnapshot(
    val maxRequestChars: Int,
    val totalRequested: Long,
    val totalRead: Long,
    val peakLiveWindows: Int,
    val liveWindows: Int,
    val materializedLines: Int,
    val materializedPages: Int,
    val waitReturns: Int,
    val cancellationChecks: Int,
    val violations: List<ReadViolation>,
    val bytesByLane: Map<ReadLane, Long>,
)

class ReadBudgetExceeded(message: String) : RuntimeException(message)

class CancellationToken {
    @Volatile private var cancelled = false
    fun cancel() { cancelled = true }
    val isCancelled: Boolean get() = cancelled
    fun throwIfCancelled() { if (cancelled) throw java.util.concurrent.CancellationException("read cancelled") }
}

class ReadBudgetTracker(val limits: ReadBudgetLimits) {
    private val lock = Any()
    private var maxRequestChars = 0
    private var totalRequested = 0L
    private var totalRead = 0L
    private var liveWindows = 0
    private var peakLiveWindows = 0
    private var materializedLines = 0
    private var materializedPages = 0
    private var waitReturns = 0
    private var cancellationChecks = 0
    private val violations = ArrayList<ReadViolation>()
    private val bytesByLane = java.util.EnumMap<ReadLane, Long>(ReadLane::class.java).apply {
        ReadLane.values().forEach { put(it, 0L) }
    }

    private fun violation(kind: String, detail: String) {
        violations += ReadViolation(kind, detail)
    }

    fun snapshot(): ReadBudgetSnapshot = synchronized(lock) {
        ReadBudgetSnapshot(
            maxRequestChars = maxRequestChars,
            totalRequested = totalRequested,
            totalRead = totalRead,
            peakLiveWindows = peakLiveWindows,
            liveWindows = liveWindows,
            materializedLines = materializedLines,
            materializedPages = materializedPages,
            waitReturns = waitReturns,
            cancellationChecks = cancellationChecks,
            violations = violations.toList(),
            bytesByLane = bytesByLane.toMap(),
        )
    }

    fun request(lane: ReadLane, count: Int, start: Long): Boolean = synchronized(lock) {
        totalRequested += count
        if (count > maxRequestChars) maxRequestChars = count
        if (count > limits.maxRequestChars) {
            violation(
                "request_over_limit",
                "lane=$lane start=$start count=$count limit=${limits.maxRequestChars}",
            )
            false
        } else {
            true
        }
    }

    fun read(lane: ReadLane, count: Int) = synchronized(lock) {
        totalRead += count
        bytesByLane[lane] = bytesByLane.getValue(lane) + count
        Unit
    }

    fun openWindow(lane: ReadLane) = synchronized(lock) {
        liveWindows++
        if (liveWindows > peakLiveWindows) peakLiveWindows = liveWindows
        if (liveWindows > limits.maxLiveWindows) {
            violation("live_window_over_limit", "lane=$lane live=$liveWindows limit=${limits.maxLiveWindows}")
        }
    }

    fun closeWindow(lane: ReadLane) = synchronized(lock) {
        if (liveWindows <= 0) {
            violation("window_underflow", "lane=$lane live=$liveWindows")
        } else {
            liveWindows--
        }
    }

    fun recordWait() = synchronized(lock) { waitReturns++ }
    fun recordCancellationCheck() = synchronized(lock) { cancellationChecks++ }

    fun recordLines(count: Int) = synchronized(lock) {
        materializedLines += count
        if (materializedLines > limits.maxLineObjects) {
            violation("line_object_over_limit", "lines=$materializedLines limit=${limits.maxLineObjects}")
        }
    }

    fun recordPages(count: Int) = synchronized(lock) {
        materializedPages += count
        if (materializedPages > limits.maxPageObjects) {
            violation("page_object_over_limit", "pages=$materializedPages limit=${limits.maxPageObjects}")
        }
    }
}

class SyntheticChapterSource(
    val length: Long,
    val tracker: ReadBudgetTracker,
    val shortReadChars: Int = Int.MAX_VALUE,
) {
    @Volatile var paused: Boolean = false
    @Volatile var pauseAt: Long? = null

    fun pause() { paused = true }
    fun resume() { paused = false }

    fun requireRequest(lane: ReadLane, count: Int, start: Long) {
        if (!tracker.request(lane, count, start)) {
            throw ReadBudgetExceeded("request $count at $start exceeds budget ${tracker.limits.maxRequestChars}")
        }
    }

    fun read(
        start: Long,
        dest: CharArray,
        offset: Int,
        count: Int,
        lane: ReadLane,
        token: CancellationToken? = null,
    ): Int {
        require(start >= 0L) { "negative start: $start" }
        require(count >= 0) { "negative count: $count" }
        require(offset >= 0 && offset <= dest.size - count) { "destination out of bounds" }
        if (count == 0) return 0
        tracker.recordCancellationCheck()
        token?.throwIfCancelled()
        requireRequest(lane, count, start)
        if (start >= length) return -1
        if (paused || pauseAt?.let { start >= it } == true) {
            tracker.recordWait()
            return 0
        }
        val available = length - start
        val n = minOf(count.toLong(), available, shortReadChars.coerceAtLeast(1).toLong()).toInt()
        for (i in 0 until n) {
            val index = start + i
            dest[offset + i] = (0x4E00 + ((index + index / 4096L) % 512L)).toInt().toChar()
        }
        tracker.read(lane, n)
        return n
    }
}

class LegacyWholeChapterReader(private val source: SyntheticChapterSource) {
    /** A deliberately unbounded v2-style reader: first screen asks for the whole chapter. */
    fun firstScreen(): Long {
        source.requireRequest(ReadLane.FOREGROUND, source.length.toInt(), 0)
        return source.length
    }
}

data class ScreenSnapshot(val endOffset: Long, val charsRead: Int, val waitReturns: Int)

class BoundedScreenReader(
    private val source: SyntheticChapterSource,
    private val windowChars: Int,
    private val windows: Int = 2,
    private val lane: ReadLane = ReadLane.FOREGROUND,
) {
    fun firstScreen(token: CancellationToken = CancellationToken()): ScreenSnapshot =
        run {
            var offset = 0L
            var total = 0
            var waits = 0
            var eof = false
            for (w in 0 until windows) {
                if (waits > 0 || eof) break
                val buffer = CharArray(windowChars)
                source.tracker.openWindow(lane)
                try {
                    var filled = 0
                    while (filled < windowChars) {
                        val n = source.read(offset, buffer, filled, windowChars - filled, lane, token)
                        when {
                            n == 0 -> {
                                waits++
                                break
                            }
                            n < 0 -> {
                                eof = true
                                break
                            }
                            else -> {
                                filled += n
                                offset += n
                            }
                        }
                    }
                    total += filled
                    if (filled > 0) {
                        source.tracker.recordLines(filled / 80)
                        source.tracker.recordPages((filled + 1999) / 2000)
                    }
                } finally {
                    source.tracker.closeWindow(lane)
                }
            }
            ScreenSnapshot(offset, total, waits)
        }
}

class WholeBookScanner(
    private val source: SyntheticChapterSource,
    private val chunkChars: Int,
    private val lane: ReadLane = ReadLane.WHOLE_BOOK,
) {
    fun scan(maxChunks: Int, token: CancellationToken = CancellationToken()): Long {
        val buffer = CharArray(chunkChars)
        var offset = 0L
        var total = 0L
        repeat(maxChunks) {
            source.tracker.openWindow(lane)
            val n = try {
                source.read(offset, buffer, 0, chunkChars, lane, token)
            } finally {
                source.tracker.closeWindow(lane)
            }
            if (n <= 0) return total
            offset += n
            total += n
        }
        return total
    }
}
