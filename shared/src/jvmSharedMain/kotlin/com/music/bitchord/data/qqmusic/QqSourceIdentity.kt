package com.music.bitchord.data.qqmusic

/**
 * [REBITCHORD-PATCH] 让 shared 歌词层确认一个 `src:<configId>::<trackId>`
 * 是否属于内置 QQ 音乐源。只有 QQ 源的 trackId 才是 QQ 歌曲 mid；
 * 别的音源也可能用字母数字 id，不能凭形状就认成精确匹配。
 *
 * app 启动时从 SourceRegistry 装一次判定；未安装时返回 false，宁可走
 * 模糊搜索也不误报精确匹配。
 */
object QqSourceIdentity {
    private var isQqConfig: (String) -> Boolean = { false }

    fun install(predicate: (String) -> Boolean) {
        isQqConfig = predicate
    }

    fun matches(configId: String): Boolean =
        runCatching { isQqConfig(configId) }.getOrDefault(false)
}
