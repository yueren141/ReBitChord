package com.music.bitchord.data.qqmusic

import java.io.ByteArrayOutputStream
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/**
 * [REBITCHORD-PATCH] QQ 音乐 QRC 逐字歌词密文解密。
 *
 * 线上 `GetPlayLyricInfo`（以及老的 `lyric_download.fcg`）返回的 `lyric` 是
 * 一串 hex：hex → 三次非标准 DES（ECB，8 字节一块）→ zlib 解压 → UTF-8 的
 * `QrcInfos` XML。这里的 DES 不是 FIPS 46：位序、置换表、S 盒下标映射都是
 * QQ 私有的，JCE 的 DESede 解不出来。实现按 qrc-decoder（MIT，移植自
 * SuJiKiNen/LyricDecoder）的逆向结果转写，只用于解歌词，不用于任何安全目的。
 */
internal object QrcCrypto {

    private val KEY_1 = "!@#)(*$%".toByteArray(Charsets.US_ASCII)
    private val KEY_2 = "123ZXC!@".toByteArray(Charsets.US_ASCII)
    private val KEY_3 = "!@#)(NHL".toByteArray(Charsets.US_ASCII)

    private val S_BOXES = arrayOf(
        intArrayOf(
            14, 4, 13, 1, 2, 15, 11, 8, 3, 10, 6, 12, 5, 9, 0, 7,
            0, 15, 7, 4, 14, 2, 13, 1, 10, 6, 12, 11, 9, 5, 3, 8,
            4, 1, 14, 8, 13, 6, 2, 11, 15, 12, 9, 7, 3, 10, 5, 0,
            15, 12, 8, 2, 4, 9, 1, 7, 5, 11, 3, 14, 10, 0, 6, 13,
        ),
        intArrayOf(
            15, 1, 8, 14, 6, 11, 3, 4, 9, 7, 2, 13, 12, 0, 5, 10,
            3, 13, 4, 7, 15, 2, 8, 15, 12, 0, 1, 10, 6, 9, 11, 5,
            0, 14, 7, 11, 10, 4, 13, 1, 5, 8, 12, 6, 9, 3, 2, 15,
            13, 8, 10, 1, 3, 15, 4, 2, 11, 6, 7, 12, 0, 5, 14, 9,
        ),
        intArrayOf(
            10, 0, 9, 14, 6, 3, 15, 5, 1, 13, 12, 7, 11, 4, 2, 8,
            13, 7, 0, 9, 3, 4, 6, 10, 2, 8, 5, 14, 12, 11, 15, 1,
            13, 6, 4, 9, 8, 15, 3, 0, 11, 1, 2, 12, 5, 10, 14, 7,
            1, 10, 13, 0, 6, 9, 8, 7, 4, 15, 14, 3, 11, 5, 2, 12,
        ),
        intArrayOf(
            7, 13, 14, 3, 0, 6, 9, 10, 1, 2, 8, 5, 11, 12, 4, 15,
            13, 8, 11, 5, 6, 15, 0, 3, 4, 7, 2, 12, 1, 10, 14, 9,
            10, 6, 9, 0, 12, 11, 7, 13, 15, 1, 3, 14, 5, 2, 8, 4,
            3, 15, 0, 6, 10, 10, 13, 8, 9, 4, 5, 11, 12, 7, 2, 14,
        ),
        intArrayOf(
            2, 12, 4, 1, 7, 10, 11, 6, 8, 5, 3, 15, 13, 0, 14, 9,
            14, 11, 2, 12, 4, 7, 13, 1, 5, 0, 15, 10, 3, 9, 8, 6,
            4, 2, 1, 11, 10, 13, 7, 8, 15, 9, 12, 5, 6, 3, 0, 14,
            11, 8, 12, 7, 1, 14, 2, 13, 6, 15, 0, 9, 10, 4, 5, 3,
        ),
        intArrayOf(
            12, 1, 10, 15, 9, 2, 6, 8, 0, 13, 3, 4, 14, 7, 5, 11,
            10, 15, 4, 2, 7, 12, 9, 5, 6, 1, 13, 14, 0, 11, 3, 8,
            9, 14, 15, 5, 2, 8, 12, 3, 7, 0, 4, 10, 1, 13, 11, 6,
            4, 3, 2, 12, 9, 5, 15, 10, 11, 14, 1, 7, 6, 0, 8, 13,
        ),
        intArrayOf(
            4, 11, 2, 14, 15, 0, 8, 13, 3, 12, 9, 7, 5, 10, 6, 1,
            13, 0, 11, 7, 4, 9, 1, 10, 14, 3, 5, 12, 2, 15, 8, 6,
            1, 4, 11, 13, 12, 3, 7, 14, 10, 15, 6, 8, 0, 5, 9, 2,
            6, 11, 13, 8, 1, 4, 10, 7, 9, 5, 0, 15, 14, 2, 3, 12,
        ),
        intArrayOf(
            13, 2, 8, 4, 6, 15, 11, 1, 10, 9, 3, 14, 5, 0, 12, 7,
            1, 15, 13, 8, 10, 3, 7, 4, 12, 5, 6, 11, 0, 14, 9, 2,
            7, 11, 4, 1, 9, 12, 14, 2, 0, 6, 10, 13, 15, 3, 5, 8,
            2, 1, 14, 7, 4, 10, 8, 13, 15, 12, 9, 0, 3, 5, 6, 11,
        ),
    )

