package com.music.bitchord.data

import com.music.bitchord.data.model.Song
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.time.Instant
import java.time.ZoneOffset

/**
 * The song info a plugin-source track can't state for itself, read out of
 * NetEase Cloud Music's catalogue.
 *
 * A module or addon row answers with only what its catalogue search carried —
 * title, byline, album name — so opening Song Info on one filled every
 * standard row with "暂无信息". YouTube ids reach their own watch page for the
 * real numbers; plugin rows (`src:…` keys, [SourceRegistry.trackKey]) had no
 * equivalent. This is that equivalent: one search of NetEase's catalogue for
 * "title artist", the best match by title, artist and duration, then the
 * album name, its release date and the song's comment count off the matched
 * row.
 *
 * Matched hard or not at all. A fuzzy match would print the wrong album on
 * the sheet, which reads as fact and is worse than "暂无信息" — so the title
 * must still match after normalising (bracketed qualifiers such as
 * "(Live)"/"（Explicit）" stripped, and the shorter side must be a real part
 * of the longer, not a two-character accident), and unless the plugin row
 * named no artist at all, one of NetEase's artists must appear in that
 * byline. Duration only breaks ties between survivors; a live take that
 * clears both gates can still win, as it can on YouTube's own page.
 *
 * Nothing here is asked for until the listener opens Song Info on such a
 * track — playback, and the queue behind it, never touches this. Matches and
 * misses alike are remembered per track for the session, so reopening the
 * sheet costs nothing and a song NetEase has no answer for doesn't get
 * searched again and again.
 */
object NetEaseSongInfo {
    private const val TAG = "BitChord"

    // NetEase's classic public web API. It answers plain JSON to anyone with a
    // browser-shaped User-Agent and its own Referer; no login, no signing.
    private const val SEARCH_URL = "https://music.163.com/api/search/get/web"
    private const val COMMENTS_URL = "https://music.163.com/api/v1/resource/comments/R_SO_4_"

    private const val CACHE_MAX = 128

    /** NetEase publishes release dates in Beijing time; a UTC date would drift a day at midnight releases. */
    private val ZONE_BEIJING: ZoneOffset = ZoneOffset.ofHours(8)

    /** Browser-shaped on purpose: NetEase's classic web API answers plain JSON to a browser and nothing else. */
    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0 Safari/537.36"

    private val json = Json { isLenient = true; ignoreUnknownKeys = true }

    private val client = HttpClient(OkHttp) {
        engine { preconfigured = Http.client }
        install(HttpTimeout) { requestTimeoutMillis = 10_000 }
    }

    /** One row of the catalogue's answer, as far as this endpoint states it. */
    internal data class Candidate(
        val songId: Long,
        val name: String,
        val artistNames: List<String>,
        val albumName: String?,
        val publishTimeMs: Long?,
        val durationMs: Long?,
    )

    /** What the sheet gets for a matched track; every field optional on its own. */
    data class Match(
        val album: String?,
        val releaseDate: String?,
        val comments: String?,
    )

