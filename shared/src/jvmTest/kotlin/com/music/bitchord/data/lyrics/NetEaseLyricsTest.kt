package com.music.bitchord.data.lyrics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [REBITCHORD-PATCH] 网易歌词的两条新能力：新内置音源的数字 id 直通，
 * 以及 eapi yrc 逐字时间轴解析。
 *
 * 精确 id 直通决定歌词是「精确匹配」还是「模糊匹配」，yrc 决定登录后
 * 是逐字点亮还是整行点亮——两条都按真实响应形状钉住。
 */
class NetEaseLyricsTest {

    init {
        com.music.bitchord.data.netease.NeteaseSourceIdentity.install { it == "netease-config" }
    }

    @Test
    fun `built-in netease source numeric id is read as exact`() {
        assertEquals("259138", NetEase.neteaseIdFrom("src:netease-config::259138"))
    }

    @Test
    fun `legacy module wy packed id is still read as exact`() {
        // {"p":"wy","id":"347230"} base64url without padding
        val meta = "eyJwIjoid3kiLCJpZCI6IjM0NzIzMCJ9"
        assertEquals("347230", NetEase.neteaseIdFrom("src:abc::xh1.$meta"))
    }

    @Test
    fun `other source ids and non numeric ids are not exact`() {
        assertEquals(null, NetEase.neteaseIdFrom("src:abc::718374928174"))
        assertEquals(null, NetEase.neteaseIdFrom("dQw4w9WgXcQ"))
        assertEquals(null, NetEase.neteaseIdFrom("src:abc::not-a-number"))
    }

    @Test
    fun `yrc parses per-character timings into word synced lines`() {
        val yrc = """
            [ti:青花瓷][ar:周杰伦]
            [44420,3000](44420,300,素)(44720,300,胚)(45020,300,勾)(45320,300,勒)
            [48480,2500](48480,500,笔)(48980,500,锋)(49480,500,浓)(49980,500,转)(50480,500,淡)
        """.trimIndent()

        val lines = NetEase.parseYrc(yrc)
        assertEquals(2, lines.size)
        val first = lines[0]
        assertEquals(44_420L, first.timeMs)
        assertEquals("素胚勾勒", first.text)
        assertTrue(first.isWordSynced)
        assertEquals(4, first.words.size)
        assertEquals(listOf(44_420L, 44_720L, 45_020L, 45_320L), first.words.map { it.startMs })
        assertEquals(listOf(44_720L, 45_020L, 45_320L, 45_620L), first.words.map { it.endMs })
        assertEquals(listOf("素", "胚", "勾", "勒"), first.words.map { it.text })
    }

    @Test
    fun `yrc keeps spaces between latin words as word boundaries`() {
        val yrc = "[1000,1200](1000,200,hel)(1200,200,lo)(1400,100, )(1500,300,world)"
        val lines = NetEase.parseYrc(yrc)
        assertEquals(1, lines.size)
        assertEquals("hello world", lines[0].text)
        assertEquals(listOf("hello", "world"), lines[0].words.map { it.text })
        assertEquals(1_000L, lines[0].words[0].startMs)
        assertEquals(1_500L, lines[0].words[1].startMs)
    }

    @Test
    fun `yrc ignores metadata tags and malformed lines`() {
        val yrc = "[ti:title]\n[ar:artist]\n[00:12.00]old lrc\n[2000,1000](2000,500,唱)(2500,500,歌)"
        val lines = NetEase.parseYrc(yrc)
        assertEquals(1, lines.size)
        assertEquals("唱歌", lines[0].text)
        assertEquals(2, lines[0].words.size)
    }

    @Test
    fun `match kind is carried through repository result`() {
        val exact = LyricsRepository.Result(LyricsSource.NETEASE_CLOUD, emptyList(), LyricsMatchKind.EXACT)
        val fuzzy = LyricsRepository.Result(LyricsSource.NETEASE_CLOUD, emptyList(), LyricsMatchKind.FUZZY)
        assertEquals(LyricsMatchKind.EXACT, exact.match)
        assertEquals(LyricsMatchKind.FUZZY, fuzzy.match)
        assertFalse(exact.match == fuzzy.match)
    }
}
