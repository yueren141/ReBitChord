package com.music.bitchord.data.lyrics

import com.music.bitchord.data.Http
import com.music.bitchord.data.netease.NeteaseAuthCookies
import com.music.bitchord.data.netease.NeteaseCrypto
import com.music.bitchord.data.netease.NeteaseSourceIdentity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Base64
import kotlin.math.abs

/**
 * Line- and word-synced lyrics from NetEase Cloud Music.
 *
 * Two routes, in order of trust:
 * - The playing track carries its own NetEase id: either the module's packed
 *   `xh1.<base64url JSON {p,id,...}>`, or the built-in source's plain numeric
 *   id in `src:<config>::<id>`. The words are looked up on the exact recording,
 *   so the lyrics are an [exact] match — no name search, no cover-version risk.
 * - Anything else falls back to a name search whose winner must report the
 *   requested title and land within [DURATION_TOLERANCE_SECONDS]; that is a
 *   [fuzzy] match and reported as such to the player UI.
 *
 * The eapi lyric endpoint carries a `yv:1` request for yrc per-character
 * timings, which NetEase only hands out to a signed-in session. Anonymous
 * listeners still get the exact line-synced lrc; after QR sign-in the same
 * request upgrades to word-synced yrc automatically via [NeteaseAuthCookies].
 */
object NetEase {

    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
        "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"
    private const val DESKTOP_UA = "Mozilla/5.0 (Windows NT 10.0; WOW64) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Safari/537.36 Chrome/91.0.4472.164 NeteaseMusicDesktop/3.1.17.204416"
    private const val DURATION_TOLERANCE_SECONDS = 8
    private const val EAPI_LYRIC_PATH = "/eapi/song/lyric/v1"

    /** What came back from a lyric lookup, and how confidently it was matched. */
    data class Found(val lines: List<LyricLine>, val exact: Boolean)

    private val YRC_LINE = Regex("""^\[(\d+),(\d+)\](.*)$""")
    private val YRC_TOKEN = Regex("""\((\d+),(\d+),([^)]*)\)""")

    /**
     * The endpoint's LRC opens with the recording's credits — 作词 / 作曲 /
     * 编曲 / 制作人 and friends — each on its own timed line. Timing they
     * have; words to sing they don't, and four of them ahead of the first
     * verse reads as a broken station.
     */
    private val CREDIT_LINE =
        Regex("""^\s*(作词|作曲|编曲|作詞|作曲|改編|改编|填詞|填词|混音|混銷|母带|母帶|监制|監製|制作人|製作人|出品|出品人|录音|錄音|录音师|和声|和聲|吉他|贝斯|貝斯|键盘|鍵盤|鼓|弦乐|弦樂|配唱|录音棚|錄音棚|OP|SP)\s*[:：]""")

    suspend fun lyrics(
        title: String,
        artist: String,
        durationMs: Long,
        videoId: String,
    ): Found? = withContext(Dispatchers.IO) {
        val exactId = neteaseIdFrom(videoId)
        val id = exactId ?: searchSongId(title, artist, durationMs) ?: return@withContext null
        val found = fetchEapiLyric(id) ?: fetchLegacyLyric(id)
        found?.let { lines ->
            Found(
                lines = lines.filterNot { CREDIT_LINE.containsMatchIn(it.text) }
                    .takeIf { lines -> lines.any { !it.isGap } }
                    ?: emptyList(),
                exact = exactId != null,
            )
        }?.takeIf { it.lines.isNotEmpty() }
    }

    /** The exact recording, straight from the playing track's own identity. */
    internal fun neteaseIdFrom(videoId: String): String? = runCatching {
        val trackId = videoId.substringAfter("::", "")
        if (videoId.startsWith("src:") && videoId.contains("::")) {
            val configId = videoId.removePrefix("src:").substringBefore("::")
            // The built-in NetEase source packs a plain numeric song id; other
            // sources' numeric ids are NOT NetEase ids, and a legacy module's
            // xh1. payload still needs the branch below.
            if (NeteaseSourceIdentity.matches(configId) && trackId.all(Char::isDigit)) {
                return@runCatching trackId.takeIf { it.isNotEmpty() }
            }
        }
        if (!trackId.startsWith("xh1.")) return@runCatching null
        val packed = trackId.substringAfter("xh1.")
        // The module's own encoder omits the padding.
        val padded = packed + "=".repeat((4 - packed.length % 4) % 4)
        val meta = Json.parseToJsonElement(
            String(Base64.getUrlDecoder().decode(padded), Charsets.UTF_8),
        ).jsonObject
        if (meta["p"]?.jsonPrimitive?.contentOrNull != "wy") return@runCatching null
        val id = meta["id"]?.jsonPrimitive?.contentOrNull ?: return@runCatching null
        id.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
    }.getOrNull()

    /**
     * A name search for tracks that don't carry their NetEase id with them.
     * The winner must name the song it was asked for, and land within the
     * duration tolerance — a common title's first result is as likely to be
     * a cover as the right recording.
     */
    private fun searchSongId(title: String, artist: String, durationMs: Long): String? {
        val seconds = (durationMs / 1000).toInt()
        val query = listOf(title, artist).filter { it.isNotBlank() }.joinToString(" ")
        if (query.isBlank()) return null
        val url = "https://music.163.com/api/search/get/web".toHttpUrl().newBuilder()
            .addQueryParameter("s", query)
            .addQueryParameter("type", "1")
            .addQueryParameter("limit", "8")
            .addQueryParameter("offset", "0")
            .build()
        val body = get(url.toString(), UA) ?: return null
        val songs = runCatching {
            Json.parseToJsonElement(body).jsonObject["result"]
                ?.jsonObject?.get("songs") as? JsonArray
        }.getOrNull() ?: return null
        return songs.mapNotNull { it as? JsonObject }
            .filter { lyricsTitlesMatch(title, it["name"]?.jsonPrimitive?.contentOrNull) }
            .filter {
                val ms = it["duration"]?.jsonPrimitive?.doubleOrNull ?: 0.0
                ms <= 0.0 || abs(ms / 1000.0 - seconds) <= DURATION_TOLERANCE_SECONDS
            }
            .minByOrNull {
                val ms = it["duration"]?.jsonPrimitive?.doubleOrNull ?: 0.0
                abs(ms / 1000.0 - seconds)
            }
            ?.get("id")?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
    }

