package com.shuli.reader.ui.pages

import androidx.compose.ui.graphics.Color
import com.shuli.reader.data.BookGroup
import com.shuli.reader.data.LocalBook
import com.shuli.reader.data.ShelfGroupDisplay
import com.shuli.reader.data.ShelfGroupSource
import com.shuli.reader.data.ShelfListDensity
import com.shuli.reader.data.ShelfCustomCategory
import com.shuli.reader.data.ShelfSort
import com.shuli.reader.data.ShelfViewMode
import com.shuli.reader.data.DEFAULT_SHELF_ENABLED_FILTERS
import com.shuli.reader.data.DEFAULT_SHELF_GRID_BADGES
import com.shuli.reader.data.DEFAULT_SHELF_LIST_BADGES
import com.shuli.reader.data.DEFAULT_SHELF_LIST_META
import com.shuli.reader.data.SHELF_GRID_SUB_FIELDS
import java.util.Locale

/** 书架显示配置快照：与阅读排版解耦，避免修改字号等参数时触发书架重组。 */
data class ShelfDisplayConfig(
    val sortMode: ShelfSort = ShelfSort.RecentRead,
    val sortAscending: Boolean = false,
    val pinFirst: Boolean = true,
    val gridColumns: Int = 3,
    val listDensity: ShelfListDensity = ShelfListDensity.Standard,
    val groupDisplay: ShelfGroupDisplay = ShelfGroupDisplay.Mixed,
    val showContinueCard: Boolean = true,
    val showFilterTabs: Boolean = true,
    val showProgress: Boolean = true,
    val showRevisionBadge: Boolean = true,
    val pureCover: Boolean = false,
    val showCover: Boolean = true,
    val compactHeader: Boolean = false,
    val groupSource: ShelfGroupSource = ShelfGroupSource.Manual,
    val hideZeroFilters: Boolean = true,
    val enabledFilters: Set<String> = DEFAULT_SHELF_ENABLED_FILTERS,
    val listMeta: Set<String> = DEFAULT_SHELF_LIST_META,
    val listBadges: Set<String> = DEFAULT_SHELF_LIST_BADGES,
    val gridBadges: Set<String> = DEFAULT_SHELF_GRID_BADGES,
    val gridSubField: String = "progress",
    val customCategories: List<ShelfCustomCategory> = emptyList(),
)

/** 状态筛选。 */
internal enum class ShelfFilter(val label: String) {
    All("全部"),
    Reading("在读"),
    Unread("未开始"),
    Finished("已读完"),
}

/** 可动态组合的书架分类胶囊（系统状态/属性 + 自定义分类）。 */
internal data class ShelfFilterPill(
    val key: String,
    val label: String,
    val count: Int,
    val isRule: Boolean = false,
)

/** 书架视图预设（对齐 demo 的 阅读模式 / 精校管理 / 大书库）。 */
internal object ShelfViewPresets {
    const val Reading = "reading"
    const val Proofread = "proofread"
    const val Library = "library"

    val all = listOf(Reading to "阅读模式", Proofread to "精校管理", Library to "大书库")
    /** 预设是否处于激活状态（与 demo 的 getActivePresetId 判定一致）。 */
    fun activeId(display: ShelfDisplayConfig, viewMode: ShelfViewMode): String? {
        val isGrid = viewMode == ShelfViewMode.Grid
        for ((id, _) in all) {
            when (id) {
                Reading -> {
                    if (isGrid && display.gridColumns == 3 && !display.pureCover &&
                        display.sortMode == ShelfSort.RecentRead && !display.sortAscending &&
                        display.groupDisplay == ShelfGroupDisplay.Mixed &&
                        display.groupSource == ShelfGroupSource.Manual &&
                        !display.compactHeader && display.showContinueCard
                    ) return id
                }
                Proofread -> {
                    if (!isGrid && display.listDensity == ShelfListDensity.Standard && display.showCover &&
                        display.sortMode == ShelfSort.RecentEdit && !display.sortAscending &&
                        display.groupDisplay == ShelfGroupDisplay.Flat &&
                        display.groupSource == ShelfGroupSource.Manual &&
                        !display.compactHeader && !display.showContinueCard
                    ) return id
                }
                Library -> {
                    if (!isGrid && display.listDensity == ShelfListDensity.Compact && !display.showCover &&
                        display.sortMode == ShelfSort.Title && display.sortAscending &&
                        display.groupDisplay == ShelfGroupDisplay.GroupsFirst &&
                        display.groupSource == ShelfGroupSource.Tag &&
                        display.compactHeader && !display.showContinueCard
                    ) return id
                }
            }
        }
        return null
    }

