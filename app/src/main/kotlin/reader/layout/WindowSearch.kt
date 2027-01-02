package reader.layout

/** Bounded random-access source used by Q01 window search (e.g. TextSnapshot adapter). */
interface WindowSearchSource {
    val length: Int
    fun read(offset: Int, maxChars: Int): CharSequence
}

class StringWindowSearchSource(
    private val text: CharSequence,
    private val maxReturnPerRead: Int? = null,
) : WindowSearchSource {
    var readCalls: Int = 0
        private set
    var maxRequest: Int = 0
        private set
    var charsRead: Long = 0L
        private set

    override val length: Int get() = text.length

    override fun read(offset: Int, maxChars: Int): CharSequence {
        require(offset in 0..text.length && maxChars >= 0) { "invalid read range" }
        readCalls++
        if (maxChars > maxRequest) maxRequest = maxChars
        val n = minOf(maxChars, text.length - offset, maxReturnPerRead ?: maxChars)
        if (n <= 0) return ""
        charsRead += n
        return text.subSequence(offset, offset + n)
    }
}

data class SearchMatch(val start: Int, val endExclusive: Int) {
    init {
        require(start >= 0 && endExclusive > start) { "invalid match range" }
    }
    val length: Int get() = endExclusive - start
}

data class WindowSearchStats(
    val readCalls: Int,
    val windows: Int,
    val maxRequest: Int,
    val charsRead: Long,
    val matchCount: Int,
    val longPattern: Boolean,
    val truncatedByLimit: Boolean,
    val sourceEndedEarly: Boolean,
)

data class WindowSearchResult(val matches: List<SearchMatch>, val stats: WindowSearchStats)

/**
 * Q01 cross-window search with bounded reads:
 * - ordinary pattern (<= half a window): each next window retains the previous window's last
 *   `pattern.length - 1` chars as overlap, so every cross-boundary match is seen; Horspool scans
 *   the combined buffer; absolute match starts are accepted monotonically and only non-overlapping
 *   matches continue (a duplicate in the overlap can never be emitted twice);
 * - a pattern longer than half the window (or larger than the read budget) uses a streaming KMP
 *   state machine over each window without retaining a text overlap of pattern length;
 * - a search range is strictly bounded: chapter ranges never read or match across chapter ends;
 * - [maxResults] stops further reads and reports truncation.
 */
object WindowSearch {
    const val DEFAULT_WINDOW_CHARS = 4096

    fun search(
        source: WindowSearchSource,
        query: CharSequence,
        rangeStart: Int = 0,
        rangeEnd: Int = source.length,
        windowChars: Int = DEFAULT_WINDOW_CHARS,
        maxResults: Int = Int.MAX_VALUE,
        ignoreCase: Boolean = true,
    ): WindowSearchResult {
        val scanner = WindowSearchScanner(
            source, query, rangeStart, rangeEnd, windowChars, maxResults, ignoreCase,
        )
        while (!scanner.finished) scanner.next()
        return scanner.result
    }
}

/**
 * Q03 incremental form of [WindowSearch]: each [next] call performs at most one bounded read
 * window and returns the matches newly accepted in that window. Callers can therefore check
 * cancellation or stale state between windows and report progress from actually read chars;
 * the matching rules are the same overlap-Horspool / streaming-KMP rules as `WindowSearch.search`.
 */
