package com.shuli.reader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomFontManagerTest {

    @Test
    fun `validates supported font file magic headers`() {
        assertTrue(CustomFontManager.isValidFontHeader(byteArrayOf(0x00, 0x01, 0x00, 0x00))) // TTF
        assertTrue(CustomFontManager.isValidFontHeader("OTTO".toByteArray()))               // OTF
        assertTrue(CustomFontManager.isValidFontHeader("ttcf".toByteArray()))               // TTC
        assertTrue(CustomFontManager.isValidFontHeader("true".toByteArray()))               // Apple TTF

        assertFalse(CustomFontManager.isValidFontHeader("PK\u0003\u0004".toByteArray()))    // ZIP
        assertFalse(CustomFontManager.isValidFontHeader(byteArrayOf(0x25, 0x50, 0x44, 0x46))) // PDF
        assertFalse(CustomFontManager.isValidFontHeader(byteArrayOf(0x00, 0x01)))           // too short
    }

    @Test
    fun `cleans display names and resolves extensions`() {
        assertEquals("NotoSerifSC-Regular", CustomFontManager.cleanDisplayName("NotoSerifSC-Regular.otf"))
        assertEquals("自定义字体", CustomFontManager.cleanDisplayName(".ttf"))
        assertEquals(32, CustomFontManager.cleanDisplayName("a".repeat(50) + ".ttf").length)

        assertEquals("otf", CustomFontManager.resolveExtension("foo.OTF"))
        assertEquals("ttc", CustomFontManager.resolveExtension("bar.ttc"))
        assertEquals("ttf", CustomFontManager.resolveExtension("baz.bin"))
    }

    @Test
    fun `parses custom font id prefixes`() {
        val id = CustomFontManager.customFontId("1234abcd")
        assertTrue(CustomFontManager.isCustomFontId(id))
        assertEquals("1234abcd", CustomFontManager.extractCustomId(id))
        assertFalse(CustomFontManager.isCustomFontId("serif"))
        assertEquals(null, CustomFontManager.extractCustomId("serif"))
    }

    @Test
    fun `sanitizes renamed custom font names`() {
        assertEquals("霞鹜文楷", CustomFontManager.sanitizeCustomName("  霞鹜文楷  "))
        assertEquals(null, CustomFontManager.sanitizeCustomName("   "))
        assertEquals(null, CustomFontManager.sanitizeCustomName(""))
        assertEquals(32, CustomFontManager.sanitizeCustomName("楷".repeat(40))?.length)
    }

    @Test
    fun `matches supported font file names case insensitively`() {
        assertTrue(TxtImportRules.isFontFileName("LXGWWenKaiGB-Regular.ttf"))
        assertTrue(TxtImportRules.isFontFileName("SourceHanSerifCN-Regular.OTF"))
        assertTrue(TxtImportRules.isFontFileName("PingFang.ttc "))
        assertFalse(TxtImportRules.isFontFileName("novel.txt"))
        assertFalse(TxtImportRules.isFontFileName("fonts.zip"))
        assertFalse(TxtImportRules.isFontFileName("web.woff2"))
    }

    @Test
    fun `groups same family font variants and picks closest real weight`() {
        assertEquals("LXGWWenKaiGB", CustomFontManager.cleanFamilyDisplayName("LXGWWenKaiGB-Regular.ttf"))
        assertEquals("LXGWWenKaiGB", CustomFontManager.cleanFamilyDisplayName("LXGWWenKaiGB-Bold.ttf"))
        assertEquals(
            CustomFontManager.inferFamilyKey("SourceHanSerif-Light"),
            CustomFontManager.inferFamilyKey("SourceHanSerif-SemiBold"),
        )
        assertEquals(300, CustomFontManager.inferWeight("LXGWWenKaiGB-Light"))
        assertEquals(400, CustomFontManager.inferWeight("LXGWWenKaiGB-Regular"))
        assertEquals(500, CustomFontManager.inferWeight("LXGWWenKaiGB-Medium"))
        assertEquals(600, CustomFontManager.inferWeight("LXGWWenKaiGB-SemiBold"))
        assertEquals(700, CustomFontManager.inferWeight("LXGWWenKaiGB-Bold"))
        assertEquals(900, CustomFontManager.inferWeight("LXGWWenKaiGB-Black"))

        val light = CustomFontInfo("1", "WenKai-Light", "1.ttf", "wenkai", 300)
        val regular = CustomFontInfo("2", "WenKai-Regular", "2.ttf", "wenkai", 400)
        val bold = CustomFontInfo("3", "WenKai-Bold", "3.ttf", "wenkai", 700)
        val all = listOf(light, regular, bold)
        assertEquals("1", CustomFontManager.pickClosestVariant(all, 250)?.id)
        assertEquals("2", CustomFontManager.pickClosestVariant(all, 400)?.id)
        assertEquals("3", CustomFontManager.pickClosestVariant(all, 680)?.id)
    }
}
