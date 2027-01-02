package reader.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * H05 JVM contract (`rapidSettingsOnlyPublishLastKey`) with a virtual clock:
 * the original anchor is fixed across a burst; each change advances the request sequence and
 * checks the in-memory cache first; a miss arms one 500–800 ms debounce and release/stability
 * starts the latest key exactly once (even when both happen at the same instant); old results
 * can never update the footer/manifest; ten rapid changes accept only the final key; render-only
 * (color) changes never alter the layout key or start a relayout.
 */
class RapidSettingsSessionTest {
    private val anchor = SettingsAnchor("book", "rev-1", "st-1", 120, AnchorAffinity.After)

    private fun spec(size: Float) = SettingsLayoutSpec(fontSizeSp = size)

    private data class Start(val seq: Long, val key: String, val anchor: SettingsAnchor)

    private fun frame(seq: Long, key: String, anchor: SettingsAnchor, lineCount: Int) =
        SettingsFrame(seq, key, anchor, lineCount)

    private fun newSession(
        debounceMs: Int = 600,
        memory: Map<String, Int> = emptyMap(),
        starts: MutableList<Start>,
    ) = RapidSettingsSession(debounceMs, memory) { seq, _, key, anchor -> starts += Start(seq, key, anchor) }

    private fun SettingsResultOutcome.acceptedFooter(): FooterSnapshot {
        assertTrue("expected Accepted, was $this", this is SettingsResultOutcome.Accepted)
        return (this as SettingsResultOutcome.Accepted).footer
    }

