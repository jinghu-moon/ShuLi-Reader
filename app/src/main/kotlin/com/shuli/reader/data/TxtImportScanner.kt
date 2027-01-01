package com.shuli.reader.data

import android.content.ContentResolver
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns

/**
 * 基于 SAF / DocumentsProvider 的导入扫描器：
 * - 多选文件：读取显示名、大小并过滤出 .txt；
 * - 文件夹：从 tree URI 开始广度优先递归遍历所有子目录，收集全部 .txt。
 *
 * 单个目录查询失败只计入 skippedFolders，不会中断其余目录扫描。
 * 所有网络/磁盘型 Provider 调用都应在 IO 线程执行。
 */
class TxtImportScanner(
    private val resolver: ContentResolver,
    private val fileMatcher: (String) -> Boolean = TxtImportRules::isTxtFileName,
    private val defaultFallbackName: String = "未命名.txt",
) {

    /** 读取用户多选的文件信息；不符合 [fileMatcher] 的文件会被忽略。 */
    fun describeFiles(uris: List<Uri>): List<ImportCandidate> = uris.mapNotNull { uri ->
        val (name, size) = queryFileMeta(uri)
        if (!fileMatcher(name)) {
            null
        } else {
            ImportCandidate(
                uri = uri,
                name = name,
                relativePath = "",
                sizeBytes = size,
            )
        }
    }

    /** 递归扫描所选文件夹下的全部 TXT 文件。 */
    fun scanFolder(treeUri: Uri): FolderScanResult {
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val rootDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)
        val folderName = queryDisplayName(rootDocUri).orEmpty().ifBlank { "所选文件夹" }

        val files = ArrayList<ImportCandidate>()
        var skippedFolders = 0
        val visited = HashSet<String>()
        val queue = ArrayDeque<Pair<String, String>>()
        queue.add(rootDocId to "")

        while (queue.isNotEmpty()) {
            val (parentDocId, parentPath) = queue.removeFirst()
            if (!visited.add(parentDocId)) continue

            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
            var cursor: Cursor? = null
            try {
                cursor = resolver.query(childrenUri, CHILD_PROJECTION, null, null, null)
                if (cursor == null) {
                    skippedFolders++
                    continue
                }

                val idIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val sizeIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                if (idIndex < 0 || nameIndex < 0) {
                    skippedFolders++
                    continue
                }

                while (cursor.moveToNext()) {
                    val docId = cursor.getString(idIndex) ?: continue
                    val name = cursor.getString(nameIndex) ?: continue
                    if (name.isBlank()) continue
                    val mime = if (mimeIndex >= 0) cursor.getString(mimeIndex) else null

                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        val path = TxtImportRules.childPath(parentPath, name)
                        queue.add(docId to path)
                    } else if (fileMatcher(name)) {
                        val path = TxtImportRules.childPath(parentPath, name)
                        val size = if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                            cursor.getLong(sizeIndex).takeIf { it >= 0L }
                        } else {
                            null
                        }
                        files.add(
                            ImportCandidate(
                                uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId),
                                name = name,
                                relativePath = path,
                                sizeBytes = size,
                            ),
                        )
                    }
                }
            } catch (_: Exception) {
                skippedFolders++
            } finally {
                cursor?.close()
            }
        }

        files.sortWith { a, b ->
            String.CASE_INSENSITIVE_ORDER.compare(a.relativePath, b.relativePath)
        }
        return FolderScanResult(
            folderName = folderName,
            files = files,
            skippedFolders = skippedFolders,
        )
    }

    private fun queryDisplayName(uri: Uri): String? = try {
        resolver.query(uri, DISPLAY_NAME_PROJECTION, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) cursor.getString(index) else null
            } else {
                null
            }
        }
    } catch (_: Exception) {
        null
    }

    private fun queryFileMeta(uri: Uri): Pair<String, Long?> {
        var name: String? = null
        var size: Long? = null
        try {
            resolver.query(uri, META_PROJECTION, null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (nameIndex >= 0) name = cursor.getString(nameIndex)
                        val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                            size = cursor.getLong(sizeIndex).takeIf { it >= 0L }
                        }
                    }
                }
        } catch (_: Exception) {
        }
        val fallback = uri.lastPathSegment
            ?.substringAfterLast('/')
            ?.takeIf { it.isNotBlank() }
            ?: defaultFallbackName
        return (name?.takeIf { it.isNotBlank() } ?: fallback) to size
    }

    private companion object {
        val CHILD_PROJECTION = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
        )
        val DISPLAY_NAME_PROJECTION = arrayOf(OpenableColumns.DISPLAY_NAME)
        val META_PROJECTION = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
    }
}
