package com.music.bitchord.playback

import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.listentogether.ListenTogether
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.QueueTier
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.playback.QueueCoordinator.asQueueEntry
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Base64

/** Most AutoPlay-suggested tracks kept queued ahead of the current one at once. */
const val MAX_QUEUED_AUTOPLAY = 10

/**
 * Whether AutoPlay is on for the music this device is playing.
 *
 * In a party it is the party's setting and not this phone's: AutoPlay is shared
 * there, so one member's preference cannot be what decides. [localPreference] is
 * `AppSettings.autoplay` and applies everywhere else.
 *
 * Shared by the playback service and by every surface that draws the toggle,
 * because they went their own ways once and the result was a button that lied:
 * the player read the local preference while the service obeyed the party's, so
 * a listener could sit under "AutoPlay on" getting no suggestions at all, press
 * it, and watch the label stay exactly as it was.
 */
fun autoplayEnabledFor(party: ListenTogether.State, localPreference: Boolean): Boolean =
    if (party.inParty) party.playback.autoplayEnabled else localPreference

/**
 * The one device in a party that tops the queue up, or null if there is none.
 *
 * Everybody runs this over the same membership and gets the same answer, which
 * is what stops five phones appending five different sets of suggestions to one
 * queue. The host supplies while it is connected; otherwise the lowest member id
 * takes over, chosen for being stable rather than for meaning anything.
 *
 * Except in a party locked to its host, where there is no stand-in. The server
 * refuses a `queueAdd` from a listener outright — `host_only`, whatever the
 * listener believes it is doing — so electing one produced a control that was
 * always refused, an error on that listener's phone and suggestions for nobody.
 * Returning null instead lets AutoPlay wait for the host, which is what the
 * party's own policy already says should happen.
 */
fun autoplaySupplierId(party: ListenTogether.State): String? {
    if (!party.inParty) return null
    val host = party.members.firstOrNull { it.isHost && it.connected }?.memberId
    if (party.hostOnlyControl) return host
    return host ?: party.members.asSequence()
        .filter { it.connected }
        .minByOrNull { it.memberId }
        ?.memberId
}

/**
 * Whether AutoPlay should forget its last seed and try the current track again.
 *
 * A completed load normally leaves its seed behind to de-duplicate the several
 * player callbacks caused by one queue edit. If that edit leaves the current
 * track with nothing after it, however, the seed is no longer useful: keeping
 * it would make an enabled AutoPlay queue stay empty forever.
 */
fun autoplayQueueNeedsRefresh(
    enabled: Boolean,
    repeatAll: Boolean,
    currentIndex: Int,
    itemCount: Int,
    loadInProgress: Boolean,
): Boolean = enabled &&
    !repeatAll &&
    !loadInProgress &&
    currentIndex >= 0 &&
    currentIndex == itemCount - 1

/**
 * Finds the YouTube id that should seed AutoPlay for a song. Module tracks do not
 * carry YouTube ids, so they are matched on YouTube before the radio request.
 */
suspend fun youtubeSeedFor(song: Song): String? {
    if (SourceRegistry.parseTrackKey(song.videoId) == null) return song.videoId
    val target = TrackMatcher.targetOf(song)
    val query = TrackMatcher.queries(target).firstOrNull() ?: return null
    return YtMusicRepository.search(query, SearchFilter.SONGS)
        .getOrNull()
        ?.filterIsInstance<SearchResult.Track>()
        ?.map { it.song }
        ?.let { TrackMatcher.best(it, target) }
        ?.videoId
}

/**
 * Loads, de-duplicates and resolves one AutoPlay batch. The playback service is
 * the only caller for the AutoPlay toggle; the player UI's explicit radio start
 * uses this same helper for its initial station batch.
 */
suspend fun loadAutoplayTracks(
    existing: List<Song>,
    seedSong: Song,
    limit: Int = MAX_QUEUED_AUTOPLAY,
): Result<List<Song>> {
    // A source-backed seed stations from its own catalogue first: matching it
    // on YouTube needs reachability the device may not have — often the very
    // reason the listener is on the source at all — and a station that answers
    // "can't load these tracks" for every module song is worse than no row.
    // YouTube's own radio stays the fallback for when the catalogue answers
    // too thinly to stand a station up.
    if (SourceRegistry.parseTrackKey(seedSong.videoId) != null) {
        loadSourceRadioTracks(existing, seedSong, limit)
            .takeIf { it.isNotEmpty() }
            ?.let { return Result.success(it) }
    }
    val seed = youtubeSeedFor(seedSong) ?: return Result.success(emptyList())
    // A music video plays on with music videos, as YouTube Music does — unless
    // they would only be converted again, when the station's songs are the answer.
    val videos = seedSong.isVideo && seed == seedSong.videoId && !MusicOnlyPlayback.isActive()
    val related = YtMusicRepository.radio(seed, preferVideo = videos).getOrElse { return Result.failure(it) }
    val extra = QueueBuilder.extend(existing, related, limit, preferVideos = videos)
    if (extra.isEmpty()) return Result.success(emptyList())

    return Result.success(extra.map {
        it.copy(
            radioName = seedSong.radioName,
            playbackSource = seedSong.playbackSource,
            playbackSourceType = seedSong.playbackSourceType,
            playbackSourceId = seedSong.playbackSourceId,
        ).asQueueEntry(QueueTier.AUTOPLAY)
    })
}

