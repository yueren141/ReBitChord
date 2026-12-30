import { useSyncExternalStore } from 'react';

/**
 * The desktop's strings, in the user's language (no i18n library: the UI has
 * one flat dictionary per language and a `t()` that reads it).
 *
 * The language is the saved pick when there is one, else the browser's, else
 * English. A dictionary entry is the English text itself or a replacement for
 * it, so an untranslated string is never lost — [t] falls back through
 * zh → the key verbatim, which is the English copy. Keys may carry
 * `{name}` placeholders, filled from the second argument.
 */

export type Language = 'en' | 'zh';

const LANG_KEY = 'bitchord:lang';

function systemLanguage(): Language | null {
  if (typeof navigator === 'undefined') return null;
  for (const tag of navigator.languages ?? [navigator.language]) {
    if (/^zh\b|^-zh\b/i.test(tag)) return 'zh';
    if (/^en\b/i.test(tag)) return 'en';
  }
  return null;
}

function savedLanguage(): Language | null {
  try {
    const saved = localStorage.getItem(LANG_KEY);
    return saved === 'zh' || saved === 'en' ? saved : null;
  } catch {
    return null;
  }
}

let current: Language = savedLanguage() ?? systemLanguage() ?? 'en';

/** The document's language tag, kept in step from the first load onward (a
 * change goes through [setLanguage]; the initial pick happens before any UI
 * renders, so it sets it here once). */
if (typeof document !== 'undefined') {
  document.documentElement.lang = current === 'zh' ? 'zh-CN' : 'en';
}

const listeners = new Set<() => void>();

/** The active language, for code outside React. */
export const activeLanguage = (): Language => current;

export function setLanguage(language: Language): void {
  current = language;
  try {
    localStorage.setItem(LANG_KEY, language);
  } catch {
    // A private mode that keeps no storage still gets the language this session.
  }
  if (typeof document !== 'undefined') document.documentElement.lang = language === 'zh' ? 'zh-CN' : 'en';
  for (const listener of listeners) listener();
}

function subscribe(listener: () => void): () => void {
  listeners.add(listener);
  return () => listeners.delete(listener);
}

function getSnapshot(): Language {
  return current;
}

/** The active language, reactive: a change re-renders every component that asks. */
export function useLanguage(): Language {
  return useSyncExternalStore(subscribe, getSnapshot, getSnapshot);
}

/** One key's text, or the key itself (an English phrase) when no translation covers it. */
export function t(key: string, params?: Record<string, string | number>): string {
  const text = current === 'zh' ? (zhDictionary.get(key) ?? key) : key;
  if (!params) return text;
  return text.replace(/\{(\w+)\}/g, (whole, name: string) =>
    name in params ? String(params[name]) : whole,
  );
}

/** [t] for components: re-renders when the language changes. */
export function useT(): (key: string, params?: Record<string, string | number>) => string {
  useSyncExternalStore(subscribe, getSnapshot, getSnapshot);
  return t;
}

// ── The Chinese dictionary ────────────────────────────────────────────────────

