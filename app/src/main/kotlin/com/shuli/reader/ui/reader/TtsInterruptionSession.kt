package com.shuli.reader.ui.reader

/** T03 playback state: user intent, temporary suspension, error needing action and sleep stop. */
enum class TtsPlaybackState { IDLE, PLAYING, PAUSED_BY_USER, SUSPENDED, NEEDS_ACTION, STOPPED_BY_SLEEP }

/**
 * T03 interruption classes with their single resume policy:
 * - temporary + [autoResumeOnClear]: cleared only by the matching event, never by user pause or sleep;
 * - temporary without auto clear ([HEADPHONES_DISCONNECTED]): resume needs explicit confirmation;
 * - permanent ([NO_ENGINE]/[VOICE_FAILURE]): user must retry (and may skip a failed sentence);
 * - [SLEEP_TIMEOUT]: stop; no late callback may restart speech.
 */
enum class TtsInterruptionKind(
    val label: String,
    val temporary: Boolean,
    val autoResumeOnClear: Boolean,
    val offersRetry: Boolean,
    val offersSkip: Boolean,
) {
    NO_ENGINE("没有可用的语音引擎", temporary = false, autoResumeOnClear = false, offersRetry = true, offersSkip = false),
    VOICE_FAILURE("语音播放失败", temporary = false, autoResumeOnClear = false, offersRetry = true, offersSkip = true),
    INCOMING_CALL("来电", temporary = true, autoResumeOnClear = true, offersRetry = false, offersSkip = false),
    AUDIO_FOCUS_LOST("音频焦点丢失", temporary = true, autoResumeOnClear = true, offersRetry = false, offersSkip = false),
    HEADPHONES_DISCONNECTED("耳机已断开", temporary = true, autoResumeOnClear = false, offersRetry = true, offersSkip = false),
    SLEEP_TIMEOUT("睡眠定时到期", temporary = false, autoResumeOnClear = false, offersRetry = false, offersSkip = false),
}

data class TtsInterruptionSnapshot(
    val state: TtsPlaybackState,
    val interruptedBy: TtsInterruptionKind?,
    val prompt: String?,
    val canRetry: Boolean,
    val canSkip: Boolean,
    val speechRate: Float,
    val sleepMinutes: Int,
    val sleepRemainingMs: Long,
    val currentText: String?,
    val utteranceId: String?,
    val speakCount: Int,
    val resumeCount: Int,
    val lateCallbacksIgnored: Int,
)

/** Replaceable speech engine boundary (JVM fake, device host, real engine wrapper). */
interface TtsAudioEngine {
    val name: String
    var available: Boolean
    var speechRate: Float
    fun speak(utteranceId: String, text: String): Boolean
    fun stop()
}

/**
 * T03 interruption/sleep session. Every interruption has one classified policy; only the
 * matching clear event of an auto-resumable suspension resumes, and only while the state is
 * still SUSPENDED by that exact cause. User pause and sleep expiry dominate every late event.
 * `speakCount` counts accepted engine instructions; interruptions never lose the user's speech
 * rate or selected sleep duration.
 */
