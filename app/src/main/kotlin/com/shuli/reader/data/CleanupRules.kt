package com.shuli.reader.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.nio.CharBuffer
import java.util.UUID
import java.util.regex.Matcher
import java.util.regex.Pattern

/** 预编译后的净化规则：全书循环中复用，避免 `chapters × rules` 重复编译正则。 */
class CompiledCleanupRule internal constructor(
    val rule: CleanupRule,
    private val pattern: Pattern?,
    private val rawReplacement: String,
    private val hasReplacementMeta: Boolean = rawReplacement.indexOf('$') >= 0 || rawReplacement.indexOf('\\') >= 0,
) {
    fun countMatches(text: CharSequence): Int {
        if (rule.pattern.isEmpty()) return 0
        val p = pattern
        return if (p != null) {
            val m = p.matcher(text)
            var count = 0
            while (m.find()) count++
            count
        } else {
            countLiteral(text, rule.pattern)
        }
    }

    /** 应用规则并返回 `(结果文本, 命中数)`；0 命中时直接返回原对象零分配，且全程使用无锁 `StringBuilder`。 */
    fun apply(text: CharSequence): Pair<CharSequence, Int> {
        if (!rule.enabled || rule.pattern.isEmpty()) return text to 0
        val p = pattern
        return if (p != null) {
            val m = p.matcher(text)
            if (!m.find()) return text to 0
            val sb = StringBuilder(text.length)
            var lastEnd = 0
            var hits = 0
            do {
                hits++
                sb.append(text, lastEnd, m.start())
                if (rawReplacement.isNotEmpty()) {
                    if (hasReplacementMeta) {
                        appendRegexReplacement(sb, m, rawReplacement)
                    } else {
                        sb.append(rawReplacement)
                    }
                }
                lastEnd = m.end()
            } while (m.find())
            sb.append(text, lastEnd, text.length)
            sb to hits
        } else {
            applyLiteral(text, rule.pattern, rule.replacement)
        }
    }
}

/** 兼容 Java `Matcher.appendReplacement` 的无锁 `StringBuilder` 实现（支持 `$0..$N`、`\$`、`\\`）。 */
private fun appendRegexReplacement(sb: StringBuilder, m: Matcher, replacement: String) {
    var i = 0
    val len = replacement.length
    val groupCount = m.groupCount()
    while (i < len) {
        val c = replacement[i]
        if (c == '\\' && i + 1 < len) {
            sb.append(replacement[i + 1])
            i += 2
        } else if (c == '$' && i + 1 < len && replacement[i + 1] in '0'..'9') {
            var ref = replacement[i + 1] - '0'
            i += 2
            while (i < len && replacement[i] in '0'..'9') {
                val nextRef = ref * 10 + (replacement[i] - '0')
                if (nextRef <= groupCount) {
                    ref = nextRef
                    i++
                } else {
                    break
                }
            }
            if (ref <= groupCount) {
                val g = m.group(ref)
                if (g != null) sb.append(g)
            }
        } else {
            sb.append(c)
            i++
        }
    }
}

private fun countLiteral(text: CharSequence, needle: String): Int {
    val nLen = needle.length
    val tLen = text.length
    if (nLen == 0 || tLen < nLen) return 0
    val first = needle[0]
    var count = 0
    var i = 0
    val limit = tLen - nLen
    while (i <= limit) {
        if (text[i] == first && matchesAt(text, i, needle)) {
            count++
            i += nLen
        } else {
            i++
        }
    }
    return count
}

private fun applyLiteral(text: CharSequence, needle: String, replacement: String): Pair<CharSequence, Int> {
    val nLen = needle.length
    val tLen = text.length
    if (nLen == 0 || tLen < nLen) return text to 0
    val first = needle[0]
    var sb: StringBuilder? = null
    var last = 0
    var hits = 0
    var i = 0
    val limit = tLen - nLen
    while (i <= limit) {
        if (text[i] == first && matchesAt(text, i, needle)) {
            val out = sb ?: StringBuilder(tLen + 32).also { sb = it }
            out.append(text, last, i)
            out.append(replacement)
            hits++
            i += nLen
            last = i
        } else {
            i++
        }
    }
    val out = sb ?: return text to 0
    out.append(text, last, tLen)
    return out to hits
}

private fun matchesAt(text: CharSequence, offset: Int, needle: String): Boolean {
    for (j in 1 until needle.length) {
        if (text[offset + j] != needle[j]) return false
    }
    return true
}

/** 正文净化 / 批量替换规则（支持纯文本或正则）。 */
data class CleanupRule(
    val id: String,
    val name: String,
    val pattern: String,
    val replacement: String = "",
    val isRegex: Boolean = false,
    val enabled: Boolean = true,
)

class CleanupRuleStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _rules = MutableStateFlow(loadRules())
    val rules: StateFlow<List<CleanupRule>> = _rules.asStateFlow()

    fun addOrUpdate(rule: CleanupRule) {
        val current = _rules.value
        val idx = current.indexOfFirst { it.id == rule.id }
        val next = if (idx >= 0) {
            current.toMutableList().also { it[idx] = rule }
        } else {
            current + rule
        }
        persist(next)
        _rules.value = next
    }

    fun toggleEnabled(id: String) {
        val next = _rules.value.map { if (it.id == id) it.copy(enabled = !it.enabled) else it }
        persist(next)
        _rules.value = next
    }

    fun delete(id: String) {
        val next = _rules.value.filterNot { it.id == id }
        persist(next)
        _rules.value = next
    }

    fun createNew(name: String, pattern: String, replacement: String, isRegex: Boolean): CleanupRule? {
        val cleanName = name.trim().ifBlank { pattern.trim().take(16) }
        if (pattern.isEmpty()) return null
        if (isRegex && runCatching { Regex(pattern) }.isFailure) return null
        val rule = CleanupRule(
            id = "rule_${UUID.randomUUID().toString().take(8)}",
            name = cleanName,
            pattern = pattern,
            replacement = replacement,
            isRegex = isRegex,
            enabled = true,
        )
        addOrUpdate(rule)
        return rule
    }

    fun reload() {
        _rules.value = loadRules()
    }

    private fun loadRules(): List<CleanupRule> {
        val raw = prefs.getString(KEY_RULES_JSON, null) ?: return defaultRules()
        return runCatching {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val id = o.optString("id")
                    val pattern = o.optString("pattern")
                    if (id.isNotEmpty() && pattern.isNotEmpty()) {
                        add(
                            CleanupRule(
                                id = id,
                                name = o.optString("name").ifBlank { pattern.take(16) },
                                pattern = pattern,
                                replacement = o.optString("replacement", ""),
                                isRegex = o.optBoolean("isRegex", false),
                                enabled = o.optBoolean("enabled", true),
                            ),
                        )
                    }
                }
            }
        }.getOrDefault(defaultRules())
    }

    private fun persist(list: List<CleanupRule>) {
        val arr = JSONArray()
        for (r in list) {
            arr.put(
                JSONObject().apply {
                    put("id", r.id)
                    put("name", r.name)
                    put("pattern", r.pattern)
                    put("replacement", r.replacement)
                    put("isRegex", r.isRegex)
                    put("enabled", r.enabled)
                },
            )
        }
        prefs.edit().putString(KEY_RULES_JSON, arr.toString()).apply()
    }

    companion object {
        const val PREFS_NAME = "cleanup_rules_v1"
        private const val KEY_RULES_JSON = "rules_json"

        fun defaultRules(): List<CleanupRule> = listOf(
            CleanupRule(
                id = "builtin_tickets",
                name = "去除求票/推荐语",
                pattern = """(（|\()?(求月票|求推荐票|求订阅|求收藏|求打赏)[！!。~]*(\)|）)?""",
                replacement = "",
                isRegex = true,
                enabled = true,
            ),
            CleanupRule(
                id = "builtin_url",
                name = "去除网址水印",
                pattern = """(?i)(https?://|www\.)[a-z0-9\-._~:/?#\[\]@!$&'()*+,;=%]+""",
                replacement = "",
                isRegex = true,
                enabled = false,
            ),
            CleanupRule(
                id = "builtin_ps",
                name = "去除 PS 附言",
                pattern = """(?m)^PS[:：].*$""",
                replacement = "",
                isRegex = true,
                enabled = false,
            ),
        )

        /** 预编译单条规则；无效正则返回 null。 */
        fun compileRule(rule: CleanupRule): CompiledCleanupRule? {
            if (rule.pattern.isEmpty()) return null
            if (!rule.isRegex) return CompiledCleanupRule(rule, null, rule.replacement, hasReplacementMeta = false)
            val compiled = runCatching { Pattern.compile(rule.pattern) }.getOrNull() ?: return null
            return CompiledCleanupRule(rule, compiled, Matcher.quoteReplacement(rule.replacement))
        }

        /** 预编译多条已启用规则。 */
        fun compileActiveRules(rules: List<CleanupRule>): List<CompiledCleanupRule> =
            rules.mapNotNull { if (it.enabled) compileRule(it) else null }

        /** 纯文本 / 正则计数预览（供单测与弹窗命中预览，不触发多余 String 拷贝）。 */
        fun countMatches(text: CharSequence, rule: CleanupRule): Int {
            val compiled = compileRule(rule) ?: return 0
            return compiled.countMatches(text)
        }

        /** 按规则执行一次替换并统计命中次数（零 lambda MatchResult 分配）。 */
        fun applyRule(text: String, rule: CleanupRule): Pair<String, Int> {
            val compiled = (if (rule.enabled) compileRule(rule) else null) ?: return text to 0
            val (out, hits) = compiled.apply(text)
            return (if (hits == 0) text else out.toString()) to hits
        }

        /** 直接对字符数组切片预览命中数（供后台异步统计，零 String 拷贝）。 */
        fun countMatchesChars(chars: CharArray, length: Int, compiled: CompiledCleanupRule): Int =
            compiled.countMatches(CharBuffer.wrap(chars, 0, length))
    }
}
