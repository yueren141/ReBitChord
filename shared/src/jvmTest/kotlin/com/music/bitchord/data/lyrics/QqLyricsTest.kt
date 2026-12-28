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
    fun `parseQrcResponse accepts only clean hex payloads`() {
        val ok = """{"code":0,"req_1":{"code":0,"data":{"qrc":1,"crypt":1,"lyric":"e6d07c1429fb287ccf237f1b"}}}"""
        assertEquals("e6d07c1429fb287ccf237f1b", QqLyrics.parseQrcResponse(ok))

        assertNull(QqLyrics.parseQrcResponse("""{"code":0,"req_1":{"code":1,"data":{"lyric":"e6d07c1429fb287c"}}}"""))
        assertNull(QqLyrics.parseQrcResponse("""{"code":0,"req_1":{"code":0,"data":{"lyric":""}}}"""))
        assertNull(QqLyrics.parseQrcResponse("""{"code":0,"req_1":{"code":0,"data":{"lyric":"不是hex"}}}"""))
        assertNull(QqLyrics.parseQrcResponse("""{"code":0,"req_1":{"code":0,"data":{"lyric":"e6d07c1429fb287c0"}}}"""))
        assertNull(QqLyrics.parseQrcResponse("""{"code":0}"""))
    }

    @Test
    fun `extractQrcText unescapes xml entities inside the LyricContent attribute`() {
        val xml = """<Lyric_1 LyricType="1" LyricContent="[0,100]A &amp; B &quot;x&quot; &#x4e2d;
[100,50]下一行"/>"""
        assertEquals(
            "[0,100]A & B \"x\" 中\n[100,50]下一行",
            QqLyrics.extractQrcText(xml),
        )
        assertNull(QqLyrics.extractQrcText("<QrcInfos></QrcInfos>"))
        assertNull(QqLyrics.extractQrcText("""<Lyric_1 LyricContent="   "/>"""))
    }

    @Test
    fun `parseQrc turns timed text runs into words with per character timings`() {
        val source = """
            [ti:晴天]
            [ar:周杰伦]
            [offset:0]
            [0,2000]晴(0,300)天(300,300) (600,300)-(900,300) (1200,300)周(1500,300)杰(1800,300)伦(2100,300)
            [2000,1500]词(2000,300)：(2300,300)周(2600,300)杰(2900,300)伦(3200,300)
            [3500,3000]故(3500,250)事(3750,250)的(4000,250)小(4250,250)黄(4500,250)花(4750,250)
            [7000,4000]Hel(7000,200)lo(7200,200) (7400,100)wor(7500,200)ld(7700,300)
        """.trimIndent()

        val parsed = QqLyrics.parseQrc(source)

        assertEquals(
            listOf("晴天 - 周杰伦", "词：周杰伦", "故事的小黄花", "Hello world"),
            parsed.map { it.text },
        )
        assertEquals(listOf(0L, 2000L, 3500L, 7000L), parsed.map { it.timeMs })

        // 中文一字一词，带各自的起止时间
        val first = parsed.first().words
        assertEquals(listOf("晴", "天", "-", "周", "杰", "伦"), first.map { it.text })
        assertEquals(0L, first.first().startMs)
        assertEquals(300L, first.first().endMs)
        assertEquals(1500L, first[3].startMs)
        assertEquals(2400L, first.last().endMs)

        // 英文按空格分词，词内音节保留各自的时间
        val last = parsed.last().words
        assertEquals(listOf("Hello", "world"), last.map { it.text })
        assertEquals(7000L, last.first().startMs)
        assertEquals(7400L, last.first().endMs)
        assertEquals(2, last.first().syllables.size)
        assertEquals(7500L, last.last().startMs)
        assertEquals(8000L, last.last().endMs)
    }

    @Test
    fun `cleanParsed drops qrc credits and header while keeping word timings`() {
        val source = """
            [0,2000]晴天 - 周杰伦 (Jay Chou)
            [2000,1500]词：周杰伦
            [3500,1500]合声编写：周杰伦
            [5000,1500]录音助理：刘勇志
            [6500,1500]混音工程：杨大纬
            [8000,3000]故(8000,250)事(8250,250)的(8500,250)小(8750,250)黄(9000,250)花(9250,250)
        """.trimIndent()

        val cleaned = QqLyrics.cleanParsed(QqLyrics.parseQrc(source), "晴天", "周杰伦")

        assertEquals(listOf("故事的小黄花"), cleaned.map { it.text })
        assertTrue(cleaned.single().isWordSynced)
        assertEquals(8000L, cleaned.single().words.first().startMs)
    }

    @Test
    fun `parseQrc skips metadata and malformed lines`() {
        val source = "[ti:晴天]\n[offset:0]\n[123,456]\n[100,200]无(100,50)标(150,50)\n乱码一行"
        val parsed = QqLyrics.parseQrc(source)
        assertEquals(listOf("无标"), parsed.map { it.text })
        assertTrue(parsed.single().isWordSynced)
    }

    @Test
    fun `qq lyrics source is offered and word synced`() {
        assertTrue(LyricsSource.QQ_MUSIC in LyricsSource.offered)
        assertTrue(LyricsSource.QQ_MUSIC.wordSynced)
        assertFalse(LyricsSource.QQ_MUSIC.hidden)
    }
}
