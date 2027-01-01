package com.shuli.reader.data

import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter

/**
 * A08: exit audit/export for the pre-v3 `.slb` library.
 *
 * The v2 `.slb` may be the only copy of proof-read text. This API must never
 * mutate or delete library files; it only inventories and exports the current
 * authoritative text plus a report of metadata that a TXT cannot carry.
 */
data class LegacyV2BookSummary(
    val bookId: String,
    val title: String,
    val sourceName: String,
    val editCount: Int,
    val chapterCount: Int,
    val revisionCount: Int,
    val bookmarkCount: Int,
    val snapshotChapterCount: Int,
    val hasLinkedSource: Boolean,
    val sourceAvailable: Boolean,
) {
    val needsAttention: Boolean
        get() = editCount > 0 || revisionCount > 0 || snapshotChapterCount > 0 || bookmarkCount > 0
}

data class LegacyV2ExportEntry(
    val summary: LegacyV2BookSummary,
    val fileName: String?,
    val exported: Boolean,
    val error: String? = null,
)

data class LegacyV2ExportReport(
    val outputDirectory: File,
    val manifestFile: File,
    val entries: List<LegacyV2ExportEntry>,
    val cancelled: Boolean,
) {
    val exportedCount: Int get() = entries.count { it.exported }
    val failedCount: Int get() = entries.count { !it.exported && it.error != null }
    val needsAttentionCount: Int get() = entries.count { it.summary.needsAttention }
}

object LegacyV2Exit {
    const val MANIFEST_NAME = "legacy-v2-export-manifest.tsv"
    const val NOTE =
        "Current proof-read text is exported as TXT. Revision history, bookmarks, original snapshots and review metadata " +
            "are counted in this manifest but are not carried inside TXT; keep the old library/build to preserve them."

    fun inventory(
        books: List<LocalBook>,
        revisions: List<ChapterRevision>,
        bookmarks: List<BookBookmark>,
        snapshotChapterCount: (LocalBook) -> Int = { 0 },
        sourceAvailable: (LocalBook) -> Boolean = { it.linkedSourceUri != null },
    ): List<LegacyV2BookSummary> {
        val revisionCounts = revisions.groupingBy { it.bookId }.eachCount()
        val bookmarkCounts = bookmarks.groupingBy { it.bookId }.eachCount()
        return books.map { book ->
            LegacyV2BookSummary(
                bookId = book.id,
                title = book.title,
                sourceName = book.sourceName,
                editCount = book.editCount,
                chapterCount = book.chapterCount,
                revisionCount = revisionCounts[book.id] ?: 0,
                bookmarkCount = bookmarkCounts[book.id] ?: 0,
                snapshotChapterCount = snapshotChapterCount(book).coerceAtLeast(0),
                hasLinkedSource = book.linkedSourceUri != null,
                sourceAvailable = sourceAvailable(book),
            )
        }
    }

    suspend fun exportAll(
        books: List<LocalBook>,
        revisions: List<ChapterRevision>,
        bookmarks: List<BookBookmark>,
        outputDirectory: File,
        snapshotChapterCount: (LocalBook) -> Int = { 0 },
        sourceAvailable: (LocalBook) -> Boolean = { it.linkedSourceUri != null },
        exportBook: suspend (LocalBook, File) -> Result<Unit>,
        isCancelled: () -> Boolean = { false },
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): LegacyV2ExportReport {
        outputDirectory.mkdirs()
        val summaries = inventory(
            books = books,
            revisions = revisions,
            bookmarks = bookmarks,
            snapshotChapterCount = snapshotChapterCount,
            sourceAvailable = sourceAvailable,
        )
        val manifest = File(outputDirectory, MANIFEST_NAME)
        val entries = ArrayList<LegacyV2ExportEntry>(summaries.size)
        var cancelled = false

        for ((index, summary) in summaries.withIndex()) {
            if (isCancelled()) {
                cancelled = true
                break
            }
            val target = File(outputDirectory, outputName(summary.bookId))
            val outcome = runCatching { exportBook(books[index], target) }
                .fold(
                    onSuccess = { it },
                    onFailure = { Result.failure(it) },
                )
            if (outcome.isSuccess) {
                entries += LegacyV2ExportEntry(
                    summary = summary,
                    fileName = target.name,
                    exported = true,
                )
            } else {
                // Never leave a half-written TXT that looks like a successful export.
                runCatching { target.delete() }
                entries += LegacyV2ExportEntry(
                    summary = summary,
                    fileName = null,
                    exported = false,
                    error = outcome.exceptionOrNull()?.message ?: "导出失败",
                )
            }
            onProgress(index + 1, summaries.size)
        }

        writeManifest(manifest, entries, cancelled)
        return LegacyV2ExportReport(
            outputDirectory = outputDirectory,
            manifestFile = manifest,
            entries = entries,
            cancelled = cancelled,
        )
    }

    private fun outputName(bookId: String): String {
        val safe = bookId.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "book" }
        return "book-$safe.txt"
    }

    private fun cleanField(value: String): String =
        value.replace('\t', ' ').replace('\r', ' ').replace('\n', ' ').trim()

    private fun writeManifest(manifest: File, entries: List<LegacyV2ExportEntry>, cancelled: Boolean) {
        OutputStreamWriter(FileOutputStream(manifest), Charsets.UTF_8).use { writer ->
            writer.write("# legacy-v2-export v1\n")
            writer.write("# note=${cleanField(NOTE)}\n")
            writer.write("# cancelled=$cancelled\n")
            writer.write(
                "# bookId\ttitle\tsourceName\tfileName\teditCount\trevisionCount\tbookmarkCount\t" +
                    "snapshotChapters\thasLinkedSource\tsourceAvailable\texported\terror\n",
            )
            for (entry in entries) {
                val s = entry.summary
                writer.write(
                    listOf(
                        "bookId=${cleanField(s.bookId)}",
                        "title=${cleanField(s.title)}",
                        "sourceName=${cleanField(s.sourceName)}",
                        "fileName=${entry.fileName.orEmpty()}",
                        "editCount=${s.editCount}",
                        "revisionCount=${s.revisionCount}",
                        "bookmarkCount=${s.bookmarkCount}",
                        "snapshotChapters=${s.snapshotChapterCount}",
                        "hasLinkedSource=${s.hasLinkedSource}",
                        "sourceAvailable=${s.sourceAvailable}",
                        "exported=${entry.exported}",
                        "error=${cleanField(entry.error.orEmpty())}",
                    ).joinToString(" "),
                )
                writer.write("\n")
            }
        }
    }
}
