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

/** T04 device-host viewport: queues paged turns until the test commits them; scroll consumes pixels. */
class AutoReadHostViewport : AutoReadViewport {
    var end: AutoReadEnd = AutoReadEnd.NONE
    var pendingSeq: Long? = null
    val turnRequests = ArrayList<Long>()
    val scrolls = ArrayList<Float>()

    override fun atEnd(): AutoReadEnd = end

    override fun requestPageTurn(seq: Long): Boolean {
        turnRequests += seq
        pendingSeq = seq
        return true
    }

    override fun scrollBy(seq: Long, deltaPx: Float): Float {
        scrolls += deltaPx
        if (end != AutoReadEnd.NONE) return 0f
        return deltaPx
    }
}

/**
 * T04 host state: a virtual frame clock (`tick`) drives the auto-read session; the Compose host
 * renders state and exposes start/pause/speech/mode/end controls while the test can advance
 * frames deterministically.
 */
class AutoReadHostState {
    var nowMs: Long = 0L
    val viewport = AutoReadHostViewport()
    val session = AutoReadClockSession(
        viewport = viewport,
        pageIntervalMs = 8_000L,
        scrollPxPerSecond = 100f,
        initialMode = AutoReadMode.PAGED,
    )
    var snapshot by mutableStateOf(session.snapshot())
        private set
    var renderTick by mutableStateOf(0L)
        private set

    fun refresh() {
        snapshot = session.snapshot()
        renderTick++
    }

    fun start() {
        nowMs = 0L
        session.start()
        session.onFrame(0L) // first running frame at t=0 establishes the countdown origin
        refresh()
    }

    fun tick(deltaMs: Long = 16L) {
        nowMs += deltaMs
        session.onFrame(nowMs)
        refresh()
    }

    fun ticks(count: Int, deltaMs: Long = 16L) {
        repeat(count) { tick(deltaMs) }
    }

    fun commitPage() {
        val seq = viewport.pendingSeq ?: return
        if (session.onPageCommitted(seq, nowMs)) viewport.pendingSeq = null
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

    fun speed2() {
        session.setSpeed(2f)
        refresh()
    }

    fun menu(on: Boolean) = interaction(AutoReadPauseReason.MENU, on)
    fun drag(on: Boolean) = interaction(AutoReadPauseReason.DRAG, on)
    fun selection(on: Boolean) = interaction(AutoReadPauseReason.SELECTION, on)
    fun settings(on: Boolean) = interaction(AutoReadPauseReason.SETTINGS, on)
    fun background(on: Boolean) = interaction(AutoReadPauseReason.BACKGROUND, on)

    private fun interaction(reason: AutoReadPauseReason, on: Boolean) {
        if (on) session.beginInteraction(reason) else session.endInteraction(reason)
        refresh()
    }

    fun speech(on: Boolean) {
        session.setSpeechActive(on)
        refresh()
    }

    fun paged() {
        session.setMode(AutoReadMode.PAGED)
        refresh()
    }

    fun scroll() {
        session.setMode(AutoReadMode.SCROLL)
        refresh()
    }

    fun setEnd(end: AutoReadEnd) {
        viewport.end = end
        refresh()
    }

    fun contentArrived() {
        viewport.end = AutoReadEnd.NONE
        session.onContentAvailable()
        refresh()
    }
}

/** T04 device host: shows state/mode/speed/counters and exposes the controls used by the test. */
@Composable
fun AutoReadHost(state: AutoReadHostState, modifier: Modifier = Modifier) {
    val s = state.snapshot
    state.renderTick
    val ink = Color(0xFF1F1F1F)
    Column(modifier.fillMaxSize().padding(12.dp)) {
        BasicText(
            text = "T04 state=${s.state} mode=${s.mode} speed=${s.speed} inner=${s.innerState} " +
                "outstanding=${s.outstandingTurn ?: "-"} turns=${s.totalTurns} turnReq=${s.turnRequests} " +
                "scrollReq=${s.scrollRequests} scrollPx=${s.totalScrolledPx} late=${s.lateCallbacksIgnored} " +
                "now=${state.nowMs} end=${state.viewport.end} pending=${state.viewport.pendingSeq ?: "-"} " +
                "frames=${s.frames}",
            style = TextStyle(fontSize = 10.sp, color = ink),
            modifier = Modifier.testTag("t04-status"),
        )
        Row(Modifier.fillMaxWidth()) {
            AutoReadAction("开始", "t04-start") { state.start() }
            AutoReadAction("一帧16", "t04-step16") { state.tick(16L) }
            AutoReadAction("可见提交", "t04-commit") { state.commitPage() }
            AutoReadAction("暂停", "t04-pause") { state.pause() }
            AutoReadAction("继续", "t04-resume") { state.resume() }
        }
        Row(Modifier.fillMaxWidth()) {
            AutoReadAction("语速2", "t04-speed2") { state.speed2() }
            AutoReadAction("菜单开", "t04-menu-on") { state.menu(true) }
            AutoReadAction("菜单关", "t04-menu-off") { state.menu(false) }
            AutoReadAction("朗读开", "t04-speech-on") { state.speech(true) }
            AutoReadAction("朗读关", "t04-speech-off") { state.speech(false) }
        }
        Row(Modifier.fillMaxWidth()) {
            AutoReadAction("选字开", "t04-select-on") { state.selection(true) }
            AutoReadAction("选字关", "t04-select-off") { state.selection(false) }
            AutoReadAction("分页", "t04-paged") { state.paged() }
            AutoReadAction("滚动", "t04-scroll") { state.scroll() }
            AutoReadAction("内容到达", "t04-content") { state.contentArrived() }
        }
    }
}

@Composable
private fun AutoReadAction(label: String, tag: String, onClick: () -> Unit) {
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