    private val P_BOX = intArrayOf(
        16, 7, 20, 21, 29, 12, 28, 17, 1, 15, 23, 26, 5, 18, 31, 10,
        2, 8, 24, 14, 32, 27, 3, 9, 19, 13, 30, 6, 22, 11, 4, 25,
    )

    private val E_BOX_TABLE = intArrayOf(
        32, 1, 2, 3, 4, 5, 4, 5, 6, 7, 8, 9, 8, 9, 10, 11,
        12, 13, 12, 13, 14, 15, 16, 17, 16, 17, 18, 19, 20, 21, 20, 21,
        22, 23, 24, 25, 24, 25, 26, 27, 28, 29, 28, 29, 30, 31, 32, 1,
    )

    private val KEY_RND_SHIFT = intArrayOf(
        1, 1, 2, 2, 2, 2, 2, 2, 1, 2, 2, 2, 2, 2, 2, 1,
    )

    private val KEY_PERM_C = intArrayOf(
        56, 48, 40, 32, 24, 16, 8, 0, 57, 49, 41, 33, 25, 17, 9, 1,
        58, 50, 42, 34, 26, 18, 10, 2, 59, 51, 43, 35,
    )

    private val KEY_PERM_D = intArrayOf(
        62, 54, 46, 38, 30, 22, 14, 6, 61, 53, 45, 37, 29, 21, 13, 5,
        60, 52, 44, 36, 28, 20, 12, 4, 27, 19, 11, 3,
    )

    private val KEY_COMPRESSION = intArrayOf(
        13, 16, 10, 23, 0, 4, 2, 27, 14, 5, 20, 9, 22, 18, 11, 3,
        25, 7, 15, 6, 26, 19, 12, 1, 40, 51, 30, 36, 46, 54, 29, 39,
        50, 44, 32, 47, 43, 48, 38, 55, 33, 52, 45, 41, 49, 35, 28, 31,
    )

    private val IP_RULE = intArrayOf(
        34, 42, 50, 58, 2, 10, 18, 26, 36, 44, 52, 60, 4, 12, 20, 28,
        38, 46, 54, 62, 6, 14, 22, 30, 40, 48, 56, 64, 8, 16, 24, 32,
        33, 41, 49, 57, 1, 9, 17, 25, 35, 43, 51, 59, 3, 11, 19, 27,
        37, 45, 53, 61, 5, 13, 21, 29, 39, 47, 55, 63, 7, 15, 23, 31,
    )

    private val INV_IP_RULE = intArrayOf(
        37, 5, 45, 13, 53, 21, 61, 29, 38, 6, 46, 14, 54, 22, 62, 30,
        39, 7, 47, 15, 55, 23, 63, 31, 40, 8, 48, 16, 56, 24, 64, 32,
        33, 1, 41, 9, 49, 17, 57, 25, 34, 2, 42, 10, 50, 18, 58, 26,
        35, 3, 43, 11, 51, 19, 59, 27, 36, 4, 44, 12, 52, 20, 60, 28,
    )

    private val DECRYPT_SCHEDULES = arrayOf(
        keySchedule(KEY_3, decrypt = true),
        keySchedule(KEY_2, decrypt = false),
        keySchedule(KEY_1, decrypt = true),
    )

    /** hex 密文 → QRC XML 文本；密文畸形、解密或解压失败都返回 null。 */
    fun decrypt(hex: String): String? = runCatching {
        val clean = hex.trim()
        require(clean.length >= 16 && clean.length % 16 == 0)
        val bytes = ByteArray(clean.length / 2)
        for (i in bytes.indices) {
            val hi = hexValue(clean[i * 2])
            val lo = hexValue(clean[i * 2 + 1])
            require(hi >= 0 && lo >= 0)
            bytes[i] = ((hi shl 4) or lo).toByte()
        }
        val decrypted = ByteArray(bytes.size)
        var off = 0
        while (off < bytes.size) {
            decryptBlock(bytes, off, decrypted, off)
            off += 8
        }
        val inflated = inflate(decrypted) ?: error("inflate failed")
        String(inflated, Charsets.UTF_8).removePrefix("\uFEFF")
    }.getOrNull()

    private fun hexValue(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }

    private fun decryptBlock(input: ByteArray, inOff: Int, output: ByteArray, outOff: Int) {
        val temp1 = ByteArray(8)
        val temp2 = ByteArray(8)
        desCrypt(input, inOff, temp1, 0, DECRYPT_SCHEDULES[0])
        desCrypt(temp1, 0, temp2, 0, DECRYPT_SCHEDULES[1])
        desCrypt(temp2, 0, output, outOff, DECRYPT_SCHEDULES[2])
    }

    private fun keySchedule(key: ByteArray, decrypt: Boolean): LongArray {
        val schedule = LongArray(16)
        val c0 = permuteFromKeyBytes(key, KEY_PERM_C)
        val d0 = permuteFromKeyBytes(key, KEY_PERM_D)
        var c = c0 shl 4
        var d = d0 shl 4
        for (i in 0 until 16) {
            val shift = KEY_RND_SHIFT[i]
            c = rotateLeft28(c, shift)
            d = rotateLeft28(d, shift)
            val toGen = if (decrypt) 15 - i else i
            var subkey = 0L
            for (k in KEY_COMPRESSION.indices) {
                val pos = KEY_COMPRESSION[k]
                val bit = if (pos < 28) {
                    (c ushr (31 - pos)) and 1L
                } else {
                    (d ushr (31 - (pos - 27))) and 1L
                }
                if (bit == 1L) subkey = subkey or (1L shl (47 - k))
            }
            schedule[toGen] = subkey
        }
        return schedule
    }

    /**
     * 从 8 字节密钥按置换表取位：密钥被当成两个小端 32 位字，第 0 位是
     * key[3] 的最高位（对应原 C 实现里的 BITNUM 宏）。
     */
    private fun permuteFromKeyBytes(key: ByteArray, table: IntArray): Long {
        var output = 0L
        var mask = 1L shl (table.size - 1)
        for (pos in table) {
            val wordIndex = pos shr 5
            val bitInWord = pos and 31
            val byteInWord = bitInWord shr 3
            val bitInByte = bitInWord and 7
            val b = key[wordIndex * 4 + 3 - byteInWord].toInt() and 0xFF
            if (((b shr (7 - bitInByte)) and 1) != 0) output = output or mask
            mask = mask shr 1
        }
        return output
    }

    private fun rotateLeft28(value: Long, amount: Int): Long {
        val mask = 0xFFFFFFF0L
        val v = value and mask
        return ((v shl amount) or (v ushr (28 - amount))) and mask
    }

    private fun applyPermutation(input: Long, rule: IntArray): Long {
        var output = 0L
        for (i in 0 until 64) {
            val src = rule[i]
            if (((input ushr (64 - src)) and 1L) != 0L) output = output or (1L shl (63 - i))
        }
        return output
    }

    private fun fFunction(state: Long, subkey48: Long): Long {
        var e = 0L
        for (i in 0 until 48) {
            val src = E_BOX_TABLE[i]
            if (((state ushr (32 - src)) and 1L) != 0L) e = e or (1L shl (47 - i))
        }
        val x = e xor subkey48
        var pre = 0L
        for (s in 0 until 8) {
            val six = ((x ushr (42 - 6 * s)) and 63L).toInt()
            val idx = ((six and 32) or ((six and 31) shr 1) or ((six and 1) shl 4)) and 63
            val v = S_BOXES[s][idx]
            pre = pre or (v.toLong() shl (28 - 4 * s))
        }
        var out = 0L
        for (i in 0 until 32) {
            val src = P_BOX[i]
            if (((pre ushr (32 - src)) and 1L) != 0L) out = out or (1L shl (31 - i))
        }
        return out
    }

    private fun desCrypt(input: ByteArray, inOff: Int, output: ByteArray, outOff: Int, schedule: LongArray) {
        var block = 0L
        for (i in 0 until 8) block = (block shl 8) or (input[inOff + i].toLong() and 0xFFL)
        val permuted = applyPermutation(block, IP_RULE)
        var left = (permuted ushr 32) and 0xFFFFFFFFL
        var right = permuted and 0xFFFFFFFFL
        for (i in 0 until 15) {
            val temp = right
            right = (left xor fFunction(right, schedule[i])) and 0xFFFFFFFFL
            left = temp
        }
        left = (left xor fFunction(right, schedule[15])) and 0xFFFFFFFFL
        val pre = (left shl 32) or right
        val out = applyPermutation(pre, INV_IP_RULE)
        for (i in 0 until 8) output[outOff + i] = ((out ushr (56 - i * 8)) and 0xFFL).toByte()
    }

    private fun inflate(data: ByteArray): ByteArray? {
        val inflater = Inflater()
        try {
            inflater.setInput(data)
            val out = ByteArrayOutputStream(data.size * 2)
            val buf = ByteArray(4096)
            while (!inflater.finished()) {
                val n = try {
                    inflater.inflate(buf)
                } catch (_: DataFormatException) {
                    return null
                }
                if (n == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) return null
                } else {
                    out.write(buf, 0, n)
                }
            }
            return out.toByteArray()
        } finally {
            inflater.end()
        }
    }
}