    /**
     * eapi lyric request, signed in when [NeteaseAuthCookies] has credentials.
     *
     * `yv:1` asks for yrc per-character timings; without a login the server
     * only fills `lrc.lyric`, so we take yrc when present and fall back to lrc
     * on the same response. A legacy plain-API request is the last resort.
     */
    private fun fetchEapiLyric(id: String): List<LyricLine>? {
        val cookies = NeteaseAuthCookies.current()
        val payload = NeteaseCrypto.neteasePayload(
            "id" to id,
            "cp" to "false",
            "lv" to "0",
            "tv" to "1",
            "rv" to "0",
            "yv" to "1",
            "ytv" to "1",
            "yrv" to "0",
        )
        // cp is a boolean in the desktop client's eapi payload, not a string.
        val rawPayload = payload.replace("\"cp\":\"false\"", "\"cp\":false")
        val body = NeteaseCrypto.eapiParams(EAPI_LYRIC_PATH, rawPayload)
        val form = "params=" + java.net.URLEncoder.encode(body, "UTF-8")
        val headers = buildMap {
            put("Content-Type", "application/x-www-form-urlencoded")
            put("Referer", "https://music.163.com")
            put("User-Agent", DESKTOP_UA)
            if (cookies.isNotEmpty()) {
                put("Cookie", cookies.entries.joinToString("; ") { "${it.key}=${it.value}" })
            }
        }
        val response = post("https://interface.music.163.com$EAPI_LYRIC_PATH", form, headers)
            ?: return null
        val root = runCatching { Json.parseToJsonElement(response).jsonObject }.getOrNull()
            ?: return null
        if (root["code"]?.jsonPrimitive?.contentOrNull != "200") return null

        val yrc = root["yrc"]?.jsonObject?.get("lyric")?.jsonPrimitive?.contentOrNull
        val parsedYrc = yrc?.takeIf { it.isNotBlank() }?.let(::parseYrc)
        if (!parsedYrc.isNullOrEmpty()) return parsedYrc

        val lrc = root["lrc"]?.jsonObject?.get("lyric")?.jsonPrimitive?.contentOrNull
        return lrc?.takeIf { it.isNotBlank() }?.let { LrcLib.parseLrc(it) }
    }

    /** [REBITCHORD-PATCH] yrc lines: `[start,dur](start,dur,char)(start,dur,char)…`. */
    internal fun parseYrc(source: String): List<LyricLine> {
        val lines = ArrayList<LyricLine>()
        for (raw in source.lineSequence()) {
            val match = YRC_LINE.matchEntire(raw.trim()) ?: continue
            val lineStart = match.groupValues[1].toLongOrNull() ?: continue
            val tokens = YRC_TOKEN.findAll(match.groupValues[3]).toList()
            if (tokens.isEmpty()) continue
            val runs = tokens.mapNotNull { token ->
                val start = token.groupValues[1].toLongOrNull() ?: return@mapNotNull null
                val dur = token.groupValues[2].toLongOrNull() ?: return@mapNotNull null
                val text = token.groupValues[3]
                TimedRun(start, start + dur, text)
            }
            if (runs.isEmpty()) continue
            val text = runs.joinToString("") { it.raw }
            lines.add(LyricLine(lineStart, text, words = wordsFromRuns(runs)))
        }
        return lines
    }

    private fun fetchLegacyLyric(id: String): List<LyricLine>? {
        val url = "https://music.163.com/api/song/lyric".toHttpUrl().newBuilder()
            .addQueryParameter("id", id)
            .addQueryParameter("lv", "1")
            .addQueryParameter("kv", "1")
            .addQueryParameter("tv", "-1")
            .build()
        val body = get(url.toString(), UA) ?: return null
        val lrc = runCatching {
            Json.parseToJsonElement(body).jsonObject["lrc"]
                ?.jsonObject?.get("lyric")?.jsonPrimitive?.contentOrNull
        }.getOrNull() ?: return null
        return LrcLib.parseLrc(lrc).takeIf { it.isNotEmpty() }
    }

    private fun get(url: String, userAgent: String, headers: Map<String, String> = emptyMap()): String? {
        val builder = Request.Builder().url(url).header("User-Agent", userAgent)
            .header("Referer", "https://music.163.com")
        headers.forEach { (k, v) -> builder.header(k, v) }
        return Http.client.newCall(builder.build()).execute().use { response ->
            if (!response.isSuccessful) null else response.body?.string()
        }
    }

    private fun post(url: String, form: String, headers: Map<String, String>): String? {
        val builder = Request.Builder().url(url)
            .post(form.toRequestBody("application/x-www-form-urlencoded".toMediaType()))
        headers.forEach { (k, v) -> builder.header(k, v) }
        return Http.client.newCall(builder.build()).execute().use { response ->
            if (!response.isSuccessful) null else response.body?.string()
        }
    }
}
