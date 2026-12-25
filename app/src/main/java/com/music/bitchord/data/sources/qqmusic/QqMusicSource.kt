package com.music.bitchord.data.sources.qqmusic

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
 * [REBITCHORD-PATCH] QQ 音乐聚合源——app 内置的第一方目录（与网易并列）。
 *
 * 匿名即可搜索、可放免费曲目（实测 128k AAC 整曲流）；VIP/付费曲拿不到地址，
 * 如实当作未命中让 [SourceResolver] 问下一家。trackId 就是 QQ 的歌曲 mid
 * （14 位字母数字），搜索与取流之间没有别的状态要续。
 *
 * 登录（QQ 扫码/微信扫码）暂未做：拿会员权益要的是一整条签名登录链路，
 * 先把匿名能用的部分做稳。[canServeLossless] 刻意 false：匿名档只有 128k
 * 一档，无损请求照样参与，只是按实际能力给流。
 */
class QqMusicSource(
    override val config: SourceConfig,
    private val client: QqMusicClient = QqMusicClient(),
) : MusicSource, SourceRegistry.ConfigBacked {

    override val configId: String get() = config.id
    override val kind: SourceKind get() = SourceKind.QQ_MUSIC
    override val displayName: String get() = config.label.ifBlank { SourceKind.QQ_MUSIC.label }

    override suspend fun health(): SourceHealth = SourceHealth.Ok("Ready · anonymous")

    override suspend fun search(
        query: String,
        limit: Int,
        waitForAll: Boolean,
        request: StreamRequest?,
        target: TrackMatcher.Target?,
    ): List<Song> {
        if (query.isBlank()) return emptyList()
        val page = try {
            client.search(query, limit)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            TrackLog.w(TAG, "${displayName}: search failed — ${e.message}")
            return emptyList()
        }
        return page.tracks.take(limit).map { row ->
            Song(
                videoId = SourceRegistry.trackKey(config.id, row.mid),
                title = row.name,
                artist = row.artist.ifBlank { "Unknown Artist" },
                thumbnailUrl = coverUrl(row.albumMid),
                albumName = row.album.ifBlank { null },
                durationText = row.durationSec.takeIf { it > 0 }?.let { s ->
                    "${s / 60}:${"%02d".format(s % 60)}"
                },
                sourceQuality = null,
            )
        }
    }

    override suspend fun stream(trackId: String, request: StreamRequest): SourceStream? {
        val mid = trackId.trim().takeIf { it.isNotEmpty() && it.all(Char::isLetterOrDigit) } ?: run {
            TrackLog.w(TAG, "${displayName}: unreadable track id $trackId")
            return null
        }
        val play = try {
            client.play(mid)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            TrackLog.w(TAG, "${displayName}: stream failed — ${e.message}")
            return null
        }
        val success = when (play) {
            is QqPlay.Success -> play
            is QqPlay.Paid -> {
                TrackLog.i(TAG, "${displayName}: song $mid needs VIP/login (vkey result=${play.result})")
                return null
            }
            QqPlay.NoUrl -> {
                TrackLog.i(TAG, "${displayName}: song $mid has no playable url")
                return null
            }
        }
        // 匿名档就这一条 128k，给了就是本源能给的最好的，不算「低于所请」——
        // canServeLossless=false，无损请求本来也不指望这里出无损。
        return SourceStream(
            url = success.url,
            format = StreamFormat(codec = success.codec, kbps = success.kbps),
        )
    }

    private companion object {
        const val TAG = "BitChord"

        /** QQ 专辑封面：专辑 mid 拼固定路径，实测 300x300 匿名可取。 */
        fun coverUrl(albumMid: String): String? =
            albumMid.takeIf { it.isNotEmpty() && it.all(Char::isLetterOrDigit) }
                ?.let { "https://y.gtimg.cn/music/photo_new/T002R300x300M000$it.jpg" }
    }
}
