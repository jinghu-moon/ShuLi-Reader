package com.shuli.reader.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T03 JVM contract (`interruptionHasSingleResumePolicy`): each injected interruption (no engine,
 * voice failure, incoming call, audio-focus loss, headphone disconnect, sleep expiry) shows a
 * clear prompt and follows one resume policy; temporary interruptions resume only on their
 * matching clear event and only once; headphones need confirmation; errors offer retry/skip;
 * user pause and sleep expiry can never be auto-resumed by late callbacks; speech rate and the
 * user's sleep selection survive every interruption; the timer is driven by the injected clock.
 */
class TtsInterruptionSessionTest {
    private class FakeEngine(override val name: String = "fake-jvm") : TtsAudioEngine {
        override var available: Boolean = true
        override var speechRate: Float = 1.0f
        val spoken = ArrayList<Pair<String, String>>()
        var stops = 0
        var failSpeak = false
        override fun speak(utteranceId: String, text: String): Boolean {
            if (!available || failSpeak) return false
            spoken += utteranceId to text
            return true
        }
        override fun stop() { stops++ }
    }

    @Test
    fun interruptionHasSingleResumePolicy() {
        var now = 0L
        val engine = FakeEngine()
        val session = TtsInterruptionSession(engine) { now }

        // Classification: exactly two temporary classes auto-clear; headphones need confirmation.
        assertFalse(TtsInterruptionKind.NO_ENGINE.temporary)
        assertFalse(TtsInterruptionKind.VOICE_FAILURE.temporary)
        assertFalse(TtsInterruptionKind.SLEEP_TIMEOUT.temporary)
        assertTrue(TtsInterruptionKind.INCOMING_CALL.temporary && TtsInterruptionKind.INCOMING_CALL.autoResumeOnClear)
        assertTrue(TtsInterruptionKind.AUDIO_FOCUS_LOST.temporary && TtsInterruptionKind.AUDIO_FOCUS_LOST.autoResumeOnClear)
        assertTrue(TtsInterruptionKind.HEADPHONES_DISCONNECTED.temporary && !TtsInterruptionKind.HEADPHONES_DISCONNECTED.autoResumeOnClear)
        assertTrue(TtsInterruptionKind.NO_ENGINE.offersRetry && !TtsInterruptionKind.NO_ENGINE.offersSkip)
        assertTrue(TtsInterruptionKind.VOICE_FAILURE.offersRetry && TtsInterruptionKind.VOICE_FAILURE.offersSkip)

        session.load("第一句。第二句。第三句。")
        engine.available = false
        session.start()
        var snap = session.snapshot()

        // 1. No engine: permanent error, clear prompt, retry offered (not skip); retry while
        //    still unavailable changes nothing.
        assertEquals(TtsPlaybackState.NEEDS_ACTION, snap.state)
        assertEquals(TtsInterruptionKind.NO_ENGINE, snap.interruptedBy)
        assertNotNull(snap.prompt)
        assertTrue("no-engine prompt is explicit: ${snap.prompt}", snap.prompt!!.contains("语音引擎"))
        assertTrue(snap.canRetry)
        assertFalse(snap.canSkip)
        assertEquals(0, snap.speakCount)
        assertTrue(engine.spoken.isEmpty())
        session.retry()
        assertEquals(TtsPlaybackState.NEEDS_ACTION, session.snapshot().state)
        assertEquals(0, session.snapshot().speakCount)
        engine.available = true
        session.retry()
        snap = session.snapshot()
        assertEquals(TtsPlaybackState.PLAYING, snap.state)
        assertNull(snap.interruptedBy)
        assertNull(snap.prompt)
        assertEquals(1, snap.speakCount)
        assertEquals("第一句。", snap.currentText)
        assertEquals("第一句。", engine.spoken.single().second)
        val firstUtterance = snap.utteranceId!!
        assertTrue("utterance id is session-local: $firstUtterance", firstUtterance.startsWith("tts:"))

        // Preserve the user's speech rate and timer selection across every interruption.
        session.setSpeechRate(1.5f)
        session.selectSleepMinutes(1)
        snap = session.snapshot()
        assertEquals(1.5f, snap.speechRate, 0.001f)
        assertEquals(1.5f, engine.speechRate, 0.001f)
        assertEquals(1, snap.sleepMinutes)
        assertEquals(60_000L, snap.sleepRemainingMs)

        // 2. Voice failure: permanent error with retry and skip; skip advances to the next sentence.
        engine.failSpeak = true
        session.onVoiceFailure()
        snap = session.snapshot()
        assertEquals(TtsPlaybackState.NEEDS_ACTION, snap.state)
        assertEquals(TtsInterruptionKind.VOICE_FAILURE, snap.interruptedBy)
        assertTrue(snap.prompt!!.contains("失败"))
        assertTrue(snap.canRetry)
        assertTrue(snap.canSkip)
        assertEquals(1, snap.speakCount)
        engine.failSpeak = false
        session.skip()
        snap = session.snapshot()
        assertEquals(TtsPlaybackState.PLAYING, snap.state)
        assertNull(snap.interruptedBy)
        assertEquals("第二句。", snap.currentText)
        assertEquals(2, snap.speakCount)
        assertEquals("第二句。", engine.spoken.last().second)

        // 3. Incoming call: suspended; a late utterance-done callback cannot advance or speak;
        //    the matching call-ended event resumes once and duplicate clears are ignored.
        val callUtterance = snap.utteranceId!!
        val spokenBeforeCall = engine.spoken.size
        session.onIncomingCall()
        snap = session.snapshot()
        assertEquals(TtsPlaybackState.SUSPENDED, snap.state)
        assertEquals(TtsInterruptionKind.INCOMING_CALL, snap.interruptedBy)
        assertTrue(snap.prompt!!.contains("来电"))
        assertFalse("temporary suspension is not an error dialog", snap.canRetry || snap.canSkip)
        val lateBefore = snap.lateCallbacksIgnored
        assertFalse("late done during a call is ignored", session.onUtteranceDone(callUtterance))
        assertEquals(TtsPlaybackState.SUSPENDED, session.snapshot().state)
        assertEquals(spokenBeforeCall, engine.spoken.size)
        assertEquals(lateBefore + 1, session.snapshot().lateCallbacksIgnored)
        session.onCallEnded()
        snap = session.snapshot()
        assertEquals(TtsPlaybackState.PLAYING, snap.state)
        assertNull(snap.interruptedBy)
        assertEquals("single resume after call", 1, snap.resumeCount)
        assertEquals("第二句。", snap.currentText)
        val afterCallUtterance = snap.utteranceId!!
        assertNotEquals(callUtterance, afterCallUtterance)
        assertEquals(spokenBeforeCall + 1, engine.spoken.size)
        session.onCallEnded()
        snap = session.snapshot()
        assertEquals("duplicate call-ended does not resume twice", 1, snap.resumeCount)
        assertEquals(spokenBeforeCall + 1, engine.spoken.size)
        assertEquals(TtsPlaybackState.PLAYING, snap.state)

        // 4. Audio focus: only focus-gain clears focus loss; a foreign clear event cannot resume it.
        session.onAudioFocusLost()
        snap = session.snapshot()
        assertEquals(TtsPlaybackState.SUSPENDED, snap.state)
        assertEquals(TtsInterruptionKind.AUDIO_FOCUS_LOST, snap.interruptedBy)
        assertTrue(snap.prompt!!.contains("音频焦点"))
        val spokenBeforeFocus = engine.spoken.size
        session.onCallEnded()
        assertEquals("call-ended cannot clear focus loss", TtsPlaybackState.SUSPENDED, session.snapshot().state)
        assertEquals(TtsInterruptionKind.AUDIO_FOCUS_LOST, session.snapshot().interruptedBy)
        assertEquals(spokenBeforeFocus, engine.spoken.size)
        session.onAudioFocusGained()
        snap = session.snapshot()
        assertEquals(TtsPlaybackState.PLAYING, snap.state)
        assertEquals(2, snap.resumeCount)
        assertEquals(spokenBeforeFocus + 1, engine.spoken.size)
        session.onAudioFocusGained()
        snap = session.snapshot()
        assertEquals("duplicate focus-gain does not resume twice", 2, snap.resumeCount)
        assertEquals(spokenBeforeFocus + 1, engine.spoken.size)

        // 5. Headphone disconnect: temporary but no auto-resume; confirmation resumes once; rate
        //    and timer selection are still the user's.
        session.onHeadphonesDisconnected()
        snap = session.snapshot()
        assertEquals(TtsPlaybackState.SUSPENDED, snap.state)
        assertEquals(TtsInterruptionKind.HEADPHONES_DISCONNECTED, snap.interruptedBy)
        assertTrue(snap.prompt!!.contains("耳机"))
        val spokenBeforeHeadphones = engine.spoken.size
        session.onAudioFocusGained()
        session.onCallEnded()
        assertEquals("foreign events cannot resume headphones", TtsPlaybackState.SUSPENDED, session.snapshot().state)
        assertEquals(spokenBeforeHeadphones, engine.spoken.size)
        session.confirmResume()
        snap = session.snapshot()
        assertEquals(TtsPlaybackState.PLAYING, snap.state)
        assertEquals(3, snap.resumeCount)
        assertEquals(spokenBeforeHeadphones + 1, engine.spoken.size)
        assertEquals(1.5f, snap.speechRate, 0.001f)
        assertEquals(1.5f, engine.speechRate, 0.001f)
        assertEquals(1, snap.sleepMinutes)
        assertEquals(60_000L, snap.sleepRemainingMs)

        // 6. User pause dominates: late callback/call/focus/timer events cannot resume; explicit
        //    user resume speaks the same sentence again.
        session.pause()
        snap = session.snapshot()
        assertEquals(TtsPlaybackState.PAUSED_BY_USER, snap.state)
        assertNull(snap.prompt)
        val pausedSpeakCount = snap.speakCount
        val pausedResumeCount = snap.resumeCount
        val pausedUtterance = snap.utteranceId
        session.onIncomingCall()
        assertEquals("call during user pause keeps user pause", TtsPlaybackState.PAUSED_BY_USER, session.snapshot().state)
        session.onCallEnded()
        session.onAudioFocusGained()
        assertFalse("late done while paused is ignored", session.onUtteranceDone(pausedUtterance))
        now = 30_000L
        session.onClockTick()
        snap = session.snapshot()
        assertEquals(TtsPlaybackState.PAUSED_BY_USER, snap.state)
        assertEquals(pausedSpeakCount, snap.speakCount)
        assertEquals(pausedResumeCount, snap.resumeCount)
        assertEquals(30_000L, snap.sleepRemainingMs)
        val spokenBeforeUserResume = engine.spoken.size
        session.resume()
        snap = session.snapshot()
        assertEquals(TtsPlaybackState.PLAYING, snap.state)
        assertEquals(pausedSpeakCount + 1, snap.speakCount)
        assertEquals(spokenBeforeUserResume + 1, engine.spoken.size)
        assertEquals("第二句。", snap.currentText)

        // 7. Sleep timer: virtual clock counts down; expiry stops once; late audio/voice/timer
        //    events never restart speech; the selected timer value itself is preserved.
        now = 59_999L
        session.onClockTick()
        snap = session.snapshot()
        assertEquals(TtsPlaybackState.PLAYING, snap.state)
        assertEquals(1L, snap.sleepRemainingMs)
        now = 60_000L
        val stopsBeforeExpiry = engine.stops
        session.onClockTick()
        snap = session.snapshot()
        assertEquals(TtsPlaybackState.STOPPED_BY_SLEEP, snap.state)
        assertEquals(TtsInterruptionKind.SLEEP_TIMEOUT, snap.interruptedBy)
        assertTrue(snap.prompt!!.contains("睡眠定时到期"))
        assertFalse(snap.canRetry || snap.canSkip)
        assertEquals(0L, snap.sleepRemainingMs)
        assertTrue(engine.stops > stopsBeforeExpiry)
        val expirySpeakCount = snap.speakCount
        val expiryResumeCount = snap.resumeCount
        val expiryUtterance = snap.utteranceId
        session.onCallEnded()
        session.onAudioFocusGained()
        session.onIncomingCall()
        assertFalse("late done after sleep expiry is ignored", session.onUtteranceDone(expiryUtterance))
        session.onClockTick()
        snap = session.snapshot()
        assertEquals(TtsPlaybackState.STOPPED_BY_SLEEP, snap.state)
        assertEquals(expirySpeakCount, snap.speakCount)
        assertEquals(expiryResumeCount, snap.resumeCount)
        assertEquals(1.5f, snap.speechRate, 0.001f)
        assertEquals("user's sleep selection survives expiry", 1, snap.sleepMinutes)
        assertTrue("late callbacks were counted: ${snap.lateCallbacksIgnored}", snap.lateCallbacksIgnored >= 4)

        println(
            "[T03] states=${TtsPlaybackState.values().toList()} speaks=${snap.speakCount} resumes=${snap.resumeCount} " +
                "late=${snap.lateCallbacksIgnored} rate=${snap.speechRate} sleepMinutes=${snap.sleepMinutes} " +
                "first=$firstUtterance afterCall=$afterCallUtterance",
        )
    }
}
