package com.shuli.reader.ui.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** T02 device-host viewport: explicitly models what the reader currently shows. */
class TtsFollowHostViewport : TtsFollowViewport {
    var chapterId: String = "ch1"
    var visibleStart: Long = 0L
    var visibleEnd: Long = 1L
    var revealBlocked: Boolean = false
    var reveals: Int = 0

    override fun isVisible(chapterId: String, sourceStart: Long, sourceEndExclusive: Long): Boolean =
        this.chapterId == chapterId && sourceStart >= visibleStart && sourceEndExclusive <= visibleEnd

    override fun reveal(chapterId: String, sourceStart: Long, sourceEndExclusive: Long): Boolean {
        reveals++
        if (revealBlocked) return false
        this.chapterId = chapterId
        visibleStart = sourceStart
        visibleEnd = sourceEndExclusive
        return true
    }

    fun userBrowse(chapterId: String, start: Long, end: Long) {
        this.chapterId = chapterId
        visibleStart = start
        visibleEnd = end
    }
}

/** T02 device-host engine: records every spoken instruction (session/version/batch/emission). */
class TtsFollowHostEngine(override val name: String = "host-engine") : TtsFollowEngine {
    var spoken: List<Pair<String, String>> = emptyList()
    var stops: Int = 0

    override fun speak(utteranceId: String, text: String): Boolean {
        spoken = spoken + (utteranceId to text)
        return true
    }

    override fun stop() {
        stops++
    }
}

class TtsFollowHostState(
    val session: TtsFollowSession,
    val viewport: TtsFollowHostViewport,
    val engine: TtsFollowHostEngine,
) {
    var snapshot by mutableStateOf(session.snapshot())
        private set
    /** Bumped on every refresh so viewport-only changes (manual browse) re-render the host. */
    var renderTick by mutableStateOf(0L)
        private set

    fun refresh() {
        snapshot = session.snapshot()
        renderTick++
    }

    fun start() {
        session.start("ch1")
        refresh()
    }

    fun pause() {
        session.pause()
        refresh()
    }

    fun resume() {
        session.resume()
        refresh()
    }

    fun done() {
        session.onUtteranceDone(session.snapshot().currentUtteranceId)
        refresh()
    }

    fun replay() {
        session.replay()
        refresh()
    }

    fun available() {
        session.onChapterAvailable("ch2")
        refresh()
    }

    fun seal() {
        session.sealBook()
        refresh()
    }

    fun returnToPlayback() {
        session.returnToPlayback()
        refresh()
    }

    fun browse() {
        viewport.userBrowse("ch1", 10L, 12L)
        refresh()
    }
}

/** T02 device host: renders follow state and exposes buttons for each manual-browse scenario. */
@Composable
fun TtsFollowHost(state: TtsFollowHostState, modifier: Modifier = Modifier) {
    val s = state.snapshot
    state.renderTick // subscribe to viewport-only refreshes as well
    val ink = Color(0xFF1F1F1F)
    val paper = Color(0xFFFFFFFF)
    Column(modifier.fillMaxSize().padding(12.dp)) {
        BasicText(
            text = "T02 status=${s.status} cursor=${s.playbackCursor?.text ?: "-"} " +
                "chapter=${s.playbackCursor?.chapterId ?: "-"} " +
                "viewport=${state.viewport.chapterId}[${state.viewport.visibleStart},${state.viewport.visibleEnd}) " +
                "reveals=${state.viewport.reveals} spoken=${state.engine.spoken.size} " +
                "stale=${s.staleCallbacksDropped} deferred=${s.deferredReveals} " +
                "navigation=${s.navigationRequests} highlight=${s.highlightOnlyEvents} " +
                "waiting=${s.waitingForChapterId ?: "-"} finished=${s.finished}",
            style = TextStyle(fontSize = 10.sp, color = ink),
            modifier = Modifier.testTag("t02-status"),
        )
        Row(Modifier.fillMaxWidth()) {
            TtsAction("开始朗读", "t02-start") { state.start() }
            TtsAction("暂停", "t02-pause") { state.pause() }
            TtsAction("继续", "t02-resume") { state.resume() }
            TtsAction("完成当前句", "t02-done") { state.done() }
        }
        Row(Modifier.fillMaxWidth()) {
            TtsAction("下一章前缀就绪", "t02-available") { state.available() }
            TtsAction("封存全书", "t02-seal") { state.seal() }
            TtsAction("回到朗读处", "t02-return") { state.returnToPlayback() }
            TtsAction("手动翻页", "t02-browse") { state.browse() }
            TtsAction("重读当前句", "t02-replay") { state.replay() }
        }
    }
}

@Composable
private fun TtsAction(label: String, tag: String, onClick: () -> Unit) {
    BasicText(
        text = label,
        style = TextStyle(fontSize = 12.sp),
        modifier = Modifier
            .testTag(tag)
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .clickable(onClick = onClick)
            .padding(6.dp),
    )
}

/** T02 device fixtures: chapter 2 starts unready (importing); chapter 1 has three sentences. */
object TtsFollowHostFixtures {
    val chapters: List<TtsFollowChapter> = listOf(
        TtsFollowChapter("ch1", "第一章", "第一句。第二句。第三句。"),
        TtsFollowChapter("ch2", "第二章", "下一章第一句。下一章第二句。"),
    )

    fun state(): TtsFollowHostState {
        val viewport = TtsFollowHostViewport()
        val engine = TtsFollowHostEngine()
        val session = TtsFollowSession(
            sessionId = 7L,
            contentVersion = 3L,
            chapters = chapters,
            readyChapterIds = setOf("ch1"),
            sealed = false,
            viewport = viewport,
            engine = engine,
            maxBatchChars = 64,
        )
        return TtsFollowHostState(session, viewport, engine)
    }
}
