package com.music.bitchord.data.sources.netease

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Set-Cookie 解析：只要「名=值」，属性段全部忽略；非法名字与危险值整条
 * 丢弃——这罐 Cookie 会原样拼进请求头，一个坏值污染的是发出去的每条请求。
 */
class NeteaseCookieParseTest {

    @Test
    fun `plain name-value`() {
        assertEquals("MUSIC_U" to "abc123", NeteaseCookieParse.nameValue("MUSIC_U=abc123"))
    }

    @Test
    fun `attributes after the first semicolon are ignored`() {
        assertEquals(
            "MUSIC_U" to "xyz",
            NeteaseCookieParse.nameValue("MUSIC_U=xyz; Path=/; Expires=Wed, 21 Oct 2026 07:28:00 GMT; Secure"),
        )
    }

    @Test
    fun `surrounding whitespace is trimmed`() {
        assertEquals("NMTID" to "00Oi0A", NeteaseCookieParse.nameValue("  NMTID = 00Oi0A ; Path=/"))
    }

    @Test
    fun `value may contain equals signs`() {
        assertEquals("K" to "a=b=c", NeteaseCookieParse.nameValue("K=a=b=c"))
    }

    @Test
    fun `empty value is rejected`() {
        assertNull(NeteaseCookieParse.nameValue("MUSIC_U="))
        assertNull(NeteaseCookieParse.nameValue("MUSIC_U=; Path=/"))
    }

    @Test
    fun `blank or missing name is rejected`() {
        assertNull(NeteaseCookieParse.nameValue("=value"))
        assertNull(NeteaseCookieParse.nameValue("novalue"))
        assertNull(NeteaseCookieParse.nameValue(""))
    }

    @Test
    fun `names outside the token alphabet are rejected`() {
        assertNull(NeteaseCookieParse.nameValue("bad name=value"))
        assertNull(NeteaseCookieParse.nameValue("名字=value"))
        assertNull(NeteaseCookieParse.nameValue("na;me=value"))
    }

    @Test
    fun `control characters in the value are rejected`() {
        assertNull(NeteaseCookieParse.nameValue("MUSIC_U=abc\nDEF"))
    }
}
