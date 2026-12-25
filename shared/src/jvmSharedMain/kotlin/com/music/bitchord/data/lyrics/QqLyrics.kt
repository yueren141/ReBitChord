package com.music.bitchord.data.lyrics

import com.music.bitchord.data.Http
import com.music.bitchord.data.qqmusic.QqSourceIdentity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import kotlin.math.abs

/**
 * [REBITCHORD-PATCH] QQ 音乐歌词：整行 LRC（匿名可取，无需 Cookie）。
 *
 * 两条路，与 [NetEase] 同一口径：
 * - 正在播放的歌自带 QQ mid（内置源打包的 `src:<configId>::<mid>`）→ 直接
 *   按 mid 取词，是精确匹配；
 * - 其它来源没有 mid → 按「歌名 歌手」走 desktop 搜索，候选必须报出对得上的
 *   名字且时长落在容差内，是模糊匹配。
 *
 * QQ 的 LRC 开头挂着带时间戳的制作名单（词：/曲：/编曲：…）和一行
 * 「歌名 - 歌手」页眉，按名字取词时会被当成正文唱出来，这里按行剔掉。
 * 逐字（QRC）加密歌词暂未接入，先把行级做稳。
 */
object QqLyrics {

    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
        "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"
    private const val REFERER = "https://y.qq.com/"
    private const val DURATION_TOLERANCE_SECONDS = 8
    private const val LYRIC_PATH = "https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg"
    private const val SEARCH_PATH = "https://u.y.qq.com/cgi-bin/musicu.fcg"

    /** 歌词正文里有没有歌，以及是怎么对上号的。 */
    data class Found(val lines: List<LyricLine>, val exact: Boolean)

    /**
     * QQ LRC 的带拍制作名单：`[00:02.25]词：周杰伦` / `編曲：…`。只有拍子
     * 没有要唱的词，开头连唱四行报幕比空着还糟。
     */
    private val CREDIT_LINE = Regex(
        """^\s*(作词|作詞|作曲|编曲|編曲|填词|填詞|词|詞|曲|制作人|製作人|监制|監製|出品|出品人|""" +
            """录音|錄音|录音师|錄音師|混音|母带|母帶|吉他|贝斯|貝斯|鼓|键盘|鍵盤|和声|和聲|""" +
            """弦乐|弦樂|配唱|企划|企劃|统筹|統籌|发行|發行|OP|SP)\s*[:：]""",
    )

    suspend fun lyrics(
        title: String,
        artist: String,
        durationMs: Long,
        videoId: String,
    ): Found? = withContext(Dispatchers.IO) {
        val exactMid = midFrom(videoId)
        val mid = exactMid ?: searchMid(title, artist, durationMs) ?: return@withContext null
        val raw = fetchLyric(mid) ?: return@withContext null
        val lines = cleanLyric(raw, title, artist)
        lines.takeIf { it.isNotEmpty() }?.let { Found(it, exact = exactMid != null) }
    }

    /**
     * 正在播放的歌自带的 QQ mid。只有内置 QQ 源确认过的 `src:` 前缀才认，
     * 老模块打包的 id 与别的源的字母数字 id 都不认——它们不是 mid，硬当成
     * mid 取词只会取回另一首歌。
     */
    internal fun midFrom(videoId: String): String? = runCatching {
        if (!videoId.startsWith("src:") || !videoId.contains("::")) return@runCatching null
        val configId = videoId.removePrefix("src:").substringBefore("::")
        val trackId = videoId.substringAfter("::", "")
        if (!QqSourceIdentity.matches(configId)) return@runCatching null
        trackId.takeIf { it.length in 8..20 && it.all(Char::isLetterOrDigit) }
    }.getOrNull()

    /**
     * 没有 mid 时按名字搜一曲 mid：候选必须报出对得上的歌名，时长落在
     * [DURATION_TOLERANCE_SECONDS] 内，取时长最近的一条。
     */
    private fun searchMid(title: String, artist: String, durationMs: Long): String? {
        val query = listOf(title, artist).filter { it.isNotBlank() }.joinToString(" ")
        if (query.isBlank()) return null
        val payload = buildJsonObject {
            put("comm", buildJsonObject {
                put("ct", 19)
                put("cv", 1859)
                put("uin", "0")
            })
            put("req", buildJsonObject {
                put("module", "music.search.SearchCgiService")
                put("method", "DoSearchForQQMusicDesktop")
                put("param", buildJsonObject {
                    put("num_per_page", 8)
                    put("page_num", 1)
                    put("query", query)
                    put("search_type", 0)
                })
            })
        }
        val url = SEARCH_PATH.toHttpUrl().newBuilder()
            .addQueryParameter("data", payload.toString())
            .build()
        val body = get(url.toString()) ?: return null
        return pickMid(body, title, (durationMs / 1000).toInt())
    }

