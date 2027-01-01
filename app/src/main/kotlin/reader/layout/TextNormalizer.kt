package reader.layout

/**
 * 标点清洗：把中文语境里的半角标点转成全角，排版引擎才能按全角标点挤压/悬挂。
 * 真正干活的是 [TextCleaner.normalizePunct]（原地字符数组、无分配、幂等）。
 *
 * 必须在记录任何阅读进度偏移之前完成（`...` → `……`、`--` → `——` 会缩短文本）。
 */
object TextNormalizer {
    fun fullWidthPunctuation(text: String): String {
        var trigger = false
        for (ch in text) {
            if (ch == ',' || ch == '.' || ch == ';' || ch == ':' || ch == '!' || ch == '?' ||
                ch == '(' || ch == '"' || ch == '-'
            ) {
                trigger = true
                break
            }
        }
        if (!trigger) return text

        var buf = CharArray(256)
        val sb = StringBuilder(text.length)
        var start = 0
        while (true) {
            val nl = text.indexOf('\n', start)
            val end = if (nl < 0) text.length else nl
            val len = end - start
            if (len > buf.size) buf = CharArray(maxOf(len, buf.size * 2))
            text.toCharArray(buf, 0, start, end)
            val m = TextCleaner.normalizePunct(buf, len)
            sb.append(buf, 0, m)
            if (nl < 0) break
            sb.append('\n')
            start = nl + 1
        }
        return sb.toString()
    }
}
