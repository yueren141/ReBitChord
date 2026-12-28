package com.music.bitchord.data.lyrics

import com.music.bitchord.data.Http
import com.music.bitchord.data.qqmusic.QqSourceIdentity
import com.music.bitchord.data.qqmusic.QrcCrypto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import kotlin.math.abs

/**
 * [REBITCHORD-PATCH] QQ 音乐歌词：逐字 QRC + 整行 LRC 兜底（匿名可取，无需 Cookie）。
 *
 * 两条路，与 [NetEase] 同一口径：
 * - 正在播放的歌自带 QQ mid（内置源打包的 `src:<configId>::<mid>`）→ 直接
 *   按 mid 取词，是精确匹配；
 * - 其它来源没有 mid → 按「歌名 歌手」走 desktop 搜索，候选必须报出对得上的
 *   名字且时长落在容差内，是模糊匹配。
 *
 * 取词先问 `GetPlayLyricInfo`（`qrc:1`）拿逐字歌词：响应里的 `lyric` 是 hex
 * 密文，经 [QrcCrypto] 解出 `QrcInfos` XML，`LyricContent` 里每行是
 * `[start,dur]字(start,dur)字(start,dur)…`，交给 [parseQrc] 变成带
 * [LyricWord] 的行。拿不到（接口无词、解密失败、畸形）再退回整行 LRC。
 *
 * QRC 与 LRC 开头都挂着带拍子的制作名单（词：/曲：/编曲：…）和一行
 * 「歌名 - 歌手」页眉，按名字取词时会被当成正文唱出来，这里按行剔掉。
 */
object QqLyrics {

    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
        "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"
    private const val REFERER = "https://y.qq.com/"
    private const val DURATION_TOLERANCE_SECONDS = 8
    private const val LYRIC_PATH = "https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg"
    private const val MUSICU_PATH = "https://u.y.qq.com/cgi-bin/musicu.fcg"

    /** 歌词正文里有没有歌，以及是怎么对上号的。 */
    data class Found(val lines: List<LyricLine>, val exact: Boolean)

    /**
     * 制作名单：`词：周杰伦` / `編曲：…` / `合声编写：…` / `录音工程：…`。
     * 只有拍子没有要唱的词，唱出来就是报幕。带 `工程师/助理/编写` 这类
     * 后缀的岗位要连后缀一起认，否则 QRC 会把整段名单当正文。
     */
    private val CREDIT_LINE = Regex(
        """^\s*(?:作词|作詞|作曲|编曲|編曲|填词|填詞|词曲|詞曲|词|詞|曲|制作人|製作人|监制|監製|""" +
            """出品人?|发行|發行|演唱|监唱|監唱|""" +
            """合声(?:编写|編寫)?|合聲(?:編寫)?|和声(?:编写|編寫)?|和聲(?:編寫)?|伴唱|""" +
            """吉他手?|贝斯手?|貝斯手?|鼓手?|键盘(?:手)?|鍵盤(?:手)?|弦乐|弦樂|""" +
            """录音(?:师|師|助理|工程|室|棚)?|錄音(?:師|助理|工程|室|棚)?|""" +
            """混音(?:师|師|工程)?|母带(?:师|師|工程)?|母帶(?:師|工程)?|""" +
            """配唱(?:制作人|製作人)?|企划|企劃|统筹|統籌|后期(?:制作|製作)?|後期(?:製作)?|""" +
            """人声(?:编辑|編輯)?|人聲(?:編輯)?|OP|SP)\s*[:：]""",
    )

    /** QRC 的行头：`[startMs,durationMs]`；`[ti:…]` 这类元数据行不匹配。 */
    private val QRC_LINE = Regex("""^\[(\d+),(\d+)](.*)$""")

    /** QRC 的字标签：`(startMs,durationMs)`，兼容带第三项的老格式。 */
    private val QRC_WORD = Regex("""\((\d+),(\d+)(?:,\d+)?\)""")

    private val QRC_CONTENT = Regex("""LyricContent="([\s\S]*?)"(?=\s|/|>)""")

