package com.music.bitchord.data

import android.content.Context
import android.content.SharedPreferences
import com.music.bitchord.data.model.LikeStatus
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Likes for tracks that no YouTube account knows about — the ones played by a
 * pluggable source (a QuickJS module such as a converted LX custom source).
 *
 * Their ids are source keys (`src:…`, see [com.music.bitchord.data.sources.
 * SourceRegistry.trackKey]), not YouTube video ids, so [com.music.bitchord.data.
 * YtMusicRepository.rate] has nothing to rate and [LikeState] — a session-scoped
 * overlay over the signed-in library — has nothing to overlay. This store is the
 * likes' actual home: persisted in its own preferences file, published as a
 * [StateFlow] for hearts, notification buttons and widgets, and holding each
 * song's row so the Library's Liked Music section can list them next to the
 * account's own likes.
 */
object LocalLikes {
    private const val PREF_NAME = "bitchord_local_likes"
    private const val KEY_ENTRIES = "likes_json"

    private lateinit var prefs: SharedPreferences
    private val lock = Any()
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private data class Entry(val status: LikeStatus, val song: Song?)

    private val _entries = MutableStateFlow<Map<String, Entry>>(emptyMap())
    private val _statuses = MutableStateFlow<Map<String, LikeStatus>>(emptyMap())
    private val _likedSongs = MutableStateFlow<List<Song>>(emptyList())

    /** Source-keyed id → rating, for hearts that must survive a restart. */
    val statuses: StateFlow<Map<String, LikeStatus>> = _statuses.asStateFlow()

    /** Songs currently liked here, newest like first, for list rows. */
    val likedSongs: StateFlow<List<Song>> = _likedSongs.asStateFlow()

    fun init(context: Context) {
        if (this::prefs.isInitialized) return
        prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        publish(load())
    }

    fun statusOf(videoId: String): LikeStatus? = _entries.value[videoId]?.status

    fun songOf(videoId: String): Song? = _entries.value[videoId]?.song

    /**
     * Records a rating for a source-backed track. INDIFFERENT removes the
     * entry — a local like is a store, not an overlay, so nothing means nothing.
     */
    fun set(videoId: String, status: LikeStatus, song: Song? = null) {
        synchronized(lock) {
            val next = _entries.value.toMutableMap()
            if (status == LikeStatus.INDIFFERENT) {
                next.remove(videoId)
            } else {
                // A like from the notification may not carry a row; keep the
                // stored one rather than downgrading a listed song to metadata-less.
                next[videoId] = Entry(status, song ?: _entries.value[videoId]?.song)
            }
            publish(next)
        }
    }

    private fun publish(next: Map<String, Entry>) {
        _entries.value = next
        _statuses.value = next.mapValues { it.value.status }
        _likedSongs.value = next.entries
            .filter { it.value.status == LikeStatus.LIKE }
            .mapNotNull { it.value.song }
            .reversed()
        if (this::prefs.isInitialized) {
            io.launch { persist(next) }
        }
    }

    private fun load(): Map<String, Entry> {
        if (!this::prefs.isInitialized) return emptyMap()
        val raw = prefs.getString(KEY_ENTRIES, null) ?: return emptyMap()
        return runCatching {
            val array = JSONArray(raw)
            buildMap {
                for (i in 0 until array.length()) {
                    val obj = array.getJSONObject(i)
                    val status = when (obj.optString("status")) {
                        "LIKE" -> LikeStatus.LIKE
                        "DISLIKE" -> LikeStatus.DISLIKE
                        else -> continue
                    }
                    put(obj.getString("videoId"), Entry(status, songFrom(obj.optJSONObject("song"))))
                }
            }
        }.getOrElse { emptyMap() }
    }

    private fun persist(next: Map<String, Entry>) {
        runCatching {
            val array = JSONArray()
            next.forEach { (id, entry) ->
                array.put(
                    JSONObject()
                        .put("videoId", id)
                        .put("status", entry.status.name)
                        .putOpt("song", entry.song?.let { songToJson(it) }),
                )
            }
            prefs.edit().putString(KEY_ENTRIES, array.toString()).apply()
        }
    }

    // ---- Song row codec: only what a list row needs to draw and play. ----

    private fun songToJson(song: Song): JSONObject = JSONObject().apply {
        put("videoId", song.videoId)
        put("title", song.title)
        put("artist", song.artist)
        putOpt("thumbnailUrl", song.thumbnailUrl)
        putOpt("durationText", song.durationText)
        putOpt("albumName", song.albumName)
    }

    private fun songFrom(obj: JSONObject?): Song? {
        if (obj == null) return null
        fun JSONObject.text(key: String): String? =
            optString(key).takeIf { it.isNotEmpty() }
        return Song(
            videoId = obj.text("videoId") ?: return null,
            title = obj.optString("title"),
            artist = obj.optString("artist"),
            thumbnailUrl = obj.text("thumbnailUrl"),
            durationText = obj.text("durationText"),
            albumName = obj.text("albumName"),
        )
    }
}
