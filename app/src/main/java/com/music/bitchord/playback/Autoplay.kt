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
 * The station is the source's own answer to "more like this": the seed's
 * artist, searched on the very source that is serving the seed, so every track
 * it returns streams the same way the seed does — no YouTube in the path at
 * all. A thin artist answer is topped up from a title search, whose rows can
 * be recordings of the seed's own song, and those are skipped rather than
 * queued: a station that opens with four versions of the song that seeded it
 * has misread its one job.
 *
 * Order inside the station is shuffled. A search ranks by its catalogue's own
 * popularity, and a radio that always opens with the same three songs is not
 * a radio. Existing queue ids are excluded so a top-up cannot repeat what is
 * already playing, and one recording under several ids — the way searches list
 * the same upload twice — is kept to a single row.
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

    if (seedSong.artist.isNotBlank()) {
        collect(
            runCatching { source.search(seedSong.artist, limit = limit * 2) }.getOrDefault(emptyList()),
            skipSeedTitle = false,
        )
    }
    if (pool.size < limit) {
        val query = listOf(seedSong.title, seedSong.artist)
            .filter { it.isNotBlank() }
            .joinToString(" ")
        if (query.isNotBlank()) {
            collect(
                runCatching { source.search(query, limit = limit * 2) }.getOrDefault(emptyList()),
                skipSeedTitle = true,
            )
        }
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