class WindowSearchScanner(
    private val source: WindowSearchSource,
    query: CharSequence,
    rangeStart: Int = 0,
    rangeEnd: Int = source.length,
    val windowChars: Int = WindowSearch.DEFAULT_WINDOW_CHARS,
    private val maxResults: Int = Int.MAX_VALUE,
    private val ignoreCase: Boolean = true,
) {
    private val rangeStart: Int
    private val rangeEnd: Int
    private val pattern: CharArray
    private val patternLength: Int
    private val longPattern: Boolean
    private val table: HashMap<Char, Int>
    private val prefix: IntArray
    private val matches = ArrayList<SearchMatch>()
    private var truncated = false
    private var endedEarly = false
    private var readCalls = 0
    private var windows = 0
    private var maxRequest = 0
    private var charsRead = 0L
    private var nextAllowed: Int
    private var offset: Int
    private var retained: CharArray = CharArray(0)
    private var kmpMatched: Int = 0
    private var absIndex: Int

    /** True when no further window will be read (range end, short read, limit or trivial input). */
    var finished: Boolean = false
        private set

    init {
        require(windowChars >= 1) { "windowChars must be positive" }
        require(maxResults >= 0) { "maxResults must not be negative" }
        val start = rangeStart.coerceIn(0, source.length)
        val end = rangeEnd.coerceIn(start, source.length)
        this.rangeStart = start
        this.rangeEnd = end
        pattern = CharArray(query.length) { normalized(query[it], ignoreCase) }
        patternLength = pattern.size
        longPattern = query.length > windowChars / 2
        table = HashMap(patternLength * 2 + 1)
        for (i in 0 until patternLength - 1) table[pattern[i]] = patternLength - 1 - i
        prefix = IntArray(patternLength)
        var k = 0
        for (i in 1 until patternLength) {
            while (k > 0 && pattern[i] != pattern[k]) k = prefix[k - 1]
            if (pattern[i] == pattern[k]) k++
            prefix[i] = k
        }
        nextAllowed = start
        offset = start
        absIndex = start
        if (query.isEmpty() || start >= end || maxResults == 0) {
            truncated = maxResults == 0
            finished = true
        }
    }

    val result: WindowSearchResult
        get() = WindowSearchResult(
            matches.toList(),
            WindowSearchStats(
                readCalls = readCalls,
                windows = windows,
                maxRequest = maxRequest,
                charsRead = charsRead,
                matchCount = matches.size,
                longPattern = longPattern,
                truncatedByLimit = truncated,
                sourceEndedEarly = endedEarly,
            ),
        )

    /** Process at most one read window; return only the matches accepted by this call. */
    fun next(): List<SearchMatch> {
        if (finished) return emptyList()
        val ask = minOf(windowChars, rangeEnd - offset)
        if (ask > maxRequest) maxRequest = ask
        val read = source.read(offset, ask)
        readCalls++
        windows++
        if (read.isEmpty()) {
            endedEarly = true
            finished = true
            return emptyList()
        }
        val take = minOf(read.length, ask)
        charsRead += take
        val newly = ArrayList<SearchMatch>()
        if (longPattern) {
            var i = 0
            while (i < take) {
                val ch = normalized(read[i], ignoreCase)
                while (kmpMatched > 0 && pattern[kmpMatched] != ch) kmpMatched = prefix[kmpMatched - 1]
                if (pattern[kmpMatched] == ch) kmpMatched++
                if (kmpMatched == patternLength) {
                    val startAbs = absIndex - patternLength + 1
                    val endAbs = absIndex + 1
                    if (startAbs >= nextAllowed && startAbs >= rangeStart && endAbs <= rangeEnd) {
                        if (matches.size >= maxResults) {
                            truncated = true
                            finished = true
                            break
                        }
                        val match = SearchMatch(startAbs, endAbs)
                        matches += match
                        newly += match
                        nextAllowed = endAbs
                    }
                    kmpMatched = 0
                }
                absIndex++
                i++
            }
            if (!finished) {
                offset += take
                if (offset >= rangeEnd) finished = true
            }
        } else {
            val tailLen = minOf(retained.size, maxOf(0, patternLength - 1))
            val combined = CharArray(tailLen + take)
            if (tailLen > 0) System.arraycopy(retained, retained.size - tailLen, combined, 0, tailLen)
            for (i in 0 until take) combined[tailLen + i] = read[i]
            val combinedStart = offset - tailLen
            val combinedEnd = combinedStart + combined.size
            var searchFrom = (nextAllowed - combinedStart).coerceAtLeast(0)
            var stop = false
            while (searchFrom <= combined.size - patternLength) {
                val found = horspoolFind(combined, pattern, table, searchFrom, ignoreCase)
                if (found < 0) break
                val absStart = combinedStart + found
                val absEnd = absStart + patternLength
                if (absStart >= nextAllowed && absStart >= rangeStart && absEnd <= rangeEnd && absEnd <= combinedEnd) {
                    if (matches.size >= maxResults) {
                        truncated = true
                        stop = true
                        break
                    }
                    val match = SearchMatch(absStart, absEnd)
                    matches += match
                    newly += match
                    nextAllowed = absEnd
                }
                searchFrom = found + 1
            }
            retained = combined
            if (stop) {
                finished = true
            } else {
                offset += take
                if (offset >= rangeEnd) finished = true
            }
        }
        return newly
    }

    private fun horspoolFind(
        hay: CharArray,
        pat: CharArray,
        table: Map<Char, Int>,
        from: Int,
        ignoreCase: Boolean,
    ): Int {
        val m = pat.size
        var i = from + m - 1
        while (i < hay.size) {
            val last = normalized(hay[i], ignoreCase)
            if (last == pat[m - 1]) {
                var j = m - 1
                while (j >= 0 && normalized(hay[i - (m - 1 - j)], ignoreCase) == pat[j]) j--
                if (j < 0) return i - m + 1
            }
            i += table[last] ?: m
        }
        return -1
    }

    private fun normalized(c: Char, ignoreCase: Boolean): Char =
        if (ignoreCase) Character.toLowerCase(c) else c
}
