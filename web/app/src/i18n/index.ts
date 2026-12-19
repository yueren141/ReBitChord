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
  document.documentElement.lang = language === 'zh' ? 'zh-CN' : 'en';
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
};

const zhDictionary = new Map<string, string>(Object.entries(zhEntries));
