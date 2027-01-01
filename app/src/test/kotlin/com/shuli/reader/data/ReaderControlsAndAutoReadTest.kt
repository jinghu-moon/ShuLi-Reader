package com.shuli.reader.data

import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderControlsAndAutoReadTest {
    @Test
    fun resolveTapZoneHandlesAllPresetModes() {
        assertEquals(TapZoneAction.Prev, ReaderSettings.resolveTapZoneAction(TapZoneMode.Standard, "", 0.1f, 0.5f))
        assertEquals(TapZoneAction.Menu, ReaderSettings.resolveTapZoneAction(TapZoneMode.Standard, "", 0.5f, 0.5f))
        assertEquals(TapZoneAction.Next, ReaderSettings.resolveTapZoneAction(TapZoneMode.Standard, "", 0.9f, 0.5f))

        assertEquals(TapZoneAction.Next, ReaderSettings.resolveTapZoneAction(TapZoneMode.LeftHanded, "", 0.1f, 0.5f))
        assertEquals(TapZoneAction.Prev, ReaderSettings.resolveTapZoneAction(TapZoneMode.LeftHanded, "", 0.9f, 0.5f))

        assertEquals(TapZoneAction.Menu, ReaderSettings.resolveTapZoneAction(TapZoneMode.FullNext, "", 0.5f, 0.5f))
        assertEquals(TapZoneAction.Next, ReaderSettings.resolveTapZoneAction(TapZoneMode.FullNext, "", 0.5f, 0.1f))
        assertEquals(TapZoneAction.Next, ReaderSettings.resolveTapZoneAction(TapZoneMode.FullNext, "", 0.1f, 0.5f))
    }

    @Test
    fun customTapZonesParseCycleAndNormalizeSafely() {
        val parsed = ReaderSettings.parseCustomTapZones("P,X")
        assertEquals(9, parsed.size)
        assertEquals(TapZoneAction.Prev, parsed[0])
        assertEquals(TapZoneAction.None, parsed[1])

        val cycled = ReaderSettings.cycleCustomTapZone(ReaderSettings.DEFAULT_CUSTOM_TAP_ZONES, 0)
        assertEquals(TapZoneAction.Next, ReaderSettings.resolveTapZoneAction(TapZoneMode.Custom, cycled, 0.1f, 0.1f))

        val cycledAgain = ReaderSettings.cycleCustomTapZone(cycled, 0)
        assertEquals(TapZoneAction.Menu, ReaderSettings.resolveTapZoneAction(TapZoneMode.Custom, cycledAgain, 0.1f, 0.1f))

        val bad = ReaderSettings(autoPageIntervalSec = 999, customTapZones = "BAD").normalized()
        assertEquals(60, bad.autoPageIntervalSec)
        assertEquals(9, bad.customTapZones.split(',').size)
    }

    @Test
    fun autoScrollSettingPreservesPreferenceAcrossPageModes() {
        val s = ReaderSettings(pageMode = PageMode.CoverHorizontal, autoScroll = AutoScrollSpeed.Fast).normalized()
        assertEquals(AutoScrollSpeed.Fast, s.autoScroll)
    }
}
