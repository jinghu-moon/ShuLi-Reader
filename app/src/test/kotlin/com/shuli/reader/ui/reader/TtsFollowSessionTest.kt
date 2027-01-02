package com.shuli.reader.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T02 JVM contract (`staleUtteranceCannotMoveViewport`): instructions carry session id, content
 * version and sentence batch id; callbacks from a paused utterance, an old chapter/batch, an old
 * content version or an old engine are dropped; a visible spoken sentence is highlight-only while
 * an invisible one goes through the unified viewport navigation; manual browsing never changes the
 * playback cursor and the reader can return to the spoken position; crossing into a chapter whose
 * prefix is not ready waits without marking playback finished; an unsealed book never reports
 * finished; replay and engine switching keep the same playback cursor and invalidate old callbacks.
 */
class TtsFollowSessionTest {
    private class FakeViewport : TtsFollowViewport {
        var chapterId: String = "ch1"
        var visibleStart: Long = 0L
        var visibleEnd: Long = 1L
        var reveals = 0
        val revealLog = ArrayList<Triple<String, Long, Long>>()
        var revealBlocked = false

        override fun isVisible(chapterId: String, sourceStart: Long, sourceEndExclusive: Long): Boolean =
            this.chapterId == chapterId && sourceStart >= visibleStart && sourceEndExclusive <= visibleEnd

