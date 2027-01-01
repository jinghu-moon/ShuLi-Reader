package com.shuli.reader.data

/**
 * 书架拖拽排序与双区命中纯算法（无 Android/Compose 依赖，便于单元测试）。
 *
 * - 排序使用 INSERT 语义：拖动项插入到目标位置，其余项按顺序顺移；
 * - 命中区分「中心成组区」与「边缘排序区」：
 *   - 文件夹核心 62% 触发「加入分组」；
 *   - 单书核心 52%（配合停留计时）触发「成组」；
 *   - 外侧边缘或经过即触发「排序」。
 */
object ShelfOrderMath {
    const val BOOK_GROUP_CORE_FRACTION = 0.52f
    const val FOLDER_GROUP_CORE_FRACTION = 0.62f

    /** 将 [fromKey] 插入到 [toKey] 所在位置；若任一键不存在或相同则返回原列表。 */
    fun moveInsert(keys: List<String>, fromKey: String, toKey: String): List<String> {
        if (fromKey == toKey) return keys
        val fromIdx = keys.indexOf(fromKey)
        val toIdx = keys.indexOf(toKey)
        if (fromIdx < 0 || toIdx < 0 || fromIdx == toIdx) return keys
        val mutable = keys.toMutableList()
        val item = mutable.removeAt(fromIdx)
        mutable.add(toIdx, item)
        return mutable
    }

    /**
     * 判断指针 `(px, py)` 是否落入矩形 `[left, top, right, bottom]` 按 [coreFraction] 居中的核心区。
     */
    fun isInsideCore(
        px: Float,
        py: Float,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        coreFraction: Float,
    ): Boolean {
        val w = right - left
        val h = bottom - top
        if (w <= 0f || h <= 0f) return false
        val marginX = w * (1f - coreFraction.coerceIn(0.1f, 1f)) * 0.5f
        val marginY = h * (1f - coreFraction.coerceIn(0.1f, 1f)) * 0.5f
        return px >= left + marginX && px <= right - marginX &&
            py >= top + marginY && py <= bottom - marginY
    }

    /**
     * 将有序条目键列表（`b:<bookId>` / `g:<groupId>`）映射为紧凑递增的 `manualOrder` 字典。
     */
    fun computeManualOrders(orderedKeys: List<String>): Pair<Map<String, Int>, Map<String, Int>> {
        val bookOrders = HashMap<String, Int>()
        val groupOrders = HashMap<String, Int>()
        orderedKeys.forEachIndexed { idx, key ->
            when {
                key.startsWith("b:") -> bookOrders[key.removePrefix("b:")] = idx
                key.startsWith("g:") -> groupOrders[key.removePrefix("g:")] = idx
            }
        }
        return bookOrders to groupOrders
    }

    /**
     * 参考 Reorderable 的线性边缘自动滚动速度乘数：
     * 距离边缘越近（`0..threshold`）速度越快，范围 `1f..10f`。
     */
    fun edgeScrollSpeedMultiplier(distancePx: Float, thresholdPx: Float): Float {
        if (thresholdPx <= 0f) return 1f
        val ratio = ((thresholdPx - distancePx.coerceIn(0f, thresholdPx)) / thresholdPx)
        return 1f + ratio * 9f
    }
}
