package com.shuli.reader.data

import org.json.JSONArray
import org.json.JSONObject

/** 书架自动聚合方式（对应 demo 的 聚合方式：手动 / 标签 / 作者 / 状态）。 */
enum class ShelfGroupSource(val label: String) {
    Manual("手动"),
    Tag("标签"),
    Author("作者"),
    Status("状态"),
}

/** 自定义分类的自动匹配规则。字段为空/any 表示不限制该条件。 */
data class ShelfCategoryRule(
    /** "all" 全部满足 / "any" 任一满足 */
    val matchMode: String = "all",
    /** "any" | "reading" | "unread" | "finished" */
    val status: String = "any",
    val tags: List<String> = emptyList(),
    /** "any" | "small" (<5MB) | "large" (>=10MB) */
    val size: String = "any",
    val revised: Boolean = false,
    val notes: Boolean = false,
    val pendingSync: Boolean = false,
)

/** 书架自定义分类：可手动选书，也可开启规则自动归类。 */
data class ShelfCustomCategory(
    val id: String,
    val name: String,
    val visible: Boolean = true,
    val useRule: Boolean = false,
    val bookIds: List<String> = emptyList(),
    val rule: ShelfCategoryRule = ShelfCategoryRule(),
) {
    /** O(1) 手动成员查询索引（不参与 equals/hashCode/序列化）。 */
    @Transient
    val bookIdSet: Set<String> = if (bookIds.size <= 4) emptySet() else HashSet(bookIds)

    fun containsBook(bookId: String): Boolean =
        if (bookIdSet.isNotEmpty()) bookId in bookIdSet else bookId in bookIds
}

object ShelfCategoryCodec {
    fun encode(categories: List<ShelfCustomCategory>): String = JSONArray().apply {
        categories.forEach { cat ->
            put(JSONObject().apply {
                put("id", cat.id)
                put("name", cat.name)
                put("visible", cat.visible)
                put("useRule", cat.useRule)
                put("bookIds", JSONArray(cat.bookIds))
                put("rule", JSONObject().apply {
                    put("matchMode", cat.rule.matchMode)
                    put("status", cat.rule.status)
                    put("tags", JSONArray(cat.rule.tags))
                    put("size", cat.rule.size)
                    put("revised", cat.rule.revised)
                    put("notes", cat.rule.notes)
                    put("pendingSync", cat.rule.pendingSync)
                })
            })
        }
    }.toString()

    fun decode(raw: String?): List<ShelfCustomCategory> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val r = o.optJSONObject("rule")
                val tags = r?.optJSONArray("tags")?.let { ta ->
                    (0 until ta.length()).mapNotNull { ti -> ta.optString(ti).takeIf { it.isNotBlank() } }
                } ?: emptyList()
                val ids = o.optJSONArray("bookIds")?.let { ia ->
                    (0 until ia.length()).mapNotNull { ii -> ia.optString(ii).takeIf { it.isNotBlank() } }
                } ?: emptyList()
                ShelfCustomCategory(
                    id = o.optString("id").ifBlank { "cat-$i" },
                    name = o.optString("name").take(14),
                    visible = o.optBoolean("visible", true),
                    useRule = o.optBoolean("useRule", false),
                    bookIds = ids,
                    rule = ShelfCategoryRule(
                        matchMode = r?.optString("matchMode", "all") ?: "all",
                        status = r?.optString("status", "any") ?: "any",
                        tags = tags,
                        size = r?.optString("size", "any") ?: "any",
                        revised = r?.optBoolean("revised", false) ?: false,
                        notes = r?.optBoolean("notes", false) ?: false,
                        pendingSync = r?.optBoolean("pendingSync", false) ?: false,
                    ),
                )
            }
        }.getOrDefault(emptyList())
    }
}

object ShelfCategoryMatcher {
    fun matches(
        category: ShelfCustomCategory,
        book: LocalBook,
        noteCount: Int = 0,
        pendingSync: Boolean = book.syncToSource && book.linkedSourceUri != null,
        libraryTags: Set<String> = emptySet(),
    ): Boolean {
        if (!category.useRule) return category.containsBook(book.id)
        return matchesRule(category.rule, book, noteCount, pendingSync, libraryTags)
    }

