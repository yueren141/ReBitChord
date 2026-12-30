import { app, dialog, net, type BrowserWindow } from 'electron';
import { configGet, configSet } from './configStore';
import { openExternally } from './windows';

/**
 * Startup update check for the Windows desktop app. The app has no bundled
 * auto-updater: it reads the latest ReBitChord release from GitHub, compares
 * the tag with app.getVersion(), and offers the platform's installer when the
 * release is newer. A dismissed version is remembered so it is not nagged
 * about on every launch, while a manual check always reports the truth.
 */
const RELEASES_API = 'https://api.github.com/repos/yueren141/ReBitChord/releases/latest';
const CHECK_INTERVAL_MS = 6 * 60 * 60 * 1000;
const REQUEST_TIMEOUT_MS = 8_000;
const KEY_LAST_CHECK = 'desktop.updateLastCheck';
const KEY_DISMISSED = 'desktop.updateDismissed';

interface ReleaseAsset {
  name?: unknown;
  browser_download_url?: unknown;
}

interface GitHubRelease {
  tag_name?: unknown;
  html_url?: unknown;
  assets?: unknown;
}

export interface UpdateInfo {
  current: string;
  latest: string;
  pageUrl: string;
  downloadUrl: string | null;
  assetName: string | null;
  updateAvailable: boolean;
}

export type UpdateCheckResult = { ok: true; info: UpdateInfo } | { ok: false; error: string };

/** Numeric dotted version as comparable fields; null when unparseable. */
export function parseVersion(value: string): number[] | null {
  const match = /^v?(\d+(?:\.\d+)*)/i.exec(value.trim());
  if (!match) return null;
  return match[1]!.split('.').map(Number);
}

/** True when [latest] is a strictly higher version than [current]. */
export function isNewerVersion(current: string, latest: string): boolean {
  const a = parseVersion(current);
  const b = parseVersion(latest);
  if (!a || !b) return false;
  const length = Math.max(a.length, b.length);
  for (let i = 0; i < length; i++) {
    const left = a[i] ?? 0;
    const right = b[i] ?? 0;
    if (right !== left) return right > left;
  }
  return false;
}

/** Picks the installer for this platform (and architecture) from a release. */
export function pickInstaller(
  assets: ReleaseAsset[],
  platform: NodeJS.Platform = process.platform,
  arch: string = process.arch,
): { name: string; url: string } | null {
  const usable = assets
    .filter((a) => typeof a.name === 'string' && typeof a.browser_download_url === 'string')
    .map((a) => ({ name: a.name as string, url: a.browser_download_url as string }));

  const score = (name: string): number => {
    const lower = name.toLowerCase();
    if (platform === 'win32') {
      if (!lower.endsWith('.exe')) return -1;
      if (!lower.includes('win')) return -1;
      return (lower.startsWith('rebitchord-') ? 10 : 0) + (lower.includes('x64') ? 2 : 0);
    }
    if (platform === 'darwin') {
      if (!lower.endsWith('.dmg')) return -1;
      return (arch === 'arm64' ? (lower.includes('arm64') ? 6 : -1) : (lower.includes('x64') ? 6 : -1))
        + (lower.startsWith('rebitchord-') ? 10 : 0);
    }
    if (platform === 'linux') {
      if (lower.endsWith('.appimage')) return 12;
      if (lower.endsWith('.deb')) return 6;
      return -1;
    }
    return -1;
  };

  const ranked = usable
    .map((a) => ({ ...a, rank: score(a.name) }))
    .filter((a) => a.rank >= 0)
    .sort((a, b) => b.rank - a.rank);
  const best = ranked[0];
  return best ? { name: best.name, url: best.url } : null;
}

function chineseUi(): boolean {
  try {
    return app.getLocale().toLowerCase().startsWith('zh');
  } catch {
    return false;
  }
}

async function promptUpdate(info: UpdateInfo, parent?: BrowserWindow | null): Promise<void> {
  const zh = chineseUi();
  const buttons = zh ? ['下载更新', '稍后', '跳过此版本'] : ['Download update', 'Later', 'Skip this version'];
  const target = parent && !parent.isDestroyed() ? parent : null;
  const options = {
    type: 'info',
    title: zh ? '发现新版本' : 'Update available',
    message: zh
      ? `ReBitChord ${info.latest} 已发布（当前版本 ${info.current}）`
      : `ReBitChord ${info.latest} is available (installed: ${info.current})`,
    detail: zh
      ? '下载最新版安装包覆盖安装，即可同步最新功能、音源与修复。'
      : 'Download the installer to get the latest features, sources and fixes.',
    buttons,
    defaultId: 0,
    cancelId: 1,
  } as const;
  const { response } = target ? await dialog.showMessageBox(target, options) : await dialog.showMessageBox(options);
  if (response === 0) {
    openExternally(info.downloadUrl ?? info.pageUrl);
  } else if (response === 2) {
    configSet({ [KEY_DISMISSED]: info.latest });
  }
}

/** Queries GitHub and optionally shows the update dialog. Never throws to the caller. */
export async function checkForUpdates(options: {
  force?: boolean;
  notify?: boolean;
  parent?: BrowserWindow | null;
} = {}): Promise<UpdateCheckResult> {
  const { force = false, notify = false, parent } = options;
  const current = app.getVersion();
  const saved = configGet();
  const lastCheck = Number(saved[KEY_LAST_CHECK] ?? 0);
  if (!force && Date.now() - lastCheck < CHECK_INTERVAL_MS) {
    return { ok: false, error: 'recently-checked' };
  }
  try {
    const response = await net.fetch(RELEASES_API, {
      headers: {
        Accept: 'application/vnd.github+json',
        'User-Agent': `ReBitChord/${current}`,
      },
      signal: AbortSignal.timeout(REQUEST_TIMEOUT_MS),
    });
    if (!response.ok) throw new Error(`HTTP ${response.status}`);
    configSet({ [KEY_LAST_CHECK]: Date.now() });
    const release = (await response.json()) as GitHubRelease;
    const tag = typeof release.tag_name === 'string' ? release.tag_name : '';
    const latest = parseVersion(tag) ? tag.replace(/^v/i, '') : '';
    if (!latest) throw new Error('No version in release');
    const assets = Array.isArray(release.assets) ? release.assets : [];
    const installer = pickInstaller(assets);
    const info: UpdateInfo = {
      current,
      latest,
      pageUrl: typeof release.html_url === 'string' ? release.html_url : 'https://github.com/yueren141/ReBitChord/releases/latest',
      downloadUrl: installer?.url ?? null,
      assetName: installer?.name ?? null,
      updateAvailable: isNewerVersion(current, latest),
    };
    if (info.updateAvailable && notify && saved[KEY_DISMISSED] !== tag) {
      await promptUpdate(info, parent);
    }
    return { ok: true, info };
  } catch (error) {
    return { ok: false, error: String(error) };
  }
}

/** Called once after the main window is up; silent on network errors. */
export function checkForUpdatesOnStartup(getParent: () => BrowserWindow | null): void {
  const timer = setTimeout(() => {
    void checkForUpdates({ notify: true, parent: getParent() }).catch(() => {});
  }, 4_000);
  timer.unref();
}