    suspend fun lyrics(
        title: String,
        artist: String,
        durationMs: Long,
        videoId: String,
    ): Found? = withContext(Dispatchers.IO) {
        val exactMid = midFrom(videoId)
        val mid = exactMid ?: searchMid(title, artist, durationMs) ?: return@withContext null
        val wordLines = fetchQrcLines(mid, title, artist)
        val lines = wordLines ?: run {
            val raw = fetchLyric(mid) ?: return@withContext null
            cleanLyric(raw, title, artist).takeIf { it.isNotEmpty() }
        } ?: return@withContext null
        Found(lines, exact = exactMid != null)
    }

    /**
     * 正在播放的歌自带的 QQ mid。只有内置 QQ 源确认过的 `src:` 前缀才认，
     * 老模块打包的 id 与别的源的字母数字 id 都不认——它们不是 mid，硬当成
     * mid 取词只会取回另一首歌。
     */
    internal fun midFrom(videoId: String): String? = runCatching {
        if (!videoId.startsWith("src:") || !videoId.contains("::")) return@runCatching null
        val configId = videoId.removePrefix("src:").substringBefore("::")
        val trackId = videoId.substringAfter("::", "")
        if (!QqSourceIdentity.matches(configId)) return@runCatching null
        trackId.takeIf { it.length in 8..20 && it.all(Char::isLetterOrDigit) }
    }.getOrNull()

    /**
     * 没有 mid 时按名字搜一曲 mid：候选必须报出对得上的歌名，时长落在
     * [DURATION_TOLERANCE_SECONDS] 内，取时长最近的一条。
     */
    private fun searchMid(title: String, artist: String, durationMs: Long): String? {
        val query = listOf(title, artist).filter { it.isNotBlank() }.joinToString(" ")
        if (query.isBlank()) return null
        val payload = buildJsonObject {
            put("comm", buildJsonObject {
                put("ct", 19)
                put("cv", 1859)
                put("uin", "0")
            })
            put("req", buildJsonObject {
                put("module", "music.search.SearchCgiService")
                put("method", "DoSearchForQQMusicDesktop")
                put("param", buildJsonObject {
                    put("num_per_page", 8)
                    put("page_num", 1)
                    put("query", query)
                    put("search_type", 0)
                })
            })
        }
        val url = MUSICU_PATH.toHttpUrl().newBuilder()
            .addQueryParameter("data", payload.toString())
            .build()
        val body = get(url.toString()) ?: return null
        return pickMid(body, title, (durationMs / 1000).toInt())
    }

    /** [pickMid] 的纯函数部分，独立可测。 */
    internal fun pickMid(searchJson: String, title: String, seconds: Int): String? = runCatching {
        val list = Json.parseToJsonElement(searchJson).jsonObject["req"]
            ?.jsonObject?.get("data")?.jsonObject
            ?.get("body")?.jsonObject
            ?.get("song")?.jsonObject
            ?.get("list") as? JsonArray ?: return@runCatching null
        list.mapNotNull { it as? JsonObject }
            .filter { row ->
                val name = row["name"]?.jsonPrimitive?.contentOrNull
                    ?: row["title"]?.jsonPrimitive?.contentOrNull
                lyricsTitlesMatch(title, name)
            }
            .filter { row ->
                val duration = row["interval"]?.jsonPrimitive?.intOrNull ?: 0
                seconds <= 0 || duration <= 0 || abs(duration - seconds) <= DURATION_TOLERANCE_SECONDS
            }
            .minByOrNull { row ->
                val duration = row["interval"]?.jsonPrimitive?.intOrNull ?: 0
                if (seconds > 0 && duration > 0) abs(duration - seconds) else 0
            }
            ?.let { row -> row["mid"]?.jsonPrimitive?.contentOrNull }
            ?.takeIf { it.length in 8..20 && it.all(Char::isLetterOrDigit) }
    }.getOrNull()

