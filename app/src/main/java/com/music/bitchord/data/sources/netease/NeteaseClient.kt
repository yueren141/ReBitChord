package com.music.bitchord.data.sources.netease
import com.music.bitchord.data.netease.NeteaseCrypto

import com.music.bitchord.data.TrackLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

/** 网易凭据的进出，由 [NeteaseAuthStore] 生产实现、测试用假实现顶替。 */
interface NeteaseCookieContext {
    fun cookies(): Map<String, String>
    fun onSetCookies(rawSetCookieHeaders: List<String>)
}

private class StoreContext : NeteaseCookieContext {
    override fun cookies(): Map<String, String> = NeteaseAuthStore.cookies()
    override fun onSetCookies(raw: List<String>) = NeteaseAuthStore.mergeFromSetCookie(raw)
}

/** 一首搜索结果行，字段是 eapi cloudsearch/pc 的形状。 */
data class NeteaseSearchSong(
    val id: Long,
    val name: String,
    val artist: String,
    val album: String,
    val picUrl: String?,
    val durationMs: Long,
    /** 0=免费，1=VIP，4=购买专辑，8=低音质免费。 */
    val fee: Int,
)

/** 搜索一页。 */
data class NeteaseSearchPage(val songs: List<NeteaseSearchSong>)

/**
 * 取流答案。网易把「放不了」拆成几种可分辨的形态，各有各的用户话术，
 * 混成一个 false 会把「这歌要 VIP」说成「这源坏了」。
 */
sealed interface NeteasePlay {
    data class Success(
        val url: String,
        /** 声明的音质档，如 standard / exhigh / lossless / hires。 */
        val level: String,
        /** 容器/编码类型，如 mp3、flac；缺省 null。 */
        val type: String?,
        /** 目录声明的时长（毫秒），未知 null。 */
        val durationMs: Long?,
        /** 响应带 freeTrialInfo：这是一段试听，放完就停，不是整曲。 */
        val preview: Boolean,
    ) : NeteasePlay

    /** code 301：凭据失效或需要登录。 */
    data object RequiresLogin : NeteasePlay

    /** 按当前账号权益拿不到全曲：VIP 或付费曲目。 */
    data object Paid : NeteasePlay

    /** 明确拒绝（data.code 404，无版权/下架）。 */
    data object NoPermission : NeteasePlay

    /** 200 但没给地址，原因不明。 */
    data object NoUrl : NeteasePlay
}

/** 扫码取码结果：[key] 用于轮询，[qrContent] 是画进二维码的文本。 */
data class NeteaseQrCreate(val key: String, val qrContent: String)

/** 轮询结果：800=过期，801=等待扫码，802=已扫码待确认，803=确认成功（凭据已入库）。 */
data class NeteaseQrPoll(val code: Int, val message: String) {
    val expired: Boolean get() = code == 800
    val waiting: Boolean get() = code == 801
    val scanned: Boolean get() = code == 802
    val confirmed: Boolean get() = code == 803
}

/**
 * [REBITCHORD-PATCH] 网易云 eapi 客户端。
 *
 * 三件事，全部实测验证过匿名可用：搜索（cloudsearch/pc）、取流
 * （song/enhance/player/url/v1）、扫码登录（login/qrcode/unikey，type=3
 * 的客户端通道——不需要网页通道的易盾设备令牌）。Cookie 由调用方通过
 * [NeteaseCookieContext] 提供，整包显式拼进请求头；响应的 Set-Cookie
 * 原样交回，由存储方决定留下什么。
 *
 * 网易流地址是 http:// 的，而正式包禁止明文流量——实测 CDN 对同一 host
 * 的 https 照常服务，所以入库前一律升级。升级失败（真有不支持的主机）
 * 会在播放器那里以连接失败显形，比在这里静默猜测更诚实。
 */