const zhEntries: Record<string, string> = {
  // ── Shell — common words
  'Home': '首页',
  'Search': '搜索',
  'Library': '媒体库',
  'Browse': '浏览',
  'Settings': '设置',
  'Addons': '插件',
  'Back': '返回',
  'Cancel': '取消',
  'Close': '关闭',
  'Save': '保存',
  'Retry': '重试',
  'Delete': '删除',
  'Remove': '移除',
  'Edit': '编辑',
  'Done': '完成',
  'Refresh': '刷新',
  'OK': '好的',
  'Off': '已关闭',
  'Working': '正常',
  'Checking…': '检查中…',

  // ── Addons page (AddonsPage.tsx)
  'Addons are available in the BitChord desktop app and the Android app.':
    '插件功能在 BitChord 桌面版和 Android 版中可用。',
  'Play From Addons': '从插件播放',
  'When an addon has a song, play it from there, in the best quality it offers. YouTube Music plays the rest.':
    '插件有这首歌时，就用它提供的最高音质播放；其余交给 YouTube Music。',
  'Direct Source Stream': '直连音源播放',
  'Off while you’re in a Listen Together party.': '一起听派对期间保持关闭。',
  'Wait for your addons before a song starts, so it plays from one from the first note. Off, a song starts on whichever answers first, and a better copy takes over mid-song.':
    '歌曲开始前先等待插件应答，从第一个音符起就由插件播放。关闭时，歌曲由最先应答的一路开始播放，途中再换上更好的版本。',
  'Track Length Tolerance': '曲目时长容差',
  'Track length tolerance': '曲目时长容差',
  ' (default)': '（默认）',
  'How far an addon’s copy may run from the song’s length and still count as the same recording. Larger accepts more matches; smaller is stricter. The default is {sec} seconds. When a song plays from YouTube, the addons keep looking, and a lossless copy, or one clearly better than YouTube’s, takes over. Upgrade Quality and Revert to Original in the song’s menu do it by hand.':
    '插件副本的时长与原曲相差不超过该秒数时，才算同一次录音。数值越大接受的匹配越多，越小越严格。默认 {sec} 秒。歌曲由 YouTube 播放时，插件会继续寻找，一旦出现无损版本或明显更好的版本就会自动接替；也可以在歌曲菜单里手动“升级音质”或“恢复原版”。',
  'Your Addons': '你的插件',
  'An addon is a server you host or were given a link to. BitChord asks it for songs over plain HTTP; no code is downloaded or run. Addons are asked in this order, before YouTube Music.':
    '插件是你自己架设或拿到链接的服务器。BitChord 通过普通 HTTP 向它索取歌曲，不会下载或运行任何代码。插件按此顺序被询问，且先于 YouTube Music。',
  'Add an Addon': '添加插件',
  'Point BitChord at an addon server you host or were given a link to': '指向你自己架设或拿到链接的插件服务器',
  'Paste the addon’s URL, either its root or its manifest.json. BitChord reads what it can search and stream, then asks it for tracks over plain HTTP. A module index is different: BitChord downloads its JS modules and runs them on this computer — add module sources you trust.':
    '粘贴插件的 URL（站点根目录或 manifest.json 均可）。BitChord 会读取它的搜索与取流能力，然后通过普通 HTTP 向它索取曲目。模块索引则不同：BitChord 会下载其中的 JS 模块并在本机运行——请只添加你信任的模块源。',
  'Add': '添加',
  'Addon URL': '插件 URL',
  'Outdated addon': '过时的插件',
  'This addon is out of date. It still works, but ask its developer to update it by following the latest BitChord addon docs.':
    '这个插件已过时。它仍可工作，但请其开发者按照最新的 BitChord 插件文档更新。',
  'Asks for BitChord verification': '要求 BitChord 验证',
  'Working · {detail}': '正常 · {detail}',
  'Not answering: {reason}': '无应答：{reason}',
  'Ask it earlier': '提前询问',
  'Ask it later': '延后询问',
  'Remove {name}?': '移除 {name}？',
  'BitChord stops asking it for songs. You can add it again with its URL.':
    'BitChord 将不再向它索取歌曲。之后仍可用它的 URL 再次添加。',
  'Use {name}': '使用 {name}',
  'Quality for {name}': '{name} 的音质',
  'Remove {name}': '移除 {name}',
  'Added {name}': '已添加 {name}',
  '{name} already uses this address': '{name} 已在使用这个地址',

  // ── Desktop settings page (DesktopSettingsPage.tsx)
  'Desktop': '桌面',
  'Keep in Menu Bar When Closed': '关闭窗口时保留在菜单栏',
  'Keep in System Tray When Closed': '关闭窗口时保留在系统托盘',
  'Closing the window keeps the music playing. Quit from the menu bar icon or with ⌘Q.':
    '关闭窗口不会停止播放。通过菜单栏图标或 ⌘Q 退出。',
  'Closing the window keeps the music playing. Quit from the tray icon.':
    '关闭窗口不会停止播放。通过托盘图标退出。',
  'App Language': '应用语言',
  'The app follows your system language until you pick one here.':
    '应用默认跟随系统语言；在此选择后将固定使用所选语言。',

  // ── Backup & Restore (DesktopSettingsPage.tsx, data/backup.ts)
  'Backup & Restore': '备份与恢复',
  'Export Backup': '导出备份',
  'Import Backup': '导入备份',
  'Export': '导出',
  'Import': '导入',
  'Import this backup?': '要导入这份备份吗？',
  'Importing replaces every preference on this computer with the backup’s. This can’t be undone.':
    '导入会用备份里的内容替换这台电脑上的全部偏好设置，且无法撤销。',
  'Backup saved to {path}': '备份已保存到 {path}',
  'Applied {applied} preferences from {from}. Reloading…': '已应用来自 {from} 的 {applied} 项设置，正在重新加载…',
  'No preferences in that backup apply to the desktop.': '该备份中没有适用于桌面版的偏好设置。',
  'an earlier backup': '更早的备份',
  'That doesn’t look like a BitChord backup.': '这看起来不像 BitChord 的备份文件。',
  'That backup is from another app.': '这份备份来自另一个应用。',
  'That backup was written by a newer version of BitChord.': '这份备份来自更新版本的 BitChord。',
  'That file couldn’t be read.': '无法读取该文件。',
  'Every preference as one JSON file you own. Like on the phone, it never contains sources or sign-ins.':
    '全部偏好设置存为一个你拥有的 JSON 文件；与手机版一样，绝不包含插件源和登录信息。',

  // ── Sidebar (Sidebar.tsx, MobileTopBar.tsx)
  'New': '新歌',
  'Playlists': '播放列表',
  'Spotify': 'Spotify',
  'All Spotify Playlists': '全部 Spotify 播放列表',
  'BitChord Extension': 'BitChord 扩展',
  'Update': '更新',
  'Version {version} is available': '有新版本 {version}',
  'Get the Android app': '获取 Android 版',
  'Close Settings': '关闭设置',
  'Back to previous page': '返回上一页',
  'Open menu': '打开菜单',
  'Main': '主导航',
  'Recently Played': '最近播放',
  'Artists': '歌手',
  'Albums': '专辑',
  'Songs': '歌曲',
  'Made for You': '为你推荐',
  'All Playlists': '全部播放列表',

  // ── Player chrome (PlayerBar.tsx, VideoQuality.tsx)
  'Player': '播放器',
  'Shuffle': '随机播放',
  'Previous': '上一首',
  'Next': '下一首',
  'Loading': '加载中',
  'Play': '播放',
  'Pause': '暂停',
  'Repeat': '循环播放',
  'Repeat all': '列表循环',
  'Repeat one': '单曲循环',
  'Lyrics': '歌词',
  'Up Next': '即将播放',
  'Auto': '自动',
  'Video quality': '视频画质',
  'Quality': '画质',

  // ── Up Next (UpNext.tsx, AutomixWarning.tsx, Banner.tsx)
  'Play {name}': '播放 {name}',
  'More options for {name}': '{name} 的更多选项',
  'Play Now': '立即播放',
  'Play Next': '下一首播放',
  'Remove from Up Next': '从即将播放中移除',
  'Playing from {name}': '播放自 {name}',
  'Clear': '清空',
  'AutoPlay': '自动连播',
  'AutoPlay: keep playing similar music when the queue ends':
    '自动连播：队列播完后继续播放相似的音乐',
  'Playback options': '播放选项',
  'Crossfade': '淡入淡出',
  '{sec} seconds': '{sec} 秒',
  'Automix': '自动混接',
  'Nothing in Up Next': '即将播放里还没有歌',
  'AutoPlay is finding similar music.': '自动连播正在寻找相似的音乐。',
  'Songs you play next appear here.': '接下来播放的歌曲会显示在这里。',
  'Similar music, from YouTube Music’s radio.': '相似音乐，来自 YouTube Music 电台。',
  'Automix Uses More Memory': '自动混接会占用更多内存',
  'Turn On Automix': '开启自动混接',
  'Automix listens to each new song with on-device models to find its beats, key and vocals. While it does, for about a minute each time a new song comes up, BitChord can use up to around 1 GB of memory.':
    '自动混接用本机模型分析每首新歌的节拍、调性和人声。每次来新歌都要分析约一分钟，期间 BitChord 可能占用最高 1 GB 左右的内存。',
  'The rest of the time it uses no more than usual. On a computer with little memory free, other apps may slow down meanwhile.':
    '其余时间占用与不开时相同。如果电脑可用内存较少，期间其他应用可能变慢。',
  'Dismiss': '关闭提示',

  // ── Account (AccountButton.tsx)
  'Continue with Google': '通过 Google 继续',
  'Connect YouTube Music': '连接 YouTube Music',
  'Reading account…': '正在读取账号…',
  'Retry YouTube Sign-In': '重试 YouTube 登录',
  'Account': '账号',
  'Brand': '品牌号',
  'Add Account': '添加账号',
  'Disconnect from BitChord': '断开与 BitChord 的连接',

  // ── Song Info (SongInfoDialog.tsx)
  'Song Info': '歌曲信息',
  'Title': '标题',
  'Album': '专辑',
  'Duration': '时长',
  'Plays': '播放次数',
  'Explicit': '脏话标记',
  'Yes': '是',
  'Source ID': '来源 ID',
  'Video ID': '视频 ID',
  'Playing ID': '播放 ID',
  'Stream': '音流',
  'Format': '格式',
  'Loudness': '响度',
  'Copy {name}': '复制{name}',
  '{name} copied': '已复制{name}',

  // ── Lyric settings (LyricsSettings.tsx)
  'Lyric settings': '歌词设置',
  'Lyric Sources': '歌词来源',
  'Providers': '歌词源',
  'Asked all at once; the first in this order with word-timed lyrics wins.':
    '同时询问所有歌词源；按此顺序取第一个带逐字时间轴的结果。',
  'Move {name} up': '上移 {name}',
  'Move {name} down': '下移 {name}',
  'Extension access': '扩展访问',
  'KuGou and Genius need the BitChord extension.': '酷狗与 Genius 需要安装 BitChord 扩展。',
  'KuGou and Genius don’t let web pages ask them directly. Allow the extension to, once.':
    '酷狗与 Genius 不允许网页直接请求它们。请授权扩展代为请求一次。',
  'Allow': '允许',
  'All providers are reachable.': '所有歌词源均可访问。',
  'Restore Defaults': '恢复默认',

  // ── Pages (NotFoundPage, ContentSettingsPage, DownloadsSettingsPage, DiscordSettingsPage, PlaylistPage, BrowsePage)
  'Page not found': '页面未找到',
  'This page doesn’t exist.': '你要找的页面不存在。',
  'Go to Home': '回首页',
  'Content Preference': '内容偏好',
  'Prefer Music Only': '优先纯音乐版本',
  'Music videos play their catalogue song, without the picture. Off in Listen Together, where everyone hears the same cut.':
    '音乐视频只播它的纯音乐版，不带画面。一起听时保持关闭，这样所有人听到的是同一版。',
  'Downloads': '下载内容',
  'Download Quality': '下载音质',
  'High (YouTube)': '高（YouTube）',
  'Lossless (addons)': '无损（插件）',
  'Connect opens discord.com in a BitChord window and reads your session there, once you’re signed in.':
    '连接会打开一个 BitChord 窗口访问 discord.com，你在那里登录后，它读取你的登录状态。',
  'Connect opens a page from the extension that reads your Discord session from a discord.com tab. The web player never sees it.':
    '连接会打开扩展提供的一个页面，从 discord.com 标签页读取你的 Discord 登录状态；网页版播放器看不到它。',
  'This uses your account’s own token, which Discord’s terms don’t allow.':
    '这里用的是你账号自己的 token，Discord 条款并不允许这么做。',
  'Presence': '状态卡片',
  'Loading more songs…': '正在加载更多歌曲…',
  'Nothing here yet': '这里还没有内容',

  // ── Pages (HomePage, SpotifyPage, LibraryPage, AccountSettingsPage, SpotifyPlaylistPage, SettingsPage)
  'Update the extension': '更新扩展',
  'This version of the BitChord extension doesn’t include Spotify yet.': '这一版 BitChord 扩展还没有 Spotify 功能。',
  'Sign in to Spotify': '登录 Spotify',
  'BitChord uses the Spotify account this browser is signed in to, through the extension.':
    'BitChord 通过扩展使用这个浏览器登录的 Spotify 账号。',
  'Sign In': '登录',
  'Spotify is disconnected': 'Spotify 未连接',
  'You’re signed in to Spotify in this browser. Connect to see your playlists here.':
    '你在这个浏览器里登录过 Spotify。连接后就能在这里看到你的播放列表。',
  'Connect': '连接',
  'Couldn’t read your Spotify account': '读不到你的 Spotify 账号',
  'Spotify didn’t answer.': 'Spotify 没有应答。',
  'Try Again': '再试一次',
  'No playlists yet': '还没有播放列表',
  'Sign in to see your library': '登录后才能看到你的媒体库',
  'BitChord uses the YouTube Music account this browser is signed in to. Sign in on music.youtube.com, then come back.':
    'BitChord 用的是这个浏览器登录的 YouTube Music 账号。先在 music.youtube.com 上登录，再回到这里。',
  'Needs the extension': '需要扩展',
  'Not signed in': '未登录',
  'Disconnected': '已断开',
  'Signed in': '已登录',
  'On': '已开启',
  'Not connected': '未连接',
  'Account & Integrations': '账号与集成',
  'Not installed': '未安装',
  'Share Listening Activity to YouTube': '向 YouTube 分享收听记录',
  'Update the BitChord extension to share: this version can’t send plays to YouTube.':
    '更新 BitChord 扩展才能分享：这一版还无法把播放记录发给 YouTube。',
  'Songs you play here go to your YouTube Music history and shape its recommendations.':
    '在这里播放的歌会进入你的 YouTube Music 历史，并影响它的推荐。',
  'YouTube Premium Audio': 'YouTube Premium 音频',
  'I have Premium: stream the higher-quality ~256 kbps Opus instead of the standard 160 kbps. Applies from the next song.':
    '我有 Premium：用更高码率的 Opus（约 256 kbps）替代标准 160 kbps，从下一首歌开始生效。',
  'Open Spotify in the sidebar to connect your account.': '在侧边栏打开 Spotify，连接你的账号。',
  '1 song': '1 首歌',
  '{n} songs': '{n} 首歌',
  'finding on YouTube Music, {done} of {total}': '正在 YouTube Music 上匹配（{done}/{total}）',
  '{n} not on YouTube Music': '{n} 首不在 YouTube Music 上',
  'Spotify Playlist': 'Spotify 播放列表',
  'From Spotify. Songs are matched to YouTube Music by title, artist and length.':
    '来自 Spotify。歌曲按标题、歌手和时长匹配到 YouTube Music。',
  'Import to YouTube Music (matching…)': '导入到 YouTube Music（匹配中…）',
  'Importing…': '导入中…',
  'Import failed. Try again': '导入失败，重试',
  'Create a private playlist of {n} songs?': '创建一个包含 {n} 首歌的私享播放列表？',
  'Import to YouTube Music': '导入到 YouTube Music',
  'Make Playlist': '创建播放列表',
  'None': '无',
  '1 on': '开启 1 个',
  '{n} on': '开启 {n} 个',
  'Menu bar': '菜单栏',
  'System tray': '系统托盘',
  'Tray': '托盘',
  'Menu Bar': '菜单栏',
  'Search settings': '搜索设置',
  'Accounts': '账号',
  'YouTube Music, Spotify, Discord and more': 'YouTube Music、Spotify、Discord 等',
  'Listen Together': '一起听',
  'In party {code}': '派对中 {code}',
  'Listen in sync with friends': '和好友同步听歌',
  'Offline playback': '离线播放',
  'Playback': '播放',
  'Autoplay, crossfade, Automix': '自动连播、淡入淡出、自动混接',
  'Music-only playback': '纯音乐播放',
  'Appearance': '外观',
  'Theme and artwork': '主题与封面',

  // ── Search page (SearchPage.tsx)
  'Song': '歌曲',
  'Video': '视频',
  'Playlist': '播放列表',
  'Artist': '歌手',
  'Episode': '单集',
  'Podcast': '播客',
  'Videos': '视频',
  'No Results': '没有结果',
  'Try a new search for something other than “{query}”.': '试试换个关键词，别搜“{query}”。',
  'None of your addons has anything for “{query}”.': '你的插件里没有与“{query}”相关的内容。',
  'Top Results': '热门结果',
  'Browse Categories': '浏览分类',
  'Addon results': '插件结果',
  'Addons: {query}': '插件：{query}',
  'Search in': '搜索范围',
  'Search Your Addons': '搜索你的插件',
  'Songs straight from your addons, in the quality they offer.': '歌曲直接来自你的插件，用它提供的音质。',

  // ── Extension page (ExtensionPage.tsx)
  'Download for Chrome': '下载 Chrome 版',
  'Chrome, Edge, Brave and other Chromium browsers': 'Chrome、Edge、Brave 及其他 Chromium 浏览器',
  'Extract the zip somewhere you’ll keep it. It holds one folder, {folder}.': '把 zip 解压到一个打算长期保留的地方，里面有一个文件夹：{folder}。',
  'Open chrome://extensions and turn on Developer mode.': '打开 chrome://extensions，开启「开发者模式」。',
  'Choose Load unpacked and select that folder.': '点「加载已解压的扩展程序」，选中那个文件夹。',
  'Come back to this page: the status above turns to Installed.': '回到这个页面：上面的状态会变成「已安装」。',
  'Extract the new zip. It holds {folder}.': '解压新的 zip，里面是 {folder}。',
  'In chrome://extensions, choose Load unpacked and select that folder. It has the same ID, so it takes the old one’s place and keeps your settings.':
    '在 chrome://extensions 里点「加载已解压的扩展程序」选中那个文件夹。扩展 ID 不变，会替换旧版本，设置也保留。',
  'Delete the old folder, then come back to this page: the version above updates on its own.': '删掉旧文件夹，再回到这个页面：上面的版本号会自动更新。',
  'Download for Firefox': '下载 Firefox 版',
  'Firefox 128 or newer': 'Firefox 128 或更新版本',
  'Extract the zip. It holds one folder, {folder}.': '解压 zip，里面有一个文件夹：{folder}。',
  'Open about:debugging#/runtime/this-firefox and choose Load Temporary Add-on.': '打开 about:debugging#/runtime/this-firefox，点「临时载入附加组件」。',
  'Select manifest.json inside that folder.': '选中该文件夹里的 manifest.json。',
  'Firefox removes temporary add-ons when it quits; a signed version is coming.': 'Firefox 退出时会移除临时附加组件；签名版本稍后提供。',
  'In about:debugging, choose Load Temporary Add-on and select manifest.json in the new folder.':
    '在 about:debugging 里点「临时载入附加组件」，选新文件夹里的 manifest.json。',
  'Playback ready · not signed in': '可以播放 · 未登录',
  'Signed in as {name}': '以 {name} 登录',
  'Signed in · no account could be read': '已登录 · 读不到账号信息',
  'Not available in this version yet': '这一版还没有这个功能',
  'Status': '状态',
  'Installed': '已安装',
  'Latest': '最新版本',
  ' · Up to date': ' · 已是最新',
  'Connection': '连接方式',
  'Direct': '直连',
  'Page relay': '页面中继',
  'Update to v{version}': '更新到 v{version}',
  'You have v{installed}. Download the new {browser} build, then reload the extension.':
    '你现在是 v{installed}。下载新的 {browser} 安装包，然后重新加载扩展。',
  'The extension does the networking and sign-in work a web page isn’t allowed to do. Addons and most lyric providers work without it.':
    '扩展负责网页不被允许的网络请求和登录工作。插件和大多数歌词源不装它也能用。',
  'Get the extension': '获取扩展',
  ' · This browser': ' · 当前浏览器',
  'Pick your browser to download the extension and see how to install it.': '选择你的浏览器下载扩展，并查看安装步骤。',
  'Integrations': '集成服务',
  'YouTube Music: {problem}.': 'YouTube Music：{problem}。',
  'Sign-ins stay inside the extension: this page only ever sees results, never your cookies or tokens.':
    '登录信息只留在扩展内部：这个页面只看到结果，看不到你的 cookie 或 token。',
  'Spotify Canvas, Discord presence and Listen Together are in': 'Spotify Canvas、Discord 状态和一起听都在',
  '.': '。',

  // ── Appearance & integrations (AppearanceSettingsPage.tsx, IntegrationSettings.tsx)
  'Dark': '深色',
  'System': '跟随系统',
  'Light': '浅色',
  'Simple': '简洁',
  'Glassy': '玻璃',
  'High': '高',
  'Low': '低',
  'Theme': '主题',
  'Animated Artwork Quality': '动图封面画质',
  'Auto adjusts to your connection speed; High uses max quality with fallback.': '「自动」按网速调整；「高」始终用最高画质，加载失败再降级。',
  'Full Screen Theme': '全屏播放器主题',
  'Lyric Sources Access': '歌词源访问',
  'Order and enabled providers': '歌词源排序与开关',
  'Prefer syllable timing': '优先逐字时间轴',
  'Keep looking past a line-timed answer for a word-timed one.': '拿到逐行时间轴后，继续寻找逐字的版本。',
  'Enter a valid http:// or https:// URL.': '请输入有效的 http:// 或 https:// 地址。',
  'Connected': '已连接',
  'Could not reach the API at that URL': '连不上这个地址',
  'Artist Signatures': '歌手签名',
  'Shows a handwritten signature when Apple Music has no title logo.': 'Apple Music 没有标题标志时，显示一张手写签名。',
  'Signature API URL': '签名服务地址',
  'Testing…': '测试中…',
  'Test': '测试',
  'Allowed': '已允许',
  'Not allowed': '未允许',
  'Artist Art': '歌手封面',
  'Artist pages take Apple Music’s photo, logo and colour.': '歌手页使用 Apple Music 的照片、标志和配色。',
  'Animated Artwork': '动图封面',
  'Apple Music’s moving covers in the full-screen player and on album pages. Not on metered connections or with reduced motion.':
    'Apple Music 的动态封面，出现在全屏播放器和专辑页。按流量计费的网络或开启减弱动态效果时不启用。',
  'Disconnect': '断开连接',
  'Not signed in in this browser': '这个浏览器里未登录',
  'your account': '你的账号',
  'Couldn’t read your account': '读不到你的账号',
  'Not in this build of the extension': '这一版扩展没有这个功能',
  '{name} · presence off': '{name} · 状态卡已关闭',
  '{name} · showing what you play': '{name} · 正在展示播放内容',
  '{name} · connecting…': '{name} · 连接中…',
  '{name} · on': '{name} · 已开启',
  'Couldn’t connect': '连接不上',
  'Spotify Canvas': 'Spotify Canvas',
  'Spotify’s looping clip behind the lyrics. Not on metered connections or with reduced motion.':
    'Spotify 的循环短片，显示在歌词背后。按流量计费的网络或开启减弱动态效果时不启用。',
  'Listening to': '正在听',
  'Playing': '正在播放',
  'Watching': '正在看',
  'Competing in': '正在比赛',
  'Online': '在线',
  'Idle': '空闲',
  'Do Not Disturb': '请勿打扰',
  'Invisible': '隐身',
  'Show what you’re playing': '展示正在播放的内容',
  'Activity': '活动',
  'Name': '名称',
  'Lead with the song': '列表里显示歌名',
  'Member lists show the song title instead of the artist.': '成员列表显示歌名而不是歌手。',
  'Listen button': '「收听」按钮',
  'Listen button text': '「收听」按钮文字',
  'Listen on YouTube Music': '在 YouTube Music 上收听',
  'BitChord button': '「BitChord」按钮',
  'BitChord button text': '「BitChord」按钮文字',
  'Visit BitChord': '访问 BitChord',
  'This uses your Discord account’s own token, which Discord’s terms don’t allow. Button text can use {song_name}, {artist_name} and {album_name}.':
    '这里用的是你 Discord 账号自己的 token，Discord 条款并不允许这么做。按钮文字里可以用 {song_name}、{artist_name} 和 {album_name}。',

  // ── Listen Together (ListenTogetherPage.tsx)
  'Listen Together uses your YouTube Music account for your name and picture in the party. Sign in on music.youtube.com, then come back.':
    '一起听用你的 YouTube Music 账号提供派对里的名字和头像。先在 music.youtube.com 上登录，再回到这里。',
  'Listen to the same music at the same moment with up to five devices. Anyone in the party can play, pause and skip.':
    '最多五台设备同时听同一首歌。派对里的每个人都能播放、暂停和切歌。',
  'Start a Party': '开一个派对',
  'Whatever you’re playing comes with you.': '你正在听的歌会一起带进派对。',
  'Starting…': '开启中…',
  'Start': '开启',
  'Join with a Code': '用口令加入',
  'Party code': '派对口令',
  'Join': '加入',
  'You': '你',
  'Name in parties': '派对昵称',
  'Your YouTube name': '你的 YouTube 昵称',
  'Party server': '派对服务器',
  'BitChord’s server': 'BitChord 官方服务器',
  'Leave the server empty to use BitChord’s. Anyone joining your party uses the server it’s on.':
    '服务器留空就用 BitChord 官方的。加入派对的人用的是派对所在的服务器。',
  'Looking up the party…': '正在查找派对…',
  '{name}’s party': '{name} 的派对',
  'A Listen Together party': '一个一起听派对',
  ' · {n} of {m} listening': ' · {n}/{m} 人正在听',
  'This party is full': '派对已满',
  'Joining…': '加入中…',
  'Tap to Join': '点按加入',
  'In sync · {ms} ms round trip': '已同步 · 往返 {ms} ms',
  'Measuring the clock…': '正在校准时钟…',
  'Reconnecting…': '正在重连…',
  'Offline': '已离线',
  'Copied': '已复制',
  'Copy Invite Link': '复制邀请链接',
  'Listening · {n} of {m}': '正在听 · {n}/{m}',
  ' (you)': '（你）',
  'Host': '房主',
  'Reconnecting': '重连中',
  'Remove from the party': '移出派对',
  'Party': '派对',
  'Keep the party going with similar music when the queue runs out.': '队列放完时，用相似音乐让派对继续。',
  'Only I control the music': '只有我能控制音乐',
  'Others can listen but not play, pause, skip or change the queue.': '其他人只能听，不能播放、暂停、切歌或改队列。',
  'The host controls the music in this party. You can still pause your own device.': '这个派对由房主控制音乐。你仍然可以暂停自己的设备。',
  'Leave Party': '退出派对',

  // ── Artist page (ArtistPage.tsx)
  'Latest Release': '最新发行',
  'Top Songs': '热门歌曲',
  'Signed by': '签名：',
  '{name}: Top Songs': '{name}：热门歌曲',
  'Apple Music artist art needs the extension’s permission.': '歌手封面需要扩展的授权。',
  'About {name}': '关于 {name}',

  // ── Audio pipeline (shell/audioPipeline.ts, AudioPipelineDialog.tsx)
  'Audio Pipeline': '音频管线',
  'System Default': '系统默认',
  'Mono': '单声道',
  'Stereo': '立体声',
  '(Surround)': '（环绕声）',
  'Browser Audio': '浏览器音频',
  'Electron Desktop': 'Electron 桌面版',
  'Upgrading quality…': '正在升级音质…',
  'Playback signal path': '播放信号链路',
  'Upgrading quality': '正在升级音质',
  'Dolby Atmos': 'Dolby Atmos',
  'Hi-Res Lossless': 'Hi-Res 无损',
  'Lossless': '无损',
  'High quality': '高音质',
  'Audio': '音频',
  '{n}-bit': '{n} 位',
  'No — lossy compressed source': '否 — 源为有损压缩',
  'No — output muted': '否 — 输出已静音',
  'No — digital volume ({pct}%)': '否 — 数字音量（{pct}%）',
  'No — active mix gain': '否 — 混音增益生效中',
  'No — phase-lock rate nudge': '否 — 相位锁定变速',
  'No — resampled ({from} → {to})': '否 — 已重采样（{from} → {to}）',
  'No — Chromium Float32 OS mixer': '否 — Chromium Float32 系统混音器',
  'No — shared OS audio mixer': '否 — 系统共享混音器',
  'Track Info': '曲目信息',
  'Source': '来源',
  'Bit depth': '位深',
  'Sample rate': '采样率',
  'Bitrate': '比特率',
  'PCM rate': 'PCM 码率',
  'Channels': '声道',
  'Decoder': '解码器',
  'Output': '输出',
  'System default rate': '跟随系统',
  'I / O rate': '输入/输出采样率',
  'Type': '类型',
  'Resampler quality': '重采样质量',
  'OS Audio Mixer': '系统混音器',
  'None (Passthrough)': '无（直通）',
  'Passthrough': '直通',
  'Resampled': '已重采样',
  'Resampler': '重采样器',
  'DSP & Mixer': 'DSP 与混音',
  'System Mixer': '系统混音器',
  '{db} dB (source)': '{db} dB（源）',
  'Flat': '未调整',
  'Blend / FX': '混合 / 效果',
  'AutoMix Loop Mix': '自动混接循环混合',
  'Crossfade Active': '淡入淡出生效中',
  'AutoMix ({bars} bars)': '自动混接（{bars} 小节）',
  'Crossfade ({sec}s)': '淡入淡出（{sec} 秒）',
  'Bypassed': '未启用',
  'Muted (0%)': '已静音（0%）',
  '{sec}s buffered': '缓冲 {sec} 秒',
  'Output API': '输出 API',
  'Bit-exact': '比特级还原',
  'Output Device': '输出设备',
  'Device': '设备',
  'Transport': '传输',
  'Mixer out': '混音器输出',

  // ── Lyrics panel (LyricsPanel.tsx)
  'Pronounce': '发音标注',
  'Translate': '翻译',
  'Lyrics provider': '歌词来源',
  'Best available': '最佳可用',
  'Lyric Settings…': '歌词设置…',
  '{hosts} need the extension’s permission.': '{hosts} 需要扩展的授权。',
  ' and {n} more': ' 及另外 {n} 个',
  'No lyrics available': '暂无歌词',
  'Play a song to see its lyrics here.': '播放一首歌，歌词就会显示在这里。',
  'Not on {source}': '{source} 没有这首歌',
  'this provider': '该歌词源',
  'This provider hasn’t got this song. Pick another, or Best available, in the list above.':
    '这个歌词源没有这首歌。可在上面的列表里换一个，或选「最佳可用」。',
  'None of the lyric providers has this song. Try another in the list above.': '所有歌词源都没有这首歌。可在上面的列表里换一个试试。',

  // ── Full-screen player (FullScreenPlayer.tsx)
  'Mixing': '混接中',
  'Now Playing': '正在播放',
  'Minimize player': '收起播放器',
  'Slide down or click to minimize': '下拉或点击收起',
  'Exit full screen': '退出全屏',
  'Enter full screen': '进入全屏',

  // ── Shared components (States, SearchField, DetailHeader, badges, shell)
  'Browse {what} with the BitChord extension': '用 BitChord 扩展浏览{what}',
  'your library': '你的媒体库',
  'and search YouTube Music': '并搜索 YouTube 音乐',
  'your Spotify playlists': '你的 Spotify 播放列表',
  'The extension lets this page reach YouTube Music from your own browser. Addons and lyrics work without it.':
    '扩展让这个页面直接从你自己的浏览器访问 YouTube 音乐。插件和歌词没有它也能用。',
  'Get the Extension': '安装扩展',
  'Couldn’t load this page': '这个页面加载失败',
  'Couldn’t load more.': '后面的内容加载失败',
  'Artists, Songs, Lyrics, and More': '歌手、歌曲、歌词，还有更多',
  'MORE': '更多',
  'Remove from Library': '从媒体库移除',
  'Add to Library': '添加到媒体库',
  'In your library': '已在媒体库中',
  'Favorite': '收藏',
  'Unfavorite': '取消收藏',
  'Now playing': '正在播放',
  'Previous Page': '上一页',
  'Next Page': '下一页',
  'Time': '时长',
  'Looking for this on YouTube Music…': '正在 YouTube 音乐里找这首歌…',
  'Not found on YouTube Music': 'YouTube 音乐里没有这首歌',
  'Pause {name}': '暂停 {name}',
  'Don’t show this again': '不再显示',
  'BitChord, Home': 'BitChord 首页',
  'Open full screen player': '打开全屏播放器',
  '{label} — Audio Pipeline': '{label} — 音频管线',
  '{label} — Open Audio Pipeline': '{label} — 打开音频管线',
  'BitChord is better in the app.': '手机上还是用 App 更好用。',
  'Phone browsers can’t run the BitChord extension. The Android app has everything.':
    '手机浏览器跑不了 BitChord 扩展。Android App 功能齐全。',
  'Get the App': '获取 App',
  'Play YouTube Music with the BitChord extension.': '用 BitChord 扩展播放 YouTube 音乐。',
  'Playback, YouTube Music sign-in, Spotify and Discord need the extension. Addons and lyrics work without it.':
    '播放、YouTube 音乐登录、Spotify 和 Discord 都需要扩展。插件和歌词没有它也能用。',

  // ── TrackMenu (playlists, sleep timer, likes, quality, queue, history)
  'Add to playlist': '添加到播放列表',
  'Loading…': '正在加载…',
  'Couldn’t load your playlists': '你的播放列表读不出来',
  'Added to {name}': '已添加到 {name}',
  'Couldn’t add to {name}': '没能添加到 {name}',
  'Sleep timer set for {time}': '睡眠定时器：{time}',
  'Sleep timer · {time} left': '睡眠定时器 · 剩 {time}',
  'Sleep timer · after this song': '睡眠定时器 · 播完这首歌',
  'Sleep timer': '睡眠定时器',
  'Playback will stop after this song': '这首歌放完就停',
  'After this song': '播完这首歌后',
  'Custom · {time}': '自定义 · {time}',
  'Shorter': '缩短',
  'Longer': '加长',
  'Lowers the volume over the last 30 seconds': '最后 30 秒音量渐弱',
  'Fade out': '淡出',
  'Sleep timer off': '睡眠定时器已关闭',
  'Turn off timer': '关闭定时器',
  'Liked': '已喜欢',
  'Like': '喜欢',
  'Disliked': '已不喜欢',
  'Dislike': '不喜欢',
  'Couldn’t update your likes': '没能更新你的喜欢',
  'Couldn’t update your rating': '没能更新你的评价',
  'Share': '分享',
  'Link copied': '链接已复制',
  'Looking for a better copy…': '正在找更好的音源…',
  'Upgraded to the addon’s copy': '已换成插件的音源',
  'No better copy found': '没找到更好的音源',
  'Nothing to upgrade right now': '现在没有可升级的',
  'Playing from {source}': '正在用 {source} 的音源',
  'Back to YouTube’s original': '已换回 YouTube 原版',
  'Couldn’t revert right now': '现在换不回去',
  'Revert to Original': '换回 YouTube 原版',
  'Music videos play from YouTube': '音乐视频走 YouTube 的流',
  'Waiting for the stream…': '等音频流接入…',
  'Upgrading Quality…': '正在升级音质…',
  'No Better Copy Found': '没找到更好的音源',
  'Upgrade Quality': '升级音质',
  'Converting…': '转换中…',
  'No Audio Version': '没有纯音乐版',
  'No Video Version': '没有视频版',
  'Convert to Audio': '转成纯音乐版',
  'Convert to Video': '转成视频版',
  'Copied {n} log lines': '已复制 {n} 条日志',
  'Couldn’t open that page': '打不开那个页面',
  'Removed from playlist': '已从播放列表移除',
  'Couldn’t remove it from the playlist': '没能把它从播放列表移除',
  'Remove from this playlist': '从此播放列表移除',
  'Couldn’t start a radio for this song': '没能为这首歌开播电台',
  'Start radio': '开始电台',
  'Playing next': '接下来就放这首',
  'Play next': '下一首播放',
  'Added to queue': '已加入队列',
  'Add to queue': '添加到队列',
  'Downloading… {percent}%': '下载中… {percent}%',
  'Download': '下载',
  'Removed from history': '已从历史记录移除',
  'Couldn’t remove it from history': '没能从历史记录移除',
  'Remove from history': '从历史记录移除',
  'Open album': '打开专辑',
  'Open artist': '打开歌手',
  'Copy log': '复制日志',

  // ── NerdStats (technical readout; codec/itag/camelot tokens stay as-is)
  'Measuring the stream…': '正在测量音频流…',
  'addon': '插件',
  '{n} channels': '{n} 声道',
  'Automix: stopped in Listen Together': '一起听时自动混接停用',
  'Automix · loop mix ready · {plan}': '自动混接 · 循环混合就绪 · {plan}',
  'waiting': '等待中',
  ', music video: no loop': '，MV 无法循环',
  'analysed (no beat{key}{video})': '已分析（无节拍{key}{video}）',
  'grid {confidence}': '网格 {confidence}',
  'weak grid {confidence}': '网格较弱 {confidence}',
  'analysed ({bpm} BPM{key}, {grid}{video})': '已分析（{bpm} BPM{key}，{grid}{video}）',
  'analysing…': '分析中…',
  'failed': '分析失败',
  'none': '无',
  'Automix · this song: {this} · next: {next}': '自动混接 · 这首：{this} · 下一首：{next}',
  '{from} → {to} BPM over {bars} bars': '{from} → {to} BPM，{bars} 小节过渡',
  ' (next in double time)': '（下一首倍速）',
  ' (next in half time)': '（下一首半速）',
  'lyrics': '歌词',
  'the vocal mask': '人声掩码',
  '{bars}-bar, clear by {by}': '{bars} 小节，{by} 判定干净',
  'out {out} · in {in} · {tempo}{fold}': '混出 {out} · 混入 {in} · {tempo}{fold}',
  'in {n} s': '{n} 秒后',
  'now': '现在',
  'Automix · {phase} · {plan}': '自动混接 · {phase} · {plan}',
  'loop mix {when}': '{when}开始循环混合',
  'looping': '循环混合中',
  'Automix · crossfading {when} · {sec} s · {reason}': '自动混接 · {when}开始淡入淡出 · {sec} 秒 · {reason}',
  'no beat match': '没对上节拍',
  'Automix · filter mix {when} · {length} · {reason}': '自动混接 · {when}开始滤波混合 · {length} · {reason}',
  '{bars} bars': '{bars} 小节',
  '{sec} s': '{sec} 秒',
  'Automix · mixing {when} · {length} · {stretch}': '自动混接 · {when}开始混接 · {length} · {stretch}',
  'same tempo': '同速',
  'next at {rate}×': '下一首 {rate}× 速',

  // ── Player controls & debug page
  'Volume': '音量',
  'Mute': '静音',
  'Unmute': '取消静音',
  'Debug': '调试',
  'Video id or YouTube link': '视频 ID 或 YouTube 链接',
  'Test tracks': '测试曲目',
  'Track log': '播放日志',
  'Show current track': '只看当前曲目',
  'Show everything': '显示全部',

  // ── Desktop app updates
  'App Updates': '应用更新',
  'Check for Updates': '检查更新',
  'Download v{version}': '下载 v{version}',
  'Version {latest} is available (installed: {version}).': '发现新版本 {latest}（当前已安装：{version}）。',
  'Up to date (version {version}).': '已是最新版本（{version}）。',
  'Installed version {version}. ReBitChord checks GitHub for updates when it starts.':
    '当前版本 {version}。启动时会检查 GitHub 是否有新版本。',
  'Could not check for updates right now.': '暂时无法检查更新，请稍后重试。',
};

const zhDictionary = new Map<string, string>(Object.entries(zhEntries));