    @Test
    fun rapidSettingsOnlyPublishLastKey() {
        val starts = ArrayList<Start>()
        val session = newSession(starts = starts)
        session.beginBurst(anchor)
        val sizes = listOf(18f, 18.67f, 19.33f, 20f, 20.67f, 21.33f, 22f, 22.67f, 23.33f, 24f)
        val outcomes = sizes.mapIndexed { i, size ->
            val out = session.onSettingChange(i * 40L, spec(size))
            assertFalse("intermediate ${out.layoutKey} must not be a memory hit", out.memoryHit)
            assertFalse(out.startedNow)
            assertTrue("intermediate ${out.layoutKey} must only arm the debounce", out.scheduled)
            assertNull("nothing published during the burst", session.footer())
            assertTrue("no layout start during the burst", starts.isEmpty())
            assertEquals("anchor fixed for all ten changes", anchor, session.anchor)
            assertEquals(anchor, session.currentFrame()?.anchor ?: anchor)
            out
        }
        for (i in 1 until outcomes.size) {
            assertEquals("request sequence advances every change", outcomes[i - 1].requestSeq + 1, outcomes[i].requestSeq)
        }
        val finalOutcome = outcomes.last()
        val lastChangeAt = (sizes.size - 1) * 40L
        // Virtual clock: must wait full debounce (500–800 ms, default 600 ms).
        assertTrue(session.onTick(lastChangeAt + 599) is SettingsStartOutcome.None)
        assertTrue(starts.isEmpty())
        val started = session.onTick(lastChangeAt + 600)
        assertTrue("debounce expiry starts the final key", started is SettingsStartOutcome.Started)
        started as SettingsStartOutcome.Started
        assertEquals(finalOutcome.requestSeq, started.requestSeq)
        assertEquals(finalOutcome.layoutKey, started.layoutKey)
        assertEquals(1, starts.size)
        assertEquals(finalOutcome.layoutKey, starts.single().key)
        assertEquals(anchor, starts.single().anchor)
        // Stability and release at the same virtual instant must not start a second computation.
        assertTrue(session.onTick(lastChangeAt + 600) is SettingsStartOutcome.None)
        assertTrue(session.onRelease(lastChangeAt + 600) is SettingsStartOutcome.None)
        assertEquals(1, session.layoutStartCount)
        assertEquals(1, starts.size)

        // An earlier round finishing after the latest request is ignored: no footer/manifest write.
        val oldOutcome = outcomes.first()
        val staleResult = session.onResult(
            oldOutcome.requestSeq,
            frame(oldOutcome.requestSeq, oldOutcome.layoutKey, anchor, lineCount = 1),
        )
        assertTrue("old round must be ignored", staleResult is SettingsResultOutcome.Ignored)
        assertNull("old round must not write the footer", session.footer())
        assertTrue("old round must not enter the manifest", session.publishedLayoutKeys().isEmpty())
        assertEquals(1L, session.staleResultsIgnored)

        // Only the final key result is accepted; the anchor remains the original one.
        val finalFooter = session.onResult(
            finalOutcome.requestSeq,
            frame(finalOutcome.requestSeq, finalOutcome.layoutKey, anchor, lineCount = 123),
        ).acceptedFooter()
        assertEquals(finalOutcome.layoutKey, finalFooter.layoutKey)
        assertEquals(finalOutcome.requestSeq, finalFooter.requestSeq)
        assertEquals(anchor, finalFooter.anchor)
        assertEquals(123, finalFooter.lineCount)
        assertEquals(finalFooter, session.footer())
        assertEquals(setOf(finalOutcome.layoutKey), session.publishedLayoutKeys())
        assertEquals(listOf(finalOutcome.layoutKey), session.startedKeys())
        assertEquals(anchor, session.currentFrame()!!.anchor)
        // A late result for a stale anchor/key/sequence is also ignored.
        assertEquals(
            SettingsResultOutcome.Ignored::class,
            session.onResult(
                finalOutcome.requestSeq,
                frame(finalOutcome.requestSeq, finalOutcome.layoutKey, anchor.copy(utf16 = 999), 5),
            ).let { it::class },
        )
        assertEquals(finalFooter, session.footer())
        assertEquals(123, session.footer()!!.lineCount)

        // Color/theme change: layout key, sequence, footer and relayout count are untouched.
        val keyBefore = session.currentLayoutKey()
        val seqBefore = session.footer()!!.requestSeq
        val startsBefore = session.layoutStartCount
        val footerBefore = session.footer()
        assertTrue(session.onRenderChange(RenderOnlySpec(colorArgb = 0xFFFF0000.toInt(), theme = "dark")))
        assertEquals("color change keeps the layout key", keyBefore, session.currentLayoutKey())
        assertEquals(seqBefore, session.footer()!!.requestSeq)
        assertEquals("color change starts no layout", startsBefore, session.layoutStartCount)
        assertEquals(footerBefore, session.footer())
        assertTrue(session.onTick(lastChangeAt + 5_000) is SettingsStartOutcome.None)
        assertEquals(startsBefore, session.layoutStartCount)
        assertEquals(1L, session.renderOnlyChanges)
        assertFalse(session.onRenderChange(RenderOnlySpec(colorArgb = 0xFFFF0000.toInt(), theme = "dark")))

        // "松手" and debounce exactly simultaneous: whichever fires first starts once.
        run {
            val startsA = ArrayList<Start>()
            val a = newSession(600, starts = startsA)
            a.beginBurst(anchor)
            a.onSettingChange(0, spec(21f))
            val releaseFirst = a.onRelease(600)
            assertTrue(releaseFirst is SettingsStartOutcome.Started)
            assertTrue(a.onTick(600) is SettingsStartOutcome.None)
            assertEquals(1, startsA.size)
            val startsB = ArrayList<Start>()
            val b = newSession(600, starts = startsB)
            b.beginBurst(anchor)
            b.onSettingChange(0, spec(21f))
            assertTrue(b.onTick(600) is SettingsStartOutcome.Started)
            assertTrue(b.onRelease(600) is SettingsStartOutcome.None)
            assertEquals(1, startsB.size)
            assertEquals(startsA.single().key, startsB.single().key)
        }

        // Release before the debounce starts immediately, exactly once.
        run {
            val startsC = ArrayList<Start>()
            val c = newSession(700, starts = startsC)
            c.beginBurst(anchor)
            c.onSettingChange(0, spec(22f))
            assertTrue(c.onRelease(120) is SettingsStartOutcome.Started)
            assertTrue(c.onTick(699) is SettingsStartOutcome.None)
            assertTrue(c.onTick(700) is SettingsStartOutcome.None)
            assertEquals(1, startsC.size)
            assertEquals(22f, c.currentLayoutSpec()!!.fontSizeSp)
        }

        // Memory hit is published immediately (no start/schedule); a later miss still waits.
        run {
            val cachedSpec = spec(20f)
            val cachedKey = cachedSpec.key()
            val memory = mapOf(cachedKey to 77)
            val startsM = ArrayList<Start>()
            val m = newSession(600, memory, startsM)
            m.beginBurst(anchor)
            val hit = m.onSettingChange(0, cachedSpec)
            assertTrue(hit.memoryHit)
            assertFalse(hit.startedNow)
            assertFalse(hit.scheduled)
            assertEquals(cachedKey, m.footer()!!.layoutKey)
            assertEquals(77, m.footer()!!.lineCount)
            assertEquals(0, startsM.size)
            assertTrue(m.onTick(600) is SettingsStartOutcome.None)
            // A later uncached change waits but the footer stays on the last accepted cached key.
            val miss = m.onSettingChange(100, spec(20.5f))
            assertFalse(miss.memoryHit)
            assertTrue(miss.scheduled)
            assertEquals(cachedKey, m.footer()!!.layoutKey)
            assertEquals(77, m.footer()!!.lineCount)
            val startedM = m.onTick(700)
            assertTrue(startedM is SettingsStartOutcome.Started)
            assertEquals(miss.layoutKey, (startedM as SettingsStartOutcome.Started).layoutKey)
            assertEquals(1, startsM.size)
            // Late result for the earlier cached request is stale.
            assertTrue(
                m.onResult(hit.requestSeq, frame(hit.requestSeq, cachedKey, anchor, 5)) is SettingsResultOutcome.Ignored,
            )
            assertEquals("stale cached round does not overwrite footer", cachedKey, m.footer()!!.layoutKey)
            val accepted = m.onResult(
                miss.requestSeq, frame(miss.requestSeq, miss.layoutKey, anchor, 80),
            ).acceptedFooter()
            assertEquals(miss.layoutKey, accepted.layoutKey)
            assertEquals(80, accepted.lineCount)
            assertEquals(setOf(cachedKey, miss.layoutKey), m.publishedLayoutKeys())
            assertEquals("only the miss was computed", listOf(miss.layoutKey), m.startedKeys())
        }

        // Changing burst/anchor makes old in-flight results stale; new anchor is fixed for new burst.
        run {
            val startsA = ArrayList<Start>()
            val a = newSession(600, starts = startsA)
            a.beginBurst(anchor)
            val old = a.onSettingChange(0, spec(19f))
            val oldStarted = a.onRelease(100)
            assertTrue(oldStarted is SettingsStartOutcome.Started)
            val newAnchor = anchor.copy(textRevision = "rev-2", utf16 = 44)
            a.beginBurst(newAnchor)
            val newChange = a.onSettingChange(200, spec(23f))
            assertTrue(a.onRelease(300) is SettingsStartOutcome.Started)
            assertEquals(2, startsA.size)
            assertTrue(
                a.onResult(old.requestSeq, frame(old.requestSeq, old.layoutKey, anchor, 50)) is SettingsResultOutcome.Ignored,
            )
            assertNull("old burst must not write a footer", a.footer())
            assertTrue(a.publishedLayoutKeys().isEmpty())
            val footer = a.onResult(
                newChange.requestSeq, frame(newChange.requestSeq, newChange.layoutKey, newAnchor, 66),
            ).acceptedFooter()
            assertEquals(newAnchor, footer.anchor)
            assertEquals(newAnchor, a.currentFrame()!!.anchor)
            assertEquals(1, a.publishedLayoutKeys().size)
            assertEquals(newChange.layoutKey, a.publishedLayoutKeys().single())
        }

        // Debounce must stay within 500–800 ms.
        run {
            val startsD = ArrayList<Start>()
            var threw = false
            try {
                newSession(499, starts = startsD)
            } catch (_: IllegalArgumentException) {
                threw = true
            }
            assertTrue("debounce < 500 ms must be rejected", threw)
            threw = false
            try {
                newSession(801, starts = startsD)
            } catch (_: IllegalArgumentException) {
                threw = true
            }
            assertTrue("debounce > 800 ms must be rejected", threw)
            newSession(500, starts = startsD)
            newSession(800, starts = startsD)
            assertNotNull(session.footer())
        }

        println(
            "[H05] changes=${sizes.size} starts=${starts.size} finalKey=${finalOutcome.layoutKey} " +
                "anchor=${session.footer()!!.anchor.utf16} lines=${session.footer()!!.lineCount} " +
                "renderOnly=${session.renderOnlyChanges}",
        )
    }
}