class NeteaseClient(
    private val context: NeteaseCookieContext,
    private val http: OkHttpClient = defaultHttp(),
    private val baseUrl: String = "https://interface.music.163.com",
    private val referer: String = "https://music.163.com",
) {

    companion object {
        private const val TAG = "BitChord"

        private const val PATH_SEARCH = "/eapi/cloudsearch/pc"
        private const val PATH_SONG_URL = "/eapi/song/enhance/player/url/v1"
        private const val PATH_QR_CREATE = "/eapi/login/qrcode/unikey"
        private const val PATH_QR_CHECK = "/eapi/login/qrcode/client/login"

        /** 桌面客户端身份：eapi 请求照它自报，实测服务端认这个形状。 */
        private const val QR_PC_CLIENT_VERSION = "3.1.17.204416"
        private const val QR_OS_VERSION = "Microsoft-Windows-10-Professional-build-19045-64bit"
        private const val PC_CLIENT_UA =
            "Mozilla/5.0 (Windows NT 10.0; WOW64) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Safari/537.36 Chrome/91.0.4472.164 NeteaseMusicDesktop/$QR_PC_CLIENT_VERSION"

        private fun defaultHttp(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    /** 生产装配：凭据走 [NeteaseAuthStore]。 */
    constructor() : this(StoreContext())

    // ── 搜索 ────────────────────────────────────────────────────────────

    suspend fun search(query: String, limit: Int, offset: Int = 0): NeteaseSearchPage =
        withContext(Dispatchers.IO) {
            val payload = NeteaseCrypto.neteasePayload(
                "s" to query,
                "type" to "1",
                "limit" to limit.toString(),
                "offset" to offset.toString(),
                "total" to "true",
            )
            val json = postEapi(PATH_SEARCH, payload, deviceCookie = null)
            NeteaseSearchPage(parseSongs(json))
        }

    // ── 取流 ────────────────────────────────────────────────────────────

    /**
     * 按音质档取流地址。[level] 是网易的档名：standard / exhigh / lossless /
     * hires（jyeffect、sky、jymaster 需要特殊权益，不主动要）。
     */
    suspend fun songUrl(songId: Long, level: String): NeteasePlay = withContext(Dispatchers.IO) {
        val payload = NeteaseCrypto.neteasePayload(
            "ids" to "[$songId]",
            "level" to level,
            "encodeType" to "flac",
        )
        val json = postEapi(PATH_SONG_URL, payload, deviceCookie = null)
        parsePlay(json)
    }

    // ── 扫码登录 ────────────────────────────────────────────────────────

    /**
     * 生成一张登录二维码。客户端通道的码绑在取码时的「设备」上——取码与
     * 轮询必须带着同一份设备信息（同一 deviceId、同一套设备 Cookie），
     * 这里生成并记住它，直到下一张码生成。
     */
    suspend fun qrCreate(): NeteaseQrCreate = withContext(Dispatchers.IO) {
        val device = QrDevice()
        qrDevice = device
        val payload = NeteaseCrypto.neteasePayloadRaw(
            "type" to "3",
            "header" to device.headerJson,
        )
        val json = postEapi(PATH_QR_CREATE, payload, deviceCookie = device.cookieHeader)
        val key = json.optString("unikey").trim()
        if (json.optInt("code", -1) != 200 || key.isEmpty()) {
            throw IOException("netease qr create failed: code=${json.optInt("code", -1)}")
        }
        NeteaseQrCreate(key = key, qrContent = "$referer/login?codekey=$key")
    }

    /** 轮询一张码的状态。803 时凭据已随 Set-Cookie 下发并入存储。 */
    suspend fun qrCheck(key: String): NeteaseQrPoll = withContext(Dispatchers.IO) {
        val device = qrDevice
            ?: throw IOException("netease qr check without a created session")
        val payload = NeteaseCrypto.neteasePayloadRaw(
            "key" to quote(key),
            "type" to "3",
            "header" to device.headerJson,
        )
        val json = postEapi(PATH_QR_CHECK, payload, deviceCookie = device.cookieHeader)
        val code = json.optInt("code", -1)
        val message = json.optString("message").ifBlank { json.optString("msg") }
        if (code == 803) captureLoginCredentials()
        NeteaseQrPoll(code = code, message = message)
    }

    private var qrDevice: QrDevice? = null

    /**
     * 取码时自报的设备信息，做法与桌面客户端一致。取码与轮询之间不变。
     */
    private class QrDevice {
        val deviceId: String = randomDeviceId()

        val headerJson: String by lazy {
            NeteaseCrypto.neteasePayload(
                "os" to "pc",
                "appver" to QR_PC_CLIENT_VERSION,
                "osver" to QR_OS_VERSION,
                "channel" to "netease",
                "deviceId" to deviceId,
                "versioncode" to "140",
                "resolution" to "1920x1080",
                "mobilename" to "",
                "buildver" to (System.currentTimeMillis() / 1000L).toString(),
                "__csrf" to "",
                "requestId" to requestId(),
            )
        }

        /** 设备信息同时以 Cookie 形式随请求走——桌面客户端就是这么发的。 */
        val cookieHeader: String by lazy {
            listOf(
                "os=pc",
                "appver=$QR_PC_CLIENT_VERSION",
                "osver=${urlEncode(QR_OS_VERSION)}",
                "channel=netease",
                "deviceId=$deviceId",
                "versioncode=140",
                "resolution=1920x1080",
            ).joinToString("; ")
        }

        private fun requestId(): String {
            val now = System.currentTimeMillis()
            return "${now}_${(now % 1000L).toString().padStart(4, '0')}"
        }

        private fun urlEncode(value: String): String =
            java.net.URLEncoder.encode(value, "UTF-8")

        companion object {
            fun randomDeviceId(): String {
                val hex = "0123456789ABCDEF"
                val random = SecureRandom()
                return buildString(52) { repeat(52) { append(hex[random.nextInt(16)]) } }
            }
        }
    }

    /** 上一个响应的 x-refresh-token；803 时作 MUSIC_U 的兜底凭据。 */
    private var lastRefreshToken: String = ""

    /** 803 确认后把凭据收进存储：Set-Cookie 已在 postEapi 交回，这里补 refresh token 兜底。 */
    private fun captureLoginCredentials() {
        val refreshToken = lastRefreshToken
        lastRefreshToken = ""
        if (refreshToken.isBlank()) return
        val current = context.cookies()
        if (current[NeteaseAuthStore.MUSIC_U].isNullOrBlank()) {
            context.onSetCookies(listOf("${NeteaseAuthStore.MUSIC_U}=$refreshToken"))
        }
    }

    // ── HTTP ────────────────────────────────────────────────────────────

    private suspend fun postEapi(path: String, payloadJson: String, deviceCookie: String?): JSONObject =
        withContext(Dispatchers.IO) {
            val params = NeteaseCrypto.eapiParams(path, payloadJson)
            val body = FormBody.Builder()
                .add("params", params)
                .build()
            val cookie = deviceCookie ?: buildMap {
                context.cookies().forEach { (k, v) ->
                    if (k.isNotBlank() && v.isNotBlank()) put(k, v)
                }
                // 基础会话 Cookie 在请求层兜底：首次启动、凭据存储尚未就绪时
                // 也要带齐，不能指望存储方记得补。
                putIfAbsent("os", "pc")
                putIfAbsent("appver", "8.10.35")
            }.entries.joinToString("; ") { "${it.key}=${it.value}" }
            val request = Request.Builder()
                .url("$baseUrl$path")
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Referer", referer)
                .header("User-Agent", PC_CLIENT_UA)
                .header("Cookie", cookie)
                .post(body)
                .build()

            http.newCall(request).execute().use { response ->
                lastRefreshToken = response.header("x-refresh-token").orEmpty()
                val setCookies = response.headers("Set-Cookie")
                if (setCookies.isNotEmpty()) context.onSetCookies(setCookies)
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw IOException("netease HTTP ${response.code} for $path")
                }
                JSONObject(text)
            }
        }

    private fun quote(value: String): String =
        "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    // ── 解析 ────────────────────────────────────────────────────────────

    /**
     * cloudsearch/pc 的 `result.songs[]`。字段形状与 app API 一致（ar/al/dt），
     * 但为了在接口换形状时不炸，旧的 artists/album/duration 也认。
     */
    private fun parseSongs(root: JSONObject): List<NeteaseSearchSong> {
        val result = root.optJSONObject("result") ?: return emptyList()
        val songs = result.optJSONArray("songs") ?: return emptyList()
        val out = ArrayList<NeteaseSearchSong>(songs.length())
        for (i in 0 until songs.length()) {
            val song = songs.optJSONObject(i) ?: continue
            val id = song.optLong("id", 0L)
            val name = song.optString("name").trim()
            if (id <= 0L || name.isEmpty()) continue
            out.add(
                NeteaseSearchSong(
                    id = id,
                    name = name,
                    artist = artistsOf(song),
                    album = song.optJSONObject("al")?.optString("name")?.trim().takeUnless { it.isNullOrEmpty() }
                        ?: song.optJSONObject("album")?.optString("name")?.trim().orEmpty(),
                    picUrl = song.optJSONObject("al")?.optString("picUrl")?.takeUnless { it.isBlank() },
                    durationMs = song.optLong("dt", 0L).takeIf { it > 0L }
                        ?: song.optLong("duration", 0L).takeIf { it > 0L }
                        ?: 0L,
                    fee = song.optInt("fee", 0),
                ),
            )
        }
        return out
    }

    private fun artistsOf(song: JSONObject): String {
        val array: JSONArray? = song.optJSONArray("ar") ?: song.optJSONArray("artists")
        if (array == null || array.length() == 0) return ""
        val names = ArrayList<String>(array.length())
        for (i in 0 until array.length()) {
            val name = array.optJSONObject(i)?.optString("name").orEmpty().trim()
            if (name.isNotEmpty()) names.add(name)
        }
        return names.joinToString(", ")
    }

    /**
     * song/enhance/player/url/v1 的答案分类。301=要登录；data[0] 里 url
     * 缺失时按 fee 与 cannotListenReason 分成付费/无权限/未知；freeTrialInfo
     * 在场说明这是一段试听。
     */
    private fun parsePlay(root: JSONObject): NeteasePlay {
        val code = root.optInt("code", -1)
        if (code == 301) return NeteasePlay.RequiresLogin
        if (code != 200) {
            TrackLog.w(TAG, "netease play code=$code")
            return NeteasePlay.NoUrl
        }
        val data: JSONObject? = when (val raw = root.opt("data")) {
            is JSONObject -> raw
            is JSONArray -> raw.optJSONObject(0)
            else -> null
        }
        if (data == null) return NeteasePlay.NoUrl

        val url = data.optString("url").trim()
            .takeUnless { it.isEmpty() || it.equals("null", ignoreCase = true) }
        if (url == null) {
            val dataCode = data.optInt("code", -1)
            val cannotListen = data.optJSONObject("freeTrialPrivilege")
                ?.optInt("cannotListenReason", -1) == 1
            val fee = data.optInt("fee", 0)
            TrackLog.w(TAG, "netease no url: songId=${data.optLong("id", 0)}, dataCode=$dataCode, fee=$fee")
            return when {
                dataCode == 404 -> NeteasePlay.NoPermission
                cannotListen || fee > 0 -> NeteasePlay.Paid
                else -> NeteasePlay.NoUrl
            }
        }
        val preview = data.has("freeTrialInfo") && !data.isNull("freeTrialInfo")
        return NeteasePlay.Success(
            url = url.replaceFirst("http://", "https://"),
            level = data.optString("level").takeUnless { it.isBlank() }.orEmpty(),
            type = data.optString("type").takeUnless { it.isBlank() },
            durationMs = data.optLong("time", 0L).takeIf { it > 0L },
            preview = preview,
        )
    }
}
