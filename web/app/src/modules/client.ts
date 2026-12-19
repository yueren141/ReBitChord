import { getBridge } from '@/extension/bridge';
import { trackLog } from '@/playback/trackLog';
import { AddonNotFound, AddonRejected, AddonUnavailable, redact, SharedCalls } from '../addons/client';
import type { AddonManifest, AddonQualityOption, AddonStream, AddonTrack } from '../addons/models';
import { parseModuleIndex, parseModuleSearch, parseModuleStream, outerId, splitOuterId, type SpineModuleDescriptor } from './models';
import * as runner from './runner';

/**
 * One module source, and every question this app asks it (ModuleManager.kt +
 * ModuleSource.kt). Unlike an addon — an HTTP server nothing of which runs
 * here — a module is JS the app downloads and executes (runner.ts), asking its
 * `searchTracks()` / `getTrackStreamUrl()` exports over the same interface the
 * addons speak, so the resolver and the sources screen treat both alike.
 */

const INDEX_TTL_MS = 10 * 60_000;
const SEARCH_TTL_MS = 10 * 60_000;
/** Short: a stream URL's expiry isn't ours to set. */
const STREAM_TTL_MS = 5 * 60_000;
/** Rows asked for per module per query (ModuleSource.MATCH_CANDIDATES' desktop shape). */
const SEARCH_LIMIT = 20;

/** The quality tiers a module export understands, as the manifest-style choices the screen shows. */
const QUALITY_OPTIONS: AddonQualityOption[] = [
  { value: 'LOSSLESS', label: 'FLAC (Lossless)' },
  { value: 'HIGH', label: '320kbps' },
  { value: 'LOW', label: '128kbps' },
];

/** `{"settings":{"quality":{"value":…}}}` — the context shape every export takes (settingsContextArg.kt). */
function contextArg(picked: string | null): { settings: { quality: { value: string } } } {
  return { settings: { quality: { value: picked ?? 'LOSSLESS' } } };
}

/** How a row spells the hi-res tier, as the addons parser spells it. */
const HI_RES_HINT = /hi[-_ ]?res|24[-_ ]?bit/i;

export class ModuleClient {
  /** The module index's own URL, kept whole (an addon's .json suffix is stripped; a module's is the document). */
  readonly baseUrl: string;
  private readonly pickedQuality: string | null;
  private readonly indexes = new SharedCalls<SpineModuleDescriptor[]>(INDEX_TTL_MS);
  private readonly searches = new SharedCalls<AddonTrack[]>(SEARCH_TTL_MS);
  private readonly streams = new SharedCalls<AddonStream>(STREAM_TTL_MS);
  private readonly loads = new SharedCalls<true>(0);

  constructor(rawBaseUrl: string, pickedQuality: string | null = null) {
    this.baseUrl = rawBaseUrl.trim();
    this.pickedQuality = pickedQuality;
  }

  /** The document the URL was pasted as, for identifying what is at a pasted address. */
  async fetchDocument(url: string): Promise<unknown> {
    return this.fetchText(url).then((text) => JSON.parse(text) as unknown);
  }

  /** Every module the index lists. A failed fetch is never kept: ask again on the next track. */
  index(): Promise<SpineModuleDescriptor[]> {
    return this.indexes.get(this.baseUrl, async () => {
      let body: unknown;
      try {
        body = await this.fetchDocument(this.baseUrl);
      } catch (error) {
        if (error instanceof SyntaxError) throw new AddonRejected('That URL answered, but not with JSON');
        throw error;
      }
      const modules = parseModuleIndex(body);
      if (!modules.length) throw new AddonRejected('That JSON lists no module under a "category:" key');
      trackLog.d(`modules: ${redact(this.baseUrl)} lists ${modules.length} module(s)`);
      return modules;
    });
  }

  /** What the source screen shows as the row's identity, in the manifest shape addons use. */
  async manifest(): Promise<AddonManifest> {
    const modules = await this.index();
    const first = modules[0]!;
    return {
      id: first.id,
      name: modules.length === 1 ? first.name : `Module index (${modules.length})`,
      version: first.version,
      resources: ['search', 'stream'],
      settings: [{ key: 'quality', defaultValue: null, options: QUALITY_OPTIONS }],
      downloadsAllowed: false,
      requiresBitChordAuth: false,
    };
  }

  /** Whether the modules answer at all, asked without anything else. Zero rows is a success. */
  async probeSearch(): Promise<number> {
    const found = await this.search('music');
    return found.length;
  }

