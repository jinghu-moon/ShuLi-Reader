package com.shuli.reader.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 本地书库索引 / 分组 / 修订记录的原子 JSON 持久化与元数据解析。
 */
internal class BookMetadataStore(private val root: File) {
    val indexFile: File = File(root, "index.json")
    val groupsFile: File = File(root, "groups.json")
    val revisionsFile: File = File(root, "revisions.json")

    fun readIndex(): List<LocalBook> {
        if (!indexFile.exists()) return emptyList()
        return runCatching {
            val array = JSONArray(indexFile.readText(Charsets.UTF_8))
            (0 until array.length()).mapNotNull { i ->
                val book = array.getJSONObject(i).toBook()
                if (File(root, "${book.id}.slb").isFile) book else null
            }
        }.getOrDefault(emptyList())
            .sortedByDescending { it.importedAt }
    }

    fun writeIndex(books: List<LocalBook>) {
        val array = JSONArray()
        books.forEach { array.put(it.toJson()) }
        atomicWrite(indexFile, array.toString())
    }

    fun readGroups(): List<BookGroup> {
        if (!groupsFile.exists()) return emptyList()
        return runCatching {
            val array = JSONArray(groupsFile.readText(Charsets.UTF_8))
            (0 until array.length()).map { i -> array.getJSONObject(i).toGroup() }
        }.getOrDefault(emptyList())
    }

    fun writeGroups(groups: List<BookGroup>) {
        val array = JSONArray()
        groups.forEach { array.put(it.toJson()) }
        atomicWrite(groupsFile, array.toString())
    }

    fun readRevisions(): List<ChapterRevision> {
        if (!revisionsFile.exists()) return emptyList()
        return runCatching {
            val array = JSONArray(revisionsFile.readText(Charsets.UTF_8))
            (0 until array.length()).map { i -> array.getJSONObject(i).toRevision() }
        }.getOrDefault(emptyList())
    }

    fun writeRevisions(revisions: List<ChapterRevision>) {
        val array = JSONArray()
        revisions.forEach { array.put(it.toJson()) }
        atomicWrite(revisionsFile, array.toString())
    }

    private fun atomicWrite(target: File, content: String) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(content, Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.writeText(content, Charsets.UTF_8)
            tmp.delete()
        }
    }
}

internal fun queryUriMeta(context: Context, uri: Uri): Pair<String, Long> {
    var name = "未命名.txt"
    var size = -1L
    try {
        context.contentResolver
            .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIdx >= 0) cursor.getString(nameIdx)?.let { name = it }
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx)
                }
            }
    } catch (_: Exception) {
    }
    return name to size
}

internal fun String.toBookTitle(): String =
    substringBeforeLast('.').trim().ifEmpty { "未命名" }

private fun LocalBook.toJson(): JSONObject = JSONObject().apply {
    put("id", id)
    put("title", title)
    put("sourceName", sourceName)
    put("charset", charset)
    put("byteSize", byteSize)
    put("chapterCount", chapterCount)
    put("totalChars", totalChars)
    put("importedAt", importedAt)
    put("lastChapter", lastChapter)
    put("lastCharOffset", lastCharOffset)
    put("progress", progress.toDouble())
    put("lastReadSeq", lastReadSeq)
    put("isFinished", isFinished)
    put("rulesVersion", rulesVersion)
    put("lastReadAt", lastReadAt ?: -1L)
    put("isPinned", isPinned)
    put("editCount", editCount)
    put("linkedSourceUri", linkedSourceUri ?: JSONObject.NULL)
    put("syncToSource", syncToSource)
    put("prefersCrlf", prefersCrlf)
    put("groupId", groupId ?: JSONObject.NULL)
    put("manualOrder", manualOrder)
    put("author", author)
    put("summary", summary)
    if (tags.isNotEmpty()) {
        val arr = JSONArray()
        tags.forEach { arr.put(it) }
        put("tags", arr)
    }
    put("customCoverFile", customCoverFile ?: JSONObject.NULL)
    if (tocRuleId != null) put("tocRuleId", tocRuleId)
    put("coverStyle", coverStyle)
    if (coverColorArgb != null) put("coverColorArgb", coverColorArgb) else remove("coverColorArgb")
}