/**
 * Builds a station for a source-backed seed out of the seed's own catalogue.
 *
 * The station prefers the source's own style radio when the seed carries the
 * upstream id the convention needs ([sourceRadioQuery]): the module answers
 * with songs drawn from style playlists around the seed's title, which is
 * what "songs like this one" means across artists. Only when that comes back
 * empty does the station fall back to the seed's artist searched on the same
 * source — same-artist rows stream the same way the seed does, which is
 * better than no station even though it is the narrower answer.
 *
 * Existing queue ids are excluded so a top-up cannot repeat what is already
 * playing, and one recording under several ids — the way playlists and
 * searches list the same upload twice — is kept to a single row. Order inside
 * the station is shuffled: a playlist ranks by its curator's whim and a search
 * by its catalogue's own popularity, and a radio that always opens with the
 * same three songs is not a radio.
 */
suspend fun loadSourceRadioTracks(
    existing: List<Song>,
    seedSong: Song,
    limit: Int,
): List<Song> {
    val (configId, _) = SourceRegistry.parseTrackKey(seedSong.videoId) ?: return emptyList()
    val source = SourceRegistry.instance(configId) ?: return emptyList()
    val skipIds = existing.mapTo(mutableSetOf()) { it.videoId }.apply { add(seedSong.videoId) }
    val seenRecordings = mutableSetOf<String>().apply {
        recordingKey(seedSong.title, seedSong.artist)?.let { add(it) }
    }
    val pool = mutableListOf<Song>()

    fun collect(rows: List<Song>, skipSeedTitle: Boolean) {
        val seedTitle = seedSong.title.trim().lowercase()
        for (row in rows) {
            if (row.videoId in skipIds) continue
            val recording = recordingKey(row.title, row.artist)
            if (recording != null && recording in seenRecordings) continue
            skipIds += row.videoId
            if (recording != null) seenRecordings += recording
            if (skipSeedTitle && row.title.trim().lowercase() == seedTitle) continue
            pool += row
        }
    }

    // The style pass is the station; it is only skipped when the seed carries
    // no upstream id at all. The same title as the seed is skipped here: a
    // playlist route still lists covers of the seed's own song, and a station
    // that opens with other versions of the song that seeded it has misread
    // its one job.
    sourceRadioQuery(seedSong.videoId)?.let { query ->
        collect(
            runCatching { source.search(query, limit = limit * 2) }.getOrDefault(emptyList()),
            skipSeedTitle = true,
        )
    }
    // The artist pass is a fallback for sources that don't know the radio
    // convention (or whose style answer came back empty), not a top-up: a
    // station padded with the seed's own artist is the answer the style pass
    // exists to avoid.
    if (pool.isEmpty() && seedSong.artist.isNotBlank()) {
        collect(
            runCatching { source.search(seedSong.artist, limit = limit * 2) }.getOrDefault(emptyList()),
            skipSeedTitle = false,
        )
    }
    if (pool.isEmpty()) return emptyList()

    return pool.shuffled().take(limit).map {
        it.copy(
            radioName = seedSong.radioName,
            playbackSource = seedSong.playbackSource,
            playbackSourceType = seedSong.playbackSourceType,
            playbackSourceId = seedSong.playbackSourceId,
        ).asQueueEntry(QueueTier.AUTOPLAY)
    }
}

/** One recording regardless of which upload or id carries it. */
private fun recordingKey(title: String, artist: String): String? =
    title.trim().lowercase().takeIf { it.isNotEmpty() }?.let { t ->
        artist.trim().lowercase().takeIf { it.isNotEmpty() }?.let { "$t|$it" } ?: t
    }

/**
 * The query that asks the seed's source for a style station, or null when the
 * seed's upstream identity cannot be read.
 *
 * Xinghai-style track ids pack `{p, id, name, ...}` as base64url JSON behind
 * the "xh1." prefix, and the module answers a "radio:<id>||<name>" query with
 * songs from style playlists around the title. The base64 is unpadded — the
 * module's own encoder omits it — so it is padded back before decoding. Any
 * module that doesn't pack ids this way gets null and the artist fallback.
 */
private fun sourceRadioQuery(videoId: String): String? {
    val trackId = SourceRegistry.parseTrackKey(videoId)?.second ?: return null
    if (!trackId.startsWith(XINGHAI_TRACK_PREFIX)) return null
    return runCatching {
        val packed = trackId.substring(XINGHAI_TRACK_PREFIX.length)
        val padded = packed + "=".repeat((4 - packed.length % 4) % 4)
        val payload = String(Base64.getUrlDecoder().decode(padded), Charsets.UTF_8)
        val meta = Json.parseToJsonElement(payload).jsonObject
        val id = meta["id"]?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
            ?: return@runCatching null
        val name = meta["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (name.isNotBlank()) "radio:$id||$name" else "radio:$id"
    }.getOrNull()
}

private const val XINGHAI_TRACK_PREFIX = "xh1."
