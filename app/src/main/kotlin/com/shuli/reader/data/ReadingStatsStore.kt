package com.shuli.reader.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

data class DailyReadingStat(
    val dateKey: String,
    val label: String,
    val seconds: Long,
    val chars: Long,
    /** 1 = 周一 .. 7 = 周日（ISO）。 */
    val dayOfWeek: Int = 1,
    val month: Int = 1,
    val dayOfMonth: Int = 1,
    /** 热力图强度等级：0 = 无，1 = 轻读，2 = 专注，3 = 沉浸，4 = 长读。 */
    val level: Int = ReadingStatsStore.intensityLevel(seconds),
)

data class ReadingStatsSnapshot(
    val totalSeconds: Long = 0L,
    val totalChars: Long = 0L,
    val todaySeconds: Long = 0L,
    val todayChars: Long = 0L,
    val last7Days: List<DailyReadingStat> = emptyList(),
    val days90: List<DailyReadingStat> = emptyList(),
    val currentStreakDays: Int = 0,
    val longestStreakDays: Int = 0,
    val activeDays90: Int = 0,
    val avgDailySeconds90: Long = 0L,
    val last7DaysSeconds: Long = 0L,
    val last7DaysChars: Long = 0L,
    val bestDay: DailyReadingStat? = null,
    val avgCharsPerMinute: Int = 0,
    val isDemo: Boolean = false,
)

data class BookProgressStat(
    val title: String,
    val progress: Float,
    val chapterLabel: String,
    val editCount: Int = 0,
)

data class LibraryStatsOverview(
    val totalBooks: Int = 0,
    val readingCount: Int = 0,
    val finishedCount: Int = 0,
    val unreadCount: Int = 0,
    val revisedBooksCount: Int = 0,
    val totalEdits: Int = 0,
    val totalLibraryChars: Long = 0L,
    val topBooks: List<BookProgressStat> = emptyList(),
)

/**
 * 阅读会话活跃时长追踪器（防挂机虚高）：
 * - 超过 [idleTimeoutMs] 无交互时，仅累计到上次交互后 [idleTimeoutMs]，自动扣除息屏/放桌闲置时间；
 * - 切到后台时调用 [onPause]，回到前台调用 [onResume]。
 */
class ReadingSessionTracker(
    private val idleTimeoutMs: Long = DEFAULT_IDLE_TIMEOUT_MS,
    startTimeMs: Long = System.currentTimeMillis(),
) {
    private var accumulatedMs: Long = 0L
    private var segmentStartMs: Long = startTimeMs
    private var lastActivityMs: Long = startTimeMs
    private var paused: Boolean = false

    fun onActivity(nowMs: Long = System.currentTimeMillis()) {
        if (paused) {
            segmentStartMs = nowMs
            lastActivityMs = nowMs
            paused = false
            return
        }
        val gap = nowMs - lastActivityMs
        if (gap > idleTimeoutMs) {
            val activeEnd = lastActivityMs + idleTimeoutMs
            accumulatedMs += (activeEnd - segmentStartMs).coerceAtLeast(0L)
            segmentStartMs = nowMs
        }
        lastActivityMs = nowMs
    }

    fun onPause(nowMs: Long = System.currentTimeMillis()) {
        if (paused) return
        val cappedEnd = minOf(nowMs, lastActivityMs + idleTimeoutMs)
        accumulatedMs += (cappedEnd - segmentStartMs).coerceAtLeast(0L)
        paused = true
    }

    fun onResume(nowMs: Long = System.currentTimeMillis()) {
        if (!paused) return
        segmentStartMs = nowMs
        lastActivityMs = nowMs
        paused = false
    }

    fun drainActiveSeconds(nowMs: Long = System.currentTimeMillis()): Long {
        if (!paused) {
            val cappedEnd = minOf(nowMs, lastActivityMs + idleTimeoutMs)
            accumulatedMs += (cappedEnd - segmentStartMs).coerceAtLeast(0L)
            segmentStartMs = nowMs
            lastActivityMs = nowMs
        }
        val secs = accumulatedMs / 1000L
        accumulatedMs %= 1000L
        return secs.coerceAtLeast(0L)
    }

    companion object {
        const val DEFAULT_IDLE_TIMEOUT_MS = 90_000L
    }
}

