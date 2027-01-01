package com.shuli.reader.ui.components

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File

/**
 * 共享有界 `ImageBitmap` 解码缓存（带 `inSampleSize` 降采样）：
 * 消除书架封面滚动时与多槽位阅读页反复从磁盘全分辨率解码图片造成的掉帧与 OOM 风险。
 */
internal object DecodedBitmapCache {
    private const val MAX_CACHE_BYTES = 16 * 1024 * 1024 // 16 MiB

    private val cache = object : LruCache<String, ImageBitmap>(MAX_CACHE_BYTES) {
        override fun sizeOf(key: String, value: ImageBitmap): Int =
            (value.width * value.height * 4).coerceAtLeast(1)
    }

    /**
     * 读取并按目标最大边 [maxEdgePx] 降采样解码本地图片；
     * 缓存键包含路径、文件长度、修改时间戳与目标尺寸，换图/覆盖自动失效。
     */
    fun load(path: String, maxEdgePx: Int): ImageBitmap? {
        val file = File(path)
        if (!file.isFile) return null
        val target = maxEdgePx.coerceAtLeast(64)
        val key = "${file.absolutePath}|${file.length()}|${file.lastModified()}|$target"
        cache.get(key)?.let { return it }

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val srcW = bounds.outWidth
        val srcH = bounds.outHeight
        if (srcW <= 0 || srcH <= 0) return null

        var sample = 1
        while (maxOf(srcW / sample, srcH / sample) > target * 2) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
        }
        val decoded = runCatching { BitmapFactory.decodeFile(file.absolutePath, opts) }.getOrNull()
            ?: return null
        val img = decoded.asImageBitmap()
        cache.put(key, img)
        return img
    }

    fun evictAll() {
        cache.evictAll()
    }
}
