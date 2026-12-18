import { describe, expect, it } from 'vitest';
import { applicableSettings, buildBackup, collectSettings, isBackedUpKey, parseBackup } from './backup';

const storage = (entries: Record<string, string>) => ({
  length: Object.keys(entries).length,
  key: (i: number) => Object.keys(entries)[i] ?? null,
  getItem: (key: string) => entries[key] ?? null,
});

describe('which keys a backup holds', () => {
  it('takes the app’s namespace and the two legacy bare keys', () => {
    expect(isBackedUpKey('bitchord:theme')).toBe(true);
    expect(isBackedUpKey('bitchord:addons')).toBe(true);
    expect(isBackedUpKey('bitchord:lang')).toBe(true);
    expect(isBackedUpKey('quality')).toBe(true);
    expect(isBackedUpKey('atmos')).toBe(true);
  });

  it('leaves out session-live state, debug state and anything foreign', () => {
    expect(isBackedUpKey('bitchord:party-session')).toBe(false);
    expect(isBackedUpKey('bitchord:party-kicked')).toBe(false);
    expect(isBackedUpKey('bitchord:debug:clients')).toBe(false);
    // The extension shim's YouTube session key: a credential, never a backup.
    expect(isBackedUpKey('O43z0dpjhgX20SCx4KAo')).toBe(false);
    expect(isBackedUpKey('bit_perfect_enabled')).toBe(false);
  });
});

describe('the backup file round-trip', () => {
  it('builds, parses and applies the settings it held', () => {
    const source = storage({
      'bitchord:theme': '"dark"',
      'bitchord:lang': '"zh"',
      'bitchord:party-session': '{"id":"x"}', // excluded
      'quality': '"auto"',
    });
    const { name, content } = buildBackup('1.10.11', source, new Date('2026-12-18T15:00:00Z'));
    expect(name).toMatch(/^bitchord-backup-\d{4}-\d{2}-\d{2}\.json$/);

    const file = parseBackup(content);
    expect(file.app).toBe('bitchord');
    expect(file.version).toBe(1);
    expect(file.versionName).toBe('1.10.11');
    expect(file.listening).toEqual([]);
    expect(Object.keys(file.settings).sort()).toEqual(['bitchord:lang', 'bitchord:theme', 'quality']);

    const applied = applicableSettings(file);
    expect(applied['bitchord:theme']).toBe('"dark"');
    expect(applied['quality']).toBe('"auto"');
    expect(Object.keys(applied)).toHaveLength(3);
  });

  it('writes each value typed, so a phone reader lands it as a string too', () => {
    const { content } = buildBackup('', storage({ 'bitchord:fs-panel': '"lyrics"' }));
    const file = parseBackup(content);
    expect(file.settings['bitchord:fs-panel']).toEqual({ type: 'string', value: '"lyrics"' });
  });
});

describe('a file that isn’t one of ours is refused whole', () => {
  it('rejects another app’s file, a newer schema, and junk', () => {
    const ours = parseBackup(buildBackup('1.10.11', storage({ 'bitchord:theme': '"dark"' })).content);
    expect(() => parseBackup(JSON.stringify({ ...ours, app: 'otherapp' }))).toThrow('other-app');
    expect(() => parseBackup(JSON.stringify({ ...ours, version: 2 }))).toThrow('newer-version');
    expect(() => parseBackup('{"app":"bitchord"}')).toThrow('not-json'); // no settings, no version
    expect(() => parseBackup('not json at all')).toThrow('not-json');
    expect(() =>
      parseBackup(JSON.stringify({ ...ours, settings: { 'bitchord:theme': 7 } })),
    ).toThrow('not-json');
  });

  it('tolerates a phone’s typed entries, and applies none of them', () => {
    const file = parseBackup(
      JSON.stringify({ ...parseBackup(buildBackup('1.10.11', storage({})).content), settings: { 'bitchord:theme': { type: 'number', value: '3' } } }),
    );
    expect(applicableSettings(file)).toEqual({});
  });
});

describe('importing a phone backup', () => {
  it('skips the phone’s preferences rather than dumping them into storage', () => {
    const file = parseBackup(
      JSON.stringify({
        app: 'bitchord',
        version: 1,
        settings: {
          bit_perfect_enabled: { type: 'bool', value: 'true' },
          'bitchord:lang': { type: 'string', value: '"zh"' },
        },
        listening: [{ month: '2026-12', entries: [] }],
      }),
    );
    const applied = applicableSettings(file);
    expect(applied).toEqual({ 'bitchord:lang': '"zh"' });
    expect(file.listening).toHaveLength(1); // reported, never applied here
  });
});