    /**
     * `GetPlayLyricInfo` 的 JSON：`req_1.data.lyric` 是 QRC 的 hex 密文
     * （`crypt:1`），`qrc` 不为 1 或 lyric 为空即没有逐字词。这里只认
     * 形状合法的 hex，解不了让调用方退回 LRC。
     */
    internal fun parseQrcResponse(json: String): String? = runCatching {
        val req = Json.parseToJsonElement(json).jsonObject["req_1"]?.jsonObject
            ?: return@runCatching null
        val code = req["code"]?.jsonPrimitive?.intOrNull ?: 0
        if (code != 0) return@runCatching null
        val data = req["data"]?.jsonObject ?: return@runCatching null
        val hex = data["lyric"]?.jsonPrimitive?.contentOrNull?.trim() ?: return@runCatching null
        val validHex = hex.length >= 16 && hex.length % 2 == 0 &&
            hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
        hex.takeIf { validHex }
    }.getOrNull()

    /** 从 `QrcInfos` XML 里取 `Lyric_1` 的 `LyricContent` 并还原 XML 转义。 */
    internal fun extractQrcText(xml: String): String? {
        val raw = QRC_CONTENT.find(xml)?.groupValues?.get(1) ?: return null
        val text = unescapeXml(raw).trim()
        return text.takeIf { it.isNotEmpty() && it.contains('[') }
    }

    /**
     * QRC 正文 → 带逐字时间的行：
     * `[start,dur]字(start,dur)字(start,dur)…`。文字写在它自己的时间戳前面；
     * 空格也是一个带时间的片段（` (320,160)`），[wordsFromRuns] 靠它分词，
     * 中文没有空格则一字一词。元数据行（`[ti:…]`）与没有片段的空行跳过。
     */
    internal fun parseQrc(source: String): List<LyricLine> {
        val lines = ArrayList<LyricLine>()
        for (raw in source.lineSequence()) {
            val match = QRC_LINE.matchEntire(raw.trim()) ?: continue
            val lineStart = match.groupValues[1].toLongOrNull() ?: continue
            val body = match.groupValues[3]
            val tokens = QRC_WORD.findAll(body).toList()
            if (tokens.isEmpty()) continue

            val runs = ArrayList<TimedRun>(tokens.size)
            var cursor = 0
            for (token in tokens) {
                val text = body.substring(cursor, token.range.first)
                cursor = token.range.last + 1
                val start = token.groupValues[1].toLongOrNull() ?: continue
                val duration = token.groupValues[2].toLongOrNull() ?: 0L
                runs.add(TimedRun(start, start + duration, text))
            }
            // 最后一个时间戳后面若还挂着字（畸形），并进最后一个片段，不丢词。
            if (cursor < body.length && runs.isNotEmpty()) {
                val last = runs.removeAt(runs.size - 1)
                runs.add(TimedRun(last.startMs, last.endMs, last.raw + body.substring(cursor)))
            }
            val text = runs.joinToString("") { it.raw }.trim()
            if (text.isEmpty()) continue
            lines.add(LyricLine(lineStart, text, words = wordsFromRuns(runs)))
        }
        return lines
    }

    /** `fcg_query_lyric_new.fcg` 的 JSON：`lyric` 是整段 LRC，`retcode` 非 0 即无词。 */
    internal fun parseLyricResponse(json: String): String? = runCatching {
        val root = Json.parseToJsonElement(json).jsonObject
        val retcode = root["retcode"]?.jsonPrimitive?.contentOrNull
        if (retcode != null && retcode != "0") return@runCatching null
        val lyric = root["lyric"]?.jsonPrimitive?.contentOrNull
        lyric?.takeIf { it.isNotBlank() && it.contains('[') }
    }.getOrNull()

    /**
     * 把原始 LRC 清成可唱的行：剔掉制作名单，以及开头那行「歌名 - 歌手」
     * 页眉（只在它是第一条有拍子的行、拍子在 0 秒附近且文字确实以歌名开头
     * 时才剔，避免误伤正文）。
     */
    internal fun cleanLyric(raw: String, title: String, artist: String): List<LyricLine> =
        cleanParsed(LrcLib.parseLrc(raw), title, artist)

