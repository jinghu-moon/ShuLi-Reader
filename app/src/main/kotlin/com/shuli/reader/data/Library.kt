package com.shuli.reader.data

/** 本地书库中的一本书（正文以预处理后的 `.slb` 二进制章节缓存作为唯一权威源）。 */
data class LocalBook(
    val id: String,
    val title: String,
    val sourceName: String,
    val charset: String,
    val byteSize: Long,
    val chapterCount: Int,
    val totalChars: Long,
    val importedAt: Long,
    val lastChapter: Int,
    val lastCharOffset: Int,
    val progress: Float,
    /** N05: monotonic generation of the persisted visible reading position. */
    val lastReadSeq: Long = 0L,
    /** N06: completion is an explicit event, separate from the displayed progress percent. */
    val isFinished: Boolean = false,
    val rulesVersion: Int,
    val lastReadAt: Long? = null,
    val isPinned: Boolean = false,
    val editCount: Int = 0,
    /** 可选外部写回目标 URI（如 SAF 可写文件）；运行期绝不直接读取它。 */
    val linkedSourceUri: String? = null,
    val syncToSource: Boolean = false,
    val prefersCrlf: Boolean = false,
    val isIndexing: Boolean = false,
    /** 所属书架分组 ID；`null` 表示位于书架顶层。 */
    val groupId: String? = null,
    /** 手动排序序号（越小越靠前）；未手动排过时保持 `Int.MAX_VALUE`。 */
    val manualOrder: Int = Int.MAX_VALUE,
    /** 书籍元数据：作者、简介、标签、自定义封面文件名（位于 `library/covers/`）、上次使用的目录规则 ID。 */
    val author: String = "",
    val summary: String = "",
    val tags: List<String> = emptyList(),
    val customCoverFile: String? = null,
    val tocRuleId: Int? = null,
    /** 程序化封面样式："solid" | "linen" | "mist" | "frame"。 */
    val coverStyle: String = "solid",
    /** 程序化封面自定义底色 ARGB；`null` 表示使用按书名散列的默认色盘。 */
    val coverColorArgb: Int? = null,
)

/** 书架分组 / 合集（一本书最多归属一个分组，解散分组不会删除书籍）。 */
data class BookGroup(
    val id: String,
    val name: String,
    val createdAt: Long,
    val isPinned: Boolean = false,
    /** 手动排序序号（越小越靠前）；未手动排过时保持 `Int.MAX_VALUE`。 */
    val manualOrder: Int = Int.MAX_VALUE,
)

/** 章节编辑修订记录（包含前后文切片与精确 diff 片段，用于修订历史与一键还原）。 */
data class ChapterRevision(
    val id: String,
    val bookId: String,
    val chapterIndex: Int,
    val chapterTitle: String,
    val editStart: Int,
    val oldSnippet: String,
    val newSnippet: String,
    val contextBefore: String,
    val contextAfter: String,
    val delta: Int,
    val timestamp: Long,
    /** "quick" | "chapter" | "replace_all" | "revert" */
    val source: String,
)
