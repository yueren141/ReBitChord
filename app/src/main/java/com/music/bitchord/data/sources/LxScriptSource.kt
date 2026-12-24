package com.music.bitchord.data.sources

import com.music.bitchord.data.LxScriptStore
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.sources.module.LxScriptRuntime
import com.music.bitchord.data.sources.module.ModuleSearchResponse
import com.music.bitchord.data.sources.module.ModuleStreamResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * [REBITCHORD-PATCH] A [MusicSource] backed by one imported LX (洛雪)
 * music-source script.
 *
 * The script lives in [LxScriptStore]; [SourceConfig.baseUrl] carries its
 * store id. Search goes through the adapter's built-in anonymous platform
 * search (wy/kg — LX scripts resolve URLs, they don't search), and streaming
 * hands the platform's musicInfo to the script's musicUrl handler. Track ids
 * are self-contained (`b64:<payload>`), so nothing has to survive between a
 * search and a stream call.
 *
 * Quality maps LOSSLESS→flac, HIGH→320k, LOW→128k — the tiers LX scripts
 * understand, regardless of what a script declares in its sources block:
 * a script asked for a tier it doesn't support answers with an error, which
 * [stream] turns into a miss and [SourceResolver] moves past.
 */
class LxScriptSource(
    override val config: SourceConfig,
) : MusicSource, SourceRegistry.ConfigBacked {

    override val configId: String get() = config.id
    override val kind: SourceKind get() = SourceKind.LX_SCRIPT
    override val displayName: String get() = config.displayName

    private val json = Json { isLenient = true; ignoreUnknownKeys = true; explicitNulls = false }

    private fun script(): LxScriptStore.LxScript? =
        LxScriptStore.get(config.baseUrl).takeIf { it?.enabled == true }

    private suspend fun ensureLoaded(script: LxScriptStore.LxScript): Boolean =
        withContext(Dispatchers.IO) {
            val load = LxScriptRuntime.load(script.id, LxScriptStore.parseHeader(script.code), script.code)
            load.fold(
                onSuccess = { true },
                onFailure = { e ->
                    TrackLog.w(TAG, "${config.displayName}: script load failed — ${e.message}")
                    false
                },
            )
        }

    override suspend fun health(): SourceHealth = withContext(Dispatchers.IO) {
        val script = script()
            ?: return@withContext SourceHealth.Rejected("The LX script was removed or disabled")
        ensureLoaded(script)
        LxScriptRuntime.searchTracks(script.id, "health", 1).fold(
            onSuccess = {
                val platforms = LxScriptRuntime.declaredPlatforms(script.code)
                val searchable = platforms.filter { it == "wy" || it == "kg" }
                SourceHealth.Ok(
                    if (searchable.isEmpty()) "Script loaded — no searchable platform (wy/kg)"
                    else "Ready · ${searchable.joinToString("/").uppercase(Locale.ROOT)} search",
                )
            },
            onFailure = { e -> SourceHealth.Unreachable(e.message ?: "Script failed to load") },
        )
    }

    override suspend fun search(
        query: String,
        limit: Int,
        waitForAll: Boolean,
        request: StreamRequest?,
        target: TrackMatcher.Target?,
    ): List<Song> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        val script = script() ?: return@withContext emptyList()
        if (!ensureLoaded(script)) return@withContext emptyList()

        val response = LxScriptRuntime.searchTracks(script.id, query, limit.coerceAtMost(20))
            .getOrElse { e ->
                TrackLog.w(TAG, "${config.displayName}: search failed — ${e.message}")
                return@withContext emptyList()
            }
        val parsed = runCatching { json.decodeFromString<ModuleSearchResponse>(response) }.getOrElse { e ->
            TrackLog.w(TAG, "${config.displayName}: search response unreadable — ${e.message}")
            return@withContext emptyList()
        }
        parsed.tracks.mapNotNull { track ->
            if (track.id.isBlank() || track.title.isBlank()) return@mapNotNull null
            Song(
                // The self-contained payload rides in the id; stream() decodes it.
                videoId = SourceRegistry.trackKey(config.id, track.id),
                title = track.title,
                artist = track.artist,
                thumbnailUrl = null,
                albumName = track.album.ifBlank { null },
                durationText = track.duration.takeIf { it > 0 }
                    ?.let { "${it / 60}:${"%02d".format(Locale.ROOT, it % 60)}" },
                sourceQuality = track.audioQuality.ifBlank { null },
            )
        }
    }

    override suspend fun stream(trackId: String, request: StreamRequest): SourceStream? =
        withContext(Dispatchers.IO) {
            val script = script() ?: return@withContext null
            if (!ensureLoaded(script)) return@withContext null
            val quality = when (request) {
                is StreamRequest.Lossless -> "LOSSLESS"
                is StreamRequest.Capped -> if (request.maxKbps >= 320) "HIGH" else "LOW"
                StreamRequest.Best -> "HIGH"
            }
            val response = LxScriptRuntime.getStreamUrl(script.id, trackId, quality)
                .getOrElse { e ->
                    TrackLog.w(TAG, "${config.displayName}: stream failed — ${e.message}")
                    return@withContext null
                }
            val parsed = runCatching { json.decodeFromString<ModuleStreamResponse>(response) }.getOrNull()
                ?: return@withContext null
            val url = parsed.streamUrl?.trim().takeUnless { it.isNullOrEmpty() } ?: return@withContext null
            SourceStream(url = url)
        }

    private companion object {
        const val TAG = "BitChord"
    }
}