    fun apply(
        presetId: String,
        current: ShelfDisplayConfig,
    ): Pair<ShelfDisplayConfig, ShelfViewMode> = when (presetId) {
        Reading -> current.copy(
            sortMode = ShelfSort.RecentRead,
            sortAscending = false,
            gridColumns = 3,
            pureCover = false,
            groupDisplay = ShelfGroupDisplay.Mixed,
            groupSource = ShelfGroupSource.Manual,
            compactHeader = false,
            showContinueCard = true,
            showFilterTabs = true,
            gridBadges = setOf("progressBar", "pin"),
            gridSubField = "progress",
        ) to ShelfViewMode.Grid

        Proofread -> current.copy(
            listDensity = ShelfListDensity.Standard,
            showCover = true,
            sortMode = ShelfSort.RecentEdit,
            sortAscending = false,
            groupDisplay = ShelfGroupDisplay.Flat,
            groupSource = ShelfGroupSource.Manual,
            compactHeader = false,
            showContinueCard = false,
            showFilterTabs = true,
            enabledFilters = setOf("reading", "unread", "finished", "revised", "notes", "pendingSync"),
            listMeta = setOf("author", "chapters", "size", "encoding"),
            listBadges = setOf("progress", "revised", "pin", "pendingSync"),
        ) to ShelfViewMode.List

        Library -> current.copy(
            listDensity = ShelfListDensity.Compact,
            showCover = false,
            sortMode = ShelfSort.Title,
            sortAscending = true,
            groupDisplay = ShelfGroupDisplay.GroupsFirst,
            groupSource = ShelfGroupSource.Tag,
            compactHeader = true,
            showContinueCard = false,
            showFilterTabs = true,
            listMeta = setOf("author", "chapters", "size"),
            listBadges = setOf("progress", "pin"),
        ) to ShelfViewMode.List

        else -> current to ShelfViewMode.Grid
    }

    fun defaultConfig(
        keepCustomCategories: List<ShelfCustomCategory> = emptyList(),
    ): ShelfDisplayConfig = ShelfDisplayConfig(
        sortMode = ShelfSort.RecentEdit,
        sortAscending = false,
        pinFirst = true,
        gridColumns = 3,
        listDensity = ShelfListDensity.Standard,
        groupDisplay = ShelfGroupDisplay.Mixed,
        groupSource = ShelfGroupSource.Manual,
        showContinueCard = false,
        showFilterTabs = true,
        showProgress = true,
        showRevisionBadge = true,
        pureCover = false,
        showCover = true,
        compactHeader = false,
        hideZeroFilters = true,
        enabledFilters = DEFAULT_SHELF_ENABLED_FILTERS,
        listMeta = DEFAULT_SHELF_LIST_META,
        listBadges = DEFAULT_SHELF_LIST_BADGES,
        gridBadges = DEFAULT_SHELF_GRID_BADGES,
        gridSubField = "progress",
        customCategories = keepCustomCategories,
    )
}

internal sealed class ShelfEntry(
    val key: String,
    val isPinned: Boolean,
    val sortTitle: String,
    val sortAuthor: String,
    val hasAuthor: Boolean,
    val lastReadAt: Long,
    val importedAt: Long,
    val progress: Float,
    val byteSize: Long,
    val manualOrder: Int,
    val lastEditAt: Long,
) {
    class BookEntry(
        val book: LocalBook,
        lastEditAt: Long = 0L,
    ) : ShelfEntry(
        key = "b:${book.id}",
        isPinned = book.isPinned,
        sortTitle = book.title,
        sortAuthor = book.author,
        hasAuthor = book.author.isNotBlank(),
        lastReadAt = book.lastReadAt ?: 0L,
        importedAt = book.importedAt,
        progress = book.progress,
        byteSize = book.byteSize,
        manualOrder = book.manualOrder,
        lastEditAt = lastEditAt,
    )

    class GroupEntry(
        val group: BookGroup,
        val members: List<LocalBook>,
        lastEditAt: Long = 0L,
        val isVirtual: Boolean = false,
    ) : ShelfEntry(
        key = "g:${group.id}",
        isPinned = group.isPinned,
        sortTitle = group.name,
        sortAuthor = members.firstOrNull { it.author.isNotBlank() }?.author.orEmpty(),
        hasAuthor = members.any { it.author.isNotBlank() },
        lastReadAt = members.maxOfOrNull { it.lastReadAt ?: 0L } ?: 0L,
        importedAt = members.maxOfOrNull { it.importedAt } ?: group.createdAt,
        progress = if (members.isEmpty()) 0f else members.map { it.progress }.average().toFloat(),
        byteSize = members.sumOf { it.byteSize },
        manualOrder = group.manualOrder,
        lastEditAt = lastEditAt,
    )
}

