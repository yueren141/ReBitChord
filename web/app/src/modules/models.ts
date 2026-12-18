/**
 * The module protocol's wire shapes (SpineModule.kt, ModuleResults.kt). A
 * module source is a URL to an index JSON listing JS plugin descriptors; each
 * plugin is a JS file exporting `searchTracks()` and `getTrackStreamUrl()`,
 * executed here by the runner (runner.ts). Parsing is lenient, as on the
 * phone: an odd field costs that field, never the whole index.
 */

type Json = Record<string, unknown>;

const isObject = (v: unknown): v is Json => typeof v === 'object' && v !== null && !Array.isArray(v);
const str = (v: unknown): string => (typeof v === 'string' ? v : typeof v === 'number' ? String(v) : '');
const optStr = (v: unknown): string | null => str(v) || null;
const strList = (v: unknown): string[] => (Array.isArray(v) ? v.map(str).filter(Boolean) : []);

/** One plugin descriptor as published in a module-source index (SpineModule.kt). */
export interface SpineModuleDescriptor {
  id: string;
  name: string;
  author: string;
  version: string;
  type: string;
  description: string;
  /** Whichever key the server published the capability list under: tags, else labels. */
  tags: string[];
  /** Absolute URL, or a filename relative to the index's own directory. */
  download: string;
  lastUpdated: string;
}

const excludedCategories = new Set(['category:artworks', 'category:testing']);

/**
 * Every module in an index body: any top-level key starting `category:`
 * contributes its list (ModuleIndex.kt). A fixed-field shape would silently
 * drop every module under an unrecognised key.
 */
export function parseModuleIndex(raw: unknown): SpineModuleDescriptor[] {
  if (!isObject(raw)) return [];
  const modules: SpineModuleDescriptor[] = [];
  for (const [key, value] of Object.entries(raw)) {
    if (!key.startsWith('category:') || excludedCategories.has(key)) continue;
    if (!Array.isArray(value)) continue;
    for (const entry of value) {
      if (!isObject(entry)) continue;
      const id = str(entry.id);
      if (!id) continue;
      const declaredTags = strList(entry.tags);
      const declaredLabels = strList(entry.labels);
      modules.push({
        id,
        name: str(entry.name) || id,
        author: str(entry.author),
        version: str(entry.version),
        type: str(entry.type) || 'MODULE',
        description: str(entry.description),
        tags: declaredTags.length ? declaredTags : declaredLabels,
        download: str(entry.download),
        lastUpdated: str(entry.lastUpdated),
      });
    }
  }
  return modules.filter((m, i, all) => all.findIndex((other) => other.id === m.id) === i);
}

// ── Track keys: which module of the index owns a row ─────────────────────────

/**
 * A module row's id as it travels through the queue (ModuleSource.trackKey's
 * desktop shape): the module id, URL-encoded so a `/` in it can't confuse the
 * split, then the row's own id. `parseTrackKey` (addons/resolve.ts) stops at
 * the *first* `::`, so any further shape inside stays intact.
 */
export const outerId = (moduleId: string, trackId: string) => `${encodeURIComponent(moduleId)}/${trackId}`;

export function splitOuterId(key: string): { moduleId: string; trackId: string } | null {
  const at = key.indexOf('/');
  if (at <= 0) return null;
  return { moduleId: decodeURIComponent(key.slice(0, at)), trackId: key.slice(at + 1) };
}

// ── Search ───────────────────────────────────────────────────────────────────

/** One track returned by a module's `searchTracks()` export (ModuleSearchResult.kt). */
export interface ModuleTrack {
  id: string;
  title: string;
  artist: string;
  album: string;
  albumCover: string | null;
  duration: number;
  audioQuality: string;
  format: string;
}

/** The top-level shape of `searchTracks()`'s answer. */
export interface ModuleSearchResponse {
  tracks: ModuleTrack[];
  total: number;
}

export function parseModuleSearch(raw: unknown): ModuleSearchResponse {
  const o = isObject(raw) ? raw : {};
  const tracks = (Array.isArray(o.tracks) ? o.tracks : []).filter(isObject).map((t) => {
    const duration = Number(t.duration);
    return {
      id: str(t.id),
      title: str(t.title),
      artist: str(t.artist),
      album: str(t.album),
      albumCover: optStr(t.albumCover) ?? optStr(t.artworkURL) ?? optStr(t.albumArtworkURL),
      duration: Number.isFinite(duration) && duration > 0 ? Math.trunc(duration) : 0,
      audioQuality: str(t.audioQuality),
      format: str(t.format),
    };
  });
  const total = Number(o.total);
  return { tracks, total: Number.isFinite(total) && total > 0 ? Math.trunc(total) : tracks.length };
}

// ── Stream ───────────────────────────────────────────────────────────────────

/** The top-level shape of `getTrackStreamUrl()`'s answer (ModuleStreamResponse.kt). */
export interface ModuleStreamResponse {
  streamUrl: string | null;
  track: {
    id: string;
    audioQuality: string;
    mimeType: string | null;
    bitDepth: number | null;
    sampleRate: number | null;
    bitrate: number | null;
  } | null;
}

export function parseModuleStream(raw: unknown): ModuleStreamResponse {
  const o = isObject(raw) ? raw : {};
  const t = isObject(o.track) ? o.track : null;
  const depth = Number(t?.bitDepth);
  const rate = Number(t?.sampleRate);
  const bitrate = Number(t?.bitrate);
  return {
    streamUrl: optStr(o.streamUrl),
    track: t
      ? {
          id: str(t.id),
          audioQuality: str(t.audioQuality),
          mimeType: optStr(t.mimeType),
          bitDepth: Number.isFinite(depth) && depth > 0 ? Math.trunc(depth) : null,
          sampleRate: Number.isFinite(rate) && rate > 0 ? rate : null,
          bitrate: Number.isFinite(bitrate) && bitrate > 0 ? Math.trunc(bitrate) : null,
        }
      : null,
  };
}
