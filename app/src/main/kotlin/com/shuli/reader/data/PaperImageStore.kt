package com.shuli.reader.data

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** 阅读背景图片私有目录管理（等比压缩至长边 ≤ 1440px，降低内存与绘制开销）。 */
object PaperImageStore {
    private const val DIR_NAME = "backgrounds"

    fun dir(context: Context): File = File(context.applicationContext.filesDir, DIR_NAME).apply { mkdirs() }

    suspend fun importBackgroundImage(context: Context, uri: Uri): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val outFile = File(dir(context), "paper_${System.currentTimeMillis()}.jpg")
            decodeAndSaveScaledJpeg(context.applicationContext, uri, outFile, maxDimPx = 1440, quality = 84)
            outFile.absolutePath
        }
    }

    fun deleteIfOwned(context: Context, path: String?) {
        if (path.isNullOrBlank()) return
        val f = File(path)
        val root = dir(context)
        if (f.parentFile?.absolutePath == root.absolutePath && f.isFile) {
            f.delete()
        }
    }
}
