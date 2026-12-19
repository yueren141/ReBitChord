import { describe, expect, it } from 'vitest';
import { outerId, parseModuleIndex, parseModuleSearch, parseModuleStream, splitOuterId } from './models';
import { callExport, loadModule, unloadAll } from './runner';

// The index shape xinghai-bitchord-module/index.json uses: category keys
// naming lists of descriptors, a download path relative to the index.
const index = {
  'category:music': [
    {
      id: 'xinghai-lx-bridge',
      name: '星海音乐源 (LX Bridge)',
      author: '万去了了 / 科学大魔王 (LX 原版) · BitChord 转换',
      version: 'v3.2.23.3',
      code: 4,
      type: 'MODULE',
      description: '由洛雪自定义音源转换的 BitChord 模块。',
      tags: ['LOSSLESS', 'FLAC', 'NETEASE', 'CHINESE'],
      download: 'xinghai-bitchord.js',
      lastUpdated: '2026-12-16',
    },
  ],
  'category:artworks': [{ id: 'not-a-music-module', name: 'Artworks source' }],
  'category:testing': [{ id: 'not-a-testing-module', name: 'Testing source' }],
};

describe('parseModuleIndex', () => {
  it('reads every category: key, skips the excluded ones, dedupes by id', () => {
    const modules = parseModuleIndex(index);
    expect(modules.map((m) => m.id)).toEqual(['xinghai-lx-bridge']);
    expect(modules[0]!.name).toBe('星海音乐源 (LX Bridge)');
    expect(modules[0]!.download).toBe('xinghai-bitchord.js');
    expect(modules[0]!.tags).toContain('LOSSLESS');
  });

  it('falls back to "labels" when a server publishes capabilities under that key', () => {
    const modules = parseModuleIndex({ 'category:music': [{ id: 'a', name: 'A', labels: ['FLAC'] }] });
    expect(modules[0]!.tags).toEqual(['FLAC']);
  });

  it('drops descriptors with no id, and odd entries, without failing the index', () => {
    const modules = parseModuleIndex({ 'category:music': [{ name: 'no id' }, 'junk', { id: 'kept', name: 'Kept' }] });
    expect(modules.map((m) => m.id)).toEqual(['kept']);
  });
});

describe('parseModuleSearch / parseModuleStream', () => {
  it('maps a searchTracks answer leniently: an odd row costs its fields, never the answer', () => {
    const answer = parseModuleSearch({
      tracks: [
        { id: '42', title: '我恨明月', artist: '金嗓子', album: '明月', albumCover: 'https://x/c.jpg', duration: 263.2, audioQuality: 'FLAC', format: 'flac' },
        { title: 'no id' }, // kept: idless rows are the resolver's filter (resolve.ts), not the parser's
        7, // dropped: not an object at all
      ],
      total: 1,
    });
    expect(answer.tracks).toHaveLength(2);
    expect(answer.tracks[0]).toMatchObject({ id: '42', duration: 263, audioQuality: 'FLAC', albumCover: 'https://x/c.jpg' });
    expect(answer.tracks[1]!.id).toBe('');
    expect(answer.total).toBe(1);
  });

  it('maps a stream answer, keeping a null streamUrl a null rather than a crash', () => {
    expect(parseModuleStream({ streamUrl: 'https://cdn/x.flac', track: { id: '42', audioQuality: 'FLAC', mimeType: 'audio/flac', bitDepth: 16, sampleRate: 44.1, bitrate: 900 } })).toMatchObject({
      streamUrl: 'https://cdn/x.flac',
      track: { bitDepth: 16, sampleRate: 44.1, bitrate: 900 },
    });
    expect(parseModuleStream({ streamUrl: null })).toMatchObject({ streamUrl: null, track: null });
    expect(parseModuleStream('junk')).toMatchObject({ streamUrl: null, track: null });
  });
});

