package com.shuli.reader.data

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class LegacyV2ArchiveSummary(
    val exportedBooks: Int,
    val failedBooks: Int,
    val needsAttentionBooks: Int,
    val manifestIncluded: Boolean,
)

/**
 * A08 user-facing exit: build a self-contained ZIP containing the current v2
 * proof-read TXT of every book plus the inventory manifest. The ZIP is written
 * to a user-selected SAF target; the library itself is opened read-only.
 */
object LegacyV2Archive {
    suspend fun exportToZip(
        context: Context,
        targetUri: Uri,
        repository: BookRepository,
        bookmarks: List<BookBookmark>,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): Result<LegacyV2ArchiveSummary> = withContext(Dispatchers.IO) {
        runCatching {
            val appContext = context.applicationContext
            val workDir = File(appContext.cacheDir, "legacy-v2-export-${System.currentTimeMillis()}").apply {
                deleteRecursively()
                mkdirs()
            }
            try {
                val books = repository.books.value
                val revisions = repository.revisions.value
                val report = LegacyV2Exit.exportAll(
                    books = books,
                    revisions = revisions,
                    bookmarks = bookmarks,
                    outputDirectory = workDir,
                    snapshotChapterCount = { book ->
                        (0 until book.chapterCount).count { chapter ->
                            repository.hasOriginalSnapshot(book.id, chapter)
                        }
                    },
                    sourceAvailable = { book ->
                        val raw = book.linkedSourceUri
                        if (raw == null) {
                            false
                        } else {
                            runCatching {
                                appContext.contentResolver.openFileDescriptor(Uri.parse(raw), "r")?.close()
                                true
                            }.getOrDefault(false)
                        }
                    },
                    exportBook = { book, file ->
                        repository.exportToUri(
                            book = book,
                            targetUri = Uri.fromFile(file),
                            options = ExportOptions(
                                charsetName = book.charset,
                                useCrlf = book.prefersCrlf,
                            ),
                        ).map { Unit }
                    },
                    onProgress = onProgress,
                )
                val zipTmp = File(workDir.parentFile, "${workDir.name}.zip.tmp")
                try {
                    FileOutputStream(zipTmp).use { fileOut ->
                        ZipOutputStream(BufferedOutputStream(fileOut)).use { zip ->
                            workDir.listFiles()?.sortedBy { it.name }?.forEach { file ->
                                if (!file.isFile) return@forEach
                                zip.putNextEntry(ZipEntry(file.name))
                                file.inputStream().use { input -> input.copyTo(zip) }
                                zip.closeEntry()
                            }
                        }
                    }
                    val out = appContext.contentResolver.openOutputStream(targetUri, "wt")
                        ?: error("无法写入导出目标")
                    out.use { target ->
                        zipTmp.inputStream().use { input -> input.copyTo(target) }
                    }
                    LegacyV2ArchiveSummary(
                        exportedBooks = report.exportedCount,
                        failedBooks = report.failedCount,
                        needsAttentionBooks = report.needsAttentionCount,
                        manifestIncluded = report.manifestFile.isFile,
                    )
                } finally {
                    zipTmp.delete()
                }
            } finally {
                workDir.deleteRecursively()
            }
        }
    }
}
