package com.music.bitchord.data.netease

/**
 * [REBITCHORD-PATCH] 网易登录凭据从 app 层注入 shared 歌词层的桥。
 *
 * 歌词解析住在 shared 模块，而加密的 Cookie 仓库住在 app 模块（要
 * Context / EncryptedPrefs）；发布方在启动时装一次提供者，歌词请求
 * 就能在登录态带上 MUSIC_U，从而拿到网易的 yrc 逐字歌词。
 * 未安装或匿名时返回空表，请求退化为匿名行级 lrc。
 */
object NeteaseAuthCookies {
    private var provider: (() -> Map<String, String>)? = null

    fun install(provider: () -> Map<String, String>) {
        this.provider = provider
    }

    fun current(): Map<String, String> =
        runCatching { provider?.invoke().orEmpty() }.getOrElse { emptyMap() }
}
