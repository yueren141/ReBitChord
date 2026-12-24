package com.music.bitchord.data.sources.netease
import com.music.bitchord.data.netease.NeteaseCrypto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * eapi 加密的向量级测试。解密回去验消息骨架，而不是只看"它产生了某个
 * 不可读的串"——格式错了（路径段换错、盐拼错）解出来的就是另一串话，
 * 只有解开比对才能抓住。
 */
class NeteaseCryptoTest {

    private fun decryptEcbHex(hex: String): String {
        val bytes = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec("e82ckenh8dichen8".toByteArray(Charsets.UTF_8), "AES"))
        return String(cipher.doFinal(bytes), Charsets.UTF_8)
    }

    @Test
    fun `md5 known vector`() {
        assertEquals("900150983cd24fb0d6963f7d28e17f72", NeteaseCrypto.md5Hex("abc"))
        assertEquals(
            "d41d8cd98f00b204e9800998ecf8427e",
            NeteaseCrypto.md5Hex(""),
        )
    }

    @Test
    fun `eapi params decrypts back to the documented message shape`() {
        val path = "/eapi/song/enhance/player/url/v1"
        val payload = """{"ids":"[347230]","level":"exhigh","encodeType":"flac"}"""

        val params = NeteaseCrypto.eapiParams(path, payload)
        val decrypted = decryptEcbHex(params)

        val expectedDigest = NeteaseCrypto.md5Hex(
            "nobody/api/song/enhance/player/url/v1use$payload" + "md5forencrypt",
        )
        val expected =
            "/api/song/enhance/player/url/v1-36cd479b6b5-$payload-36cd479b6b5-$expectedDigest"
        assertEquals(expected, decrypted)
    }

    @Test
    fun `eapi params is uppercase hex and block aligned`() {
        val params = NeteaseCrypto.eapiParams(
            "/eapi/cloudsearch/pc",
            """{"s":"青花瓷","type":"1"}""",
        )
        assertTrue(params.matches(Regex("[0-9A-F]+")))
        assertEquals(0, params.length % 32)
    }

    @Test
    fun `same input produces same params - no hidden randomness`() {
        val a = NeteaseCrypto.eapiParams("/eapi/cloudsearch/pc", """{"s":"a"}""")
        val b = NeteaseCrypto.eapiParams("/eapi/cloudsearch/pc", """{"s":"a"}""")
        assertEquals(a, b)
    }

    @Test
    fun `different paths produce different params`() {
        val a = NeteaseCrypto.eapiParams("/eapi/cloudsearch/pc", """{"s":"a"}""")
        val b = NeteaseCrypto.eapiParams("/eapi/login/qrcode/unikey", """{"s":"a"}""")
        assertNotEquals(a, b)
    }

    @Test
    fun `payload builder escapes quotes and backslashes`() {
        val built = NeteaseCrypto.neteasePayload("s" to "a\"b\\c")
        assertEquals("""{"s":"a\"b\\c"}""", built)
    }

    @Test
    fun `raw payload builder keeps values as-is for numbers and objects`() {
        val built = NeteaseCrypto.neteasePayloadRaw(
            "type" to "3",
            "header" to """{"os":"pc"}""",
        )
        assertEquals("""{"type":3,"header":{"os":"pc"}}""", built)
    }
}