    fun matchesRule(
        rule: ShelfCategoryRule,
        book: LocalBook,
        noteCount: Int = 0,
        pendingSync: Boolean = book.syncToSource && book.linkedSourceUri != null,
        libraryTags: Set<String> = emptySet(),
    ): Boolean {
        val matchAny = rule.matchMode == "any"
        var hasCheck = false
        var allOk = true
        var anyOk = false

        when (rule.status) {
            "reading" -> {
                val ok = book.progress > 0f && book.progress < 1f
                hasCheck = true; if (ok) anyOk = true else allOk = false
            }
            "unread" -> {
                val ok = book.progress <= 0f
                hasCheck = true; if (ok) anyOk = true else allOk = false
            }
            "finished" -> {
                val ok = book.progress >= 1f
                hasCheck = true; if (ok) anyOk = true else allOk = false
            }
        }
        if (matchAny && anyOk) return true
        if (!matchAny && !allOk) return false

        if (rule.tags.isNotEmpty()) {
            val ok = rule.tags.any { tag -> book.tags.any { it.equals(tag, ignoreCase = true) } }
            hasCheck = true; if (ok) anyOk = true else allOk = false
            if (matchAny && anyOk) return true
            if (!matchAny && !allOk) return false
        }
        when (rule.size) {
            "small" -> {
                val ok = book.byteSize < 5L * 1024 * 1024
                hasCheck = true; if (ok) anyOk = true else allOk = false
            }
            "large" -> {
                val ok = book.byteSize >= 10L * 1024 * 1024
                hasCheck = true; if (ok) anyOk = true else allOk = false
            }
        }
        if (matchAny && anyOk) return true
        if (!matchAny && !allOk) return false

        if (rule.revised) {
            val ok = book.editCount > 0
            hasCheck = true; if (ok) anyOk = true else allOk = false
            if (matchAny && anyOk) return true
            if (!matchAny && !allOk) return false
        }
        if (rule.notes) {
            val ok = noteCount > 0
            hasCheck = true; if (ok) anyOk = true else allOk = false
            if (matchAny && anyOk) return true
            if (!matchAny && !allOk) return false
        }
        if (rule.pendingSync) {
            hasCheck = true; if (pendingSync) anyOk = true else allOk = false
        }
        if (!hasCheck) return false
        return if (matchAny) anyOk else allOk
    }

    fun hasCondition(rule: ShelfCategoryRule): Boolean =
        rule.status != "any" ||
            rule.tags.isNotEmpty() ||
            rule.size != "any" ||
            rule.revised ||
            rule.notes ||
            rule.pendingSync

    fun describe(rule: ShelfCategoryRule): String {
        val parts = ArrayList<String>()
        when (rule.status) {
            "reading" -> parts += "在读"
            "unread" -> parts += "未开始"
            "finished" -> parts += "已读完"
        }
        if (rule.tags.isNotEmpty()) parts += "标签:${rule.tags.joinToString("/")}"
        when (rule.size) {
            "small" -> parts += "<5MB"
            "large" -> parts += "≥10MB"
        }
        if (rule.revised) parts += "有修订"
        if (rule.notes) parts += "有书签"
        if (rule.pendingSync) parts += "待写回"
        if (parts.isEmpty()) return "尚未勾选规则条件"
        return parts.joinToString(if (rule.matchMode == "any") " 或 " else " + ")
    }
}

/** Demo 默认的书架分类开关 / 信息字段，供设置模型与弹窗预设复用。 */
val DEFAULT_SHELF_ENABLED_FILTERS: Set<String> = setOf("reading", "unread", "finished", "revised")
val DEFAULT_SHELF_LIST_META: Set<String> = setOf("author", "chapters", "size")
val DEFAULT_SHELF_LIST_BADGES: Set<String> = setOf("progress", "revised", "pin", "pendingSync")
val DEFAULT_SHELF_GRID_BADGES: Set<String> = setOf("progressBar", "revised", "pin", "pendingSync")

val SHELF_FILTER_CATALOG: List<Pair<String, String>> = listOf(
    "reading" to "在读",
    "unread" to "未开始",
    "finished" to "已读完",
    "revised" to "有修订",
    "notes" to "有书签",
    "pinned" to "已置顶",
    "pendingSync" to "待写回",
)
val SHELF_LIST_META_FIELDS: List<Pair<String, String>> = listOf(
    "author" to "作者",
    "tag" to "标签",
    "chapters" to "章节数",
    "size" to "文件大小",
    "encoding" to "文件编码",
    "lastRead" to "最后阅读",
)
val SHELF_LIST_BADGE_FIELDS: List<Pair<String, String>> = listOf(
    "progress" to "阅读进度",
    "revised" to "修订角标",
    "pin" to "置顶标识",
    "pendingSync" to "待写回",
)
val SHELF_GRID_BADGE_FIELDS: List<Pair<String, String>> = listOf(
    "progressBar" to "底边进度条",
    "revised" to "修订角标",
    "pin" to "置顶标识",
    "pendingSync" to "待写回圆点",
)
val SHELF_GRID_SUB_FIELDS: List<Pair<String, String>> = listOf(
    "progress" to "阅读进度",
    "author" to "作者",
    "chapters" to "章节数",
    "tag" to "标签",
    "none" to "隐藏",
)
