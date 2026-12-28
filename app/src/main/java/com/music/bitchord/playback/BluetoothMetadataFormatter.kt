package com.music.bitchord.playback

/**
 * [REBITCHORD-PATCH] 外部蓝牙歌词（AVRCP 借位）的元数据编排。
 *
 * AVRCP 没有独立歌词字段，车机/音箱只渲染 title / artist / album 三格。
 * 参考 NeriPlayer 的 ExternalBluetoothLyrics：给出三种呈现方式，并对写进
 * 元数据的文本做控制字符清理和 UTF-8 240 字节安全截断（超过上限部分车机
 * 会整条丢弃或直接乱码，按码点截断而不是按 char，避免把代理对劈开）。
 *
 * 默认 [BluetoothMetadataMode.LYRICS] 与本项目既有行为一致：歌词行占 title，
 * 「歌名 · 歌手」占 artist，真歌名放 album；这样只画两行的车机既能滚歌词
 * 也始终能看到歌名。
 */
enum class BluetoothMetadataMode(val storageValue: String) {
    LYRICS("lyrics"),
    SONG_AND_LYRICS("song_and_lyrics"),
    SONG_INFO("song_info");

    companion object {
        fun fromStorage(value: String?): BluetoothMetadataMode =
            entries.firstOrNull { it.storageValue == value } ?: LYRICS
    }
}

/** 改写后的会话元数据；[BluetoothMetadataMode.SONG_INFO] 下为 null，表示不借位。 */
data class BluetoothMetadataText(
    val title: String?,
    val artist: String?,
    val album: String?,
    val displayTitle: String?,
)

object BluetoothMetadataFormatter {

    /** AVRCP 元数据字段的经验上限，按 UTF-8 字节计。 */
    const val MAX_UTF8_BYTES = 240

    private const val ELLIPSIS = "…"

    /**
     * 把换行、制表、零宽/控制字符压成单个空格并裁到 [MAX_UTF8_BYTES]。
     * 控制字符在车机 UI 上常被渲染成方块或截断整条字段。
     */
    fun sanitize(value: String?): String? {
        if (value == null) return null
        val normalized = buildString(value.length) {
            var pendingSpace = false
            for (ch in value) {
                if (ch.isWhitespace() || ch.isISOControl()) {
                    pendingSpace = isNotEmpty()
                } else {
                    if (pendingSpace) {
                        append(' ')
                        pendingSpace = false
                    }
                    append(ch)
                }
            }
        }.trim()
        return normalized.takeIf { it.isNotEmpty() }?.truncateUtf8()
    }

    /**
     * [realTitle] / [realArtist] 是会话原本的歌名与歌手，[lyricLine] 是提前量
     * 补偿后的当前歌词行。任一行写不进 title 时返回 null，让上层维持原元数据。
     */
    fun resolve(
        realTitle: String?,
        realArtist: String?,
        lyricLine: String?,
        mode: BluetoothMetadataMode,
    ): BluetoothMetadataText? {
        if (mode == BluetoothMetadataMode.SONG_INFO) return null
        val lyric = sanitize(lyricLine) ?: return null
        val title = sanitize(realTitle)
        val artist = sanitize(realArtist)
        val songInfo = listOfNotNull(title, artist).joinToString(" · ")

        return when (mode) {
            BluetoothMetadataMode.SONG_INFO -> null
            BluetoothMetadataMode.LYRICS -> BluetoothMetadataText(
                title = lyric,
                artist = songInfo.ifEmpty { null },
                album = title,
                // 显示端可能优先读 DISPLAY_TITLE，必须与 title 一致，
                // 否则车机大字区仍显示歌名而不是当前歌词。
                displayTitle = lyric,
            )
            BluetoothMetadataMode.SONG_AND_LYRICS -> {
                val combined = sanitize(listOfNotNull(title, lyric).joinToString(" | ")) ?: lyric
                BluetoothMetadataText(
                    title = combined,
                    artist = artist,
                    album = title,
                    displayTitle = combined,
                )
            }
        }
    }

    private fun String.truncateUtf8(): String {
        val bytes = toByteArray(Charsets.UTF_8)
        if (bytes.size <= MAX_UTF8_BYTES) return this
        val budget = MAX_UTF8_BYTES - ELLIPSIS.toByteArray(Charsets.UTF_8).size
        val prefix = buildString {
            var offset = 0
            var used = 0
            while (offset < this@truncateUtf8.length) {
                val cp = Character.codePointAt(this@truncateUtf8, offset)
                val text = String(Character.toChars(cp))
                val size = text.toByteArray(Charsets.UTF_8).size
                if (used + size > budget) break
                append(text)
                used += size
                offset += Character.charCount(cp)
            }
        }.trimEnd()
        return prefix + ELLIPSIS
    }
}
