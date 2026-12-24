package com.music.bitchord.data.lyrics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * [REBITCHORD-PATCH] LRC 文件级 `[offset:±ms]` 标签的解析。规范语义：正数把
 * 时间整体上移（歌词更早出现），所以从每个时间戳里减掉。带 offset 的侧载
 * 文件不解析它，应用内歌词与蓝牙标题就会整体漂移一个写文件时已经修掉的量。
 */
class LrcOffsetTagTest {

    // 解析器会在首行足够远时自己插一条 0ms 间奏空行（见 parseLrc 尾部的
    // intro-break 逻辑），那是既有行为、另有测试覆盖；这里只关心 offset
    // 标签对真实行的位移，把间奏行滤掉让断言落在演唱行本身。
    private fun linesOf(lrc: String): List<LyricLine> =
        LrcLib.parseLrc(lrc).filterNot { it.isGap }

    @Test
    fun `no offset tag leaves stamps untouched`() {
        val lines = linesOf("[00:10.00]a\n[00:20.00]b")
        assertEquals(listOf(10_000L, 20_000L), lines.map { it.timeMs })
    }

    @Test
    fun `positive offset shifts stamps earlier`() {
        val lines = linesOf("[offset:+500]\n[00:10.00]a\n[00:20.00]b")
        assertEquals(listOf(9_500L, 19_500L), lines.map { it.timeMs })
    }

    @Test
    fun `negative offset shifts stamps later`() {
        val lines = linesOf("[offset:-300]\n[00:10.00]a")
        assertEquals(10_300L, lines.single().timeMs)
    }

    @Test
    fun `offset tag tolerates whitespace around the number`() {
        val lines = linesOf("[offset: 1200 ]\n[00:10.00]a")
        assertEquals(8_800L, lines.single().timeMs)
    }

    @Test
    fun `first offset tag wins when a file repeats it`() {
        val lines = linesOf("[offset:+500]\n[offset:-999]\n[00:10.00]a")
        assertEquals(9_500L, lines.single().timeMs)
    }

    @Test
    fun `tag without a number is ignored`() {
        val lines = linesOf("[offset:]\n[00:10.00]a")
        assertEquals(10_000L, lines.single().timeMs)
    }

    @Test
    fun `offset tag itself never becomes a line`() {
        val lines = linesOf("[offset:+500]\n[00:10.00]a")
        assertEquals(listOf("a"), lines.map { it.text })
    }

    @Test
    fun `order is kept after the shift re-sorts stamps`() {
        // offset 大到把两行的时间戳对调时，解析层的排序要把演唱顺序救回来。
        val lines = linesOf("[offset:+30_000]\n[01:00.00]first\n[00:50.00]second")
        assertTrue(lines.map { it.text } == listOf("second", "first"))
    }
}
