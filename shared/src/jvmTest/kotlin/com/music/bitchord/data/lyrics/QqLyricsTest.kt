package com.music.bitchord.data.lyrics

import com.music.bitchord.data.qqmusic.QqSourceIdentity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [REBITCHORD-PATCH] QQ 音乐歌词源：mid 直通（精确）与名字搜索（模糊）两条路，
 * 以及 LRC 制作名单/页眉清理——都按真实响应形状钉住。
 */
class QqLyricsTest {

    init {
        QqSourceIdentity.install { it == "qq-config" }
    }

    @Test
    fun `built-in qq source mid is read as exact`() {
        assertEquals("0039MnYb0qxYhV", QqLyrics.midFrom("src:qq-config::0039MnYb0qxYhV"))
    }

    @Test
    fun `other source ids and non mid shapes are not exact`() {
        assertNull(QqLyrics.midFrom("src:other-config::0039MnYb0qxYhV"))
        assertNull(QqLyrics.midFrom("dQw4w9WgXcQ"))
        assertNull(QqLyrics.midFrom("src:qq-config::bad-mid!"))
        assertNull(QqLyrics.midFrom("src:qq-config::"))
    }

    @Test
    fun `pickMid prefers the title match with the nearest duration`() {
        val searchJson = """
            {"code":0,"req":{"code":0,"data":{"body":{"song":{"list":[
              {"mid":"AAAABBBBCCCCDD","name":"晴天 (Live)","interval":200},
              {"mid":"0039MnYb0qxYhV","name":"晴天","interval":269},
              {"mid":"004Fs2FP1EvZYc","name":"晴天","interval":271},
              {"mid":"bad mid!","name":"晴天","interval":269}
            ]}}}}}
        """.trimIndent()
        assertEquals("004Fs2FP1EvZYc", QqLyrics.pickMid(searchJson, "晴天", 271))
    }

    @Test
    fun `pickMid rejects candidates whose duration is far off or whose title differs`() {
        val searchJson = """
            {"code":0,"req":{"code":0,"data":{"body":{"song":{"list":[
              {"mid":"AAAA1111BBBB","name":"晴天","interval":120},
              {"mid":"CCCC2222DDDD","name":"七里香","interval":269}
            ]}}}}}
        """.trimIndent()
        assertNull(QqLyrics.pickMid(searchJson, "晴天", 269))

        assertNull(QqLyrics.pickMid("""{"code":0}""", "晴天", 269))
    }

    @Test
    fun `parseLyricResponse reads plain lrc and refuses error envelopes`() {
        val ok = """{"retcode":0,"code":0,"lyric":"[ti:晴天]\n[00:00.00]晴天 - 周杰伦\n[00:30.00]故事的小黄花"}"""
        val lrc = QqLyrics.parseLyricResponse(ok)
        assertNotNull(lrc)
        assertTrue(lrc.contains("[00:30.00]故事的小黄花"))

        assertNull(QqLyrics.parseLyricResponse("""{"retcode":-1901,"code":-1901,"lyric":""}"""))
        assertNull(QqLyrics.parseLyricResponse("""{"retcode":0,"lyric":"   "}"""))
        assertNull(QqLyrics.parseLyricResponse("""{"retcode":0,"lyric":"纯文本没有时间轴"}"""))
    }

    @Test
    fun `cleanLyric drops credit rows and the title-artist header but keeps the verse`() {
        val raw = """
            [ti:晴天]
            [ar:周杰伦]
            [00:00.00]晴天 - 周杰伦 (Jay Chou)
            [00:02.25]词：周杰伦
            [00:04.50]曲：周杰伦
            [00:06.75]编曲：周杰伦
            [00:09.00]制作人：周杰伦
            [00:30.00]故事的小黄花
            [00:34.00]从出生那年就飘着
        """.trimIndent()

        val lines = QqLyrics.cleanLyric(raw, "晴天", "周杰伦")

        assertEquals(listOf("故事的小黄花", "从出生那年就飘着"), lines.map { it.text })
        assertEquals(listOf(30_000L, 34_000L), lines.map { it.timeMs })
    }

    @Test
    fun `cleanLyric keeps a first line that only sounds like the title`() {
        // 正文第一句恰好以歌名开头，且没有歌手名：不是页眉，不能吞。
        val raw = "[00:00.50]晴天里有你\n[00:05.00]第二句"
        val lines = QqLyrics.cleanLyric(raw, "晴天", "周杰伦")
        assertEquals(listOf("晴天里有你", "第二句"), lines.map { it.text })
    }

    @Test
    fun `cleanLyric returns nothing when only credits are present`() {
        val raw = "[00:00.00]词：某人\n[00:02.00]曲：某人"
        assertTrue(QqLyrics.cleanLyric(raw, "无词歌", "某人").isEmpty())
    }

    @Test
    fun `title normalization strips whitespace punctuation and symbols`() {
        // 该归一化是模糊匹配与 cleanLyric 页眉判定的公共入口：正则必须在 JVM 上可编译。
        assertEquals("晴天live", "《晴天》 (Live)  ".normalizeForLyricsMatch())
        assertEquals("雪少年电影版", "《雪少年 (电影版)》".normalizeForLyricsMatch())
    }

    @Test
    fun `qq lyrics source is offered and line synced`() {
        assertTrue(LyricsSource.QQ_MUSIC in LyricsSource.offered)
        assertFalse(LyricsSource.QQ_MUSIC.wordSynced)
        assertFalse(LyricsSource.QQ_MUSIC.hidden)
    }
}
