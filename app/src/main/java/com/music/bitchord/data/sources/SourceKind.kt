package com.music.bitchord.data.sources

/**
 * The kinds of source this build knows how to talk to.
 *
 * Fixed and small on purpose. **[rank] is the order sources are tried** — see
 * `SourceRegistry.active()`, which sorts on it — so the sources a user added
 * come first, then the legacy built-in module kind, then JioSaavn, then
 * YouTube Music. Adding a source means adding a [MusicSource]
 * implementation and an entry here, which is the point — every protocol the
 * app speaks is one someone can read in this repo, and a source can't teach
 * the app a new way to behave after it ships.
 *
 * What varies per *instance* — which index, whose module — is [SourceConfig].
 */
enum class SourceKind(
    val label: String,
    val detail: String,
    /** The chips under the name on the sources screen. */
    val labels: List<String>,
    /** Whether an instance needs a URL before it can do anything — and so needs an editor. */
    val needsServer: Boolean,
    /** Whether this kind can serve bit-exact audio when asked. */
    val canServeLossless: Boolean,
    /**
     * Whether this kind answers quickly enough to be worth asking *before* a
     * track is played, so its copy can be pinned and cached ahead of time.
     *
     * Measured on this device, the gap is not close: JioSaavn answers a search
     * and hands back a stream URL in about 0.4s, while a module index takes
     * 7-13s to walk its backends — and read-ahead runs on the track *after* the
     * one playing, so a lookup that slow is usually still going when the
     * listener arrives. A wasted JioSaavn resolve costs one HTTP round trip; a
     * wasted module resolve costs a QuickJS engine, an index fetch and several
     * backend searches. The first is worth spending speculatively and the
     * second is not.
     *
     * False for [YOUTUBE] as well, though it *is* warmed ahead of time — that
     * happens through its own read-ahead in
     * [AudioCache][com.music.bitchord.playback.AudioCache], which speaks video
     * ids directly and needs no cross-source match to find the track.
     */
    val worthPrefetching: Boolean = false,
    /**
     * Where this kind sits in the walk, low first.
     *
     * Separate from [ordinal] because two kinds share a position: an addon and
     * a module index are both sources the user added on purpose, and which of
     * *those* is asked first is theirs to set by dragging — see
     * [SourceRegistry.reorderAddons][com.music.bitchord.data.sources.SourceRegistry.reorderAddons].
     * Sorting on `ordinal` made that impossible to express: a stable sort would
     * always put every addon ahead of every module index whatever order the
     * list was in, so the drag would have moved a row on screen and changed
     * nothing about what was actually asked first.
     */
    val rank: Int,
) {
    /**
     * An addon server the user pointed at themselves.
     *
     * The one kind that can be added on the sources screen, and the answer to
     * "who supplies the catalogue" now that it is nobody this app ships with.
     * An addon is a plain HTTP server — `/manifest.json`, `/search`, `/stream`,
     * JSON both ways — so unlike [MODULE] there is no code to download and
     * nothing to sandbox: the app asks questions and reads answers.
     *
     * Any number may be configured, tried in the order they were added, which
     * is why this carries no single-instance rule of the sort [CUSTOM_MODULE]
     * had. Declared first so a source the user chose on purpose is asked before
     * anything the app fell back to.
     */
    ADDON(
        label = "Addon",
        detail = "An addon server you host or were given a link to. Searched and streamed over " +
            "plain HTTP — no code is downloaded or run.",
        labels = listOf("FLAC", "Lossless", "Hi-Res"),
        needsServer = true,
        canServeLossless = true,
        // Literal, not [USER_ADDED]: an enum entry is constructed before
        // its own companion exists.
        rank = 0,
    ),

    /**
     * [REBITCHORD-PATCH] An LX (洛雪) music-source script the user imported.
     *
     * The script file lives in [LxScriptStore][com.music.bitchord.data.LxScriptStore];
     * [SourceConfig.baseUrl] carries its store id. Unlike [ADDON] nothing is
     * fetched — the script is already on the device — so [needsServer] is
     * false. Search runs on the adapter's built-in anonymous wy/kg endpoints;
     * streaming is the script's own musicUrl resolution, so lossless is
     * possible but never promised (the script's declared quality list decides
     * per row).
     */
    LX_SCRIPT(
        label = "LX script",
        detail = "An imported LX (luoxue) music-source script. Search runs on built-in " +
            "anonymous endpoints; the script resolves the stream URL.",
        labels = listOf("Plugins", "Lossless"),
        needsServer = false,
        canServeLossless = true,
        rank = 0,
    ),

    /**
     * A module index the user pointed at themselves.
     *
     * Legacy, and no longer offered: the sources screen has no way to add one
     * and [ADDON] is what that entry point creates now. Kept as a kind so an
     * index configured by an earlier build keeps working for whoever still has
     * one — same protocol as [MODULE], served by the same [ModuleSource].
     */
    CUSTOM_MODULE(
        label = "Custom module",
        detail = "Your own compatible module index. Tried before the built-in one.",
        labels = listOf("FLAC", "Lossless", "Hi-Res", "Plugins"),
        needsServer = true,
        canServeLossless = true,
        // Literal, not [USER_ADDED]: an enum entry is constructed before
        // its own companion exists.
        rank = 0,
    ),

    /**
     * A URL to a compatible module-index JSON.
     *
     * The index lists JS plugin descriptors; each plugin ships a JS file
     * that exports `searchTracks()` and `getTrackStreamUrl()`. The app
     * fetches the index, loads each plugin's JS into a QuickJS sandbox,
     * and calls those functions.
     *
     * The JS runs in a sandboxed QuickJS VM with no access to the Android
     * runtime, only to a wired-in `fetch()` implementation.
     *
     * Legacy, and no longer created by anything: this kind was only ever
     * seeded from a build-time index URL, which this build no longer carries.
     * [SourceRegistry.init] drops any left over from an install that did. Kept
     * so the enum a stored config names still exists — see the decode there,
     * which loses an entry whose kind it cannot resolve.
     */
    MODULE(
        label = "Module source",
        detail = "A URL to a compatible module index. Modules are JS plugins that " +
            "can search and stream from services like Tidal, Qobuz, Apple Music and more.",
        labels = listOf("FLAC", "Lossless", "Hi-Res", "Plugins"),
        needsServer = true,
        canServeLossless = true,
        rank = 1,
    ),

    /**
     * [REBITCHORD-PATCH] 网易云音乐聚合源——内置的第一方中文目录。
     *
     * 与 [JIOSAAVN] 同级（同为内置的补充曲库），但排在它前面：对这台
     * app 的主要受众，网易是中文曲目的第一来源。匿名即可搜索并播放免费
     * 曲目；扫码登录后按账号权益解锁更高音质。详见
     * [NeteaseSource][com.music.bitchord.data.sources.netease.NeteaseSource]。
     *
     * [canServeLossless] 刻意 false：网易拿不到无损时可以给 320k，这不是
     * "没有能服务的音质"，而是"按权益给了能给的"——把 true 留给"回答
     * 不了就整源跳过"的语义，会让 HIGH 天花板的连接错失整个网易目录。
     */
    NETEASE(
        label = "NetEase",
        detail = "网易云音乐聚合源。匿名可搜索并播放免费曲目，扫码登录后按账号权益解锁更高音质。",
        labels = listOf("Free", "VIP", "320k+"),
        needsServer = false,
        canServeLossless = false,
        worthPrefetching = true,
        rank = 2,
    ),

    /**
     * [REBITCHORD-PATCH] QQ 音乐聚合源——内置的第二方中文目录。
     *
     * 与 [NETEASE] 同级：匿名可搜索、可放免费曲目（128k AAC 整曲流）；VIP 曲
     * 拿不到地址，按未命中让行。登录（会员权益）尚未接入。详见
     * [QqMusicSource][com.music.bitchord.data.sources.qqmusic.QqMusicSource]。
     *
     * [canServeLossless] 同为 false：匿名档只有 128k 一档，不能让 HIGH 天花板的
     * 连接把整个 QQ 目录跳过。
     */
    QQ_MUSIC(
        label = "QQ Music",
        detail = "QQ 音乐聚合源。匿名可搜索并播放免费曲目（128k AAC）；VIP 曲目暂不可播。",
        labels = listOf("Free", "128k AAC"),
        needsServer = false,
        canServeLossless = false,
        worthPrefetching = true,
        rank = 2,
    ),

    JIOSAAVN(
        label = "JioSaavn",
        detail = "Optional JioSaavn streams up to 320kbps AAC/MP4. Catalogue matching can select the wrong song.",
        labels = listOf("High Quality", "320kbps"),
        needsServer = false,
        canServeLossless = false,
        worthPrefetching = true,
        rank = 2,
    ),

    /**
     * The source the app was built on, listed here so it always has a fixed
     * place: second, behind the module source. It cannot be removed — see
     * [SourceRegistry]. Nothing else in the app can supply a home feed, a
     * radio station or a related-tracks queue.
     */
    YOUTUBE(
        label = "YouTube Music",
        detail = "The full catalogue, at Opus up to about 171 kbps. Lossy — there is no " +
            "lossless rendition to ask for.",
        labels = listOf("Lossy", "Full catalogue", "Radio"),
        needsServer = false,
        canServeLossless = false,
        rank = 3,
    ),
    ;

    /** Whether this is a source the user configured, rather than one that ships. */
    val isUserAdded: Boolean get() = rank == USER_ADDED

    companion object {
        /**
         * The shared rank of every source the user added. Their order among
         * themselves is the stored list order, which is what a drag rewrites.
         */
        const val USER_ADDED = 0
    }
}