class TtsInterruptionSession(
    private val engine: TtsAudioEngine,
    private val clock: () -> Long,
) {
    private val sentences = ArrayList<String>()
    private var index = 0
    private var state = TtsPlaybackState.IDLE
    private var interruptedBy: TtsInterruptionKind? = null
    private var prompt: String? = null
    private var speechRate = 1.0f
    private var sleepMinutes = 0
    private var sleepDeadlineMs: Long? = null
    private var utteranceSeq = 0L
    private var currentUtteranceId: String? = null
    private var speakCount = 0
    private var resumeCount = 0
    private var lateCallbacksIgnored = 0

    /** Replace the loaded book text; sentence boundaries match the existing TTS splitter. */
    fun load(text: String) {
        sentences.clear()
        sentences.addAll(splitSentences(text))
        index = 0
        currentUtteranceId = null
        state = TtsPlaybackState.IDLE
        interruptedBy = null
        prompt = null
    }

    fun start() {
        if (sentences.isEmpty()) {
            state = TtsPlaybackState.IDLE
            currentUtteranceId = null
            return
        }
        state = TtsPlaybackState.PLAYING
        interruptedBy = null
        prompt = null
        speakCurrent()
    }

    fun setSpeechRate(rate: Float) {
        speechRate = rate.coerceIn(0.5f, 2.5f)
        engine.speechRate = speechRate
    }

    /** Select (and start) the sleep timer; 0 turns it off. The selection itself is preserved. */
    fun selectSleepMinutes(minutes: Int) {
        sleepMinutes = minutes.coerceAtLeast(0)
        sleepDeadlineMs = if (sleepMinutes > 0) clock() + sleepMinutes * 60_000L else null
    }

    /** Virtual/real clock tick: expiry stops speech exactly once and clears the deadline. */
    fun onClockTick() {
        val deadline = sleepDeadlineMs ?: return
        if (clock() < deadline) return
        sleepDeadlineMs = null
        if (state == TtsPlaybackState.IDLE || state == TtsPlaybackState.STOPPED_BY_SLEEP) {
            interruptedBy = null
            prompt = null
            return
        }
        interrupt(TtsInterruptionKind.SLEEP_TIMEOUT)
    }

    fun onUtteranceDone(utteranceId: String?): Boolean {
        if (state != TtsPlaybackState.PLAYING || utteranceId == null || utteranceId != currentUtteranceId) {
            lateCallbacksIgnored++
            return false
        }
        index++
        if (index >= sentences.size) {
            state = TtsPlaybackState.IDLE
            interruptedBy = null
            prompt = null
            currentUtteranceId = null
        } else {
            speakCurrent()
        }
        return true
    }

    fun onVoiceFailure() {
        if (state != TtsPlaybackState.PLAYING) {
            lateCallbacksIgnored++
            return
        }
        interrupt(TtsInterruptionKind.VOICE_FAILURE)
    }

    fun onIncomingCall() {
        if (state != TtsPlaybackState.PLAYING) {
            lateCallbacksIgnored++
            return
        }
        interrupt(TtsInterruptionKind.INCOMING_CALL)
    }

    fun onCallEnded() {
        if (state == TtsPlaybackState.SUSPENDED && interruptedBy == TtsInterruptionKind.INCOMING_CALL) {
            resumeFromInterruption()
        } else {
            lateCallbacksIgnored++
        }
    }

    fun onAudioFocusLost() {
        if (state != TtsPlaybackState.PLAYING) {
            lateCallbacksIgnored++
            return
        }
        interrupt(TtsInterruptionKind.AUDIO_FOCUS_LOST)
    }

    fun onAudioFocusGained() {
        if (state == TtsPlaybackState.SUSPENDED && interruptedBy == TtsInterruptionKind.AUDIO_FOCUS_LOST) {
            resumeFromInterruption()
        } else {
            lateCallbacksIgnored++
        }
    }

    fun onHeadphonesDisconnected() {
        if (state != TtsPlaybackState.PLAYING) {
            lateCallbacksIgnored++
            return
        }
        interrupt(TtsInterruptionKind.HEADPHONES_DISCONNECTED)
    }

    /** User pause dominates temporary suspensions and late clear events. */
    fun pause() {
        if (state != TtsPlaybackState.PLAYING && state != TtsPlaybackState.SUSPENDED) {
            lateCallbacksIgnored++
            return
        }
        engine.stop()
        state = TtsPlaybackState.PAUSED_BY_USER
        interruptedBy = null
        prompt = null
    }

    /** Explicit user resume of a user pause; re-speaks the same sentence with a new id. */
    fun resume() {
        if (state != TtsPlaybackState.PAUSED_BY_USER) {
            lateCallbacksIgnored++
            return
        }
        state = TtsPlaybackState.PLAYING
        interruptedBy = null
        prompt = null
        speakCurrent()
    }

    fun retry() {
        if (state != TtsPlaybackState.NEEDS_ACTION) {
            lateCallbacksIgnored++
            return
        }
        if (interruptedBy == TtsInterruptionKind.NO_ENGINE && !engine.available) return
        state = TtsPlaybackState.PLAYING
        interruptedBy = null
        prompt = null
        speakCurrent()
    }

    fun skip() {
        if (state != TtsPlaybackState.NEEDS_ACTION || interruptedBy?.offersSkip != true) {
            lateCallbacksIgnored++
            return
        }
        interruptedBy = null
        prompt = null
        index++
        if (index >= sentences.size) {
            state = TtsPlaybackState.IDLE
            currentUtteranceId = null
        } else {
            state = TtsPlaybackState.PLAYING
            speakCurrent()
        }
    }

    /** Explicit confirmation for a temporary suspension that does not auto-resume. */
    fun confirmResume() {
        if (state == TtsPlaybackState.SUSPENDED) resumeFromInterruption() else lateCallbacksIgnored++
    }

    fun snapshot(): TtsInterruptionSnapshot = TtsInterruptionSnapshot(
        state = state,
        interruptedBy = interruptedBy,
        prompt = prompt,
        canRetry = state == TtsPlaybackState.NEEDS_ACTION && interruptedBy?.offersRetry == true,
        canSkip = state == TtsPlaybackState.NEEDS_ACTION && interruptedBy?.offersSkip == true,
        speechRate = speechRate,
        sleepMinutes = sleepMinutes,
        sleepRemainingMs = sleepDeadlineMs?.let { (it - clock()).coerceAtLeast(0L) } ?: 0L,
        currentText = sentences.getOrNull(index),
        utteranceId = currentUtteranceId,
        speakCount = speakCount,
        resumeCount = resumeCount,
        lateCallbacksIgnored = lateCallbacksIgnored,
    )

    private fun interrupt(kind: TtsInterruptionKind) {
        engine.stop()
        interruptedBy = kind
        prompt = promptFor(kind)
        state = when {
            kind == TtsInterruptionKind.SLEEP_TIMEOUT -> TtsPlaybackState.STOPPED_BY_SLEEP
            kind.temporary -> TtsPlaybackState.SUSPENDED
            else -> TtsPlaybackState.NEEDS_ACTION
        }
    }

    private fun resumeFromInterruption() {
        interruptedBy = null
        prompt = null
        state = TtsPlaybackState.PLAYING
        resumeCount++
        speakCurrent()
    }

    private fun speakCurrent() {
        val text = sentences.getOrNull(index)
        if (text == null) {
            state = TtsPlaybackState.IDLE
            currentUtteranceId = null
            return
        }
        val id = "tts:${++utteranceSeq}"
        engine.speechRate = speechRate
        if (engine.speak(id, text)) {
            currentUtteranceId = id
            speakCount++
        } else {
            currentUtteranceId = null
            interrupt(
                if (!engine.available) TtsInterruptionKind.NO_ENGINE else TtsInterruptionKind.VOICE_FAILURE,
            )
        }
    }

    private fun promptFor(kind: TtsInterruptionKind): String = when (kind) {
        TtsInterruptionKind.NO_ENGINE -> "没有可用的语音引擎，请安装或启用语音引擎后重试"
        TtsInterruptionKind.VOICE_FAILURE -> "语音播放失败，可重试或跳过本句"
        TtsInterruptionKind.INCOMING_CALL -> "来电中，通话结束后自动继续"
        TtsInterruptionKind.AUDIO_FOCUS_LOST -> "音频焦点被占用，恢复后自动继续"
        TtsInterruptionKind.HEADPHONES_DISCONNECTED -> "耳机已断开，请确认后继续"
        TtsInterruptionKind.SLEEP_TIMEOUT -> "睡眠定时到期，已停止朗读"
    }

    private fun splitSentences(text: String): List<String> {
        val out = ArrayList<String>()
        var start = 0
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\n' || c == '。' || c == '！' || c == '？' || c == '!' || c == '?' || c == '；' || c == ';') {
                var end = i + 1
                while (end < text.length && text[end] in "”’」』）)\"") end++
                val slice = text.substring(start, end).trim()
                if (slice.isNotEmpty()) out += slice
                start = end
                i = end
            } else {
                i++
            }
        }
        if (start < text.length) {
            val slice = text.substring(start).trim()
            if (slice.isNotEmpty()) out += slice
        }
        return out
    }
}
