package com.music.bitchord.data.lyrics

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
import okhttp3.Request
import java.util.Base64
import kotlin.math.abs
import com.music.bitchord.data.Http

/**
 * Line-synced lyrics from NetEase Cloud Music's public song/lyric endpoint —
 * the very catalogue these module tracks play from, so its Chinese coverage
 * is what the other sources' searches only approximate, and what it has for a
 * brand-new local release the volunteer databases will not see for months.
 *
 * Two routes, in order of trust:
 * - A module track carries its own NetEase id packed inside its track key
 *   ("src:<config>::xh1.<base64url JSON {p,id,...}>"), so the words are
 *   looked up on the exact recording. Nothing to fuzzy-match, nothing to
 *   mis-sing — the id comes from the search that queued the song.
 * - Anything else, or a key this build can't unpack, falls back to a name
 *   search whose winner must report the requested title — the same rule
 *   [lyricsTitlesMatch] enforces for KuGou's fallback — and land within the
 *   [DURATION_TOLERANCE_SECONDS] the duration alone has already proven it
 *   needs (see [KuGou.searchSongs]).
 */
object NetEase {

    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
        "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"
    private const val DURATION_TOLERANCE_SECONDS = 8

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
    ): List<LyricLine>? = withContext(Dispatchers.IO) {
        val id = neteaseIdFrom(videoId)
            ?: searchSongId(title, artist, durationMs)
            ?: return@withContext null
        fetchLyric(id)?.let { lrc ->
            LrcLib.parseLrc(lrc)
                .filterNot { CREDIT_LINE.containsMatchIn(it.text) }
                .takeIf { lines -> lines.any { !it.isGap } }
        }
    }

    /** The exact recording, straight from the playing track's own identity. */
    private fun neteaseIdFrom(videoId: String): String? = runCatching {
        val trackId = videoId.substringAfter("::", "")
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
        val body = get(url.toString()) ?: return null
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

    private fun fetchLyric(id: String): String? {
        val url = "https://music.163.com/api/song/lyric".toHttpUrl().newBuilder()
            .addQueryParameter("id", id)
            .addQueryParameter("lv", "1")
            .addQueryParameter("kv", "1")
            .addQueryParameter("tv", "-1")
            .build()
        val body = get(url.toString()) ?: return null
        return runCatching {
            Json.parseToJsonElement(body).jsonObject["lrc"]
                ?.jsonObject?.get("lyric")?.jsonPrimitive?.contentOrNull
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    private fun get(url: String): String? {
        val request = Request.Builder().url(url)
            .header("User-Agent", UA)
            .header("Referer", "https://music.163.com")
            .build()
        return Http.client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) null else response.body?.string()
        }
    }
}
