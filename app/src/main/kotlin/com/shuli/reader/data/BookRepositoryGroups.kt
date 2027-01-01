package com.shuli.reader.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * 书架分组 / 合集状态管理与空/单书自动解散规则。
 * 所有分组变更均在内存中完成空/单书清理后再一次性写入磁盘（最多写 1 次 groups.json + 1 次 index.json）。
 */
internal class BookGroupStore(
    private val store: BookMetadataStore,
    private val stateMutex: Mutex,
    private val booksFlow: MutableStateFlow<List<LocalBook>>,
    private val groupsFlow: MutableStateFlow<List<BookGroup>>,
) {
    data class PruneResult(
        val books: List<LocalBook>,
        val groups: List<BookGroup>,
        val groupsChanged: Boolean,
        val booksChanged: Boolean,
    )

    suspend fun createGroupWithBooks(
        name: String,
        bookIds: Collection<String>,
    ): BookGroup = withContext(Dispatchers.IO) {
        stateMutex.withLock {
            val idSet = bookIds.toHashSet()
            val curBooks = booksFlow.value
            val curGroups = groupsFlow.value
            val sourceGroupIds = HashSet<String>()
            val trimmed = name.trim().ifEmpty { "合集 ${curGroups.size + 1}" }
            val group = BookGroup(
                id = "grp-${System.currentTimeMillis()}-${UUID.randomUUID().toString().take(6)}",
                name = trimmed,
                createdAt = System.currentTimeMillis(),
            )
            val mappedBooks = curBooks.map { b ->
                if (b.id in idSet) {
                    b.groupId?.let { sourceGroupIds.add(it) }
                    b.copy(groupId = group.id)
                } else b
            }
            val pruned = pruneInMemory(
                books = mappedBooks,
                groups = listOf(group) + curGroups,
                dissolveSingleIds = sourceGroupIds,
            )
            store.writeGroups(pruned.groups)
            store.writeIndex(pruned.books)
            groupsFlow.value = pruned.groups
            booksFlow.value = pruned.books
            group
        }
    }

    suspend fun moveBooksToGroup(
        bookIds: Collection<String>,
        groupId: String?,
    ) = withContext(Dispatchers.IO) {
        stateMutex.withLock {
            if (bookIds.isEmpty()) return@withLock
            val curGroups = groupsFlow.value
            if (groupId != null && curGroups.none { it.id == groupId }) return@withLock
            val idSet = bookIds.toHashSet()
            val sourceGroupIds = HashSet<String>()
            var changed = false
            val mappedBooks = booksFlow.value.map { b ->
                if (b.id in idSet && b.groupId != groupId) {
                    b.groupId?.let { sourceGroupIds.add(it) }
                    changed = true
                    b.copy(groupId = groupId)
                } else b
            }
            if (!changed) return@withLock
            val pruned = pruneInMemory(mappedBooks, curGroups, dissolveSingleIds = sourceGroupIds)
            store.writeIndex(pruned.books)
            booksFlow.value = pruned.books
            if (pruned.groupsChanged) {
                store.writeGroups(pruned.groups)
                groupsFlow.value = pruned.groups
            }
        }
    }

    suspend fun renameGroup(groupId: String, newName: String) = withContext(Dispatchers.IO) {
        stateMutex.withLock {
            val trimmed = newName.trim()
            if (trimmed.isEmpty()) return@withLock
            var changed = false
            val next = groupsFlow.value.map { g ->
                if (g.id == groupId && g.name != trimmed) {
                    changed = true
                    g.copy(name = trimmed)
                } else g
            }
            if (changed) {
                store.writeGroups(next)
                groupsFlow.value = next
            }
        }
    }

    suspend fun toggleGroupPin(groupId: String) = withContext(Dispatchers.IO) {
        stateMutex.withLock {
            var changed = false
            val next = groupsFlow.value.map { g ->
                if (g.id == groupId) {
                    changed = true
                    g.copy(isPinned = !g.isPinned)
                } else g
            }
            if (changed) {
                store.writeGroups(next)
                groupsFlow.value = next
            }
        }
    }

    /** 解散分组：仅把成员退回书架顶层，绝不删除任何书籍。 */
    suspend fun dissolveGroup(groupId: String) = withContext(Dispatchers.IO) {
        stateMutex.withLock {
            var booksChanged = false
            val nextBooks = booksFlow.value.map { b ->
                if (b.groupId == groupId) {
                    booksChanged = true
                    b.copy(groupId = null)
                } else b
            }
            val curGroups = groupsFlow.value
            val nextGroups = curGroups.filterNot { it.id == groupId }
            if (booksChanged) {
                store.writeIndex(nextBooks)
                booksFlow.value = nextBooks
            }
            if (nextGroups.size != curGroups.size) {
                store.writeGroups(nextGroups)
                groupsFlow.value = nextGroups
            }
        }
    }

    /** 批量写入手动排序序号（同时支持顶层书籍、分组及组内书籍顺序）。 */
    suspend fun applyManualOrder(
        bookOrders: Map<String, Int>,
        groupOrders: Map<String, Int>,
    ) = withContext(Dispatchers.IO) {
        stateMutex.withLock {
            if (bookOrders.isEmpty() && groupOrders.isEmpty()) return@withLock
            var booksChanged = false
            val nextBooks = if (bookOrders.isEmpty()) {
                booksFlow.value
            } else {
                booksFlow.value.map { b ->
                    val ord = bookOrders[b.id]
                    if (ord != null && ord != b.manualOrder) {
                        booksChanged = true
                        b.copy(manualOrder = ord)
                    } else b
                }
            }
            var groupsChanged = false
            val nextGroups = if (groupOrders.isEmpty()) {
                groupsFlow.value
            } else {
                groupsFlow.value.map { g ->
                    val ord = groupOrders[g.id]
                    if (ord != null && ord != g.manualOrder) {
                        groupsChanged = true
                        g.copy(manualOrder = ord)
                    } else g
                }
            }
            if (booksChanged) {
                store.writeIndex(nextBooks)
                booksFlow.value = nextBooks
            }
            if (groupsChanged) {
                store.writeGroups(nextGroups)
                groupsFlow.value = nextGroups
            }
        }
    }

    /** 纯内存清理空分组及受影响的单书分组，避免二次磁盘写入。 */
    fun pruneInMemory(
        books: List<LocalBook>,
        groups: List<BookGroup>,
        dissolveSingleIds: Set<String> = emptySet(),
    ): PruneResult {
        val counts = HashMap<String, Int>()
        books.forEach { b ->
            val gid = b.groupId ?: return@forEach
            counts[gid] = (counts[gid] ?: 0) + 1
        }
        val droppedIds = HashSet<String>()
        for (group in groups) {
            val count = counts[group.id] ?: 0
            if (count == 0 || (group.id in dissolveSingleIds && count < 2)) {
                droppedIds.add(group.id)
            }
        }
        if (droppedIds.isEmpty()) {
            return PruneResult(books = books, groups = groups, groupsChanged = false, booksChanged = false)
        }
        val nextGroups = groups.filterNot { it.id in droppedIds }
        var booksChanged = false
        val nextBooks = books.map { b ->
            if (b.groupId != null && b.groupId in droppedIds) {
                booksChanged = true
                b.copy(groupId = null)
            } else b
        }
        return PruneResult(
            books = nextBooks,
            groups = nextGroups,
            groupsChanged = nextGroups.size != groups.size,
            booksChanged = booksChanged,
        )
    }
}