/** 纯本地轻量阅读统计：内存缓存每日映射与累计值，复用 `Date` 与 `ThreadLocal` 日期格式，零重复解析。 */
class ReadingStatsStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val lock = Any()
    private val daysCache = HashMap<String, Pair<Long, Long>>()
    private var totalSecCache = 0L
    private var totalChCache = 0L
    private val _snapshot: MutableStateFlow<ReadingStatsSnapshot>
    val snapshot: StateFlow<ReadingStatsSnapshot>

    init {
        loadFromPrefsLocked()
        _snapshot = MutableStateFlow(
            buildReadingStatsSnapshot(daysCache, totalSecCache, totalChCache, System.currentTimeMillis(), isDemo = false),
        )
        snapshot = _snapshot.asStateFlow()
    }

    fun recordSession(elapsedSeconds: Long, estimatedChars: Long = 0L, nowMillis: Long = System.currentTimeMillis()) {
        val addSec = elapsedSeconds.coerceAtLeast(0L)
        val addCh = estimatedChars.coerceAtLeast(0L)
        if (addSec <= 0L && addCh <= 0L) return
        synchronized(lock) {
            val dayKey = formatDayKey(nowMillis)
            val prev = daysCache[dayKey]
            daysCache[dayKey] = ((prev?.first ?: 0L) + addSec) to ((prev?.second ?: 0L) + addCh)
            pruneOldDaysLocked(nowMillis)
            totalSecCache += addSec
            totalChCache += addCh

            val obj = JSONObject()
            for ((k, v) in daysCache) {
                obj.put(
                    k,
                    JSONObject().put("sec", v.first).put("ch", v.second),
                )
            }
            prefs.edit()
                .putString(KEY_DAYS_JSON, obj.toString())
                .putLong(KEY_TOTAL_SECONDS, totalSecCache)
                .putLong(KEY_TOTAL_CHARS, totalChCache)
                .apply()
            _snapshot.value = buildReadingStatsSnapshot(daysCache, totalSecCache, totalChCache, nowMillis, isDemo = false)
        }
    }

    fun reload() = synchronized(lock) {
        loadFromPrefsLocked()
        _snapshot.value = buildReadingStatsSnapshot(daysCache, totalSecCache, totalChCache, System.currentTimeMillis(), isDemo = false)
    }

    private fun loadFromPrefsLocked() {
        daysCache.clear()
        totalSecCache = prefs.getLong(KEY_TOTAL_SECONDS, 0L)
        totalChCache = prefs.getLong(KEY_TOTAL_CHARS, 0L)
        val raw = prefs.getString(KEY_DAYS_JSON, null) ?: return
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return
        val it = obj.keys()
        while (it.hasNext()) {
            val k = it.next()
            val entry = obj.optJSONObject(k) ?: continue
            daysCache[k] = entry.optLong("sec", 0L) to entry.optLong("ch", 0L)
        }
    }

    private fun pruneOldDaysLocked(nowMillis: Long) {
        val cal = Calendar.getInstance().apply {
            timeInMillis = nowMillis
            add(Calendar.DAY_OF_YEAR, -HEATMAP_DAYS)
        }
        val cutoffKey = formatDayKey(cal.timeInMillis)
        val it = daysCache.entries.iterator()
        while (it.hasNext()) {
            if (it.next().key < cutoffKey) it.remove()
        }
    }

    companion object {
        const val PREFS_NAME = "reading_stats_v1"
        private const val KEY_DAYS_JSON = "days_json"
        private const val KEY_TOTAL_SECONDS = "total_sec"
        private const val KEY_TOTAL_CHARS = "total_chars"
        const val HEATMAP_DAYS = 90

        private val localDayFmt = object : ThreadLocal<SimpleDateFormat>() {
            override fun initialValue() = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
        }
        private val localLabelFmt = object : ThreadLocal<SimpleDateFormat>() {
            override fun initialValue() = SimpleDateFormat("M/d", Locale.ROOT)
        }

        fun formatDayKey(millis: Long): String = localDayFmt.get()!!.format(Date(millis))

        fun formatDuration(seconds: Long): String {
            val mins = seconds / 60L
            return when {
                seconds < 60L -> "${seconds}秒"
                mins < 60L -> "${mins}分钟"
                else -> "${mins / 60}小时${mins % 60}分"
            }
        }

        fun formatChars(chars: Long): String = when {
            chars >= 10_000L -> String.format(Locale.ROOT, "%.1f万", chars / 10_000f)
            else -> "${chars}字"
        }

        /** 按绝对阅读时长划分热力图色阶（0..4），避免仅读 5 分钟就显示最高峰。 */
        fun intensityLevel(seconds: Long): Int = when {
            seconds <= 0L -> 0
            seconds <= 15L * 60L -> 1
            seconds <= 45L * 60L -> 2
            seconds <= 90L * 60L -> 3
            else -> 4
        }

        /**
         * 纯函数：从「yyyy-MM-dd -> (秒, 字)」映射构建包含 90 天热力图、连续天数与均速的完整统计快照。
         */
        fun buildReadingStatsSnapshot(
            days: Map<String, Pair<Long, Long>>,
            totalSec: Long,
            totalCh: Long,
            nowMillis: Long,
            isDemo: Boolean = false,
        ): ReadingStatsSnapshot {
            val todayKey = formatDayKey(nowMillis)
            val dayFmt = localDayFmt.get()!!
            val labelFmt = localLabelFmt.get()!!
            val reusedDate = Date()
            val cal = Calendar.getInstance().apply {
                timeInMillis = nowMillis
                add(Calendar.DAY_OF_YEAR, -(HEATMAP_DAYS - 1))
            }

            val days90 = ArrayList<DailyReadingStat>(HEATMAP_DAYS)
            var activeDays = 0
            var sum90Sec = 0L
            var longestStreak = 0
            var runningStreak = 0
            var bestDay: DailyReadingStat? = null

            for (i in 0 until HEATMAP_DAYS) {
                reusedDate.time = cal.timeInMillis
                val key = dayFmt.format(reusedDate)
                val pair = days[key]
                val sec = (pair?.first ?: 0L).coerceAtLeast(0L)
                val ch = (pair?.second ?: 0L).coerceAtLeast(0L)
                val calDow = cal.get(Calendar.DAY_OF_WEEK)
                val isoDow = if (calDow == Calendar.SUNDAY) 7 else calDow - 1
                val stat = DailyReadingStat(
                    dateKey = key,
                    label = if (key == todayKey) "今天" else labelFmt.format(reusedDate),
                    seconds = sec,
                    chars = ch,
                    dayOfWeek = isoDow,
                    month = cal.get(Calendar.MONTH) + 1,
                    dayOfMonth = cal.get(Calendar.DAY_OF_MONTH),
                    level = intensityLevel(sec),
                )
                days90.add(stat)
                if (sec > 0L) {
                    activeDays++
                    sum90Sec += sec
                    runningStreak++
                    if (runningStreak > longestStreak) longestStreak = runningStreak
                    if (bestDay == null || sec > bestDay.seconds) bestDay = stat
                } else {
                    runningStreak = 0
                }
                cal.add(Calendar.DAY_OF_YEAR, 1)
            }

            // 当前连续天数：若今天未读但昨天读了，仍保留截至昨天的连续记录
            var currentStreak = 0
            val startIdx = if (days90.lastOrNull()?.seconds ?: 0L > 0L) {
                days90.lastIndex
            } else {
                days90.lastIndex - 1
            }
            for (idx in startIdx downTo 0) {
                if (days90[idx].seconds > 0L) currentStreak++ else break
            }

            val last7 = days90.takeLast(7)
            val last7Sec = last7.sumOf { it.seconds }
            val last7Ch = last7.sumOf { it.chars }
            val todayStat = days90.lastOrNull()
            val effectiveTotalSec = maxOf(totalSec, sum90Sec)
            val effectiveTotalCh = maxOf(totalCh, days90.sumOf { it.chars })
            val avgCpm = if (effectiveTotalSec >= 60L && effectiveTotalCh > 0L) {
                ((effectiveTotalCh * 60.0) / effectiveTotalSec.toDouble()).toInt().coerceIn(1, 3000)
            } else 0

            return ReadingStatsSnapshot(
                totalSeconds = effectiveTotalSec,
                totalChars = effectiveTotalCh,
                todaySeconds = todayStat?.seconds ?: 0L,
                todayChars = todayStat?.chars ?: 0L,
                last7Days = last7,
                days90 = days90,
                currentStreakDays = currentStreak,
                longestStreakDays = longestStreak,
                activeDays90 = activeDays,
                avgDailySeconds90 = if (activeDays > 0) sum90Sec / activeDays else 0L,
                last7DaysSeconds = last7Sec,
                last7DaysChars = last7Ch,
                bestDay = bestDay,
                avgCharsPerMinute = avgCpm,
                isDemo = isDemo,
            )
        }

        /** 从本地书架列表汇总馆藏状态分布与 Top 3 活跃书籍。 */
        fun buildLibraryOverview(books: List<LocalBook>): LibraryStatsOverview {
            if (books.isEmpty()) return LibraryStatsOverview()
            var reading = 0
            var finished = 0
            var unread = 0
            var revisedBooks = 0
            var totalEdits = 0
            var totalChars = 0L
            for (b in books) {
                when {
                    b.progress >= 0.99f -> finished++
                    b.progress > 0.001f || b.lastReadAt != null -> reading++
                    else -> unread++
                }
                if (b.editCount > 0) {
                    revisedBooks++
                    totalEdits += b.editCount
                }
                totalChars += b.totalChars.coerceAtLeast(0L)
            }
            val top = books
                .filter { it.progress > 0.001f || it.lastReadAt != null }
                .sortedWith(compareByDescending<LocalBook> { it.lastReadAt ?: 0L }.thenByDescending { it.progress })
                .take(3)
                .map { b ->
                    val ch = b.chapterCount.coerceAtLeast(1)
                    val cur = (b.lastChapter + 1).coerceIn(1, ch)
                    BookProgressStat(
                        title = b.title,
                        progress = b.progress.coerceIn(0f, 1f),
                        chapterLabel = "$cur/$ch 章",
                        editCount = b.editCount,
                    )
                }
            return LibraryStatsOverview(
                totalBooks = books.size,
                readingCount = reading,
                finishedCount = finished,
                unreadCount = unread,
                revisedBooksCount = revisedBooks,
                totalEdits = totalEdits,
                totalLibraryChars = totalChars,
                topBooks = top,
            )
        }
    }
}

