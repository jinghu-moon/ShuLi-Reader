package com.shuli.reader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TxtImportRulesTest {

    @Test
    fun `only txt extension is accepted case-insensitively`() {
        assertTrue(TxtImportRules.isTxtFileName("三体.txt"))
        assertTrue(TxtImportRules.isTxtFileName("README.TXT"))
        assertTrue(TxtImportRules.isTxtFileName("  novel.TxT  "))
        assertFalse(TxtImportRules.isTxtFileName("novel.txt.bak"))
        assertFalse(TxtImportRules.isTxtFileName("novel.pdf"))
        assertFalse(TxtImportRules.isTxtFileName("novel"))
        assertFalse(TxtImportRules.isTxtFileName(""))
    }

    @Test
    fun `relative path joins nested folder names`() {
        assertEquals("第一卷.txt", TxtImportRules.childPath("", "第一卷.txt"))
        assertEquals("卷一卷二/第一章.txt", TxtImportRules.childPath("卷一卷二", "第一章.txt"))
        assertEquals("a/b/c.txt", TxtImportRules.childPath("a/b", "c.txt"))
    }
}
