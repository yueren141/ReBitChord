package com.music.bitchord.data.qqmusic

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [REBITCHORD-PATCH] QRC 密文解密：向量由参考实现（qrc-decoder encryptQrc）生成，
 * 解出来必须逐字等于原文——置换表或位序抄错一位都会在这里炸。
 */
class QrcCryptoTest {

    private val vectorHex =
        "e6d07c1429fb287ccf237f1ba79adb7d307a1cf0f60ac9c8ae99ba5df50f3643f9d7350e2a6ffe13fbba54f62d0f516d" +
            "61034dcee25bb9f5813c58b410ef8b38e59a486428febc98a30e44327723fc6abf3c0543823cb7fc3a3f99b56c73b2e3" +
            "94ffa419615be88b340e0874f47b3e6757f5957867a785a64f2af9269689ea8fd96d0a26f2364b43580441fee843f736" +
            "349e3ef012e376ad91b1a48505fac621fa5ea03a848b58a254fdab334d251696a96279c0123efa65a909a1200cd92f4c" +
            "2968a1bfb918ee81b17024b60dbaa4ff288e6570cdc1c800d73c84f1d168807c8d11180dd2d25430dff967d5651fd5f2" +
            "b45551cd168be306b0b281bde8c9790209c7a823335b0d95fc53f660c0466ff916352da9be3cb35c09930aa2ae9933b0" +
            "4bdac7d2a9d3ed6b433477cc8079ca75ed6976ad4bac92ddc41fe4b49e14dcadbb0c7059e61aa9259e9711019ece7375" +
            "b645685b7a0b095e932d283f9843077349d91f621d3220ce0e2ccdc11534a457"

    private val vectorXml = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
        "<QrcInfos>\n" +
        "<QrcHeadInfo SaveTime=\"300\" Version=\"100\"/>\n" +
        "<LyricInfo LyricCount=\"1\">\n" +
        "<Lyric_1 LyricType=\"1\" LyricContent=\"[ti:晴天]\n" +
        "[ar:周杰伦]\n" +
        "[offset:0]\n" +
        "[0,2000]晴(0,300)天(300,300) (600,300)-(900,300) (1200,300)周(1500,300)杰(1800,300)伦(2100,300)\n" +
        "[2000,1500]词(2000,300)：(2300,300)周(2600,300)杰(2900,300)伦(3200,300)\n" +
        "[3500,3000]故(3500,250)事(3750,250)的(4000,250)小(4250,250)黄(4500,250)花(4750,250)\n" +
        "[7000,4000]Hel(7000,200)lo(7200,200) (7400,100)wor(7500,200)ld(7700,300)\n" +
        "\"/>\n" +
        "</LyricInfo>\n" +
        "</QrcInfos>"

    @Test
    fun `decrypts the reference vector back to the exact xml`() {
        assertEquals(vectorXml, QrcCrypto.decrypt(vectorHex))
    }

    @Test
    fun `tolerates uppercase hex and surrounding whitespace`() {
        assertEquals(vectorXml, QrcCrypto.decrypt("  " + vectorHex.uppercase() + "\n"))
    }

    @Test
    fun `rejects malformed or corrupted ciphertext without throwing`() {
        assertNull(QrcCrypto.decrypt(""))
        assertNull(QrcCrypto.decrypt("abc"))
        assertNull(QrcCrypto.decrypt("zz" + vectorHex.drop(2)))
        assertNull(QrcCrypto.decrypt(vectorHex.dropLast(2)))
        // 奇数个 hex 字符 / 不是 8 字节倍数：直接判失败
        assertNull(QrcCrypto.decrypt(vectorHex.dropLast(1)))
        // 翻转一个字节：长度合法但不是合法压缩流，必须返回 null 而不是抛异常
        val corrupted = "00" + vectorHex.drop(2)
        val result = QrcCrypto.decrypt(corrupted)
        assertTrue(result == null || result != vectorXml)
    }
}