internal fun shelfEntryComparator(
    sortMode: ShelfSort,
    ascending: Boolean,
    pinFirst: Boolean,
    groupsFirst: Boolean,
): Comparator<ShelfEntry> = Comparator { a, b ->
    if (pinFirst && a.isPinned != b.isPinned) {
        return@Comparator if (a.isPinned) -1 else 1
    }
    if (groupsFirst) {
        val aIsGroup = a is ShelfEntry.GroupEntry
        val bIsGroup = b is ShelfEntry.GroupEntry
        if (aIsGroup != bIsGroup) return@Comparator if (aIsGroup) -1 else 1
    }
    if (sortMode == ShelfSort.Manual) {
        val c1 = a.manualOrder.compareTo(b.manualOrder)
        if (c1 != 0) return@Comparator c1
        val c2 = b.lastReadAt.compareTo(a.lastReadAt)
        if (c2 != 0) return@Comparator c2
        return@Comparator b.importedAt.compareTo(a.importedAt)
    }
    val raw = when (sortMode) {
        ShelfSort.RecentRead -> a.lastReadAt.compareTo(b.lastReadAt)
        ShelfSort.RecentImport -> a.importedAt.compareTo(b.importedAt)
        ShelfSort.RecentEdit -> a.lastEditAt.compareTo(b.lastEditAt)
        ShelfSort.Title -> a.sortTitle.compareTo(b.sortTitle, ignoreCase = true)
        ShelfSort.Author -> {
            if (a.hasAuthor != b.hasAuthor) return@Comparator if (a.hasAuthor) -1 else 1
            a.sortAuthor.compareTo(b.sortAuthor, ignoreCase = true)
                .takeIf { it != 0 } ?: a.sortTitle.compareTo(b.sortTitle, ignoreCase = true)
        }
        ShelfSort.Progress -> a.progress.compareTo(b.progress)
        ShelfSort.Size -> a.byteSize.compareTo(b.byteSize)
        ShelfSort.Manual -> 0
    }
    if (ascending) raw else -raw
}

internal fun shelfBookComparator(
    sortMode: ShelfSort,
    ascending: Boolean,
    pinFirst: Boolean,
    lastEditTimes: Map<String, Long> = emptyMap(),
): Comparator<LocalBook> = Comparator { a, b ->
    if (pinFirst && a.isPinned != b.isPinned) {
        return@Comparator if (a.isPinned) -1 else 1
    }
    if (sortMode == ShelfSort.Manual) {
        val c1 = a.manualOrder.compareTo(b.manualOrder)
        if (c1 != 0) return@Comparator c1
        val c2 = (b.lastReadAt ?: 0L).compareTo(a.lastReadAt ?: 0L)
        if (c2 != 0) return@Comparator c2
        return@Comparator b.importedAt.compareTo(a.importedAt)
    }
    val raw = when (sortMode) {
        ShelfSort.RecentRead -> (a.lastReadAt ?: 0L).compareTo(b.lastReadAt ?: 0L)
        ShelfSort.RecentImport -> a.importedAt.compareTo(b.importedAt)
        ShelfSort.RecentEdit -> (lastEditTimes[a.id] ?: 0L).compareTo(lastEditTimes[b.id] ?: 0L)
        ShelfSort.Title -> a.title.compareTo(b.title, ignoreCase = true)
        ShelfSort.Author -> {
            val aHas = a.author.isNotBlank()
            val bHas = b.author.isNotBlank()
            when {
                aHas != bHas -> return@Comparator if (aHas) -1 else 1
                else -> a.author.compareTo(b.author, ignoreCase = true)
                    .takeIf { it != 0 } ?: a.title.compareTo(b.title, ignoreCase = true)
            }
        }
        ShelfSort.Progress -> a.progress.compareTo(b.progress)
        ShelfSort.Size -> a.byteSize.compareTo(b.byteSize)
        ShelfSort.Manual -> 0
    }
    if (ascending) raw else -raw
}

internal val FinishedGreenLight = Color(0xFF37674C)
internal val FinishedGreenDark = Color(0xFF8FC9A5)
internal val FinishedDotLight = Color(0xFF509B71)
internal val FinishedDotDark = Color(0xFF64AE82)

internal fun Long.formatSize(): String = when {
    this >= 1024L * 1024L -> String.format(Locale.ROOT, "%.1f MB", this / 1024f / 1024f)
    this >= 1024L -> "${this / 1024} KB"
    else -> "$this B"
}

/** 书架「最后阅读」字段的相对时间文案。 */
internal fun formatLastReadLabel(lastReadAt: Long?, now: Long = System.currentTimeMillis()): String {
    if (lastReadAt == null || lastReadAt <= 0L) return "未阅读"
    val diff = (now - lastReadAt).coerceAtLeast(0L)
    val minutes = diff / 60_000L
    return when {
        minutes < 1 -> "刚刚"
        minutes < 60 -> "$minutes 分钟前"
        minutes < 24 * 60 -> "${minutes / 60} 小时前"
        minutes < 48 * 60 -> "昨天"
        minutes < 30L * 24 * 60 -> "${minutes / (24 * 60)} 天前"
        else -> "很久以前"
    }
}

/** 书名已带《》时不再重复包裹。 */
internal fun String.quotedTitle(): String =
    if (trimStart().startsWith("《")) this else "《$this》"
