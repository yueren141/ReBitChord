package com.music.bitchord.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BluetoothMetadataFormatterTest {

    @Test
    fun `lyrics mode keeps the existing avrcp layout`() {
        val out = BluetoothMetadataFormatter.resolve(
            realTitle = "晴天",
            realArtist = "周杰伦",
            lyricLine = "故事的小黄花",
            mode = BluetoothMetadataMode.LYRICS,
        )
        assertEquals("故事的小黄花", out?.title)
        assertEquals("晴天 · 周杰伦", out?.artist)
        assertEquals("晴天", out?.album)
        assertEquals("故事的小黄花", out?.displayTitle)
    }

    @Test
    fun `song and lyrics mode puts both in the title and artist in the artist slot`() {
        val out = BluetoothMetadataFormatter.resolve(
            realTitle = "晴天",
            realArtist = "周杰伦",
            lyricLine = "故事的小黄花",
            mode = BluetoothMetadataMode.SONG_AND_LYRICS,
        )
        assertEquals("晴天 | 故事的小黄花", out?.title)
        assertEquals("周杰伦", out?.artist)
        assertEquals("晴天", out?.album)
        assertEquals(out?.title, out?.displayTitle)
    }

    @Test
    fun `song info mode never borrows the title slot`() {
        assertNull(
            BluetoothMetadataFormatter.resolve(
                realTitle = "晴天",
                realArtist = "周杰伦",
                lyricLine = "故事的小黄花",
                mode = BluetoothMetadataMode.SONG_INFO,
            ),
        )
    }

    @Test
    fun `mode storage round trips with lyrics as the default`() {
        assertEquals(BluetoothMetadataMode.LYRICS, BluetoothMetadataMode.fromStorage(null))
        assertEquals(BluetoothMetadataMode.LYRICS, BluetoothMetadataMode.fromStorage("unknown"))
        for (mode in BluetoothMetadataMode.entries) {
            assertEquals(mode, BluetoothMetadataMode.fromStorage(mode.storageValue))
        }
    }

    @Test
    fun `sanitize collapses control characters and whitespace`() {
        assertEquals("晴天 周杰伦", BluetoothMetadataFormatter.sanitize(" 晴天\r\n\t周杰伦\u0007 "))
        assertNull(BluetoothMetadataFormatter.sanitize(" \n\t "))
        assertNull(BluetoothMetadataFormatter.sanitize(null))
    }

    @Test
    fun `truncates on code point boundaries within the avrcp byte budget`() {
        val long = "歌".repeat(120)
        val out = BluetoothMetadataFormatter.sanitize(long)!!
        assertTrue(out.endsWith("…"))
        assertTrue(out.toByteArray(Charsets.UTF_8).size <= BluetoothMetadataFormatter.MAX_UTF8_BYTES)
        // 3 bytes per CJK char + 3 bytes for the ellipsis => 79 full chars + ellipsis = 240 bytes.
        assertEquals("歌".repeat(79) + "…", out)

        // An emoji (4-byte UTF-8 surrogate pair) must not be split in half.
        val emoji = "🎵".repeat(100)
        val trimmed = BluetoothMetadataFormatter.sanitize(emoji)!!
        assertTrue(trimmed.endsWith("…"))
        assertTrue(trimmed.toByteArray(Charsets.UTF_8).size <= BluetoothMetadataFormatter.MAX_UTF8_BYTES)
        assertEquals("🎵".repeat(59) + "…", trimmed)
    }

    @Test
    fun `no lyric returns null in both lyric modes`() {
        for (mode in listOf(BluetoothMetadataMode.LYRICS, BluetoothMetadataMode.SONG_AND_LYRICS)) {
            assertNull(BluetoothMetadataFormatter.resolve("晴天", "周杰伦", null, mode))
            assertNull(BluetoothMetadataFormatter.resolve("晴天", "周杰伦", "  \n ", mode))
        }
    }

    @Test
    fun `song info still appears when metadata is incomplete`() {
        val out = BluetoothMetadataFormatter.resolve(
            realTitle = null,
            realArtist = "周杰伦",
            lyricLine = "故事的小黄花",
            mode = BluetoothMetadataMode.LYRICS,
        )
        assertEquals("故事的小黄花", out?.title)
        assertEquals("周杰伦", out?.artist)
        assertNull(out?.album)
    }
}
