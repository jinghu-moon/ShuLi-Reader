package com.shuli.reader.ui.reader

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import com.shuli.reader.data.PaperTexture
import com.shuli.reader.ui.components.DecodedBitmapCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/**
 * 程序化可平铺纸张纹理缓存（零 APK 体积开销，120fps `ShaderBrush` 平铺渲染）。
 */
internal object PaperTextureCache {
    private val cache = ConcurrentHashMap<String, Bitmap>()

    fun bitmapFor(texture: PaperTexture, isDark: Boolean): Bitmap? {
        if (texture == PaperTexture.None || texture == PaperTexture.Image) return null
        val key = "${texture.name}_$isDark"
        return cache.computeIfAbsent(key) { generate(texture, isDark) }
    }

    private fun generate(texture: PaperTexture, isDark: Boolean): Bitmap {
        val size = 256
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val rng = Random(texture.ordinal * 7919 + if (isDark) 31 else 7)
        val pixels = IntArray(size * size)
        val baseInk = if (isDark) 0xFFFFFF else 0x5A4632
        val maxAlpha = when (texture) {
            PaperTexture.Xuan -> if (isDark) 10 else 14
            PaperTexture.Kraft -> if (isDark) 14 else 22
            PaperTexture.Grain -> if (isDark) 11 else 13
            else -> 0
        }
        for (i in pixels.indices) {
            val a = rng.nextInt(maxAlpha + 1)
            pixels[i] = (a shl 24) or baseInk
        }
        bmp.setPixels(pixels, 0, size, 0, 0, size, size)

        if (texture == PaperTexture.Xuan || texture == PaperTexture.Kraft) {
            val c = Canvas(bmp)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                strokeWidth = if (texture == PaperTexture.Kraft) 1.4f else 0.9f
                color = ((if (isDark) 14 else 24) shl 24) or baseInk
            }
            val fiberCount = if (texture == PaperTexture.Kraft) 70 else 44
            for (k in 0 until fiberCount) {
                val x0 = rng.nextFloat() * size
                val y0 = rng.nextFloat() * size
                val len = 10f + rng.nextFloat() * 28f
                val dx = (rng.nextFloat() - 0.5f) * len * 1.4f
                val dy = (rng.nextFloat() - 0.5f) * (if (texture == PaperTexture.Kraft) 6f else 18f)
                c.drawLine(x0, y0, x0 + dx, y0 + dy, paint)
            }
        }
        return bmp
    }
}

@Composable
internal fun rememberCustomBackgroundBitmap(path: String?): ImageBitmap? {
    val config = LocalConfiguration.current
    val density = LocalDensity.current
    val maxEdgePx = remember(config.screenWidthDp, config.screenHeightDp, density.density) {
        (maxOf(config.screenWidthDp, config.screenHeightDp) * density.density).toInt().coerceIn(512, 2048)
    }
    val bmp by produceState<ImageBitmap?>(initialValue = null, key1 = path, key2 = maxEdgePx) {
        value = if (path.isNullOrBlank()) null else withContext(Dispatchers.IO) {
            runCatching { DecodedBitmapCache.load(path, maxEdgePx) }.getOrNull()
        }
    }
    return bmp
}

/** 阅读页底层纸张纹理 + 自定义图片 + 压暗遮罩 + 色温护眼叠层。 */
@Composable
internal fun PaperBackgroundOverlay(
    texture: PaperTexture,
    imagePath: String?,
    dimAlpha: Float,
    warmthAlpha: Float,
    isDark: Boolean,
    modifier: Modifier = Modifier,
) {
    val customBmp = if (texture == PaperTexture.Image) rememberCustomBackgroundBitmap(imagePath) else null
    val tileBrush = remember(texture, isDark) {
        PaperTextureCache.bitmapFor(texture, isDark)?.let { bmp ->
            ShaderBrush(android.graphics.BitmapShader(bmp, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT))
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        if (texture == PaperTexture.Image && customBmp != null) {
            Image(
                bitmap = customBmp,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            if (dimAlpha > 0.005f) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = dimAlpha.coerceIn(0f, 0.75f))),
                )
            }
        } else if (tileBrush != null) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawRect(brush = tileBrush)
            }
        }

        if (warmthAlpha > 0.005f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFFFFB74D).copy(alpha = warmthAlpha.coerceIn(0f, 0.28f))),
            )
        }
    }
}