        override fun reveal(chapterId: String, sourceStart: Long, sourceEndExclusive: Long): Boolean {
            reveals++
            revealLog += Triple(chapterId, sourceStart, sourceEndExclusive)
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

    private class FakeEngine(override val name: String = "engine-1") : TtsFollowEngine {
        val spoken = ArrayList<Pair<String, String>>()
        var stops = 0
        override fun speak(utteranceId: String, text: String): Boolean {
            spoken += utteranceId to text
            return true
        }
        override fun stop() { stops++ }
    }

    @Test
    fun staleUtteranceCannotMoveViewport() {
        val viewport = FakeViewport()
        val engine1 = FakeEngine()
        val chapters = listOf(
            TtsFollowChapter("ch1", "第一章", "第一句。第二句。第三句。"),
            TtsFollowChapter("ch2", "第二章", "下一章第一句。下一章第二句。"),
        )
        val session = TtsFollowSession(
            sessionId = 7L,
            contentVersion = 3L,
            chapters = chapters,
            readyChapterIds = setOf("ch1"),
            sealed = false,
            viewport = viewport,
            engine = engine1,
            maxBatchChars = 64,
        )
        assertTrue(session.start("ch1"))
        var snap = session.snapshot()
        assertEquals(TtsFollowStatus.PLAYING, snap.status)
        assertEquals("第一句。", snap.playbackCursor?.text)
        assertEquals("ch1", snap.playbackCursor?.chapterId)
        assertEquals(0L, snap.playbackCursor?.sourceStart)
        assertEquals(4L, snap.playbackCursor?.sourceEndExclusive)
        assertEquals(1, engine1.spoken.size)
        val firstToken = snap.currentUtteranceId!!
        assertTrue("token carries session/version/batch: $firstToken", firstToken.startsWith("shuli:7:3:"))
        assertEquals("invisible first sentence navigates through the unified viewport", 1, viewport.reveals)
        assertEquals(Triple("ch1", 0L, 4L), viewport.revealLog.single())
        assertEquals(1, snap.navigationRequests)
        assertEquals(0, snap.highlightOnlyEvents)

        // Old session / old content version / malformed ids are stale and cannot move anything.
        val parts = firstToken.split(":")
        assertFalse(session.onUtteranceDone("shuli:6:3:${parts[3]}:${parts[4]}"))
        assertFalse(session.onUtteranceDone("shuli:7:2:${parts[3]}:${parts[4]}"))
        assertFalse(session.onUtteranceDone("shuli:7:3:${parts[3]}:${parts[4].toLong() + 1}"))
        assertFalse(session.onUtteranceDone("not-a-token"))
        assertEquals(1, engine1.spoken.size)
        assertEquals(1, viewport.reveals)
        assertEquals(4, session.snapshot().staleCallbacksDropped)
        assertEquals(TtsFollowStatus.PLAYING, session.snapshot().status)

        // Done of the live utterance advances to the next batch; its own callback is no longer live.
        assertTrue(session.onUtteranceDone(firstToken))
        assertFalse("repeated terminal callback cannot advance twice", session.onUtteranceDone(firstToken))
        snap = session.snapshot()
        assertEquals("第二句。", snap.playbackCursor?.text)
        assertEquals(2, engine1.spoken.size)
        val secondToken = snap.currentUtteranceId!!
        assertNotEquals(firstToken, secondToken)
        assertTrue(session.onUtteranceDone(secondToken))
        snap = session.snapshot()
        assertEquals("第三句。", snap.playbackCursor?.text)
        assertEquals(3, engine1.spoken.size)
        val thirdToken = snap.currentUtteranceId!!

        // Pause invalidates the in-flight utterance; a late callback cannot advance or navigate.
        val stopsBeforePause = engine1.stops
        session.pause()
        assertEquals(TtsFollowStatus.PAUSED, session.snapshot().status)
        assertEquals(stopsBeforePause + 1, engine1.stops)
        val revealsWhilePaused = viewport.reveals
        assertFalse("callback after pause is dropped", session.onUtteranceDone(thirdToken))
        assertEquals("第三句。", session.snapshot().playbackCursor?.text)
        assertEquals(3, engine1.spoken.size)
        assertEquals(revealsWhilePaused, viewport.reveals)

        // Resume re-speaks the same batch with a new token; the pre-pause token stays stale.
        session.resume()
        snap = session.snapshot()
        assertEquals(TtsFollowStatus.PLAYING, snap.status)
        assertEquals("第三句。", snap.playbackCursor?.text)
        assertEquals(4, engine1.spoken.size)
        val resumedToken = snap.currentUtteranceId!!
        assertNotEquals(thirdToken, resumedToken)
        assertFalse(session.onUtteranceDone(thirdToken))
        assertTrue(session.onUtteranceDone(resumedToken))

        // Chapter 2 is still importing: wait for its prefix instead of finishing or navigating.
        snap = session.snapshot()
        assertEquals(TtsFollowStatus.WAITING_FOR_PREFIX, snap.status)
        assertEquals("ch2", snap.waitingForChapterId)
        assertFalse(snap.finished)
        assertEquals("第三句。", snap.playbackCursor?.text)
        assertEquals(4, engine1.spoken.size)
        assertFalse("late callback while waiting is ignored", session.onUtteranceDone(resumedToken))
        assertEquals(TtsFollowStatus.WAITING_FOR_PREFIX, session.snapshot().status)

        // The new prefix arrives: playback continues at chapter 2's first sentence.
        session.onChapterAvailable("ch2")
        snap = session.snapshot()
        assertEquals(TtsFollowStatus.PLAYING, snap.status)
        assertEquals(null, snap.waitingForChapterId)
        assertEquals("下一章第一句。", snap.playbackCursor?.text)
        assertEquals("ch2", snap.playbackCursor?.chapterId)
        assertEquals(0L, snap.playbackCursor?.sourceStart)
        assertEquals(7L, snap.playbackCursor?.sourceEndExclusive)
        assertEquals(5, engine1.spoken.size)
        val ch2First = snap.currentUtteranceId!!
        assertTrue(session.onUtteranceDone(ch2First))
        snap = session.snapshot()
        assertEquals("下一章第二句。", snap.playbackCursor?.text)
        assertEquals(6, engine1.spoken.size)
        val ch2Second = snap.currentUtteranceId!!

        // The user is mid page-turn: unified navigation is deferred, never fought, and speech continues.
        viewport.revealBlocked = true
        viewport.userBrowse("ch2", 0L, 7L)
        val narrationCursor = snap.playbackCursor
        val beforeDeferred = viewport.reveals
        // Re-attach current utterance through replay so its visibility check happens while blocked.
        session.replay()
        assertEquals(beforeDeferred + 1, viewport.reveals)
        assertTrue("deferred reveal recorded", session.snapshot().deferredReveals >= 1)
        assertEquals("viewport not moved while user is turning", "ch2", viewport.chapterId)
        assertEquals(7L, viewport.visibleEnd)
        viewport.revealBlocked = false
        val afterReplay = session.snapshot().currentUtteranceId!!

        // Manual browse does not change playback cursor; reader can return to the spoken sentence.
        viewport.userBrowse("ch1", 10L, 12L)
        snap = session.snapshot()
        assertEquals(narrationCursor?.text, snap.playbackCursor?.text)
        assertEquals(narrationCursor?.sourceStart, snap.playbackCursor?.sourceStart)
        assertEquals(TtsFollowStatus.PLAYING, snap.status)
        assertTrue(session.returnToPlayback())
        assertEquals("ch2", viewport.chapterId)
        assertEquals(narrationCursor?.sourceStart, viewport.visibleStart)
        assertEquals(narrationCursor?.sourceEndExclusive, viewport.visibleEnd)
        assertEquals(narrationCursor, session.snapshot().playbackCursor)

        // Replay re-speaks the same batch with a fresh emission; old callbacks are stale.
        val beforeReplayCount = engine1.spoken.size
        session.replay()
        val replayToken = session.snapshot().currentUtteranceId!!
        assertNotEquals(afterReplay, replayToken)
        assertEquals(beforeReplayCount + 1, engine1.spoken.size)
        assertEquals(narrationCursor, session.snapshot().playbackCursor)
        assertFalse(session.onUtteranceDone(afterReplay))

        // Engine switch keeps cursor and speaks through the new engine; old-engine callbacks are stale.
        val engine2 = FakeEngine("engine-2")
        session.switchEngine(engine2)
        val switchedToken = session.snapshot().currentUtteranceId!!
        assertNotEquals(replayToken, switchedToken)
        assertEquals(1, engine2.spoken.size)
        assertEquals("下一章第二句。", session.snapshot().playbackCursor?.text)
        assertFalse("old-engine callback is stale", session.onUtteranceDone(replayToken))
        assertTrue(session.onUtteranceDone(switchedToken))

        // Unsealed book end waits (no false completion); seal then finishes.
        snap = session.snapshot()
        assertEquals(TtsFollowStatus.WAITING_FOR_PREFIX, snap.status)
        assertEquals(null, snap.waitingForChapterId)
        assertFalse(snap.finished)
        assertFalse(session.onUtteranceDone(switchedToken))
        session.sealBook()
        snap = session.snapshot()
        assertEquals(TtsFollowStatus.FINISHED, snap.status)
        assertTrue(snap.finished)

        // A visible spoken sentence is highlight-only: no navigation request at all.
        val visibleViewport = FakeViewport().apply { chapterId = "only"; visibleStart = 0L; visibleEnd = 100L }
        val sealedEngine = FakeEngine("engine-sealed")
        val sealedSession = TtsFollowSession(
            sessionId = 8L, contentVersion = 4L,
            chapters = listOf(TtsFollowChapter("only", "单章", "只有一句。")),
            readyChapterIds = setOf("only"), sealed = true,
            viewport = visibleViewport, engine = sealedEngine, maxBatchChars = 64,
        )
        assertTrue(sealedSession.start("only"))
        assertEquals("visible sentence must not navigate", 0, visibleViewport.reveals)
        assertEquals(0, sealedSession.snapshot().navigationRequests)
        assertEquals(1, sealedSession.snapshot().highlightOnlyEvents)
        val onlyToken = sealedSession.snapshot().currentUtteranceId!!
        assertTrue(sealedSession.onUtteranceDone(onlyToken))
        assertEquals(TtsFollowStatus.FINISHED, sealedSession.snapshot().status)
        assertTrue(sealedSession.snapshot().finished)

        println(
            "[T02] firstToken=$firstToken resumed=$resumedToken waiting=ch2 " +
                "reveals=${viewport.reveals} stale=${session.snapshot().staleCallbacksDropped} " +
                "deferred=${session.snapshot().deferredReveals} highlightOnly=${sealedSession.snapshot().highlightOnlyEvents} " +
                "sealedFinished=${sealedSession.snapshot().finished}",
        )
    }
}
