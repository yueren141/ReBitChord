package com.music.bitchord.data.sources.qqmusic

import com.music.bitchord.data.TrackLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

/** 一首 QQ 音乐搜索结果，字段形状来自 `musicu.fcg` 的 `music.search.SearchCgiService`。 */
data class QqSearchTrack(
    /** 歌曲 mid（如 `0039MnYb0qxYhV`），是取流与歌词都认的 id，一个字符串自含全部。 */
    val mid: String,
    val name: String,
    val artist: String,
    val album: String,
    val albumMid: String,
    val durationSec: Int,
    /** `pay.pay_play`：1 表示播放要会员/付费，0 免费。只作提示；真以 vkey 的 result 为准。 */
    val payPlay: Int,
)

/** 搜索一页。 */
data class QqSearchPage(val tracks: List<QqSearchTrack>)

/**
 * 取流答案。QQ 把「放不了」与「要会员」分在两个字段里（result 与 purl 是否为空），
 * 混成一个 false 会把「这歌要 VIP」说成「这源坏了」。
 */
sealed interface QqPlay {
    /** 匿名可用的一条流；目前只有 128k AAC（m4a 容器）。 */
    data class Success(val url: String, val kbps: Int, val codec: String) : QqPlay

    /** vkey result 104003：会员/付费/版权受限，匿名拿不到 purl。 */
    data class Paid(val result: Int) : QqPlay

    /** result 为别的值或结构不全，原因不明。 */
    data object NoUrl : QqPlay
}

/**
 * [REBITCHORD-PATCH] QQ 音乐 `musicu.fcg` 客户端（匿名）。
 *
 * 两件事，实测匿名都可用，无需 Cookie 与签名：
 * - 搜索：`music.search.SearchCgiService / DoSearchForQQMusicDesktop`，返回带 mid、
 *   歌手、专辑、时长的列表；
 * - 取流：`vkey.GetVkeyServer / CgiGetVkey`（uin=0、platform=20）。免费曲直接给
 *   `purl`，拼上 CDN 基址就是整曲 128k AAC（`audio/mp4`，支持 Range）；VIP 曲
 *   `purl` 为空且 `result=104003`。
 *
 * 流地址只认 `https://ws.stream.qqmusic.qq.com/`：服务端在 `sip` 里报的
 * `aqqmusic.tc.qq.com` / `sjy6.stream.qqmusic.qq.com` 实测 https 握手失败或 403，
 * 而正式包禁明文——用 `ws.` 主机既走 https 又照常出流。
 */