    /** [pickMid] 的纯函数部分，独立可测。 */
    internal fun pickMid(searchJson: String, title: String, seconds: Int): String? = runCatching {
        val list = Json.parseToJsonElement(searchJson).jsonObject["req"]
            ?.jsonObject?.get("data")?.jsonObject
            ?.get("body")?.jsonObject
            ?.get("song")?.jsonObject
            ?.get("list") as? JsonArray ?: return@runCatching null
        list.mapNotNull { it as? JsonObject }
            .filter { row ->
                val name = row["name"]?.jsonPrimitive?.contentOrNull
                    ?: row["title"]?.jsonPrimitive?.contentOrNull
                lyricsTitlesMatch(title, name)
            }
            .filter { row ->
                val duration = row["interval"]?.jsonPrimitive?.intOrNull ?: 0
                seconds <= 0 || duration <= 0 || abs(duration - seconds) <= DURATION_TOLERANCE_SECONDS
            }
            .minByOrNull { row ->
                val duration = row["interval"]?.jsonPrimitive?.intOrNull ?: 0
                if (seconds > 0 && duration > 0) abs(duration - seconds) else 0
            }
            ?.let { row -> row["mid"]?.jsonPrimitive?.contentOrNull }
            ?.takeIf { it.length in 8..20 && it.all(Char::isLetterOrDigit) }
    }.getOrNull()

    /** `fcg_query_lyric_new.fcg` 的 JSON：`lyric` 是整段 LRC，`retcode` 非 0 即无词。 */
    internal fun parseLyricResponse(json: String): String? = runCatching {
        val root = Json.parseToJsonElement(json).jsonObject
        val retcode = root["retcode"]?.jsonPrimitive?.contentOrNull
        if (retcode != null && retcode != "0") return@runCatching null
        val lyric = root["lyric"]?.jsonPrimitive?.contentOrNull
        lyric?.takeIf { it.isNotBlank() && it.contains('[') }
    }.getOrNull()

    /**
     * 把原始 LRC 清成可唱的行：剔掉制作名单，以及开头那行「歌名 - 歌手」
     * 页眉（只在它是第一条有拍子的行、拍子在 0 秒附近且文字确实以歌名开头
     * 时才剔，避免误伤正文）。
     */
    internal fun cleanLyric(raw: String, title: String, artist: String): List<LyricLine> {
        val parsed = LrcLib.parseLrc(raw)
        val withoutCredits = parsed.filterNot { CREDIT_LINE.containsMatchIn(it.text) }
        val firstReal = withoutCredits.indexOfFirst { !it.isGap }
        if (firstReal < 0) return emptyList()
        val candidate = withoutCredits[firstReal]
        if (candidate.timeMs <= 1_500L && isHeaderLine(candidate.text, title, artist)) {
            return withoutCredits.filterIndexed { index, _ -> index != firstReal }
        }
        return withoutCredits
    }

    private fun isHeaderLine(text: String, title: String, artist: String): Boolean {
        val want = title.normalizeForLyricsMatch()
        if (want.isEmpty()) return false
        val got = text.normalizeForLyricsMatch()
        if (!got.startsWith(want)) return false
        val performers = artist.split(',', '/', '&', '、')
            .map { it.normalizeForLyricsMatch() }
            .filter { it.isNotEmpty() }
        // 归一化把「 - 」这类分隔符都去掉了，页眉归一化后就是 歌名+歌手+…
        return got.length > want.length && (performers.isEmpty() || performers.any { got.contains(it) })
    }

    private fun fetchLyric(mid: String): String? {
        val url = LYRIC_PATH.toHttpUrl().newBuilder()
            .addQueryParameter("songmid", mid)
            .addQueryParameter("format", "json")
            .addQueryParameter("nobase64", "1")
            .addQueryParameter("g_tk", "5381")
            .build()
        val body = get(url.toString()) ?: return null
        return parseLyricResponse(body)
    }

    private fun get(url: String): String? {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", UA)
            .header("Referer", REFERER)
            .build()
        return Http.client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) null else response.body?.string()
        }
    }
}
