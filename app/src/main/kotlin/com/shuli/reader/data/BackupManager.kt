package com.shuli.reader.data

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * 书库配置与资产打包备份（纯标准库 `ZipOutputStream` / `ZipInputStream`）：
 * 打包导出：阅读设置、自定义字体与字体文件、排版方案预设、净化规则、书签、阅读统计、书架分组与进度索引。
 */
object BackupManager {

    private val PREF_FILES = listOf(
        ReadingPreferences.PREFS_NAME,
        CustomFontManager.PREFS_NAME,
        ReaderPresetStore.PREFS_NAME,
        CleanupRuleStore.PREFS_NAME,
        BookmarkStore.PREFS_NAME,
        ReadingStatsStore.PREFS_NAME,
        TocRuleStore.PREFS_NAME,
        PrivacyLockStore.PREFS_NAME,
    )

    suspend fun exportBackup(
        context: Context,
        targetUri: Uri,
        includeFontBinaries: Boolean = true,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val appCtx = context.applicationContext
            val out = appCtx.contentResolver.openOutputStream(targetUri, "wt")
                ?: error("无法写入目标备份文件")
            var fileCount = 0
            BufferedOutputStream(out, IO_BUFFER_BYTES).use { bos ->
                ZipOutputStream(bos).use { zos ->
                    zos.setLevel(Deflater.BEST_SPEED)
                    val copyBuf = ByteArray(IO_BUFFER_BYTES)
                    // SharedPreferences XML
                    val prefsDir = File(appCtx.applicationInfo.dataDir, "shared_prefs")
                    for (name in PREF_FILES) {
                        val f = File(prefsDir, "$name.xml")
                        if (f.isFile) {
                            addFile(zos, "prefs/$name.xml", f, copyBuf)
                            fileCount++
                        }
                    }
                    // 书架元数据
                    val libDir = File(appCtx.filesDir, "library")
                    for (metaName in listOf("index.json", "groups.json", "revisions.json")) {
                        val f = File(libDir, metaName)
                        if (f.isFile) {
                            addFile(zos, "library/$metaName", f, copyBuf)
                            fileCount++
                        }
                    }
                    // 自定义字体二进制
                    if (includeFontBinaries) {
                        val fontsDir = File(appCtx.filesDir, "fonts")
                        fontsDir.listFiles()?.forEach { f ->
                            if (f.isFile && !f.name.startsWith(".")) {
                                addFile(zos, "fonts/${f.name}", f, copyBuf)
                                fileCount++
                            }
                        }
                    }
                }
            }
            "已备份 $fileCount 项数据与配置"
        }
    }

    suspend fun restoreBackup(
        context: Context,
        sourceUri: Uri,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val appCtx = context.applicationContext
            val input = appCtx.contentResolver.openInputStream(sourceUri)
                ?: error("无法读取备份文件")
            val prefsDir = File(appCtx.applicationInfo.dataDir, "shared_prefs").apply { mkdirs() }
            val libDir = File(appCtx.filesDir, "library").apply { mkdirs() }
            val fontsDir = File(appCtx.filesDir, "fonts").apply { mkdirs() }
            var restoredCount = 0

            val copyBuf = ByteArray(IO_BUFFER_BYTES)
            BufferedInputStream(input, IO_BUFFER_BYTES).use { bis ->
                ZipInputStream(bis).use { zis ->
                    while (true) {
                        val entry = zis.nextEntry ?: break
                        val name = entry.name
                        if (entry.isDirectory || name.contains("..")) {
                            zis.closeEntry()
                            continue
                        }
                        val baseDir = when {
                            name.startsWith("prefs/") && name.endsWith(".xml") -> prefsDir
                            name.startsWith("library/") && name.endsWith(".json") -> libDir
                            name.startsWith("fonts/") -> fontsDir
                            else -> null
                        }
                        val target = when {
                            name.startsWith("prefs/") && name.endsWith(".xml") ->
                                File(prefsDir, name.removePrefix("prefs/"))
                            name.startsWith("library/") && name.endsWith(".json") ->
                                File(libDir, name.removePrefix("library/"))
                            name.startsWith("fonts/") ->
                                File(fontsDir, name.removePrefix("fonts/"))
                            else -> null
                        }
                        if (baseDir != null && target != null) {
                            val baseCanon = baseDir.canonicalPath + File.separator
                            if (!target.canonicalPath.startsWith(baseCanon)) {
                                zis.closeEntry()
                                continue
                            }
                            target.parentFile?.mkdirs()
                            val tmp = File(target.parentFile, "${target.name}.restore.tmp")
                            tmp.outputStream().use { out ->
                                var n: Int
                                while (zis.read(copyBuf).also { n = it } >= 0) {
                                    out.write(copyBuf, 0, n)
                                }
                            }
                            if (!tmp.renameTo(target)) {
                                val bak = File(target.parentFile, "${target.name}.restore.bak")
                                if (bak.exists()) bak.delete()
                                val backed = target.exists() && target.renameTo(bak)
                                if (tmp.renameTo(target)) {
                                    if (backed) bak.delete()
                                } else {
                                    if (backed && !target.exists()) bak.renameTo(target)
                                    tmp.delete()
                                }
                            }
                            restoredCount++
                        }
                        zis.closeEntry()
                    }
                }
            }
            // 通知 SharedPreferences 重新加载（清除内存缓存需使用 MODE_MULTI_PROCESS 或直接重启生效）
            "已恢复 $restoredCount 项配置，重启应用后全部生效"
        }
    }

    private const val IO_BUFFER_BYTES = 64 * 1024

    private fun addFile(zos: ZipOutputStream, entryName: String, file: File, buf: ByteArray) {
        zos.putNextEntry(ZipEntry(entryName))
        file.inputStream().use { input ->
            var n: Int
            while (input.read(buf).also { n = it } >= 0) {
                zos.write(buf, 0, n)
            }
        }
        zos.closeEntry()
    }
}
