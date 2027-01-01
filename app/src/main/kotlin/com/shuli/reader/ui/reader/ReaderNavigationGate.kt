package com.shuli.reader.ui.reader

import java.util.concurrent.atomic.AtomicLong

/**
 * N02: monotonically increasing navigation request ids.
 *
 * Every absolute jump (TOC, slider, search, bookmark, TTS, chapter buttons) begins a
 * new request. A background load may only publish when its id is still current.
 */
internal class ReaderNavigationGate {
    private val nextId = AtomicLong(0L)
    @Volatile private var latest = 0L

    fun begin(): Long {
        val id = nextId.incrementAndGet()
        latest = id
        return id
    }

    fun isCurrent(requestId: Long): Boolean {
        return requestId == latest
    }

    fun latest(): Long = latest
}

/**
 * Test-only seam used by the on-device navigation journey to hold one chapter read in flight
 * while a newer absolute jump is issued. Production leaves the hook null.
 */
internal object ReaderNavigationTestHooks {
    @Volatile
    var beforeChapterLoad: (suspend (chapterIndex: Int) -> Unit)? = null
}
