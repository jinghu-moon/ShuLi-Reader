package com.shuli.reader.ui.pages

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.shuli.reader.data.BookGroup
import com.shuli.reader.data.LocalBook
import com.shuli.reader.data.ShelfOrderMath
import com.shuli.reader.data.ShelfSort
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * 书架拖拽状态机：统一管理主书架重排、双区成组/入组、浮层组内排序、拖出浮层与落位弹性回弹。
 * 将高频拖拽状态与 `ShelfPage` 编排层解耦，避免每帧拖动触发无关区域重组。
 */
@Stable
internal class ShelfDragController(
    private val haptics: ShelfHaptics,
    private val scope: CoroutineScope,
) {
    // 使用普通 HashMap 避免滚动时每帧触发 Snapshot 失效
    val itemBounds = HashMap<String, Rect>()
    val folderItemBounds = HashMap<String, Rect>()

    var containerOriginInRoot by mutableStateOf(Offset.Zero)
    var containerHeightPx by mutableIntStateOf(0)
    var folderBoundsInRoot by mutableStateOf(Rect.Zero)

    var draggedEntryKey by mutableStateOf<String?>(null)
        private set
    var draggedBook by mutableStateOf<LocalBook?>(null)
        private set
    var draggedGroup by mutableStateOf<ShelfEntry.GroupEntry?>(null)
        private set
    var dragFromGroupId by mutableStateOf<String?>(null)
        private set
    var dragPosInRoot by mutableStateOf(Offset.Zero)
        private set
    var dragTiltTarget by mutableFloatStateOf(0f)
        private set
    var dragGrabOffset by mutableStateOf(Offset.Zero)
        private set
    var dragGhostSizePx by mutableIntStateOf(100)
        private set

    var liveRootKeys by mutableStateOf<List<String>?>(null)
    var liveFolderKeys by mutableStateOf<List<String>?>(null)
    var didReorder by mutableStateOf(false)
    var coreCandidateKey by mutableStateOf<String?>(null)
    var groupTargetKey by mutableStateOf<String?>(null)
    var reorderCandidateKey by mutableStateOf<String?>(null)

    private var lastDragPosX = 0f
    private var wasOutsideFolder = false

    // 落位弹性回弹动画（参考 ReorderableLazyCollection）
    var settlingBook by mutableStateOf<LocalBook?>(null)
        private set
    var settlingGroup by mutableStateOf<ShelfEntry.GroupEntry?>(null)
        private set
    var settlingSizePx by mutableIntStateOf(100)
        private set
    val settleOffset = Animatable(Offset.Zero, Offset.VectorConverter)

    val isAnyDragging: Boolean
        get() = draggedEntryKey != null

    val isDraggingFromFolder: Boolean
        get() = draggedBook != null && dragFromGroupId != null

    val isDraggedOutsideFolder by derivedStateOf {
        isDraggingFromFolder &&
            folderBoundsInRoot != Rect.Zero &&
            !folderBoundsInRoot.contains(dragPosInRoot)
    }

    fun hintText(
        books: List<LocalBook>,
        groupMap: Map<String, BookGroup>,
        activeSort: ShelfSort,
    ): String? = when {
        !isAnyDragging -> null
        isDraggingFromFolder && !isDraggedOutsideFolder ->
            if (didReorder) "松手保存组内顺序" else "拖动排序 · 拖到框外移出"
        isDraggingFromFolder && isDraggedOutsideFolder -> {
            val target = groupTargetKey
            when {
                target != null && target.startsWith("g:") -> {
                    val gName = groupMap[target.removePrefix("g:")]?.name ?: "分组"
                    "松手加入「$gName」"
                }
                target != null && target.startsWith("b:") -> {
                    val bTitle = books.firstOrNull { it.id == target.removePrefix("b:") }?.title ?: "书籍"
                    val shortTitle = bTitle.trimStart('《').substringBefore('》').let {
                        if (it.length > 8) "${it.take(8)}…" else it
                    }
                    "松手与《$shortTitle》成组"
                }
                else -> "松手移出分组"
            }
        }
        groupTargetKey != null && groupTargetKey!!.startsWith("g:") -> {
            val gName = groupMap[groupTargetKey!!.removePrefix("g:")]?.name ?: "分组"
            "松手加入「$gName」"
        }
        groupTargetKey != null && groupTargetKey!!.startsWith("b:") -> {
            val bTitle = books.firstOrNull { it.id == groupTargetKey!!.removePrefix("b:") }?.title ?: "书籍"
            val shortTitle = bTitle.trimStart('《').substringBefore('》').let {
                if (it.length > 8) "${it.take(8)}…" else it
            }
            "松手与《$shortTitle》成组"
        }
        draggedGroup != null ->
            if (didReorder && activeSort != ShelfSort.Manual) "松手排序 · 将切换为手动排序" else "拖动调整合集顺序"
        else ->
            if (didReorder && activeSort != ShelfSort.Manual) "松手排序 · 将切换为手动排序"
            else "拖动排序 · 停在书中央成组"
    }

    private fun findHitEntry(
        sourceKey: String,
        sourceGroupId: String?,
        boundsMap: Map<String, Rect>,
        pointerRoot: Offset,
    ): Pair<String, Rect>? {
        val selfGroupKey = sourceGroupId?.let { "g:$it" }
        return boundsMap.entries.firstOrNull { (k, rect) ->
            k != sourceKey && k != selfGroupKey && rect.contains(pointerRoot)
        }?.let { it.key to it.value }
    }

    fun startBookDrag(
        book: LocalBook,
        fromGroupId: String?,
        rootPos: Offset,
        grabOffset: Offset,
        widthPx: Int,
        baseRootKeys: List<String>,
        baseFolderKeys: List<String>,
    ) {
        haptics.perform(ShelfHapticType.START)
        settlingBook = null
        settlingGroup = null
        draggedEntryKey = "b:${book.id}"
        draggedBook = book
        draggedGroup = null
        dragFromGroupId = fromGroupId
        dragPosInRoot = rootPos
        lastDragPosX = rootPos.x
        dragTiltTarget = 0f
        dragGrabOffset = grabOffset
        dragGhostSizePx = widthPx
        didReorder = false
        coreCandidateKey = null
        groupTargetKey = null
        wasOutsideFolder = false
        if (fromGroupId != null) {
            liveFolderKeys = baseFolderKeys
            liveRootKeys = null
        } else {
            liveRootKeys = baseRootKeys
            liveFolderKeys = null
        }
    }

    fun startGroupDrag(
        entry: ShelfEntry.GroupEntry,
        rootPos: Offset,
        grabOffset: Offset,
        widthPx: Int,
        baseRootKeys: List<String>,
    ) {
        haptics.perform(ShelfHapticType.START)
        settlingBook = null
        settlingGroup = null
        draggedEntryKey = entry.key
        draggedBook = null
        draggedGroup = entry
        dragFromGroupId = null
        dragPosInRoot = rootPos
        lastDragPosX = rootPos.x
        dragTiltTarget = 0f
        dragGrabOffset = grabOffset
        dragGhostSizePx = widthPx
        didReorder = false
        coreCandidateKey = null
        groupTargetKey = null
        wasOutsideFolder = false
        liveRootKeys = baseRootKeys
        liveFolderKeys = null
    }

    fun moveDrag(rootPos: Offset, baseFolderKeys: List<String>) {
        val srcKey = draggedEntryKey ?: return
        val dx = rootPos.x - lastDragPosX
        lastDragPosX = rootPos.x
        dragTiltTarget = (dx * 0.18f).coerceIn(-5f, 5f)
        dragPosInRoot = rootPos

        val fromGroup = dragFromGroupId
        if (fromGroup != null) {
            val outside = folderBoundsInRoot != Rect.Zero && !folderBoundsInRoot.contains(rootPos)
            if (outside != wasOutsideFolder) {
                wasOutsideFolder = outside
                haptics.perform(ShelfHapticType.MOVE)
            }
            if (!outside) {
                coreCandidateKey = null
                groupTargetKey = null
                val hit = findHitEntry(srcKey, fromGroup, folderItemBounds, rootPos)
                if (hit != null) {
                    val curKeys = liveFolderKeys ?: baseFolderKeys
                    val nextKeys = ShelfOrderMath.moveInsert(curKeys, srcKey, hit.first)
                    if (nextKeys != curKeys) {
                        liveFolderKeys = nextKeys
                        didReorder = true
                        haptics.perform(ShelfHapticType.MOVE)
                    }
                }
                return
            }
            val hit = findHitEntry(srcKey, fromGroup, itemBounds, rootPos)
            val nextCore = hit?.takeIf { (k, rect) ->
                val frac = if (k.startsWith("g:")) ShelfOrderMath.FOLDER_GROUP_CORE_FRACTION else ShelfOrderMath.BOOK_GROUP_CORE_FRACTION
                ShelfOrderMath.isInsideCore(rootPos.x, rootPos.y, rect.left, rect.top, rect.right, rect.bottom, frac)
            }?.first
            if (nextCore != coreCandidateKey) {
                coreCandidateKey = nextCore
                groupTargetKey = null
            }
            return
        }

        val hit = findHitEntry(srcKey, null, itemBounds, rootPos)
        if (hit == null) {
            coreCandidateKey = null
            groupTargetKey = null
            reorderCandidateKey = null
            return
        }
        val (targetKey, targetRect) = hit
        val isSrcBook = draggedBook != null
        val inCore = isSrcBook && ShelfOrderMath.isInsideCore(
            px = rootPos.x,
            py = rootPos.y,
            left = targetRect.left,
            top = targetRect.top,
            right = targetRect.right,
            bottom = targetRect.bottom,
            coreFraction = if (targetKey.startsWith("g:")) {
                ShelfOrderMath.FOLDER_GROUP_CORE_FRACTION
            } else {
                ShelfOrderMath.BOOK_GROUP_CORE_FRACTION
            },
        )
        if (inCore) {
            reorderCandidateKey = null
            if (coreCandidateKey != targetKey) {
                coreCandidateKey = targetKey
                groupTargetKey = null
            }
            return
        }
        coreCandidateKey = null
        groupTargetKey = null
        reorderCandidateKey = targetKey
    }

    private fun launchSettle(
        book: LocalBook?,
        group: ShelfEntry.GroupEntry?,
        targetKey: String,
        boundsMap: Map<String, Rect>,
        releaseCenterInContainer: Offset,
        sizePx: Int,
    ) {
        val targetRect = boundsMap[targetKey] ?: return
        val halfH = sizePx * (4f / 3f) * 0.5f
        val targetTopLeft = Offset(
            targetRect.center.x - containerOriginInRoot.x - sizePx * 0.5f,
            targetRect.top - containerOriginInRoot.y,
        )
        val startTopLeft = Offset(
            releaseCenterInContainer.x - sizePx * 0.5f,
            releaseCenterInContainer.y - halfH,
        )
        settlingBook = book
        settlingGroup = group
        settlingSizePx = sizePx
        scope.launch {
            settleOffset.snapTo(startTopLeft)
            settleOffset.animateTo(
                targetValue = targetTopLeft,
                animationSpec = spring(dampingRatio = 0.84f, stiffness = Spring.StiffnessMediumLow),
            )
            settlingBook = null
            settlingGroup = null
        }
    }

    fun finishDrag(
        groupCount: Int,
        activeSort: ShelfSort,
        onApplyManualOrder: (Map<String, Int>, Map<String, Int>) -> Unit,
        onSortModeChange: (ShelfSort) -> Unit,
        onMoveBooksToGroup: (Collection<String>, String?) -> Unit,
        onCreateAndRenameGroup: (defaultName: String, memberIds: List<String>, closeFolder: Boolean) -> Unit,
    ) {
        val srcKey = draggedEntryKey
        val srcBook = draggedBook
        val srcGroup = draggedGroup
        val fromGroup = dragFromGroupId
        val target = groupTargetKey
        val finalRootKeys = liveRootKeys
        val finalFolderKeys = liveFolderKeys
        val reordered = didReorder
        val releaseSizePx = dragGhostSizePx
        val releaseCenter = Offset(
            dragPosInRoot.x - dragGrabOffset.x - containerOriginInRoot.x,
            dragPosInRoot.y - dragGrabOffset.y - containerOriginInRoot.y,
        )
        val outsideFolder = fromGroup != null &&
            folderBoundsInRoot != Rect.Zero &&
            !folderBoundsInRoot.contains(dragPosInRoot)

        haptics.perform(ShelfHapticType.END)
        resetActiveState()

        if (srcKey == null) return

        if (fromGroup != null && srcBook != null) {
            if (!outsideFolder) {
                if (reordered && finalFolderKeys != null) {
                    val (bOrders, gOrders) = ShelfOrderMath.computeManualOrders(finalFolderKeys)
                    onApplyManualOrder(bOrders, gOrders)
                    if (activeSort != ShelfSort.Manual) onSortModeChange(ShelfSort.Manual)
                }
                launchSettle(srcBook, null, srcKey, folderItemBounds, releaseCenter, releaseSizePx)
                return
            }
            when {
                target != null && target.startsWith("g:") -> {
                    onMoveBooksToGroup(listOf(srcBook.id), target.removePrefix("g:"))
                }
                target != null && target.startsWith("b:") -> {
                    val targetBookId = target.removePrefix("b:")
                    if (targetBookId != srcBook.id) {
                        onCreateAndRenameGroup("合集 ${groupCount + 1}", listOf(targetBookId, srcBook.id), true)
                    }
                }
                else -> {
                    onMoveBooksToGroup(listOf(srcBook.id), null)
                }
            }
            return
        }

        if (srcBook != null && target != null) {
            when {
                target.startsWith("g:") -> {
                    onMoveBooksToGroup(listOf(srcBook.id), target.removePrefix("g:"))
                    return
                }
                target.startsWith("b:") -> {
                    val targetBookId = target.removePrefix("b:")
                    if (targetBookId != srcBook.id) {
                        onCreateAndRenameGroup("合集 ${groupCount + 1}", listOf(targetBookId, srcBook.id), false)
                        return
                    }
                }
            }
        }

        if (reordered && finalRootKeys != null) {
            val (bOrders, gOrders) = ShelfOrderMath.computeManualOrders(finalRootKeys)
            onApplyManualOrder(bOrders, gOrders)
            if (activeSort != ShelfSort.Manual) onSortModeChange(ShelfSort.Manual)
        }
        launchSettle(srcBook, srcGroup, srcKey, itemBounds, releaseCenter, releaseSizePx)
    }

    fun cancelDrag() {
        resetActiveState()
    }

    private fun resetActiveState() {
        draggedEntryKey = null
        draggedBook = null
        draggedGroup = null
        dragFromGroupId = null
        coreCandidateKey = null
        groupTargetKey = null
        reorderCandidateKey = null
        dragTiltTarget = 0f
        wasOutsideFolder = false
        didReorder = false
        liveRootKeys = null
        liveFolderKeys = null
    }
}
