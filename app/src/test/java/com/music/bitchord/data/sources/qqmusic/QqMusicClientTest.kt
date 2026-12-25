package com.music.bitchord.data.sources.qqmusic

import com.music.bitchord.data.sources.SourceConfig
import com.music.bitchord.data.sources.SourceHealth
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.data.sources.StreamRequest
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

/**
 * QQ 音乐协议层：发出去什么形状、拿回来怎么分。用真 HTTP 服务器
 * （[MockWebServer]）接住请求，照 [com.music.bitchord.data.sources.netease.NeteaseClientTest]
 * 的写法断言请求体与响应分类。
 */
class QqMusicClientTest {

    private lateinit var server: MockWebServer
    private lateinit var client: QqMusicClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = QqMusicClient(
            baseUrl = server.url("/").toString().removeSuffix("/"),
            streamBase = "https://ws.stream.qqmusic.qq.com/",
            guid = "3982823384",
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun json(body: String): MockResponse =
        MockResponse().setResponseCode(200)
            .setHeader("Content-Type", "application/json")
            .setBody(body)

    private fun dataOf(request: okhttp3.mockwebserver.RecordedRequest): JSONObject =
        JSONObject(("https://x" + request.path!!).toHttpUrl().queryParameter("data")!!)

    private val searchOk = """
        {"code":0,"req":{"code":0,"data":{"body":{"song":{"list":[
          {"mid":"0039MnYb0qxYhV","name":"晴天","title":"晴天","interval":269,
           "singer":[{"name":"周杰伦"}],
           "album":{"mid":"000MkMni19ClKG","name":"叶惠美"},
           "pay":{"pay_play":1}},
          {"mid":"003hKob536i6FA","name":"起风了","interval":325,
           "singer":[{"name":"买辣椒也用券"},{"name":"第二歌手"}],
           "album":{"mid":"004fXSyj3bWTMN","name":"起风了"},
           "pay":{"pay_play":0}}
        ]}}}}}
    """.trimIndent()

    // ── 搜索 ────────────────────────────────────────────────────────────

    @Test
    fun `search posts musicu desktop query and parses rows`() = runBlocking<Unit> {
        server.enqueue(json(searchOk))

        val page = client.search("晴天 周杰伦", 5)

        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/cgi-bin/musicu.fcg", request.requestUrl!!.encodedPath)
        assertEquals("https://y.qq.com/", request.getHeader("Referer"))
        val data = dataOf(request)
        val req = data.getJSONObject("req")
        assertEquals("music.search.SearchCgiService", req.getString("module"))
        assertEquals("DoSearchForQQMusicDesktop", req.getString("method"))
        assertEquals("晴天 周杰伦", req.getJSONObject("param").getString("query"))
        assertEquals(5, req.getJSONObject("param").getInt("num_per_page"))
        assertEquals("0", data.getJSONObject("comm").getString("uin"))

        assertEquals(2, page.tracks.size)
        val first = page.tracks[0]
        assertEquals("0039MnYb0qxYhV", first.mid)
        assertEquals("晴天", first.name)
        assertEquals("周杰伦", first.artist)
        assertEquals("叶惠美", first.album)
        assertEquals("000MkMni19ClKG", first.albumMid)
        assertEquals(269, first.durationSec)
        assertEquals(1, first.payPlay)
        assertEquals("买辣椒也用券, 第二歌手", page.tracks[1].artist)
        assertEquals(0, page.tracks[1].payPlay)
    }

    @Test
    fun `search skips rows without a usable mid and empty lists are empty pages`() = runBlocking<Unit> {
        server.enqueue(
            json(
                """{"code":0,"req":{"code":0,"data":{"body":{"song":{"list":[
                    {"mid":"","name":"没有 mid"},
                    {"mid":"bad mid!","name":"坏 mid"},
                    {"mid":"003hKob536i6FA","name":""}
                ]}}}}}""",
            ),
        )
        assertTrue(client.search("x", 5).tracks.isEmpty())

        server.enqueue(json("""{"code":0,"req":{"code":0,"data":{"body":{}}}}"""))
        assertTrue(client.search("x", 5).tracks.isEmpty())
    }

    @Test(expected = IOException::class)
    fun `search fails loudly when musicu answers with an error code`() = runBlocking<Unit> {
        server.enqueue(json("""{"code":500001,"req":{"code":0}}"""))
        client.search("x", 5)
    }

    @Test(expected = IOException::class)
    fun `search fails loudly when the req envelope itself refuses`() = runBlocking<Unit> {
        server.enqueue(json("""{"code":0,"req":{"code":-1}}"""))
        client.search("x", 5)
    }

    // ── 取流 ────────────────────────────────────────────────────────────

    @Test
    fun `play asks vkey with the device guid and joins purl onto the streaming host`() = runBlocking<Unit> {
        server.enqueue(
            json(
                """{"code":0,"req_0":{"code":0,"data":{"midurlinfo":[
                    {"songmid":"003hKob536i6FA","filename":"C400002JkHfm3Mws2i.m4a",
                     "purl":"C400002JkHfm3Mws2i.m4a?guid=3982823384&vkey=ABCDEF",
                     "result":0}
                ]}}}""",
            ),
        )

        val play = client.play("003hKob536i6FA")

        val request = server.takeRequest()
        assertEquals("/cgi-bin/musicu.fcg", request.requestUrl!!.encodedPath)
        val req0 = dataOf(request).getJSONObject("req_0")
        assertEquals("vkey.GetVkeyServer", req0.getString("module"))
        assertEquals("CgiGetVkey", req0.getString("method"))
        val param = req0.getJSONObject("param")
        assertEquals("3982823384", param.getString("guid"))
        assertEquals("003hKob536i6FA", param.getJSONArray("songmid").getString(0))
        assertEquals("0", param.getString("uin"))

        assertTrue(play is QqPlay.Success)
        play as QqPlay.Success
        assertEquals(
            "https://ws.stream.qqmusic.qq.com/C400002JkHfm3Mws2i.m4a?guid=3982823384&vkey=ABCDEF",
            play.url,
        )
        assertEquals(128, play.kbps)
        assertEquals("mp4", play.codec)
    }

    @Test
    fun `play classifies the empty purl as paid when vkey says 104003`() = runBlocking<Unit> {
        server.enqueue(
            json(
                """{"code":0,"req_0":{"code":0,"data":{"midurlinfo":[
                    {"songmid":"0039MnYb0qxYhV","purl":"","result":104003}
                ]}}}""",
            ),
        )
        val play = client.play("0039MnYb0qxYhV")
        assertTrue(play is QqPlay.Paid)
        assertEquals(104003, (play as QqPlay.Paid).result)
    }

    @Test
    fun `play treats other empty purl results and missing rows as no url`() = runBlocking<Unit> {
        server.enqueue(
            json(
                """{"code":0,"req_0":{"code":0,"data":{"midurlinfo":[
                    {"songmid":"x1","purl":"","result":99}
                ]}}}""",
            ),
        )
        assertEquals(QqPlay.NoUrl, client.play("x1"))

        server.enqueue(json("""{"code":0,"req_0":{"code":0,"data":{"midurlinfo":[]}}}"""))
        assertEquals(QqPlay.NoUrl, client.play("x1"))
    }

    @Test(expected = IOException::class)
    fun `play fails loudly when vkey envelope refuses`() = runBlocking<Unit> {
        server.enqueue(json("""{"code":0,"req_0":{"code":-1}}"""))
        client.play("003hKob536i6FA")
    }

    // ── 源实现 ──────────────────────────────────────────────────────────

    private fun source(): QqMusicSource =
        QqMusicSource(SourceConfig(kind = SourceKind.QQ_MUSIC), client)

    @Test
    fun `source maps search rows into songs the queue can carry`() = runBlocking<Unit> {
        server.enqueue(json(searchOk))
        val src = source()
        val configId = src.config.id

        val songs = src.search("晴天", 10)

        assertEquals(2, songs.size)
        val first = songs[0]
        assertEquals(SourceRegistry.trackKey(configId, "0039MnYb0qxYhV"), first.videoId)
        assertEquals("晴天", first.title)
        assertEquals("周杰伦", first.artist)
        assertEquals("叶惠美", first.albumName)
        assertEquals("4:29", first.durationText)
        assertEquals(
            "https://y.gtimg.cn/music/photo_new/T002R300x300M000000MkMni19ClKG.jpg",
            first.thumbnailUrl,
        )
        assertEquals("5:25", songs[1].durationText)
    }

    @Test
    fun `source search returns empty on failure instead of throwing`() = runBlocking<Unit> {
        server.enqueue(json("""{"code":500001}"""))
        assertTrue(source().search("x", 10).isEmpty())
        assertTrue(source().search("   ", 10).isEmpty())
    }

    @Test
    fun `source stream returns a 128k mp4 stream for a free track`() = runBlocking<Unit> {
        server.enqueue(
            json(
                """{"code":0,"req_0":{"code":0,"data":{"midurlinfo":[
                    {"songmid":"003hKob536i6FA","purl":"C400002JkHfm3Mws2i.m4a?guid=1&vkey=K",
                     "result":0}
                ]}}}""",
            ),
        )
        val stream = source().stream("003hKob536i6FA", StreamRequest.Best)
        assertNotNull(stream)
        assertEquals(
            "https://ws.stream.qqmusic.qq.com/C400002JkHfm3Mws2i.m4a?guid=1&vkey=K",
            stream!!.url,
        )
        assertEquals("mp4", stream.format.codec)
        assertEquals(128, stream.format.kbps)
        assertFalse(stream.belowRequest)
    }

    @Test
    fun `source stream misses for paid tracks and bad ids`() = runBlocking<Unit> {
        server.enqueue(
            json(
                """{"code":0,"req_0":{"code":0,"data":{"midurlinfo":[
                    {"songmid":"0039MnYb0qxYhV","purl":"","result":104003}
                ]}}}""",
            ),
        )
        assertNull(source().stream("0039MnYb0qxYhV", StreamRequest.Best))
        assertNull(source().stream("bad id!", StreamRequest.Best))
        assertNull(source().stream("", StreamRequest.Best))
    }

    @Test
    fun `source health reports anonymous readiness`() = runBlocking<Unit> {
        val health = source().health()
        assertTrue(health is SourceHealth.Ok)
    }
}
