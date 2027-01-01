package com.shuli.reader.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import reader.layout.ChapterFile
import reader.layout.ChapterMatchView
import reader.layout.TocRule
import reader.layout.TocRules
import java.util.regex.Pattern

/** 单条目录预览命中条目（含原文件近似行号）。 */
data class TocPreviewHit(
    val lineNumber: Int,
    val title: String,
)

/** 单条目录规则对当前书籍的实时预览结果。 */
data class TocPreviewResult(
    val matchCount: Int,
    val sampleTitles: List<String>,
    val scannedLines: Int,
    val invalidRegex: Boolean = false,
    val sampleHits: List<TocPreviewHit> = emptyList(),
)

/**
 * 目录规则库（零外部依赖）：
 * - 内置常用中文小说规则，兼容 Legado `txtTocRule.json`；
 * - 支持用户新增自定义正则与批量导入 `txtTocRule.json`；
 * - 提供 [previewRule] 供 UI 实时预览命中章数与样例标题。
 */
class TocRuleStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _rules = MutableStateFlow(loadUserRules())
    val userRules: StateFlow<List<TocRule>> = _rules.asStateFlow()

    @Volatile private var cachedAllRules: List<TocRule> = BUILTIN_RULES + _rules.value

    val allRules: List<TocRule>
        get() = cachedAllRules

    private fun updateUserRules(next: List<TocRule>) {
        cachedAllRules = BUILTIN_RULES + next
        _rules.value = next
    }

    fun findById(id: Int?): TocRule? = if (id == null) null else allRules.firstOrNull { it.id == id }

    fun addCustomRule(name: String, regex: String, example: String = ""): Result<TocRule> = runCatching {
        val cleanName = name.trim().ifEmpty { "自定义规则" }.take(32)
        val cleanRegex = regex.trim()
        require(cleanRegex.isNotEmpty()) { "正则表达式不能为空" }
        Pattern.compile(cleanRegex, Pattern.MULTILINE) // 立即校验正则合法性
        val nextId = nextUserRuleId(_rules.value)
        val rule = TocRule(
            id = nextId,
            enable = true,
            name = cleanName,
            rule = cleanRegex,
            example = example.trim().take(60),
            serialNumber = 100 + _rules.value.size,
        )
        val next = _rules.value + rule
        persist(next)
        updateUserRules(next)
        rule
    }

    fun deleteUserRule(id: Int) {
        val next = _rules.value.filterNot { it.id == id }
        if (next.size == _rules.value.size) return
        persist(next)
        updateUserRules(next)
    }

    fun importLegadoJson(json: String): Result<Int> = runCatching {
        val parsed = TocRules.parse(json)
            .filter { it.rule.isNotBlank() && isValidRegex(it.rule) }
        require(parsed.isNotEmpty()) { "未解析到有效的目录规则" }
        val existingRegex = allRules.mapTo(HashSet()) { it.rule }
        var nextId = nextUserRuleId(_rules.value)
        val added = ArrayList<TocRule>()
        for (r in parsed) {
            if (r.rule in existingRegex) continue
            existingRegex.add(r.rule)
            added.add(
                r.copy(
                    id = nextId++,
                    name = r.name.ifBlank { "导入规则" }.take(32),
                    enable = true,
                ),
            )
        }
        if (added.isNotEmpty()) {
            val next = _rules.value + added
            persist(next)
            updateUserRules(next)
        }
        added.size
    }

    fun reload() {
        updateUserRules(loadUserRules())
    }

    private fun loadUserRules(): List<TocRule> {
        val raw = prefs.getString(KEY_RULES_JSON, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val rule = o.optString("rule")
                    if (rule.isNotEmpty()) {
                        add(
                            TocRule(
                                id = o.optInt("id", USER_ID_BASE + i),
                                enable = o.optBoolean("enable", true),
                                name = o.optString("name", "自定义规则"),
                                rule = rule,
                                example = o.optString("example", ""),
                                serialNumber = o.optInt("serialNumber", 100 + i),
                            ),
                        )
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun persist(list: List<TocRule>) {
        val arr = JSONArray()
        for (r in list) {
            arr.put(
                JSONObject().apply {
                    put("id", r.id)
                    put("enable", r.enable)
                    put("name", r.name)
                    put("rule", r.rule)
                    put("example", r.example)
                    put("serialNumber", r.serialNumber)
                },
            )
        }
        prefs.edit().putString(KEY_RULES_JSON, arr.toString()).apply()
    }

    companion object {
        const val PREFS_NAME = "toc_rules_v1"
        private const val KEY_RULES_JSON = "user_rules_json"
        const val AUTO_RULE_ID = 0
        const val NO_SPLIT_RULE_ID = -100
        private const val USER_ID_BASE = 1000

        /** 内置常用规则（覆盖绝大部分中文网文与出版 TXT 格式）。 */
        val BUILTIN_RULES: List<TocRule> = listOf(
            TocRule(
                id = -1,
                enable = true,
                name = "第X章/节/回/卷（通用）",
                rule = """^[ \t\u3000\u00A0]*(?:第[ \t\u3000\u00A0]*[零一二三四五六七八九十百千万〇0-9](?:[ \t\u3000\u00A0]*[零一二三四五六七八九十百千万〇0-9]){0,11}[ \t\u3000\u00A0]*[章节回卷集部篇][^\n]{0,40}|(?:序[ \t\u3000\u00A0]*章|序[ \t\u3000\u00A0]*言|楔[ \t\u3000\u00A0]*子|引[ \t\u3000\u00A0]*子|前[ \t\u3000\u00A0]*言|后[ \t\u3000\u00A0]*记|尾[ \t\u3000\u00A0]*声|番[ \t\u3000\u00A0]*外|终[ \t\u3000\u00A0]*章)[^\n]{0,30})$""",
                example = "第1章 开始 / 第一百二十章 余音",
                serialNumber = 1,
            ),
            TocRule(
                id = -2,
                enable = true,
                name = "数字序号标题（1. / 001、）",
                rule = """^[ \t\u3000\u00A0]*[0-9]{1,5}[.、 ][^\n]{1,36}$""",
                example = "001 序幕 / 12. 归途",
                serialNumber = 2,
            ),
            TocRule(
                id = -3,
                enable = true,
                name = "英文 Chapter / Part",
                rule = """^[ \t\u3000\u00A0]*(?:Chapter|CHAPTER|Part|PART|Volume|VOLUME)[ \t\u3000\u00A0]+[0-9IVXLCDM]+[^\n]{0,40}$""",
                example = "Chapter 1 Prologue",
                serialNumber = 3,
            ),
            TocRule(
                id = -4,
                enable = true,
                name = "括号卷章（【第一章】/ [01]）",
                rule = """^[ \t\u3000\u00A0]*[【\[](?:第?[ \t\u3000\u00A0]*[零一二三四五六七八九十百千万〇0-9](?:[ \t\u3000\u00A0]*[零一二三四五六七八九十百千万〇0-9]){0,11}[ \t\u3000\u00A0]*[章节回卷集部篇]?|序[ \t\u3000\u00A0]*章|番[ \t\u3000\u00A0]*外|尾[ \t\u3000\u00A0]*声)[^】\]\n]{0,30}[】\]][^\n]{0,24}$""",
                example = "【第一章】初遇",
                serialNumber = 4,
            ),
            TocRule(
                id = -5,
                enable = true,
                name = "纯「正文」或卷名分隔",
                rule = """^[ \t\u3000\u00A0]*(?:正文|卷[零一二三四五六七八九十百千万〇0-9]+)[ \t\u3000\u00A0]+[^\n]{1,36}$""",
                example = "正文 第一节 初入江湖",
                serialNumber = 5,
            ),
            TocRule(
                id = NO_SPLIT_RULE_ID,
                enable = true,
                name = "按字数兜底切分（无正则）",
                rule = "",
                example = "每约 1 万字自动切为一节",
                serialNumber = 999,
            ),
        )

        private fun nextUserRuleId(existing: List<TocRule>): Int =
            maxOf(USER_ID_BASE, (existing.maxOfOrNull { it.id } ?: (USER_ID_BASE - 1)) + 1)

        fun isValidRegex(regex: String): Boolean =
            runCatching { Pattern.compile(regex, Pattern.MULTILINE) }.isSuccess

        /** 在已建库的 `.slb` 章节缓存上实时预览目录规则命中情况（纯计算，无文件修改）。 */
        fun previewOnChapterFile(
            chapterFile: ChapterFile,
            regex: String,
            maxSampleTitles: Int = 6,
            maxCharsToScan: Int = 1_500_000,
            requireSingleLine: Boolean = true,
            maxTitleLength: Int = 40,
        ): TocPreviewResult {
            val clean = regex.trim()
            if (clean.isEmpty()) {
                val est = ((chapterFile.totalChars + 9_999L) / 10_000L).toInt().coerceAtLeast(1)
                val hits = (1..minOf(est, maxSampleTitles)).map { TocPreviewHit(it, "第${it}节") }
                return TocPreviewResult(
                    matchCount = est,
                    sampleTitles = hits.map { it.title },
                    scannedLines = 0,
                    sampleHits = hits,
                )
            }
            val pattern = try {
                Pattern.compile(clean, Pattern.MULTILINE)
            } catch (_: Exception) {
                return TocPreviewResult(0, emptyList(), 0, invalidRegex = true)
            }
            var scannedChars = 0
            var scannedLines = 0
            var matches = 0
            val samples = ArrayList<String>(maxSampleTitles)
            val hits = ArrayList<TocPreviewHit>(maxSampleTitles)
            var buf: CharArray? = null
            val sentinel = PreviewSentinelSlice()
            val matcher = pattern.matcher(sentinel)

            for (ch in 0 until chapterFile.chapterCount) {
                if (scannedChars >= maxCharsToScan) break
                val len = chapterFile.chapterChars(ch)
                val chars = chapterFile.readChapterInto(ch, buf)
                buf = chars
                var pos = 0
                while (pos < len && scannedChars < maxCharsToScan) {
                    var end = pos
                    while (end < len && chars[end] != '\n' && chars[end] != '\r') end++
                    val lineLen = end - pos
                    scannedChars += lineLen + 1
                    scannedLines++
                    // C01: same trimmed candidate range/length and 1:1 matching view as
                    // TextPreprocessor. The sample title is always sliced from the raw line.
                    val candidate = ChapterMatchView.candidate(chars, pos, end, maxTitleLength)
                    if (candidate != null) {
                        val view = CharArray(candidate.length)
                        ChapterMatchView.normalizeCandidate(chars, candidate.start, candidate.endExclusive, view)
                        sentinel.set(view, 0, candidate.length)
                        matcher.reset(sentinel)
                        if (matcher.find()) {
                            matches++
                            if (samples.size < maxSampleTitles) {
                                val title = String(chars, candidate.start, candidate.length)
                                samples.add(title)
                                hits.add(TocPreviewHit(scannedLines, title))
                            }
                        }
                    }
                    pos = if (end < len && chars[end] == '\r' && end + 1 < len && chars[end + 1] == '\n') {
                        end + 2
                    } else {
                        end + 1
                    }
                }
            }
            return TocPreviewResult(
                matchCount = matches,
                sampleTitles = samples,
                scannedLines = scannedLines,
                sampleHits = hits,
            )
        }

        private class PreviewSentinelSlice : CharSequence {
            private var buf: CharArray = CharArray(0)
            private var offset = 0
            private var n = 0
            fun set(b: CharArray, start: Int, len: Int) {
                buf = b
                offset = start
                n = len
            }
            override val length: Int get() = n + 1
            override fun get(index: Int): Char = if (index == 0) '\n' else buf[offset + index - 1]
            override fun subSequence(startIndex: Int, endIndex: Int): CharSequence {
                val sb = StringBuilder(endIndex - startIndex)
                for (k in startIndex until endIndex) sb.append(get(k))
                return sb
            }
            override fun toString(): String = subSequence(0, length).toString()
        }
    }
}