    /** [cleanLyric] 的已解析版本：LRC 与 QRC 共用同一套名单/页眉过滤。 */
    internal fun cleanParsed(parsed: List<LyricLine>, title: String, artist: String): List<LyricLine> {
        val withoutCredits = parsed.filterNot { CREDIT_LINE.containsMatchIn(it.text) }
        val firstReal = withoutCredits.indexOfFirst { !it.isGap }
        if (firstReal < 0) return emptyList()
        val candidate = withoutCredits[firstReal]
        if (candidate.timeMs <= 1_500L && isHeaderLine(candidate.text, title, artist)) {
            return withoutCredits.filterIndexed { index, _ -> index != firstReal }
        }
        return withoutCredits
    }

    private fun isHeaderLine(text: String, title: String, artist: String): Boolean {
        val want = title.normalizeForLyricsMatch()
        if (want.isEmpty()) return false
        val got = text.normalizeForLyricsMatch()
        if (!got.startsWith(want)) return false
        val performers = artist.split(',', '/', '&', '、')
            .map { it.normalizeForLyricsMatch() }
            .filter { it.isNotEmpty() }
        // 归一化把「 - 」这类分隔符都去掉了，页眉归一化后就是 歌名+歌手+…
        return got.length > want.length && (performers.isEmpty() || performers.any { got.contains(it) })
    }

    private fun fetchQrcLines(mid: String, title: String, artist: String): List<LyricLine>? {
        // 逐字这一路是增强：请求失败、密文解不开、XML 畸形都只算没拿到，
        // 不能把异常抛给上层把整家源判死——同一次调用还要退回 LRC。
        val source = runCatching {
            val payload = buildJsonObject {
                put("comm", buildJsonObject {
                    put("ct", 19)
                    put("cv", 1859)
                    put("uin", "0")
                })
                put("req_1", buildJsonObject {
                    put("module", "music.musichallSong.PlayLyricInfo")
                    put("method", "GetPlayLyricInfo")
                    put("param", buildJsonObject {
                        put("songMID", mid)
                        put("songID", 0)
                        put("crypt", 1)
                        put("qrc", 1)
                        put("qrc_t", 0)
                        put("trans", 0)
                        put("trans_t", 0)
                        put("roma", 0)
                        put("roma_t", 0)
                    })
                })
            }
            val url = MUSICU_PATH.toHttpUrl().newBuilder()
                .addQueryParameter("data", payload.toString())
                .build()
            val body = get(url.toString()) ?: return@runCatching null
            val hex = parseQrcResponse(body) ?: return@runCatching null
            val xml = QrcCrypto.decrypt(hex) ?: return@runCatching null
            extractQrcText(xml)
        }.getOrNull() ?: return null
        return cleanParsed(parseQrc(source), title, artist).takeIf { it.isNotEmpty() }
    }

    private fun fetchLyric(mid: String): String? {
        val url = LYRIC_PATH.toHttpUrl().newBuilder()
            .addQueryParameter("songmid", mid)
            .addQueryParameter("format", "json")
            .addQueryParameter("nobase64", "1")
            .addQueryParameter("g_tk", "5381")
            .build()
        val body = get(url.toString()) ?: return null
        return parseLyricResponse(body)
    }

    private fun unescapeXml(text: String): String {
        if ('&' !in text) return text
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '&') {
                val semi = text.indexOf(';', i + 1)
                if (semi in (i + 2)..(i + 12)) {
                    val entity = text.substring(i + 1, semi)
                    val replacement = when (entity) {
                        "quot" -> "\""
                        "apos" -> "'"
                        "lt" -> "<"
                        "gt" -> ">"
                        "amp" -> "&"
                        else -> when {
                            entity.startsWith("#x") || entity.startsWith("#X") ->
                                entity.substring(2).toIntOrNull(16)?.let(::codePointText)
                            entity.startsWith("#") ->
                                entity.substring(1).toIntOrNull()?.let(::codePointText)
                            else -> null
                        }
                    }
                    if (replacement != null) {
                        out.append(replacement)
                        i = semi + 1
                        continue
                    }
                }
            }
            out.append(c)
            i++
        }
        return out.toString()
    }

    private fun codePointText(codePoint: Int): String? =
        if (codePoint in 0..0x10FFFF) runCatching { String(Character.toChars(codePoint)) }.getOrNull() else null

    private fun get(url: String): String? {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", UA)
            .header("Referer", REFERER)
            .build()
        return Http.client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) null else response.body?.string()
        }
    }
}
