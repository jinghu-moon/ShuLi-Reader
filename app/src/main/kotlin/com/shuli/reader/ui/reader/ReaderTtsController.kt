package com.shuli.reader.ui.reader

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Locale

data class TtsSentence(
    val startOffset: Int,
    val endOffset: Int,
    val text: String,
)

data class TtsUiState(
    val active: Boolean = false,
    val playing: Boolean = false,
    val speechRate: Float = 1.0f,
    val pitch: Float = 1.0f,
    val sleepMinutesRemaining: Int = 0,
    val currentChapter: Int = 0,
    val currentOffset: Int = 0,
)

/**
 * 纯本地 Android `TextToSpeech` 听书控制器（零第三方依赖）：
 * - 按标点/换行切分句元并保留精确 UTF-16 字符偏移；
 * - 朗读时回调 `onSentenceReached` 同步翻页；支持语速/音调调节与 15/30/60 分钟定时停止。
 */
class ReaderTtsController(
    context: Context,
    private val onSentenceReached: (chapter: Int, charOffset: Int) -> Unit,
    private val onChapterFinished: (nextChapter: Int) -> Unit,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var tts: TextToSpeech? = null
    private var ready = false
    private var sentences: List<TtsSentence> = emptyList()
    private var sentenceIndex = 0
    private var chapterIndex = 0
    private var totalChapters = 0
    private var sleepJob: Job? = null
    private var sleepEndMillis = 0L

    private val _state = MutableStateFlow(TtsUiState())
    val state: StateFlow<TtsUiState> = _state.asStateFlow()

    fun start(chapter: Int, chapterText: CharArray, startOffset: Int, chapterCount: Int) {
        chapterIndex = chapter
        totalChapters = chapterCount
        sentences = splitSentences(chapterText)
        if (sentences.isEmpty()) return
        sentenceIndex = sentences.indexOfFirst { it.endOffset > startOffset }.coerceAtLeast(0)
        _state.value = _state.value.copy(active = true, playing = true, currentChapter = chapter, currentOffset = sentences[sentenceIndex].startOffset)

        if (tts == null) {
            tts = TextToSpeech(appContext) { status ->
                ready = status == TextToSpeech.SUCCESS
                if (ready) {
                    tts?.language = Locale.SIMPLIFIED_CHINESE
                    tts?.setSpeechRate(_state.value.speechRate)
                    tts?.setPitch(_state.value.pitch)
                    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {}
                        @Deprecated("Deprecated in Android API")
                        override fun onError(utteranceId: String?) {}
                        override fun onDone(utteranceId: String?) {
                            scope.launch {
                                if (!_state.value.playing) return@launch
                                advanceSentence()
                            }
                        }
                    })
                    speakCurrent()
                }
            }
        } else if (ready) {
            speakCurrent()
        }
    }

    fun togglePlayPause() {
        val cur = _state.value
        if (!cur.active) return
        if (cur.playing) {
            tts?.stop()
            _state.value = cur.copy(playing = false)
        } else {
            _state.value = cur.copy(playing = true)
            speakCurrent()
        }
    }

    fun prevSentence() {
        if (sentences.isEmpty()) return
        sentenceIndex = (sentenceIndex - 1).coerceAtLeast(0)
        if (_state.value.playing) speakCurrent() else notifyCurrent()
    }

    fun nextSentence() {
        if (sentences.isEmpty()) return
        if (sentenceIndex + 1 < sentences.size) {
            sentenceIndex++
            if (_state.value.playing) speakCurrent() else notifyCurrent()
        } else if (chapterIndex + 1 < totalChapters) {
            onChapterFinished(chapterIndex + 1)
        }
    }

    fun setSpeechRate(rate: Float) {
        val r = rate.coerceIn(0.6f, 2.0f)
        tts?.setSpeechRate(r)
        _state.value = _state.value.copy(speechRate = r)
    }

    fun setPitch(pitch: Float) {
        val p = pitch.coerceIn(0.7f, 1.4f)
        tts?.setPitch(p)
        _state.value = _state.value.copy(pitch = p)
    }

    fun setSleepMinutes(minutes: Int) {
        sleepJob?.cancel()
        if (minutes <= 0) {
            sleepEndMillis = 0L
            _state.value = _state.value.copy(sleepMinutesRemaining = 0)
            return
        }
        sleepEndMillis = System.currentTimeMillis() + minutes * 60_000L
        _state.value = _state.value.copy(sleepMinutesRemaining = minutes)
        sleepJob = scope.launch {
            while (true) {
                val leftMs = sleepEndMillis - System.currentTimeMillis()
                if (leftMs <= 0L) {
                    stop()
                    break
                }
                _state.value = _state.value.copy(sleepMinutesRemaining = ((leftMs + 59_999L) / 60_000L).toInt())
                delay(15_000L)
            }
        }
    }

    fun stop() {
        sleepJob?.cancel()
        tts?.stop()
        _state.value = _state.value.copy(active = false, playing = false, sleepMinutesRemaining = 0)
    }

    fun release() {
        stop()
        tts?.shutdown()
        tts = null
        ready = false
    }

    private fun advanceSentence() {
        if (sentenceIndex + 1 < sentences.size) {
            sentenceIndex++
            speakCurrent()
        } else if (chapterIndex + 1 < totalChapters) {
            onChapterFinished(chapterIndex + 1)
        } else {
            stop()
        }
    }

    private fun speakCurrent() {
        if (!ready || sentenceIndex !in sentences.indices) return
        val s = sentences[sentenceIndex]
        notifyCurrent()
        tts?.speak(s.text, TextToSpeech.QUEUE_FLUSH, null, "shuli_${chapterIndex}_$sentenceIndex")
    }

    private fun notifyCurrent() {
        val s = sentences.getOrNull(sentenceIndex) ?: return
        _state.value = _state.value.copy(currentChapter = chapterIndex, currentOffset = s.startOffset)
        onSentenceReached(chapterIndex, s.startOffset)
    }

    companion object {
        /** 按句末标点与换行切分朗读句元，保留精确 UTF-16 起止偏移。 */
        fun splitSentences(chars: CharArray): List<TtsSentence> {
            val out = ArrayList<TtsSentence>()
            var start = 0
            val n = chars.size
            for (i in 0 until n) {
                val c = chars[i]
                val isEnd = c == '\n' || c == '。' || c == '！' || c == '？' || c == '!' || c == '?' || c == '；'
                if (isEnd || i == n - 1) {
                    val end = i + 1
                    val slice = String(chars, start, end - start).trim()
                    if (slice.isNotEmpty()) {
                        out.add(TtsSentence(startOffset = start, endOffset = end, text = slice))
                    }
                    start = end
                }
            }
            return out
        }
    }
}
