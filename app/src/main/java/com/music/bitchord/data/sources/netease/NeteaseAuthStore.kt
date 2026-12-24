package com.music.bitchord.data.sources.netease

import android.content.Context
import android.content.SharedPreferences
import com.music.bitchord.auth.EncryptedPrefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/**
 * [REBITCHORD-PATCH] 网易云登录凭据（Cookie）的存储。
 *
 * 网易的登录态就是一组 Cookie，其中 [MUSIC_U] 是身份本体，`__csrf`、
 * `NMTID` 等是会话上下文。整包按 Cookie 名平铺存进加密 prefs——复用与
 * 音源配置同一套 [EncryptedPrefs] 自修复机制：换机恢复的 keyset 与本机
 * Keystore 对不上时自动重建，Keystore 坏掉的 OEM 机降级明文（与音源配置
 * 的取舍一致，登录失败重扫即可，不值得为它放弃可用性）。
 *
 * Cookie 只进不出的例外是退出登录：[clear] 全部丢弃，回到匿名态。
 */
object NeteaseAuthStore {

    /** 身份 Cookie；存在即视为已登录。 */
    const val MUSIC_U = "MUSIC_U"

    /** 请求时必须携带、但登录不会下发的基础 Cookie。 */
    private const val OS_COOKIE = "os"
    private const val OS_VALUE = "pc"
    private const val APPVER_COOKIE = "appver"
    private const val APPVER_VALUE = "8.10.35"

    private const val PREFS_NAME = "netease_auth"
    private const val PLAIN_PREFS_NAME = "netease_auth_plain"
    private const val KEY_COOKIES = "cookies"

    private lateinit var prefs: SharedPreferences

    private val _loginState = MutableStateFlow(false)

    /** 当前是否已登录，供音源行与播放页直接观察。 */
    val loginState: StateFlow<Boolean> = _loginState.asStateFlow()

    fun init(context: Context) {
        prefs = EncryptedPrefs.open(context, PREFS_NAME, PLAIN_PREFS_NAME)
        _loginState.value = isLoggedIn()
    }

    /**
     * 当前应随请求发送的完整 Cookie 表：存储的登录凭据 + 基础会话 Cookie。
     * 基础项只在缺的时候补，不覆盖存储值——扫码后下发的 os/appver 与这里
     * 的默认一致，但以服务端给的为准。
     */
    fun cookies(): Map<String, String> {
        if (!::prefs.isInitialized) return fallbackCookies(emptyMap())
        val stored = runCatching { parseJson(prefs.getString(KEY_COOKIES, null)) }
            .getOrElse { emptyMap() }
        return fallbackCookies(stored)
    }

    fun isLoggedIn(): Boolean = cookies()[MUSIC_U]?.isNotBlank() == true

    /**
     * 把响应下发的 Set-Cookie 并进来。网易在扫码确认（803）的响应里随
     * Set-Cookie 下发凭据；解析失败的条目直接丢弃，不让一个坏值把整罐
     * Cookie 写坏。没变化不落盘。
     */
    fun mergeFromSetCookie(rawHeaders: List<String>) {
        if (!::prefs.isInitialized) return
        val incoming = rawHeaders.mapNotNull(NeteaseCookieParse::nameValue)
        if (incoming.isEmpty()) return
        val current = cookies().toMutableMap()
        var changed = false
        for ((name, value) in incoming) {
            if (current[name] != value) {
                current[name] = value
                changed = true
            }
        }
        if (changed) persist(current)
    }

    /** 直接并进一组已知 Cookie（QR 登录成功后的凭据合并走这里）。 */
    fun merge(cookies: Map<String, String>) {
        if (!::prefs.isInitialized || cookies.isEmpty()) return
        val current = cookies().toMutableMap()
        var changed = false
        for ((name, value) in cookies) {
            if (value.isNotBlank() && current[name] != value) {
                current[name] = value
                changed = true
            }
        }
        if (changed) persist(current)
    }

    fun clear() {
        if (!::prefs.isInitialized) return
        prefs.edit().remove(KEY_COOKIES).apply()
        _loginState.value = false
    }

    private fun persist(all: Map<String, String>) {
        prefs.edit().putString(KEY_COOKIES, JSONObject(all).toString()).apply()
        _loginState.value = all[MUSIC_U]?.isNotBlank() == true
    }

    private fun fallbackCookies(stored: Map<String, String>): Map<String, String> =
        stored.toMutableMap().apply {
            putIfAbsent(OS_COOKIE, OS_VALUE)
            putIfAbsent(APPVER_COOKIE, APPVER_VALUE)
        }

    private fun parseJson(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        val obj = JSONObject(raw)
        val out = LinkedHashMap<String, String>()
        for (key in obj.keys()) out[key] = obj.optString(key)
        return out
    }
}

/**
 * 一条 Set-Cookie 头里的「名=值」对，只要凭据部分，属性（Path/Expires/
 * Domain/Secure…）一律忽略——这罐 Cookie 全程显式拼进请求头发给网易的
 * 两个域，不用按域区分属性。
 */
object NeteaseCookieParse {

    /** Cookie 名的合法字符（RFC 6265 token，从紧）；带这些之外的字符整条丢弃。 */
    private val NAME_REGEX = Regex("^[!#$%&'*+.^_`|~0-9A-Za-z-]+$")

    fun nameValue(setCookieHeader: String): Pair<String, String>? {
        val first = setCookieHeader.trim().substringBefore(';')
        val eq = first.indexOf('=')
        if (eq <= 0) return null
        val name = first.substring(0, eq).trim()
        val value = first.substring(eq + 1).trim()
        if (!NAME_REGEX.matches(name) || value.isEmpty()) return null
        if (value.any { it.isISOControl() }) return null
        return name to value
    }
}
