package com.shuli.reader.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import reader.layout.EditDiff
import reader.layout.TextEdit
import java.util.UUID

/** 轻量阅读书签：仅存字符偏移与首句摘要，重排不漂移，编辑后支持 `EditDiff` 自动偏移自愈。 */
data class BookBookmark(
    val id: String,
    val bookId: String,
    val chapterIndex: Int,
    val charOffset: Int,
    val chapterTitle: String,
    val snippet: String,
    val createdAt: Long,
)

class BookmarkStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _bookmarks = MutableStateFlow(loadAll())
    val bookmarks: StateFlow<List<BookBookmark>> = _bookmarks.asStateFlow()

    fun forBook(bookId: String): List<BookBookmark> =
        _bookmarks.value.filter { it.bookId == bookId }.sortedWith(
            compareBy<BookBookmark> { it.chapterIndex }.thenBy { it.charOffset },
        )

    fun isBookmarked(bookId: String, chapterIndex: Int, startOffset: Int, endOffset: Int): Boolean =
        _bookmarks.value.any {
            it.bookId == bookId && it.chapterIndex == chapterIndex && it.charOffset in startOffset..endOffset
        }

    fun toggle(
        bookId: String,
        chapterIndex: Int,
        startOffset: Int,
        endOffset: Int,
        chapterTitle: String,
        snippet: String,
    ): Boolean {
        val current = _bookmarks.value
        val existing = current.firstOrNull {
            it.bookId == bookId && it.chapterIndex == chapterIndex && it.charOffset in startOffset..endOffset
        }
        val next = if (existing != null) {
            current.filterNot { it.id == existing.id }
        } else {
            val cleanSnippet = snippet.replace('\n', ' ').trim().take(60)
            listOf(
                BookBookmark(
                    id = "bm_${UUID.randomUUID().toString().take(8)}",
                    bookId = bookId,
                    chapterIndex = chapterIndex,
                    charOffset = startOffset,
                    chapterTitle = chapterTitle,
                    snippet = cleanSnippet,
                    createdAt = System.currentTimeMillis(),
                ),
            ) + current
        }
        persist(next)
        _bookmarks.value = next
        return existing == null
    }

    fun delete(id: String) {
        val next = _bookmarks.value.filterNot { it.id == id }
        if (next.size == _bookmarks.value.size) return
        persist(next)
        _bookmarks.value = next
    }

    fun deleteForBook(bookId: String) {
        val next = _bookmarks.value.filterNot { it.bookId == bookId }
        if (next.size == _bookmarks.value.size) return
        persist(next)
        _bookmarks.value = next
    }

    /** 章节编辑后自动平移后续书签偏移。 */
    fun healAfterEdit(bookId: String, chapterIndex: Int, edit: TextEdit) {
        var changed = false
        val next = _bookmarks.value.map { bm ->
            if (bm.bookId == bookId && bm.chapterIndex == chapterIndex) {
                val healed = EditDiff.healOffset(bm.charOffset, edit)
                if (healed != bm.charOffset) {
                    changed = true
                    bm.copy(charOffset = healed)
                } else bm
            } else bm
        }
        if (changed) {
            persist(next)
            _bookmarks.value = next
        }
    }

    fun reload() {
        _bookmarks.value = loadAll()
    }

    private fun loadAll(): List<BookBookmark> {
        val raw = prefs.getString(KEY_BOOKMARKS_JSON, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        BookBookmark(
                            id = o.optString("id"),
                            bookId = o.optString("bookId"),
                            chapterIndex = o.optInt("chapterIndex"),
                            charOffset = o.optInt("charOffset"),
                            chapterTitle = o.optString("chapterTitle"),
                            snippet = o.optString("snippet"),
                            createdAt = o.optLong("createdAt"),
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun persist(list: List<BookBookmark>) {
        val arr = JSONArray()
        for (bm in list) {
            arr.put(
                JSONObject().apply {
                    put("id", bm.id)
                    put("bookId", bm.bookId)
                    put("chapterIndex", bm.chapterIndex)
                    put("charOffset", bm.charOffset)
                    put("chapterTitle", bm.chapterTitle)
                    put("snippet", bm.snippet)
                    put("createdAt", bm.createdAt)
                },
            )
        }
        prefs.edit().putString(KEY_BOOKMARKS_JSON, arr.toString()).apply()
    }

    companion object {
        const val PREFS_NAME = "bookmarks_v1"
        private const val KEY_BOOKMARKS_JSON = "bookmarks_json"
    }
}