private fun JSONObject.toBook(): LocalBook = LocalBook(
    id = optString("id"),
    title = optString("title"),
    sourceName = optString("sourceName"),
    charset = optString("charset"),
    byteSize = optLong("byteSize"),
    chapterCount = optInt("chapterCount"),
    totalChars = optLong("totalChars"),
    importedAt = optLong("importedAt"),
    lastChapter = optInt("lastChapter"),
    lastCharOffset = optInt("lastCharOffset"),
    progress = optDouble("progress", 0.0).toFloat(),
    lastReadSeq = optLong("lastReadSeq", 0L),
    isFinished = optBoolean("isFinished", optDouble("progress", 0.0) >= 1.0),
    rulesVersion = optInt("rulesVersion", BookRepository.BASE_RULES_VERSION),
    lastReadAt = optLong("lastReadAt", -1L).takeIf { it > 0L },
    isPinned = optBoolean("isPinned", false),
    editCount = optInt("editCount", 0),
    linkedSourceUri = optString("linkedSourceUri", "").takeIf { it.isNotEmpty() && it != "null" },
    syncToSource = optBoolean("syncToSource", false),
    prefersCrlf = optBoolean("prefersCrlf", false),
    groupId = optString("groupId", "").takeIf { it.isNotEmpty() && it != "null" },
    manualOrder = optInt("manualOrder", Int.MAX_VALUE),
    author = optString("author", ""),
    summary = optString("summary", ""),
    tags = optJSONArray("tags")?.let { arr ->
        buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val t = arr.optString(i).trim()
                if (t.isNotEmpty()) add(t)
            }
        }
    }.orEmpty(),
    customCoverFile = optString("customCoverFile", "").takeIf { it.isNotEmpty() && it != "null" },
    tocRuleId = if (has("tocRuleId") && !isNull("tocRuleId")) optInt("tocRuleId") else null,
    coverStyle = optString("coverStyle", "solid").takeIf { it in setOf("solid", "linen", "mist", "frame") } ?: "solid",
    coverColorArgb = if (has("coverColorArgb") && !isNull("coverColorArgb")) optInt("coverColorArgb") else null,
)

private fun BookGroup.toJson(): JSONObject = JSONObject().apply {
    put("id", id)
    put("name", name)
    put("createdAt", createdAt)
    put("isPinned", isPinned)
    put("manualOrder", manualOrder)
}

private fun JSONObject.toGroup(): BookGroup = BookGroup(
    id = optString("id"),
    name = optString("name"),
    createdAt = optLong("createdAt"),
    isPinned = optBoolean("isPinned", false),
    manualOrder = optInt("manualOrder", Int.MAX_VALUE),
)

private fun ChapterRevision.toJson(): JSONObject = JSONObject().apply {
    put("id", id)
    put("bookId", bookId)
    put("chapterIndex", chapterIndex)
    put("chapterTitle", chapterTitle)
    put("editStart", editStart)
    put("oldSnippet", oldSnippet)
    put("newSnippet", newSnippet)
    put("contextBefore", contextBefore)
    put("contextAfter", contextAfter)
    put("delta", delta)
    put("timestamp", timestamp)
    put("source", source)
}

private fun JSONObject.toRevision(): ChapterRevision = ChapterRevision(
    id = optString("id"),
    bookId = optString("bookId"),
    chapterIndex = optInt("chapterIndex"),
    chapterTitle = optString("chapterTitle"),
    editStart = optInt("editStart"),
    oldSnippet = optString("oldSnippet"),
    newSnippet = optString("newSnippet"),
    contextBefore = optString("contextBefore"),
    contextAfter = optString("contextAfter"),
    delta = optInt("delta"),
    timestamp = optLong("timestamp"),
    source = optString("source", "chapter"),
)
