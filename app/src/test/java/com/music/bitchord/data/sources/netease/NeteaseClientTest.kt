package com.music.bitchord.data.sources.netease

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

/**
 * 协议层的"发出去什么、拿回来怎么分"——用真 HTTP 服务器而非手搓假客户端，
 * 见 [com.music.bitchord.AddonSourceTest] 的同款论证。凭据流走一个假
 * Cookie 罐，断言服务端 Set-Cookie 被完整交回、请求头带上存储的凭据。
 */
class NeteaseClientTest {

    private class FakeContext : NeteaseCookieContext {
        val store = linkedMapOf<String, String>()
        val setCookieCalls = mutableListOf<List<String>>()
        override fun cookies(): Map<String, String> = store.toMap()
        override fun onSetCookies(raw: List<String>) {
            setCookieCalls += raw
            raw.mapNotNull(NeteaseCookieParse::nameValue).forEach { (k, v) -> store[k] = v }
        }
    }

    private lateinit var server: MockWebServer
    private lateinit var context: FakeContext
    private lateinit var client: NeteaseClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        context = FakeContext()
        client = NeteaseClient(
            context = context,
            baseUrl = server.url("/").toString().removeSuffix("/"),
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

    // ── 搜索 ────────────────────────────────────────────────────────────

    @Test
    fun `search parses ar-al-dt rows and carries cookies`() = runBlocking {
        server.enqueue(
            json(
                """{"code":200,"result":{"songCount":2,"songs":[
                    {"id":259138,"name":"青花瓷","fee":0,"dt":268878,
                     "ar":[{"id":1,"name":"刘芳"}],
                     "al":{"id":2,"name":"精选","picUrl":"http://p1.music.126.net/cover.jpg"}},
                    {"id":2,"name":"第二首","fee":1,"dt":200000,
                     "ar":[{"id":3,"name":"A"},{"id":4,"name":"B"}],
                     "al":{"id":5,"name":""}}]}}""",
            ),
        )
        context.store["MUSIC_U"] = "tok"

        val page = client.search("青花瓷", 2)

        assertEquals(2, page.songs.size)
        val first = page.songs[0]
        assertEquals(259138L, first.id)
        assertEquals("青花瓷", first.name)
        assertEquals("刘芳", first.artist)
        assertEquals("精选", first.album)
        assertEquals("http://p1.music.126.net/cover.jpg", first.picUrl)
        assertEquals(268878L, first.durationMs)
        assertEquals(0, first.fee)
        assertEquals("A, B", page.songs[1].artist)

        val sent = server.takeRequest()
        assertEquals("/eapi/cloudsearch/pc", sent.path)
        assertEquals("POST", sent.method)
        assertTrue(sent.getHeader("Cookie")!!.contains("MUSIC_U=tok"))
        assertTrue(sent.getHeader("Cookie")!!.contains("os=pc"))
        assertTrue(sent.getHeader("Referer")!!.startsWith("https://music.163.com"))
        assertTrue(sent.getHeader("User-Agent")!!.contains("NeteaseMusicDesktop"))
        val body = sent.body.readUtf8()
        assertTrue(body.startsWith("params="))
    }

    @Test
    fun `search drops rows without id or name`() = runBlocking {
        server.enqueue(
            json(
                """{"code":200,"result":{"songs":[
                    {"id":0,"name":"no id"},
                    {"id":5,"name":""},
                    {"id":6,"name":"ok","ar":[]}]}}""",
            ),
        )
        val page = client.search("x", 10)
        assertEquals(1, page.songs.size)
        assertEquals(6L, page.songs[0].id)
    }

    // ── 取流分类 ────────────────────────────────────────────────────────

    @Test
    fun `song url success upgrades http to https`() = runBlocking {
        server.enqueue(
            json(
                """{"code":200,"data":[{"id":259138,"url":"http://m801.music.126.net/a.mp3",
                    "level":"exhigh","type":"mp3","size":10757268,"time":268878,"fee":0}]}""",
            ),
        )
        val play = client.songUrl(259138, "exhigh")
        val success = play as NeteasePlay.Success
        assertEquals("https://m801.music.126.net/a.mp3", success.url)
        assertEquals("exhigh", success.level)
        assertEquals("mp3", success.type)
        assertEquals(268878L, success.durationMs)
        assertFalse(success.preview)
    }

    @Test
    fun `song url with freeTrialInfo is a preview`() = runBlocking {
        server.enqueue(
            json(
                """{"code":200,"data":[{"id":347230,"url":"http://m802.music.126.net/t.mp3",
                    "level":"standard","type":"mp3","time":268878,"fee":1,
                    "freeTrialInfo":{"start":0,"end":45}}]}""",
            ),
        )
        val play = client.songUrl(347230, "lossless")
        val success = play as NeteasePlay.Success
        assertTrue(success.preview)
        assertEquals("standard", success.level)
    }

    @Test
    fun `code 301 means login required`() = runBlocking {
        server.enqueue(json("""{"code":301,"data":null}"""))
        assertEquals(NeteasePlay.RequiresLogin, client.songUrl(1L, "lossless"))
    }

    @Test
    fun `missing url with fee means paid`() = runBlocking {
        server.enqueue(
            json("""{"code":200,"data":[{"id":5,"url":null,"fee":1,"code":200}]}"""),
        )
        assertEquals(NeteasePlay.Paid, client.songUrl(5L, "lossless"))
    }

    @Test
    fun `missing url with cannotListenReason means paid`() = runBlocking {
        server.enqueue(
            json(
                """{"code":200,"data":[{"id":5,"url":null,"fee":0,
                    "freeTrialPrivilege":{"cannotListenReason":1}}]}""",
            ),
        )
        assertEquals(NeteasePlay.Paid, client.songUrl(5L, "standard"))
    }

    @Test
    fun `data code 404 means no permission`() = runBlocking {
        server.enqueue(
            json("""{"code":200,"data":[{"id":5,"url":null,"fee":0,"code":404}]}"""),
        )
        assertEquals(NeteasePlay.NoPermission, client.songUrl(5L, "lossless"))
    }

    @Test
    fun `missing url without a reason is unknown`() = runBlocking {
        server.enqueue(json("""{"code":200,"data":[{"id":5,"url":null,"fee":0}]}"""))
        assertEquals(NeteasePlay.NoUrl, client.songUrl(5L, "lossless"))
    }

    @Test
    fun `empty data array is no url`() = runBlocking {
        server.enqueue(json("""{"code":200,"data":[]}"""))
        assertEquals(NeteasePlay.NoUrl, client.songUrl(5L, "lossless"))
    }

    // ── 扫码登录 ────────────────────────────────────────────────────────

    @Test
    fun `qr create returns the codekey content and sends device cookies`() = runBlocking {
        server.enqueue(json("""{"code":200,"unikey":"uni-key-1"}"""))

        val created = client.qrCreate()

        assertEquals("uni-key-1", created.key)
        assertEquals("https://music.163.com/login?codekey=uni-key-1", created.qrContent)
        val sent = server.takeRequest()
        val cookie = sent.getHeader("Cookie")!!
        assertTrue(cookie.contains("deviceId="))
        assertTrue(cookie.contains("os=pc"))
        assertTrue(cookie.contains("appver=3.1.17.204416"))
        assertFalse(cookie.contains("MUSIC_U"))
    }

    @Test
    fun `qr check captures MUSIC_U from set-cookie on 803`() = runBlocking {
        server.enqueue(json("""{"code":200,"unikey":"k1"}"""))
        client.qrCreate()

        server.enqueue(
            json("""{"code":803,"message":"成功"}""")
                .setHeader("Set-Cookie", "MUSIC_U=real-cookie; Path=/; Domain=.music.163.com")
                .addHeader("Set-Cookie", "__csrf=csrf1; Path=/"),
        )
        val poll = client.qrCheck("k1")

        assertTrue(poll.confirmed)
        assertEquals("real-cookie", context.store["MUSIC_U"])
        assertEquals("csrf1", context.store["__csrf"])
    }

    @Test
    fun `qr check falls back to x-refresh-token when set-cookie misses MUSIC_U`() = runBlocking {
        server.enqueue(json("""{"code":200,"unikey":"k1"}"""))
        client.qrCreate()
        // create 的响应也可能带 Set-Cookie（NMTID），先清掉记录避免干扰
        server.enqueue(
            json("""{"code":803,"message":"ok"}""").setHeader("x-refresh-token", "refresh-tok"),
        )
        val poll = client.qrCheck("k1")

        assertTrue(poll.confirmed)
        assertEquals("refresh-tok", context.store["MUSIC_U"])
    }

    @Test
    fun `qr check without create is refused`() {
        val error = runCatching { runBlocking { client.qrCheck("nope") } }
        assertTrue(error.exceptionOrNull() is IOException)
    }

    @Test
    fun `qr poll waiting and expired codes map cleanly`() = runBlocking {
        server.enqueue(json("""{"code":200,"unikey":"k1"}"""))
        client.qrCreate()
        server.enqueue(json("""{"code":801,"message":"等待扫码"}"""))
        val waiting = client.qrCheck("k1")
        assertTrue(waiting.waiting)
        assertFalse(waiting.confirmed)

        server.enqueue(json("""{"code":800,"message":"二维码过期"}"""))
        val expired = client.qrCheck("k1")
        assertTrue(expired.expired)
    }

    // ── 设备一致性 ──────────────────────────────────────────────────────

    @Test
    fun `create and check share one device identity`() = runBlocking {
        server.enqueue(json("""{"code":200,"unikey":"k1"}"""))
        client.qrCreate()
        server.enqueue(json("""{"code":801,"message":""}"""))
        client.qrCheck("k1")

        val createCookie = server.takeRequest().getHeader("Cookie")!!
        val checkCookie = server.takeRequest().getHeader("Cookie")!!
        val createDevice = createCookie.substringAfter("deviceId=").substringBefore(';')
        val checkDevice = checkCookie.substringAfter("deviceId=").substringBefore(';')
        assertEquals(createDevice, checkDevice)
        assertEquals(52, createDevice.length)
    }

    @Test
    fun `non-2xx response surfaces as IOException`() {
        server.enqueue(MockResponse().setResponseCode(500).setBody("boom"))
        val error = runCatching { runBlocking { client.search("x", 1) } }
        assertTrue(error.exceptionOrNull() is IOException)
    }

    @Test
    fun `search with blank result parses to empty page`() = runBlocking {
        server.enqueue(json("""{"code":200,"result":{"songCount":0,"songs":[]}}"""))
        assertTrue(client.search("nothing", 5).songs.isEmpty())
        assertNull(context.store["MUSIC_U"])
    }
}
