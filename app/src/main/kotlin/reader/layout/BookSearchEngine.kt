package reader.layout

/** 全文搜索命中条目。 */
data class SearchHit(
    val chapterIndex: Int,
    val chapterTitle: String,
    val charOffset: Int,
    val matchLength: Int,
    val snippet: String,
    val highlightStart: Int,
)

/** 跨书全文搜索命中条目。 */
data class GlobalSearchHit(
    val bookId: String,
    val bookTitle: String,
    val hit: SearchHit,
)

/**
 * 基于 `.slb` 顺序扫描的高速全文搜索引擎：
 * - 复用 `CharArray` 缓冲，零整书内存拷贝；
 * - 多字符查询采用 Boyer-Moore-Horspool 坏字符跳表加速（纯中文/长词大幅减少比较次数）；
 * - 支持取消回调、单章/范围限定与实时扫描进度回调。
 */
object BookSearchEngine {

    private const val SKIP_TABLE_MASK = 0xFFFF // 直接覆盖 BMP 字符（含全部常用汉字），无哈希冲突

    fun search(
        chapterFile: ChapterFile,
        query: String,
        maxHits: Int = 200,
        contextChars: Int = 18,
        ignoreCase: Boolean = true,
        chapterRange: IntRange? = null,
        onProgress: ((scanned: Int, total: Int) -> Unit)? = null,
        isCancelled: () -> Boolean = { false },
    ): List<SearchHit> {
        val needle = query.trim()
        if (needle.isEmpty() || maxHits <= 0) return emptyList()
        return searchInto(
            chapterFile = chapterFile,
            needle = needle,
            maxHits = maxHits,
            contextChars = contextChars,
            ignoreCase = ignoreCase,
            chapterRange = chapterRange,
            onProgress = onProgress,
            isCancelled = isCancelled,
        )
    }

    /** 跨书检索辅助：复用单书核心扫描逻辑并按书籍上限截断。 */
    fun searchBookForLibrary(
        bookId: String,
        bookTitle: String,
        chapterFile: ChapterFile,
        query: String,
        maxHitsPerBook: Int = 20,
        contextChars: Int = 18,
        ignoreCase: Boolean = true,
        isCancelled: () -> Boolean = { false },
    ): List<GlobalSearchHit> {
        val needle = query.trim()
        if (needle.isEmpty() || maxHitsPerBook <= 0) return emptyList()
        return searchInto(chapterFile, needle, maxHitsPerBook, contextChars, ignoreCase, null, null, isCancelled)
            .map { GlobalSearchHit(bookId = bookId, bookTitle = bookTitle, hit = it) }
    }

    private fun searchInto(
        chapterFile: ChapterFile,
        needle: String,
        maxHits: Int,
        contextChars: Int,
        ignoreCase: Boolean,
        chapterRange: IntRange?,
        onProgress: ((scanned: Int, total: Int) -> Unit)?,
        isCancelled: () -> Boolean,
    ): List<SearchHit> {
        val hits = ArrayList<SearchHit>()
        val nLen = needle.length
        val hasCase = ignoreCase && needle.any { it.lowercaseChar() != it.uppercaseChar() }
        val foldedNeedle = if (hasCase) CharArray(nLen) { needle[it].lowercaseChar() } else needle.toCharArray()
        val useHorspool = nLen >= 2
        val skipTable = if (useHorspool) buildSkipTable(foldedNeedle) else null
        var buf: CharArray? = null
        val chCount = chapterFile.chapterCount
        if (chCount <= 0) return hits

        val startCh = (chapterRange?.first ?: 0).coerceIn(0, chCount - 1)
        val endCh = (chapterRange?.last ?: (chCount - 1)).coerceIn(startCh, chCount - 1)
        val totalToScan = endCh - startCh + 1
        val progressStep = maxOf(1, totalToScan / 30)

        for (ch in startCh..endCh) {
            if (isCancelled() || hits.size >= maxHits) break
            val scanned = ch - startCh + 1
            if (onProgress != null && (scanned == 1 || scanned % progressStep == 0 || scanned == totalToScan)) {
                onProgress(scanned, totalToScan)
            }
            val len = chapterFile.chapterChars(ch)
            if (len < nLen) continue
            val chars = chapterFile.readChapterInto(ch, buf)
            buf = chars
            var title: String? = null
            var pos = 0
            while (pos <= len - nLen && hits.size < maxHits) {
                if (isCancelled()) break
                val found = if (skipTable != null) {
                    indexOfHorspool(chars, len, foldedNeedle, skipTable, pos, hasCase)
                } else {
                    indexOfSingleOrLinear(chars, len, foldedNeedle, pos, hasCase)
                }
                if (found < 0) break
                val chTitle = title ?: runCatching { chapterFile.title(ch) }.getOrDefault("第 ${ch + 1} 章").also { title = it }
                val s = (found - contextChars).coerceAtLeast(0)
                val e = (found + nLen + contextChars).coerceAtMost(len)
                val snippet = buildString(e - s + 2) {
                    if (s > 0) append('…')
                    for (k in s until e) {
                        val c = chars[k]
                        append(if (c == '\n' || c == '\r') ' ' else c)
                    }
                    if (e < len) append('…')
                }
                val hlStart = (found - s) + (if (s > 0) 1 else 0)
                hits.add(
                    SearchHit(
                        chapterIndex = ch,
                        chapterTitle = chTitle,
                        charOffset = found,
                        matchLength = nLen,
                        snippet = snippet,
                        highlightStart = hlStart,
                    ),
                )
                pos = found + nLen
            }
        }
        return hits
    }

