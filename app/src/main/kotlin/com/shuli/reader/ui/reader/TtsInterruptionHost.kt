package com.shuli.reader.ui.reader

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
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
import androidx.core.content.ContextCompat

/** T03 device-host engine: counts accepted instructions and stops. */
class TtsInterruptionHostEngine : TtsAudioEngine {
    override val name: String = "interruption-host-engine"
    override var available: Boolean = true
    override var speechRate: Float = 1.0f
    var spoken: List<Pair<String, String>> = emptyList()
    var stops: Int = 0

    override fun speak(utteranceId: String, text: String): Boolean {
        if (!available) return false
        spoken = spoken + (utteranceId to text)
        return true
    }

    override fun stop() {
        stops++
    }
}

/**
 * T03 device host state: a virtual clock for sleep-timer determinism plus real Android audio
 * events — a context-registered receiver for ACTION_AUDIO_BECOMING_NOISY (headphones unplugged)
 * and an OnAudioFocusChangeListener registered with AudioManager.
 */
class TtsInterruptionHostState(context: Context) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    var nowMs: Long = 0L
    val engine = TtsInterruptionHostEngine()
    val session = TtsInterruptionSession(engine) { nowMs }
    var snapshot by mutableStateOf(session.snapshot())
        private set
    var renderTick by mutableStateOf(0L)
        private set
    var focusRequestResult: Int = Int.MIN_VALUE
        private set
    val noisyEvents = ArrayList<String>()
    val focusEvents = ArrayList<Int>()
    private var attached = false

    val focusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        focusEvents += focusChange
        if (focusChange < 0) session.onAudioFocusLost() else session.onAudioFocusGained()
        refresh()
    }

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                noisyEvents += AudioManager.ACTION_AUDIO_BECOMING_NOISY
                session.onHeadphonesDisconnected()
                refresh()
            }
        }
    }

    fun attach() {
        if (attached) return
        attached = true
        ContextCompat.registerReceiver(
            appContext,
            noisyReceiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        @Suppress("DEPRECATION")
        focusRequestResult = audioManager.requestAudioFocus(
            focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN,
        )
    }

    fun detach() {
        if (!attached) return
        attached = false
        runCatching { appContext.unregisterReceiver(noisyReceiver) }
        @Suppress("DEPRECATION")
        audioManager.abandonAudioFocus(focusListener)
    }

    fun simulateFocusChange(focusChange: Int) {
        focusListener.onAudioFocusChange(focusChange)
    }

    /**
     * Android rejects app-sent protected ACTION_AUDIO_BECOMING_NOISY broadcasts
     * (SecurityException "not allowed to send broadcast"). The device test therefore hands the
     * same intent directly to the receiver instance that was registered with the context.
     */
    fun deliverNoisyToRegisteredReceiver() {
        noisyReceiver.onReceive(appContext, Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
    }

    fun refresh() {
        snapshot = session.snapshot()
        renderTick++
    }

    fun start() {
        session.load("第一句。第二句。第三句。")
        session.start()
        refresh()
    }

    fun retry() {
        session.retry()
        refresh()
    }

    fun skip() {
        session.skip()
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

    fun confirm() {
        session.confirmResume()
        refresh()
    }

    fun call() {
        session.onIncomingCall()
        refresh()
    }

    fun callEnded() {
        session.onCallEnded()
        refresh()
    }

    fun rate15() {
        session.setSpeechRate(1.5f)
        refresh()
    }

    fun timer1() {
        session.selectSleepMinutes(1)
        refresh()
    }

    fun advanceClock(ms: Long) {
        nowMs += ms
        session.onClockTick()
        refresh()
    }

    fun lateDone() {
        session.onUtteranceDone(snapshot.utteranceId)
        refresh()
    }
}

/** T03 device host: shows state/prompt/retry-skip flags, rate, timer and audio-event counters. */
@Composable
fun TtsInterruptionHost(state: TtsInterruptionHostState, modifier: Modifier = Modifier) {
    val s = state.snapshot
    state.renderTick
    val ink = Color(0xFF1F1F1F)
    Column(modifier.fillMaxSize().padding(12.dp)) {
        BasicText(
            text = "T03 state=${s.state} interruptedBy=${s.interruptedBy ?: "-"} prompt=${s.prompt ?: "-"} " +
                "canRetry=${s.canRetry} canSkip=${s.canSkip} rate=${s.speechRate} " +
                "sleepMinutes=${s.sleepMinutes} remaining=${s.sleepRemainingMs} " +
                "speaks=${s.speakCount} resumes=${s.resumeCount} late=${s.lateCallbacksIgnored} " +
                "engineSpoken=${state.engine.spoken.size} noisy=${state.noisyEvents.size} " +
                "focus=${state.focusEvents.joinToString(",")} focusRequest=${state.focusRequestResult}",
            style = TextStyle(fontSize = 10.sp, color = ink),
            modifier = Modifier.testTag("t03-status"),
        )
        Row(Modifier.fillMaxWidth()) {
            InterruptionAction("开始", "t03-start") { state.start() }
            InterruptionAction("重试", "t03-retry") { state.retry() }
            InterruptionAction("跳过", "t03-skip") { state.skip() }
            InterruptionAction("暂停", "t03-pause") { state.pause() }
            InterruptionAction("继续", "t03-resume") { state.resume() }
        }
        Row(Modifier.fillMaxWidth()) {
            InterruptionAction("确认继续", "t03-confirm") { state.confirm() }
            InterruptionAction("模拟来电", "t03-call") { state.call() }
            InterruptionAction("通话结束", "t03-call-end") { state.callEnded() }
            InterruptionAction("语速1.5", "t03-rate") { state.rate15() }
            InterruptionAction("定时1分钟", "t03-timer") { state.timer1() }
        }
    }
}

@Composable
private fun InterruptionAction(label: String, tag: String, onClick: () -> Unit) {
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
