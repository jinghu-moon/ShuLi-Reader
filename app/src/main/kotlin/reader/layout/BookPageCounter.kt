package reader.layout

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import kotlin.math.floor

/**
 * 进度百分比计算（统一使用 `endOffset` 表示"已读至本屏底部"）：
 * - 首章首页特判 `0.0%`；
 * - 末章末页特判 `100.0%`；
 * - 中间页面向下截断并限幅 `0.1..99.9`，防止 `99.96%` 提前四舍五入显示 `100.0%`。
 */
object ProgressMath {
    fun bookRatio(
        chapterIndex: Int,
        pageIndex: Int,
        endOffset: Int,
        chapterCharOffset: Long,
        totalChars: Long,
        isLastPageOfBook: Boolean,
    ): Float {
        if (chapterIndex == 0 && pageIndex == 0) return 0f
        if (isLastPageOfBook) return 1f
        if (totalChars <= 0L) return 0f
        val raw = (chapterCharOffset + endOffset).toDouble() / totalChars.toDouble()
        // 向下截断到 0.1%，且中间页绝不达到 100%
        val pct10 = floor(raw * 1000.0).coerceIn(1.0, 999.0)
        return (pct10 / 1000.0).toFloat()
    }

    fun formatPercent(ratio: Float): String {
        val clamped = if (ratio.isFinite()) ratio.coerceIn(0f, 1f) else 0f
        return when {
            clamped <= 0f -> "0.0%"
            clamped >= 1f -> "100%"
            else -> {
                val tenths = floor(clamped * 1000.0).toInt().coerceIn(1, 999)
                "${tenths / 10}.${tenths % 10}%"
            }
        }
    }
}

/**
 * 整书真实物理页数前缀和缓存（每章仅存 1 个 `Int`，2000 章仅 8KB）。
 * 支持：O(1) 全书页码查询、二分按页跳转、编辑/运行时自愈后的 O(C) 局部后缀刷新。
 */
class BookPageCounts(
    val paginationHash: Int,
    private val counts: IntArray,
) {
    private val prefix = IntArray(counts.size + 1)

    init {
        recomputePrefixFrom(0)
    }

    val chapterCount: Int get() = counts.size
    val totalPages: Int get() = prefix[counts.size]

    fun chapterPages(chapterIndex: Int): Int =
        if (chapterIndex in counts.indices) counts[chapterIndex] else 0

    /** 1-based 全书物理页码。 */
    fun globalPage(chapterIndex: Int, pageInChapter: Int): Int {
        val safeCh = chapterIndex.coerceIn(0, (counts.size - 1).coerceAtLeast(0))
        val chMax = (counts.getOrElse(safeCh) { 1 } - 1).coerceAtLeast(0)
        return prefix[safeCh] + pageInChapter.coerceIn(0, chMax) + 1
    }

    /** 二分定位 1-based 全书页码 → `(chapterIndex, pageInChapter)`。 */
    fun locateGlobalPage(globalPage1Based: Int): Pair<Int, Int> {
        if (counts.isEmpty() || totalPages <= 0) return 0 to 0
        val target0 = (globalPage1Based - 1).coerceIn(0, totalPages - 1)
        var lo = 0
        var hi = counts.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (prefix[mid] <= target0) lo = mid else hi = mid - 1
        }
        return lo to (target0 - prefix[lo]).coerceAtLeast(0)
    }

    /** 更新单章页数并仅重算后缀和（编辑保存 & 运行时自愈共用）。 */
    fun updateChapter(chapterIndex: Int, newPageCount: Int): Boolean {
        if (chapterIndex !in counts.indices) return false
        val safe = newPageCount.coerceAtLeast(1)
        if (counts[chapterIndex] == safe) return false
        counts[chapterIndex] = safe
        recomputePrefixFrom(chapterIndex)
        return true
    }

    private fun recomputePrefixFrom(startChapter: Int) {
        var acc = prefix[startChapter]
        for (i in startChapter until counts.size) {
            acc += counts[i].coerceAtLeast(0)
            prefix[i + 1] = acc
        }
    }

    fun toIntArray(): IntArray = counts.copyOf()

    fun saveTo(file: File) {
        val tmp = File(file.parentFile, "${file.name}.tmp")
        DataOutputStream(FileOutputStream(tmp).buffered()).use { out ->
            out.writeInt(MAGIC)
            out.writeInt(paginationHash)
            out.writeInt(counts.size)
            for (c in counts) out.writeInt(c)
        }
        if (!tmp.renameTo(file)) {
            file.writeBytes(tmp.readBytes())
            tmp.delete()
        }
    }

    companion object {
        private const val MAGIC = 0x534C5047 // "SLPG"

        fun loadFrom(file: File, expectedHash: Int, expectedChapters: Int): BookPageCounts? {
            if (!file.isFile) return null
            return runCatching {
                DataInputStream(FileInputStream(file).buffered()).use { input ->
                    if (input.readInt() != MAGIC) return null
                    val hash = input.readInt()
                    if (hash != expectedHash) return null
                    val n = input.readInt()
                    if (n != expectedChapters || n < 0) return null
                    val arr = IntArray(n) { input.readInt() }
                    BookPageCounts(hash, arr)
                }
            }.getOrNull()
        }

        /** 等距抽样 12–15 章估算全书总页数（后台精确计数完成前占位）。 */
        fun estimateBySampling(
            chapterFile: ChapterFile,
            metrics: PageMetrics,
            layouters: Layouters,
            maxSamples: Int = 14,
        ): Int {
            val n = chapterFile.chapterCount
            val totalChars = chapterFile.totalChars
            if (n <= 0 || totalChars <= 0L) return 0
            val samples = minOf(n, maxSamples)
            var sampledChars = 0L
            var sampledPages = 0
            for (s in 0 until samples) {
                val idx = if (samples == 1) 0 else ((s.toLong() * (n - 1)) / (samples - 1)).toInt()
                val text = runCatching { chapterFile.readChapter(idx) }.getOrNull() ?: continue
                val hasHeading = runCatching { chapterFile.hasHeading(idx) }.getOrDefault(false)
                sampledChars += text.size
                sampledPages += fastCountPages(text, metrics, layouters, hasHeading).coerceAtLeast(1)
            }
            if (sampledChars <= 0L || sampledPages <= 0) return 0
            val charsPerPage = sampledChars.toDouble() / sampledPages.toDouble()
            return (totalChars.toDouble() / charsPerPage).toInt().coerceAtLeast(n)
        }
    }
}
