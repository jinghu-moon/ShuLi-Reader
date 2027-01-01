package reader.layout

/**
 * 目录规则，字段与 Legado 的 txtTocRule.json 一致。
 * 规则按单行匹配：每行前补 `\n` 交给 `Pattern.MULTILINE` 正则，保持 `^`、`$`、`(?<=[　\s])` 语义。
 */
data class TocRule(
    val id: Int,
    val enable: Boolean,
    val name: String,
    val rule: String,
    val example: String = "",
    val serialNumber: Int = 0,
)

object TocRules {
    /** 解析 txtTocRule.json。零外部依赖，JVM 与 Android 行为一致。 */
    fun parse(json: String): List<TocRule> {
        val root = MiniJson(json).parse()
        val arr = root as? List<*> ?: throw IllegalArgumentException("目录规则文件应当是一个 JSON 数组")
        return arr.mapNotNull { o ->
            val m = o as? Map<*, *> ?: return@mapNotNull null
            TocRule(
                id = (m["id"] as? Number)?.toInt() ?: 0,
                enable = m["enable"] as? Boolean ?: true,
                name = m["name"] as? String ?: "",
                rule = m["rule"] as? String ?: "",
                example = m["example"] as? String ?: "",
                serialNumber = (m["serialNumber"] as? Number)?.toInt() ?: 0,
            )
        }
    }
}

private class MiniJson(private val s: String) {
    private var i = 0

    fun parse(): Any? {
        val v = value()
        skipWs()
        if (i != s.length) fail("多余的内容")
        return v
    }

    private fun fail(msg: String): Nothing = throw IllegalArgumentException("JSON 解析失败（位置 $i）：$msg")
    private fun skipWs() { while (i < s.length && s[i].isWhitespace()) i++ }

    private fun value(): Any? {
        skipWs()
        if (i >= s.length) fail("意外的结尾")
        return when (val c = s[i]) {
            '{' -> obj()
            '[' -> arr()
            '"' -> str()
            't' -> literal("true", true)
            'f' -> literal("false", false)
            'n' -> literal("null", null)
            else -> if (c == '-' || c.isDigit()) num() else fail("意外的字符 '$c'")
        }
    }

    private fun literal(word: String, v: Any?): Any? {
        if (!s.startsWith(word, i)) fail("应为 $word")
        i += word.length
        return v
    }

    private fun num(): Number {
        val st = i
        if (s[i] == '-') i++
        while (i < s.length && (s[i].isDigit() || s[i] == '.' || s[i] == 'e' || s[i] == 'E' || s[i] == '+' || s[i] == '-')) i++
        return s.substring(st, i).toDouble()
    }

    private fun str(): String {
        i++
        val sb = StringBuilder()
        while (true) {
            if (i >= s.length) fail("字符串没有结束")
            val c = s[i++]
            when (c) {
                '"' -> return sb.toString()
                '\\' -> {
                    if (i >= s.length) fail("转义不完整")
                    when (val e = s[i++]) {
                        '"', '\\', '/' -> sb.append(e)
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            if (i + 4 > s.length) fail("\\u 转义不完整")
                            sb.append(s.substring(i, i + 4).toInt(16).toChar())
                            i += 4
                        }
                        else -> fail("未知转义 \\$e")
                    }
                }
                else -> sb.append(c)
            }
        }
    }

    private fun arr(): List<Any?> {
        i++
        val out = ArrayList<Any?>()
        skipWs()
        if (i < s.length && s[i] == ']') { i++; return out }
        while (true) {
            out += value()
            skipWs()
            if (i >= s.length) fail("数组没有结束")
            when (s[i++]) { ',' -> continue; ']' -> return out; else -> fail("数组里应为 , 或 ]") }
        }
    }

    private fun obj(): Map<String, Any?> {
        i++
        val out = LinkedHashMap<String, Any?>()
        skipWs()
        if (i < s.length && s[i] == '}') { i++; return out }
        while (true) {
            skipWs()
            if (i >= s.length || s[i] != '"') fail("对象的键应为字符串")
            val k = str()
            skipWs()
            if (i >= s.length || s[i++] != ':') fail("键后面应为 :")
            out[k] = value()
            skipWs()
            if (i >= s.length) fail("对象没有结束")
            when (s[i++]) { ',' -> continue; '}' -> return out; else -> fail("对象里应为 , 或 }") }
        }
    }
}