describe('runner', () => {
  // A module that never touches the network: the export contract (CommonJS
  // exports, async answers, state kept between calls) without a bridge.
  const code = `
    var calls = 0;
    module.exports.searchTracks = async function (query, limit, context) {
      calls++;
      return { tracks: [{ id: 'r' + calls, title: query, artist: 'A', duration: 100 + limit, audioQuality: 'FLAC' }], total: 1 };
    };
    module.exports.getTrackStreamUrl = async function (trackId, quality, context) {
      var picked = quality
        || (context && context.settings && context.settings.quality && context.settings.quality.value);
      return { streamUrl: 'https://cdn/' + trackId + '/' + picked + '.flac', track: { id: trackId, audioQuality: picked === 'LOSSLESS' ? 'FLAC' : picked + 'kbps' } };
    };
  `;

  it('compiles a module once and keeps its state between calls', async () => {
    loadModule('https://index.test/x.json', 'test-module', code);
    const first = (await callExport('https://index.test/x.json', 'test-module', 'searchTracks', ['q', 20, { settings: {} }])) as { tracks: { id: string }[] };
    const second = (await callExport('https://index.test/x.json', 'test-module', 'searchTracks', ['q', 20, { settings: {} }])) as { tracks: { id: string }[] };
    expect(first.tracks[0]!.id).toBe('r1');
    expect(second.tracks[0]!.id).toBe('r2'); // the module's own counter survived the call
    unloadAll();
  });

  it('reads the quality from the context the host hands over', async () => {
    loadModule('https://index.test/x.json', 'test-module', code);
    const answer = (await callExport('https://index.test/x.json', 'test-module', 'getTrackStreamUrl', ['42', '', contextShape('HIGH')])) as { streamUrl: string };
    expect(answer.streamUrl).toBe('https://cdn/42/HIGH.flac');
    unloadAll();
  });

  it('refuses to call a module that was not loaded', async () => {
    await expect(callExport('https://index.test/x.json', 'no-such-module', 'searchTracks', [])).rejects.toThrow(/not loaded/);
  });

  it('keeps two sources\' same-id modules apart', async () => {
    // Two indexes shipping a module under one id: loading one must never
    // replace the other's compiled code (each source's export is its own).
    const other = code.replace("'r' + calls", "'s' + calls");
    loadModule('https://index.test/x.json', 'shared-id', code);
    loadModule('https://other.test/y.json', 'shared-id', other);
    const fromX = (await callExport('https://index.test/x.json', 'shared-id', 'searchTracks', ['q', 20, { settings: {} }])) as { tracks: { id: string }[] };
    const fromY = (await callExport('https://other.test/y.json', 'shared-id', 'searchTracks', ['q', 20, { settings: {} }])) as { tracks: { id: string }[] };
    expect(fromX.tracks[0]!.id).toBe('r1');
    expect(fromY.tracks[0]!.id).toBe('s1');
    // Clearing one source leaves the other's compiled module alive.
    const { unload, isLoaded, residentIds } = await import('./runner');
    unload('https://index.test/x.json', 'shared-id');
    expect(isLoaded('https://index.test/x.json', 'shared-id')).toBe(false);
    expect(isLoaded('https://other.test/y.json', 'shared-id')).toBe(true);
    expect(residentIds('https://other.test/y.json')).toEqual(['shared-id']);
    unloadAll();
  });

  const contextShape = (quality: string) => ({ settings: { quality: { value: quality } } });
});

describe('module row ids in the queue', () => {
  it('round-trips through the one-separator shape parseTrackKey leaves alone', () => {
    const key = outerId('xinghai-lx-bridge', 'netease/song/42');
    expect(splitOuterId(key)).toEqual({ moduleId: 'xinghai-lx-bridge', trackId: 'netease/song/42' });
    const odd = outerId('module with spaces/and::colons', 'id::with::separators');
    expect(splitOuterId(odd)).toEqual({ moduleId: 'module with spaces/and::colons', trackId: 'id::with::separators' });
  });
});
