package com.music.bitchord.data.sources.netease

import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.sources.MusicSource
import com.music.bitchord.data.sources.SourceConfig
import com.music.bitchord.data.sources.SourceHealth
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.data.sources.SourceStream
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.data.sources.StreamRequest
import com.music.bitchord.data.sources.TrackMatcher

/**
 * [REBITCHORD-PATCH] 网易云音乐聚合源——app 内置的第一方目录。
 *
 * 匿名就能搜索、能放免费曲目（实测免费歌直接给到 320k 完整流）；扫码
 * 登录后按账号权益解锁更高音质与 VIP 曲目。trackId 就是网易的歌曲 id，
 * 一个数字自含全部信息——搜索与取流之间没有别的状态要续。
 *
 * [canServeLossless] 刻意是 false：音质天花板在 HIGH 的连接上也要问得到
 * 网易（它是很多中文曲目的唯一来源），LOSSLESS 档照样参与，只是要不到
 * 无损时以 [StreamRequest] 的降级口径如实回答（belowRequest 标记）。
 */
class NeteaseSource(
    override val config: SourceConfig,
) : MusicSource, SourceRegistry.ConfigBacked {

    override val configId: String get() = config.id
    override val kind: SourceKind get() = SourceKind.NETEASE
    override val displayName: String get() = config.label.ifBlank { SourceKind.NETEASE.label }

    private val client = NeteaseClient()

    override suspend fun health(): SourceHealth =
        if (NeteaseAuthStore.loginState.value) {
            SourceHealth.Ok("Ready · logged in")
        } else {
            SourceHealth.Ok("Ready · anonymous")
        }

    override suspend fun search(
        query: String,
        limit: Int,
        waitForAll: Boolean,
        request: StreamRequest?,
        target: TrackMatcher.Target?,
    ): List<Song> {
        if (query.isBlank()) return emptyList()
        val page = try {
            client.search(query, limit.coerceIn(1, 50))
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            TrackLog.w(TAG, "${displayName}: search failed — ${e.message}")
            return emptyList()
        }
        return page.songs.map { row ->
            Song(
                videoId = SourceRegistry.trackKey(config.id, row.id.toString()),
                title = row.name,
                artist = row.artist.ifBlank { "Unknown Artist" },
                thumbnailUrl = row.picUrl?.replace(Regex("^http://"), "https://"),
                albumName = row.album.ifBlank { null },
                durationText = row.durationMs.takeIf { it > 0 }
                    ?.let { ms -> val s = ms / 1000; "${s / 60}:${"%02d".format(s % 60)}" },
                sourceQuality = null,
            )
        }
    }

    override suspend fun stream(trackId: String, request: StreamRequest): SourceStream? {
        val songId = trackId.toLongOrNull() ?: run {
            TrackLog.w(TAG, "${displayName}: unreadable track id $trackId")
            return null
        }
        val level = when (request) {
            is StreamRequest.Lossless -> "lossless"
            is StreamRequest.Capped -> if (request.maxKbps >= 320) "exhigh" else "standard"
            StreamRequest.Best -> "exhigh"
        }
        val play = try {
            client.songUrl(songId, level)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            TrackLog.w(TAG, "${displayName}: stream failed — ${e.message}")
            return null
        }
        val success = when (play) {
            is NeteasePlay.Success -> play
            is NeteasePlay.RequiresLogin -> {
                TrackLog.i(TAG, "${displayName}: song $songId needs login (code 301)")
                return null
            }
            is NeteasePlay.Paid -> {
                TrackLog.i(TAG, "${displayName}: song $songId is paid/VIP-gated for this account")
                return null
            }
            is NeteasePlay.NoPermission, NeteasePlay.NoUrl -> {
                TrackLog.i(TAG, "${displayName}: song $songId not playable (${play::class.simpleName})")
                return null
            }
        }
        return SourceStream(
            url = success.url,
            format = StreamFormat(codec = success.type, kbps = estimateKbps(success.level)),
            // 试听片段与拿不到的档位都如实标记：播放器知道这低于所请，
            // QualityUpgrade 才会在播放中再问一轮别的源。
            belowRequest = success.preview || success.level.let { got ->
                got != level && !(level == "lossless" && got in LEVELS_UP_TO_LOSSLESS)
            },
            durationSec = success.durationMs?.let { (it / 1000).toInt() },
        )
    }

    private companion object {
        const val TAG = "BitChord"

        /** 各音质档的标称码率，给 UI 与换源判断一个可比的数。 */
        fun estimateKbps(level: String): Int? = when (level) {
            "standard" -> 128
            "higher", "exhigh" -> 320
            "lossless" -> 900
            "hires" -> 1400
            else -> null
        }

        val LEVELS_UP_TO_LOSSLESS = setOf("standard", "higher", "exhigh", "lossless")
    }
}