class QqMusicClient(
    private val http: OkHttpClient = defaultHttp(),
    private val baseUrl: String = "https://u.y.qq.com",
    private val streamBase: String = "https://ws.stream.qqmusic.qq.com/",
    private val guid: String = randomGuid(),
) {

    companion object {
        private const val TAG = "BitChord"

        private const val PATH_API = "/cgi-bin/musicu.fcg"
        private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"
        private const val REFERER = "https://y.qq.com/"

        /** vkey 的 result：要会员/付费，匿名拿不到地址。 */
        const val RESULT_NEED_VIP = 104003

        /** 匿名档文件的固定码率与容器（文件名前缀 C400 即 128k AAC）。 */
        const val ANONYMOUS_KBPS = 128
        const val ANONYMOUS_CODEC = "mp4"

        private fun defaultHttp(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()

        /** 10 位数字的设备号；purl 绑它，只要求同一请求内自洽。 */
        fun randomGuid(): String {
            val random = SecureRandom()
            val first = 1 + random.nextInt(9)
            return buildString(10) {
                append(first)
                repeat(9) { append(random.nextInt(10)) }
            }
        }
    }

    // ── 搜索 ────────────────────────────────────────────────────────────

    suspend fun search(query: String, limit: Int): QqSearchPage = withContext(Dispatchers.IO) {
        val req = JSONObject()
            .put("module", "music.search.SearchCgiService")
            .put("method", "DoSearchForQQMusicDesktop")
            .put("param", JSONObject()
                .put("num_per_page", limit.coerceIn(1, 50))
                .put("page_num", 1)
                .put("query", query)
                .put("search_type", 0))
        val data = JSONObject()
            .put("comm", JSONObject().put("ct", 19).put("cv", 1859).put("uin", "0"))
            .put("req", req)
        val root = getJson(PATH_API, data)
        val code = root.optInt("code", -1)
        val reqObj = root.optJSONObject("req")
        val reqCode = reqObj?.optInt("code", -1) ?: -1
        if (code != 0 || reqCode != 0) {
            throw IOException("qq search failed: code=$code reqCode=$reqCode")
        }
        val list = reqObj
            ?.optJSONObject("data")
            ?.optJSONObject("body")
            ?.optJSONObject("song")
            ?.optJSONArray("list")
        QqSearchPage(parseTracks(list))
    }

    // ── 取流 ────────────────────────────────────────────────────────────

    suspend fun play(mid: String): QqPlay = withContext(Dispatchers.IO) {
        val req = JSONObject()
            .put("module", "vkey.GetVkeyServer")
            .put("method", "CgiGetVkey")
            .put("param", JSONObject()
                .put("guid", guid)
                .put("songmid", JSONArray().put(mid))
                .put("songtype", JSONArray().put(0))
                .put("uin", "0")
                .put("loginflag", 1)
                .put("platform", "20"))
        val data = JSONObject()
            .put("req_0", req)
            .put("comm", JSONObject().put("uin", 0).put("format", "json").put("ct", 24).put("cv", 0))
        val root = getJson(PATH_API, data)
        val req0 = root.optJSONObject("req_0")
            ?: throw IOException("qq vkey: no req_0 (code=${root.optInt("code", -1)})")
        if (req0.optInt("code", -1) != 0) {
            throw IOException("qq vkey failed: code=${req0.optInt("code", -1)}")
        }
        val info = req0.optJSONObject("data")
            ?.optJSONArray("midurlinfo")
            ?.optJSONObject(0)
            ?: return@withContext QqPlay.NoUrl
        val result = info.optInt("result", -1)
        val purl = info.optString("purl").trim()
            .takeUnless { it.isEmpty() || it.equals("null", ignoreCase = true) }
        if (result != 0 || purl == null) {
            TrackLog.w(TAG, "qq vkey no url: mid=$mid result=$result")
            return@withContext if (result == RESULT_NEED_VIP) QqPlay.Paid(result) else QqPlay.NoUrl
        }
        QqPlay.Success(
            url = streamBase + purl.trimStart('/'),
            kbps = ANONYMOUS_KBPS,
            codec = ANONYMOUS_CODEC,
        )
    }

    // ── HTTP ────────────────────────────────────────────────────────────

    private fun getJson(path: String, payload: JSONObject): JSONObject {
        val url = (baseUrl + path).toHttpUrl().newBuilder()
            .addQueryParameter("data", payload.toString())
            .build()
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", UA)
            .header("Referer", REFERER)
            .build()
        http.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IOException("qq HTTP ${response.code} for $path")
            return JSONObject(text)
        }
    }

    // ── 解析 ────────────────────────────────────────────────────────────

    private fun parseTracks(list: JSONArray?): List<QqSearchTrack> {
        if (list == null) return emptyList()
        val out = ArrayList<QqSearchTrack>(list.length())
        for (i in 0 until list.length()) {
            val song = list.optJSONObject(i) ?: continue
            val mid = song.optString("mid").trim()
            if (mid.isEmpty() || !mid.all(Char::isLetterOrDigit)) continue
            val name = song.optString("name").trim().ifEmpty { song.optString("title").trim() }
            if (name.isEmpty()) continue
            val album = song.optJSONObject("album")
            out.add(
                QqSearchTrack(
                    mid = mid,
                    name = name,
                    artist = artistsOf(song),
                    album = album?.optString("name").orEmpty().trim(),
                    albumMid = album?.optString("mid").orEmpty().trim(),
                    durationSec = song.optInt("interval", 0).coerceAtLeast(0),
                    payPlay = song.optJSONObject("pay")?.optInt("pay_play", 0) ?: 0,
                ),
            )
        }
        return out
    }

    private fun artistsOf(song: JSONObject): String {
        val array = song.optJSONArray("singer") ?: return ""
        val names = ArrayList<String>(array.length())
        for (i in 0 until array.length()) {
            val name = array.optJSONObject(i)?.optString("name").orEmpty().trim()
            if (name.isNotEmpty()) names.add(name)
        }
        return names.joinToString(", ")
    }
}