/**
 * 内置只读演示统计数据：
 * - 确定性生成 90 天贴近真实习惯的阅读热力图（覆盖 0..4 全五档强度、周末高峰、当前连续 12 天、历史最长连续）；
 * - 绝不写入 `SharedPreferences`，可随时与真实数据自由切换。
 */
object ReadingStatsDemo {
    // 确定性 90 天分钟模板（索引 0 = 89 天前 .. 89 = 今天）
    private val MINUTES_PATTERN_90 = intArrayOf(
        // 第 1–2 周：起步与一段小连读
        18, 25, 0, 32, 40, 72, 85,
        22, 0, 0, 28, 35, 64, 96,
        // 第 3–4 周：稳定期 + 少量休息
        42, 30, 14, 48, 0, 108, 76,
        12, 26, 38, 52, 44, 0, 62,
        // 第 5–7 周：最长连续 19 天（含沉浸/长读峰）
        20, 34, 46, 28, 56, 98, 118,
        32, 48, 22, 60, 40, 105, 84,
        24, 36, 52, 66, 92, 0, 0,
        // 第 8–9 周：间歇期
        14, 0, 28, 42, 0, 78, 94,
        0, 18, 30, 0, 46, 68, 54,
        // 第 10–11 周：回升
        26, 40, 0, 50, 64, 112, 88,
        34, 22, 48, 0, 38, 74, 102,
        // 最近 13 天：当前连续 13 天（今天有充足记录，柱图与热力图都饱满）
        28, 46, 38, 62, 54, 116,
        42, 35, 58, 76, 48, 94, 68,
    )

