package com.music.bitchord.data.sources.netease

import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * [REBITCHORD-PATCH] 网易云音乐 eapi 协议的请求加密。
 *
 * 这个 app 对网易只说 eapi 一种方言：它同时覆盖匿名搜索、按账号权益取流
 * 和扫码登录，全部走 `interface.music.163.com`，不需要网页通道的 weapi
 * 双层 AES + RSA——那套在网页搜索上已被匿名拒绝（实测 code 50000005），
 * 留着只是多一份要维护的加密代码。
 *
 * eapi 的格式是把「路径 + 载荷 + 载荷摘要」拼成一串再用固定密钥 AES-ECB
 * 加密成大写 hex，作为表单里的 `params` 字段发出。摘要盐值和分隔符都是
 * 服务端约定，不随请求变化；可变的是路径与载荷本身。
 */
object NeteaseCrypto {

    private const val EAPI_KEY = "e82ckenh8dichen8"

    /** 服务端约定的消息骨架：路径、载荷、载荷摘要各占一段，分隔符固定。 */
    private const val EAPI_FORMAT = "%s-36cd479b6b5-%s-36cd479b6b5-%s"

    /** 摘要的盐值模板：`nobody<路径>use<载荷>md5forencrypt` 的 MD5。 */
    private const val EAPI_SALT = "nobody%suse%smd5forencrypt"

    fun md5Hex(data: String): String =
        MessageDigest.getInstance("MD5")
            .digest(data.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    /**
     * 一个 eapi 请求的加密 `params` 值。
     *
     * @param path 形如 `/eapi/cloudsearch/pc` 的请求路径；骨架里写的是把
     *   `/eapi` 段换回 `/api` 后的形态，与 URL 里发出去的不一致——这是服务
     *   端自己的约定，别“修正”它。
     * @param payloadJson 载荷的 JSON 文本，键序就是构造顺序（org.json 的
     *   JSONObject 不保序，载荷要用 [neteasePayload] 拼）。
     */
    fun eapiParams(path: String, payloadJson: String): String {
        val url = path.replace("/eapi", "/api")
        val digest = md5Hex(String.format(EAPI_SALT, url, payloadJson))
        val message = String.format(EAPI_FORMAT, url, payloadJson, digest)
        return aesEcbHexUpper(message)
    }

    /**
     * 手工拼一个 JSON 载荷。org.json 的 JSONObject 会按键排序重排——而
     * eapi 的摘要签在载荷文本上，同样的键值换个键序就是另一个请求，服务
     * 端不一定都收。网易客户端发出的载荷有自己的键序习惯，照它来。
     */
    fun neteasePayload(vararg pairs: Pair<String, String>): String =
        neteasePayloadRaw(*pairs.map { (k, v) -> k to "\"" + jsonEscape(v) + "\"" }.toTypedArray())

    /**
     * 值已是 JSON 片段的版本：数字字面量（扫码接口的 `"type":3`）或嵌套
     * 对象（设备信息 header）。调用方保证片段本身合法。
     */
    fun neteasePayloadRaw(vararg pairs: Pair<String, String>): String =
        pairs.joinToString(prefix = "{", postfix = "}", separator = ",") { (key, value) ->
            "\"$key\":$value"
        }

    private fun jsonEscape(value: String): String = value
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\n", "\\n")
        .replace("\r", "\\r")
        .replace("\t", "\\t")

    private fun aesEcbHexUpper(text: String): String {
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(EAPI_KEY.toByteArray(Charsets.UTF_8), "AES"))
        return cipher.doFinal(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02X".format(it) }
    }
}
