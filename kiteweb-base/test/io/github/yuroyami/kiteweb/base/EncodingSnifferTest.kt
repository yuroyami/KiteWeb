package io.github.yuroyami.kiteweb.base

import kotlin.test.Test
import kotlin.test.assertEquals

class EncodingSnifferTest {
    private fun bytes(text: String) = text.encodeToByteArray()
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test
    fun markBeatsHeaderBeatsMeta() {
        val page = "<meta charset=shift_jis>"
        assertEquals("UTF-8", EncodingSniffer.sniff(bytes(0xEF, 0xBB, 0xBF) + bytes(page), "gbk").encoding)
        assertEquals("GBK", EncodingSniffer.sniff(bytes(page), "gb2312").encoding)
        assertEquals("Shift_JIS", EncodingSniffer.sniff(bytes(page)).encoding)
    }

    @Test
    fun metaTags() {
        fun meta(text: String) = EncodingSniffer.prescan(bytes(text))
        assertEquals("windows-1252", meta("<html><head><meta http-equiv=Content-Type content='text/html; charset=iso-8859-1'>"))
        assertEquals(null, meta("<meta content='text/html; charset=iso-8859-1'>"))
        assertEquals("KOI8-R", meta("<!-- <meta charset=utf-8> --><meta charset = 'koi8-r'>"))
        assertEquals("UTF-8", meta("<meta charset=utf-16>"))
        assertEquals("UTF-8", meta("<a title='<meta charset=gbk>'><meta charset=utf8>"))
        assertEquals(null, meta(" ".repeat(1024) + "<meta charset=utf8>"))
    }

    @Test
    fun guesses() {
        fun guess(b: ByteArray, tld: String? = null) = EncodingSniffer.guess(b, tld).encoding
        assertEquals("UTF-8", guess(bytes("Grüße aus München")))
        assertEquals("windows-1252", guess(bytes("plain")))
        // "Привет, как дела" in windows-1251 and in KOI8-R.
        assertEquals("windows-1251", guess(bytes(0xCF, 0xF0, 0xE8, 0xE2, 0xE5, 0xF2, 0x2C, 0x20, 0xEA, 0xE0, 0xEA, 0x20, 0xE4, 0xE5, 0xEB, 0xE0)))
        assertEquals("KOI8-R", guess(bytes(0xF0, 0xD2, 0xC9, 0xD7, 0xC5, 0xD4, 0x2C, 0x20, 0xCB, 0xC1, 0xCB, 0x20, 0xC4, 0xC5, 0xCC, 0xC1)))
        // "これは日本語です" in Shift_JIS and in EUC-JP.
        assertEquals("Shift_JIS", guess(bytes(0x82, 0xB1, 0x82, 0xEA, 0x82, 0xCD, 0x93, 0xFA, 0x96, 0x7B, 0x8C, 0xEA, 0x82, 0xC5, 0x82, 0xB7)))
        assertEquals("EUC-JP", guess(bytes(0xA4, 0xB3, 0xA4, 0xEC, 0xA4, 0xCF, 0xC6, 0xFC, 0xCB, 0xDC, 0xB8, 0xEC, 0xA4, 0xC7, 0xA4, 0xB9)))
        // "안녕하세요" in EUC-KR.
        assertEquals("EUC-KR", guess(bytes(0xBE, 0xC8, 0xB3, 0xE7, 0xC7, 0xCF, 0xBC, 0xBC, 0xBF, 0xE4)))
        // A French word in windows-1252, and a Greek page by its domain.
        assertEquals("windows-1252", guess(bytes("caf") + bytes(0xE9) + bytes(" au lait")))
        assertEquals("ISO-8859-7", guess(bytes("abc") + bytes(0xE1) + bytes(" x"), "gr"))
    }
}
