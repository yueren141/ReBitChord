import { describe, expect, it, vi } from 'vitest';

vi.mock('electron', () => ({
  app: { getLocale: () => 'en-US', getVersion: () => '1.10.20', userAgentFallback: 'Electron' },
  dialog: { showMessageBox: vi.fn() },
  net: { fetch: vi.fn() },
}));

const { isNewerVersion, parseVersion, pickInstaller } = await import('./updater');

describe('desktop updater version comparison', () => {
  it('parses tagged and plain dotted versions', () => {
    expect(parseVersion('v1.10.20')).toEqual([1, 10, 20]);
    expect(parseVersion('1.10.20')).toEqual([1, 10, 20]);
    expect(parseVersion('release-1')).toBeNull();
  });

  it('only reports strictly newer releases', () => {
    expect(isNewerVersion('1.10.20', 'v1.10.21')).toBe(true);
    expect(isNewerVersion('1.10.9', 'v1.10.10')).toBe(true);
    expect(isNewerVersion('1.10.20', 'v1.10.20')).toBe(false);
    expect(isNewerVersion('1.10.20', 'v1.10.19')).toBe(false);
    expect(isNewerVersion('1.10.20', 'bad')).toBe(false);
  });
});

describe('pickInstaller', () => {
  const assets = [
    { name: 'ReBitChord-1.10.21_arm64-v8a.apk', browser_download_url: 'https://example.com/phone.apk' },
    { name: 'BitChord-1.10.21-win-x64.exe', browser_download_url: 'https://example.com/old.exe' },
    { name: 'ReBitChord-1.10.21-win-x64.exe', browser_download_url: 'https://example.com/new.exe' },
    { name: 'BitChord-1.10.21-mac-arm64.dmg', browser_download_url: 'https://example.com/mac.dmg' },
    { name: 'BitChord-1.10.21-linux-x64.AppImage', browser_download_url: 'https://example.com/linux.AppImage' },
  ];

  it('prefers the ReBitChord Windows installer', () => {
    expect(pickInstaller(assets, 'win32', 'x64')?.url).toBe('https://example.com/new.exe');
  });

  it('picks the matching macOS and Linux installers', () => {
    expect(pickInstaller(assets, 'darwin', 'arm64')?.url).toBe('https://example.com/mac.dmg');
    expect(pickInstaller(assets, 'darwin', 'x64')).toBeNull();
    expect(pickInstaller(assets, 'linux', 'x64')?.url).toBe('https://example.com/linux.AppImage');
  });

  it('ignores unrelated assets', () => {
    expect(pickInstaller([], 'win32', 'x64')).toBeNull();
    expect(pickInstaller(assets.slice(0, 1), 'win32', 'x64')).toBeNull();
  });
});