    internal fun indexOf(
        haystack: CharArray,
        haystackLen: Int,
        needle: String,
        fromIndex: Int,
        ignoreCase: Boolean,
    ): Int {
        val nLen = needle.length
        if (nLen == 0) return fromIndex
        val hasCase = ignoreCase && needle.any { it.lowercaseChar() != it.uppercaseChar() }
        val foldedNeedle = if (hasCase) CharArray(nLen) { needle[it].lowercaseChar() } else needle.toCharArray()
        return if (nLen >= 2) {
            indexOfHorspool(haystack, haystackLen, foldedNeedle, buildSkipTable(foldedNeedle), fromIndex, hasCase)
        } else {
            indexOfSingleOrLinear(haystack, haystackLen, foldedNeedle, fromIndex, hasCase)
        }
    }

    private fun buildSkipTable(foldedNeedle: CharArray): IntArray {
        val m = foldedNeedle.size
        // 使用轻量 IntArray(1024) 哈希桶记录最小安全步长，避免每次搜索分配 256 KB
        val table = IntArray(SKIP_BUCKET_SIZE) { m }
        val last = m - 1
        for (i in 0 until last) {
            val bucket = foldedNeedle[i].code and SKIP_BUCKET_MASK
            val shift = last - i
            if (shift < table[bucket]) table[bucket] = shift
        }
        return table
    }

    private const val SKIP_BUCKET_SIZE = 1024
    private const val SKIP_BUCKET_MASK = SKIP_BUCKET_SIZE - 1

    /** Boyer-Moore-Horspool（保守桶化坏字符跳表）：零额外对象分配，长文本显著快于逐字符扫描。 */
    private fun indexOfHorspool(
        haystack: CharArray,
        haystackLen: Int,
        foldedNeedle: CharArray,
        skipTable: IntArray,
        fromIndex: Int,
        hasCase: Boolean,
    ): Int {
        val m = foldedNeedle.size
        val last = m - 1
        val limit = haystackLen - m
        var i = fromIndex.coerceAtLeast(0)
        while (i <= limit) {
            var j = last
            while (j >= 0) {
                val hc = if (hasCase) haystack[i + j].lowercaseChar() else haystack[i + j]
                if (hc != foldedNeedle[j]) break
                j--
            }
            if (j < 0) return i
            val tailChar = if (hasCase) haystack[i + last].lowercaseChar() else haystack[i + last]
            val step = skipTable[tailChar.code and SKIP_BUCKET_MASK]
            i += if (step > 0) step else 1
        }
        return -1
    }

    private fun indexOfSingleOrLinear(
        haystack: CharArray,
        haystackLen: Int,
        foldedNeedle: CharArray,
        fromIndex: Int,
        hasCase: Boolean,
    ): Int {
        val nLen = foldedNeedle.size
        if (nLen == 0) return fromIndex
        val limit = haystackLen - nLen
        val first = foldedNeedle[0]
        var i = fromIndex.coerceAtLeast(0)
        while (i <= limit) {
            val c = if (hasCase) haystack[i].lowercaseChar() else haystack[i]
            if (c == first) {
                var j = 1
                while (j < nLen) {
                    val hc = if (hasCase) haystack[i + j].lowercaseChar() else haystack[i + j]
                    if (hc != foldedNeedle[j]) break
                    j++
                }
                if (j == nLen) return i
            }
            i++
        }
        return -1
    }
}