    private val cache = object : LinkedHashMap<String, Match?>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Match?>): Boolean = size > CACHE_MAX
    }

    suspend fun load(song: Song): Match? = withContext(Dispatchers.IO) {
        synchronized(cache) { cache[song.videoId] }?.let { return@withContext it }
        val match = try {
            match(song)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            TrackLog.w(TAG, "NetEase song info lookup failed for ${song.videoId}: ${e.message}")
            null
        }
        synchronized(cache) { cache[song.videoId] = match }
        match
    }

    private suspend fun match(song: Song): Match? {
        val query = listOf(song.title, song.artist).filter { it.isNotBlank() }.joinToString(" ").trim()
        if (query.isEmpty()) return null
        val best = pickBest(search(query), song.title, song.artist, song.durationText?.let(::parseDurationSec))
            ?: return null
        val comments = try {
            commentTotal(best.songId)
        } catch (e: Exception) {
            TrackLog.w(TAG, "NetEase comment count failed for ${best.songId}: ${e.message}")
            null
        }
        return Match(
            album = best.albumName?.takeIf { it.isNotBlank() },
            releaseDate = best.publishTimeMs?.let(::releaseDateOf),
            comments = comments?.let(::formatComments),
        )
    }

    // ── NetEase's answers ────────────────────────────────────────────────

    private suspend fun search(query: String): List<Candidate> {
        val response = client.get(SEARCH_URL) {
            header(HttpHeaders.UserAgent, USER_AGENT)
            header(HttpHeaders.Referrer, "https://music.163.com")
            parameter("s", query)
            parameter("type", "1") // songs
            parameter("limit", "10")
            parameter("offset", "0")
        }
        if (response.status != HttpStatusCode.OK) {
            TrackLog.w(TAG, "NetEase search answered HTTP ${response.status.value}")
            return emptyList()
        }
        val root = runCatching { json.parseToJsonElement(response.bodyAsText()) as? JsonObject }.getOrNull()
            ?: return emptyList()
        // A blocked request answers 200 with an error body: `{"code":460,"msg":"..."}`.
        if ((root.long("code") ?: 200L) != 200L) return emptyList()
        // `result` is an object holding the songs array, not the array itself.
        val songs = root.obj("result")?.obj("songs") as? JsonArray ?: return emptyList()
        return songs.mapNotNull { (it as? JsonObject)?.let(::parseCandidate) }
    }

    internal fun parseCandidate(row: JsonObject): Candidate? {
        val id = row.long("id") ?: return null
        val name = row.str("name")?.takeIf { it.isNotBlank() } ?: return null
        val artists = row.array("artists")
            ?.mapNotNull { (it as? JsonObject)?.str("name") }
            ?.filter { it.isNotBlank() }
            .orEmpty()
        val album = row.obj("album") as? JsonObject
        return Candidate(
            songId = id,
            name = name,
            artistNames = artists,
            albumName = album?.str("name")?.takeIf { it.isNotBlank() },
            publishTimeMs = album?.long("publishTime"),
            durationMs = row.long("duration"),
        )
    }

    /** The song's comment total; NetEase's comments are as much a fact about the song as its album. */
    private suspend fun commentTotal(songId: Long): Long? {
        val response = client.get("$COMMENTS_URL$songId") {
            header(HttpHeaders.UserAgent, USER_AGENT)
            header(HttpHeaders.Referrer, "https://music.163.com")
            parameter("limit", "1")
        }
        if (response.status != HttpStatusCode.OK) return null
        val root = runCatching { json.parseToJsonElement(response.bodyAsText()) as? JsonObject }.getOrNull()
            ?: return null
        return root.long("total")?.takeIf { it >= 0 }
    }

    // ── Matching ─────────────────────────────────────────────────────────

    /**
     * The row to print, or none. Title and artist are hard gates; duration
     * only orders the survivors, exact title spellings ahead of loose ones.
     */
    internal fun pickBest(
        candidates: List<Candidate>,
        title: String,
        artist: String,
        durationSec: Long?,
    ): Candidate? {
        val core = coreTitle(title)
        if (core.isEmpty()) return null
        return candidates.asSequence()
            .filter { titlesMatch(core, coreTitle(it.name)) }
            .filter { artistMatches(it.artistNames, artist) }
            .minByOrNull { candidate ->
                val exact = if (normalize(title) == normalize(candidate.name)) 0L else 1L
                val diff = if (durationSec != null && candidate.durationMs != null) {
                    kotlin.math.abs(candidate.durationMs / 1000 - durationSec)
                } else Long.MAX_VALUE
                exact * 1_000_000L + diff
            }
    }

    internal fun titlesMatch(a: String, b: String): Boolean {
        if (a.isEmpty() || b.isEmpty()) return false
        if (a == b) return true
        val (short, long) = if (a.length <= b.length) a to b else b to a
        // A real part of the longer title, not a two-character accident inside it.
        return long.contains(short) && short.length * 5 >= long.length * 3
    }

    internal fun artistMatches(candidateArtists: List<String>, byline: String): Boolean {
        val tokens = byline.split(',', '，', '/', '&', '、', ';', '；', '+')
            .map(::normalize)
            .filter { it.isNotEmpty() }
        // The plugin row named nobody: title and duration have to carry the match alone.
        if (tokens.isEmpty()) return true
        return candidateArtists.any { candidate ->
            val name = normalize(candidate)
            name.isNotEmpty() && tokens.any { token ->
                when {
                    name == token -> true
                    // Containment only counts when the shorter side is a real
                    // name ("周" inside "周杰伦" is not Jay Chou answering).
                    name.length >= 2 && token.contains(name) -> true
                    token.length >= 2 && name.contains(token) -> true
                    else -> false
                }
            }
        }
    }

    // ── Normalising ──────────────────────────────────────────────────────

    /** A title with its bracketed qualifier gone: "晴天 (Live)" is the song 晴天 here. */
    internal fun coreTitle(title: String): String =
        normalize(BRACKETED.replace(title, " "))

    /** Lowercase, and without the marks spacing and punctuation leave behind. */
    internal fun normalize(text: String): String =
        text.lowercase().replace(PUNCTUATION, "")

    /** "(Live)", "（Explicit）", "[Remaster]" and friends — qualifiers, not the title. */
    private val BRACKETED = Regex("[（(【\\[][^（(【\\[\\]）)】\\]]*[）)】\\]]")

    private val PUNCTUATION = Regex("[\\s\\p{Punct}\\u3000-\\u303F\\uFF00-\\uFF0F\\uFF1A-\\uFF1F\\uFF3B-\\uFF40]+")

    // ── Shaping the facts ────────────────────────────────────────────────

    internal fun releaseDateOf(publishTimeMs: Long): String? {
        if (publishTimeMs <= 0) return null
        val date = Instant.ofEpochMilli(publishTimeMs).atZone(ZONE_BEIJING).toLocalDate()
        return date.takeIf { it.year in 1900..2100 }?.toString()
    }

    internal fun formatComments(total: Long): String = compactCount(total.toString())

    /** "4:30" → 270, "1:02:03" → 3723; anything the tags never stated stays unknown. */
    internal fun parseDurationSec(text: String): Long? {
        val parts = text.trim().split(':').map { it.toLongOrNull() ?: return null }
        if (parts.isEmpty() || parts.any { it < 0 }) return null
        return parts.fold(0L) { acc, part -> acc * 60 + part }.takeIf { it > 0 }
    }

    // ── Lenient reading ──────────────────────────────────────────────────

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull

    private fun JsonObject.array(key: String): JsonArray? = this[key] as? JsonArray

    private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
}