  /** Tracks the index's modules hold for [query]; every module is asked, answers merged in index order. */
  async search(query: string, title = '', artist = ''): Promise<AddonTrack[]> {
    const q = query.trim();
    if (!q) return [];
    void title;
    void artist;
    return this.searches.get(`${q.length}:${q}@${this.pickedQuality ?? ''}`, async () => {
      trackLog.d(`modules: search q="${q}" quality=${this.pickedQuality ?? ''}`);
      const modules = await this.index();
      const context = contextArg(this.pickedQuality);
      const settled = await Promise.allSettled(
        modules.map(async (module) => {
          await this.load(module);
          const raw = (await runner.callExport(this.baseUrl, module.id, 'searchTracks', [q, SEARCH_LIMIT, context])) as unknown;
          return { module, answer: parseModuleSearch(raw) };
        }),
      );
      const tracks: AddonTrack[] = [];
      for (const settledOne of settled) {
        if (settledOne.status === 'rejected') {
          const reason = settledOne.reason instanceof Error ? settledOne.reason.message : String(settledOne.reason);
          trackLog.w(`modules: a module failed the search: ${reason}`);
          continue;
        }
        const { module, answer } = settledOne.value;
        for (const row of answer.tracks) {
          if (!row.id || !row.title) continue;
          tracks.push({
            id: outerId(module.id, row.id),
            title: row.title,
            artist: row.artist,
            album: row.album,
            durationSec: row.duration > 0 ? row.duration : null,
            artwork: row.albumCover,
            format: row.format,
            audioQuality: row.audioQuality,
            streamURL: null,
            isDolbyAtmos: false,
            isHiRes: HI_RES_HINT.test(`${row.audioQuality} ${row.format}`),
          });
        }
      }
      return tracks;
    });
  }

  /** A playable URL for one of the modules' ids, as `moduleId/trackId` (splitOuterId). */
  async stream(trackId: string, stereoOnly = false): Promise<AddonStream> {
    void stereoOnly;
    return this.streams.get(`${trackId.length}:${trackId}@${this.pickedQuality ?? ''}`, async () => {
      const parsed = splitOuterId(trackId);
      const modules = await this.index();
      const module = parsed ? modules.find((m) => m.id === parsed.moduleId) : null;
      if (!parsed || !module) throw new AddonNotFound();
      await this.load(module);
      const context = contextArg(this.pickedQuality);
      trackLog.d(`modules: stream ${redact(this.baseUrl)} id="${parsed.trackId}" quality=${this.pickedQuality ?? ''}`);
      const answer = parseModuleStream((await runner.callExport(this.baseUrl, module.id, 'getTrackStreamUrl', [parsed.trackId, this.pickedQuality ?? 'LOSSLESS', context])) as unknown);
      const track = answer.track;
      const qualityText = track?.audioQuality ?? '';
      const bitrate = track?.bitrate ?? null;
      return {
        url: answer.streamUrl ?? '',
        format: track?.mimeType?.split('/').pop()?.split(';')[0]?.trim().toLowerCase() ?? '',
        qualityText,
        statedCodec: null,
        statedContainer: null,
        mimeType: track?.mimeType ?? null,
        transport: null,
        isEncrypted: false,
        sampleRateHz: track?.sampleRate ? Math.trunc(track.sampleRate < 1000 ? track.sampleRate * 1000 : track.sampleRate) : null,
        bits: track?.bitDepth ?? null,
        kbps: bitrate ? Math.trunc(bitrate > 3000 ? bitrate / 1000 : bitrate) : null,
        isDolbyAtmos: false,
        error: answer.streamUrl ? null : 'No stream',
      };
    });
  }

  /** Downloads a module's JS and compiles it, sharing one download between everyone who misses together. */
  private load(module: SpineModuleDescriptor): Promise<true> {
    return this.loads.get(module.id, async () => {
      // Compiled under this source's own namespace (runner.ts): another
      // source's module with the same id is a different module.
      if (runner.isLoaded(this.baseUrl, module.id)) return true;
      if (!module.download) throw new AddonRejected(`Module ${module.id} names no download`);
      const downloadUrl = /^https?:\/\//i.test(module.download)
        ? module.download
        : `${this.baseUrl.slice(0, this.baseUrl.lastIndexOf('/'))}/${module.download}`;
      const bridge = getBridge();
      if (!bridge) throw new AddonUnavailable('Module sources need the BitChord desktop app');
      const response = await bridge.call('addon.fetch', { url: downloadUrl }, { timeoutMs: 50_000 });
      if (response.status !== 200) throw new AddonUnavailable(`HTTP ${response.status} downloading module ${module.id}`);
      if (!response.body.trim()) throw new AddonRejected(`Module ${module.id} answered with an empty file`);
      try {
        runner.loadModule(this.baseUrl, module.id, response.body);
      } catch (error) {
        throw new AddonRejected(error instanceof Error ? error.message : String(error));
      }
      return true;
    });
  }

  /** One GET through the main process, as text. */
  private async fetchText(url: string): Promise<string> {
    const bridge = getBridge();
    if (!bridge) throw new AddonUnavailable('Module sources need the BitChord desktop app');
    const response = await bridge.call('addon.fetch', { url }, { timeoutMs: 50_000 });
    if (response.status === 404) throw new AddonNotFound();
    if (response.status >= 200 && response.status < 300) return response.body;
    if (response.status >= 500) throw new AddonUnavailable(`HTTP ${response.status}`);
    throw new AddonRejected(`HTTP ${response.status}`);
  }

  /** For an explicit retry: the next lookups ask the modules again. */
  clearCompletedTrackCalls(): void {
    this.searches.clearCompleted();
    this.streams.clearCompleted();
  }

  clear(): void {
    this.indexes.clear();
    this.searches.clear();
    this.streams.clear();
    this.loads.clear();
    // Only this source's compiled modules: another source's residents are its own.
    for (const id of runner.residentIds(this.baseUrl)) runner.unload(this.baseUrl, id);
  }
}