    fun buildSnapshot(nowMillis: Long = System.currentTimeMillis()): ReadingStatsSnapshot {
        val cal = Calendar.getInstance().apply {
            timeInMillis = nowMillis
            add(Calendar.DAY_OF_YEAR, -(ReadingStatsStore.HEATMAP_DAYS - 1))
        }
        val days = LinkedHashMap<String, Pair<Long, Long>>(ReadingStatsStore.HEATMAP_DAYS)
        var totalSec = 0L
        var totalCh = 0L
        for (i in 0 until ReadingStatsStore.HEATMAP_DAYS) {
            val mins = MINUTES_PATTERN_90.getOrElse(i) { 0 }
            val sec = mins * 60L
            // 约 310~390 字/分钟的确定性自然波动
            val speedCpm = 310 + (i * 19 + 11) % 81
            val ch = mins.toLong() * speedCpm
            val key = ReadingStatsStore.formatDayKey(cal.timeInMillis)
            if (sec > 0L) {
                days[key] = sec to ch
                totalSec += sec
                totalCh += ch
            }
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return ReadingStatsStore.buildReadingStatsSnapshot(
            days = days,
            totalSec = totalSec,
            totalCh = totalCh,
            nowMillis = nowMillis,
            isDemo = true,
        )
    }

    fun buildLibraryOverview(): LibraryStatsOverview = LibraryStatsOverview(
        totalBooks = 24,
        readingCount = 7,
        finishedCount = 6,
        unreadCount = 11,
        revisedBooksCount = 5,
        totalEdits = 38,
        totalLibraryChars = 18_420_000L,
        topBooks = listOf(
            BookProgressStat("诡秘之主", 0.68f, "942/1394 章", editCount = 12),
            BookProgressStat("红楼梦（精校版）", 0.42f, "50/120 回", editCount = 9),
            BookProgressStat("凡人修仙传", 0.24f, "588/2446 章", editCount = 6),
        ),
    )
}
