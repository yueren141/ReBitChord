package com.music.bitchord.data.netease

/**
 * [REBITCHORD-PATCH] 让 shared 歌词层确认一个 `src:<configId>::<trackId>`
 * 是否属于内置网易音源。只有网易源的纯数字 trackId 才是网易歌曲 id；
 * 别的音源也可能用数字 id，不能凭「全是数字」就认成精确匹配。
 *
 * app 启动时从 SourceRegistry 装一次判定；未安装时返回 false，宁可走
 * 模糊搜索也不误报精确匹配。
 */
object NeteaseSourceIdentity {
    private var isNeteaseConfig: (String) -> Boolean = { false }

    fun install(predicate: (String) -> Boolean) {
        isNeteaseConfig = predicate
    }

    fun matches(configId: String): Boolean =
        runCatching { isNeteaseConfig(configId) }.getOrDefault(false)
}
