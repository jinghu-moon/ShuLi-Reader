package reader.layout

/** 章节编辑的最小变更区间（通过公共前缀 + 公共后缀计算）。 */
data class TextEdit(
    val start: Int,
    val oldEnd: Int,
    val newEnd: Int,
) {
    val delta: Int get() = newEnd - oldEnd
}

/** 修订记录的上下文与变更切片（用于历史面板渲染红删绿增内联 Diff）。 */
data class DiffSnippet(
    val oldSnippet: String,
    val newSnippet: String,
    val contextBefore: String,
    val contextAfter: String,
)

/**
 * 编辑偏移自愈工具：
 * 保存章节修订后，用 O(N) 公共前缀/后缀定位变更区间，自动平移后续书签/划线偏移。
 */
object EditDiff {
    fun compute(oldText: CharSequence, newText: CharSequence): TextEdit? {
        val oldLen = oldText.length
        val newLen = newText.length
        var prefix = 0
        val minLen = minOf(oldLen, newLen)
        while (prefix < minLen && oldText[prefix] == newText[prefix]) prefix++
        if (prefix == oldLen && prefix == newLen) return null

        var suffix = 0
        val maxSuffix = minLen - prefix
        while (suffix < maxSuffix && oldText[oldLen - 1 - suffix] == newText[newLen - 1 - suffix]) {
            suffix++
        }
        return TextEdit(
            start = prefix,
            oldEnd = oldLen - suffix,
            newEnd = newLen - suffix,
        )
    }

    /** 提取紧凑可读的 diff 片段与前后文（防止超长编辑把历史 JSON 撑爆）。 */
    fun extractSnippet(
        oldText: CharSequence,
        newText: CharSequence,
        edit: TextEdit,
        contextChars: Int = 14,
        maxSnippetChars: Int = 120,
    ): DiffSnippet {
        val ctxStart = (edit.start - contextChars).coerceAtLeast(0)
        val ctxEndOld = (edit.oldEnd + contextChars).coerceAtMost(oldText.length)
        val oldSliceEnd = minOf(edit.oldEnd, edit.start + maxSnippetChars)
        val newSliceEnd = minOf(edit.newEnd, edit.start + maxSnippetChars)
        val rawOld = oldText.subSequence(edit.start, oldSliceEnd).toString().replace('\n', '↵')
        val rawNew = newText.subSequence(edit.start, newSliceEnd).toString().replace('\n', '↵')
        val clippedOld = if (edit.oldEnd > oldSliceEnd) "$rawOld…" else rawOld
        val clippedNew = if (edit.newEnd > newSliceEnd) "$rawNew…" else rawNew
        return DiffSnippet(
            oldSnippet = clippedOld,
            newSnippet = clippedNew,
            contextBefore = oldText.subSequence(ctxStart, edit.start).toString().replace('\n', ' '),
            contextAfter = oldText.subSequence(edit.oldEnd, ctxEndOld).toString().replace('\n', ' '),
        )
    }

    /** 修正单个字符偏移（如书签或阅读进度锚点）。 */
    fun healOffset(offset: Int, edit: TextEdit): Int = when {
        offset <= edit.start -> offset
        offset >= edit.oldEnd -> (offset + edit.delta).coerceAtLeast(0)
        else -> edit.newEnd
    }

    /** 修正划线区间 `[start, end)`；若整个区间被删除则返回 `null`。 */
    fun healSpan(spanStart: Int, spanEnd: Int, edit: TextEdit): Pair<Int, Int>? {
        val s = spanStart.coerceAtLeast(0)
        val e = spanEnd.coerceAtLeast(s)
        return when {
            e <= edit.start -> s to e
            s >= edit.oldEnd -> (s + edit.delta) to (e + edit.delta)
            else -> {
                val ns = minOf(s, edit.start)
                val ne = if (e <= edit.oldEnd) {
                    maxOf(ns, edit.start)
                } else {
                    maxOf(ns, e + edit.delta)
                }
                if (ne <= ns) null else ns to ne
            }
        }
    }
}
