import { create } from 'zustand';
import { config } from '@/config';
import { getBridge } from '@/extension/bridge';
import { trackLog } from '@/playback/trackLog';
import { AddonClient, AddonNotFound, AddonRejected, AddonUnavailable, manifestUrl, normalizeBase, redact } from './client';
import { displayNameOf, isPlayable, parseManifest, qualityOptions, type AddonManifest, type AddonQualityOption } from './models';
import { ModuleClient } from '../modules/client';
import type { SpineModuleDescriptor } from '../modules/models';
import { parseModuleIndex } from '../modules/models';

/**
 * The user's addons (SourceRegistry.kt, addons only: the desktop app's other
 * source is YouTube Music, which is always there and always last). The list
 * order is the order they're asked in. Kept by the desktop app, encrypted:
 * an addon URL can carry its user's private token.
 */
export interface AddonConfig {
  id: string;
  /** What the addon calls itself (its manifest's name), or what the user typed. */
  label: string;
  baseUrl: string;
  enabled: boolean;
  /**
   * What kind of source this is. An `addon` (the default, for saved lists
   * that predate modules) is an HTTP server nothing of which runs here; a
   * `module` is a module-index URL whose JS plugins run on this page
   * (modules/client.ts). A module's `baseUrl` keeps the index's own address
   * whole — unlike an addon's, its `.json` suffix is not stripped.
   */
  kind?: 'addon' | 'module';
  /** The manifest's `quality` choices as it last said, and the user's pick (null: the first). */
  qualityOptions: AddonQualityOption[];
  pickedQuality: string | null;
  /** The manifest's `bitchordAuth` as it last said; null until read, false for an outdated addon. */
  bitchordAuth: boolean | null;
}

export type AddonHealth =
  | { kind: 'ok'; detail: string | null }
  /** Wrong in a way retrying won't fix: a bad URL, a refused verification. */
  | { kind: 'rejected'; reason: string }
  /** Down for now; still used, and asked again next track. */
  | { kind: 'unreachable'; reason: string };

const SETTINGS_KEY = 'bitchord:addons';

interface AddonsState {
  loaded: boolean;
  sources: AddonConfig[];
  /** Play a YouTube Music track from an addon when one has it, before trying YouTube. */
  playFromAddons: boolean;
  /**
   * The phone's Direct Source Stream: a track waits for the addons and plays
   * from one from its first note, with YouTube only the fallback. Off, a track
   * starts on whichever answers first and a better copy is swapped in mid-song.
   */
  directSourceStream: boolean;
  /** The phone's "Track length tolerance": how far a substitute's runtime may sit from the recording's. */
  lengthSlackSec: number;
  setPlayFromAddons: (on: boolean) => void;
  setDirectSourceStream: (on: boolean) => void;
  setLengthSlackSec: (sec: number) => void;
}

/** The phone's bounds and default (AppSettings.*_UPGRADE_LENGTH_SLACK_SECONDS). */
export const MIN_LENGTH_SLACK_SEC = 0;
export const MAX_LENGTH_SLACK_SEC = 10;
export const DEFAULT_LENGTH_SLACK_SEC = 5;

type Settings = Pick<AddonsState, 'playFromAddons' | 'directSourceStream' | 'lengthSlackSec'>;

const clampSlack = (sec: number) => Math.min(MAX_LENGTH_SLACK_SEC, Math.max(MIN_LENGTH_SLACK_SEC, Math.round(sec)));

function loadSettings(): Settings {
  const defaults: Settings = { playFromAddons: true, directSourceStream: false, lengthSlackSec: DEFAULT_LENGTH_SLACK_SEC };
  try {
    const saved = JSON.parse(localStorage.getItem(SETTINGS_KEY) ?? '{}') as Partial<Settings>;
    return {
      playFromAddons: saved.playFromAddons ?? defaults.playFromAddons,
      directSourceStream: saved.directSourceStream ?? defaults.directSourceStream,
      lengthSlackSec: typeof saved.lengthSlackSec === 'number' ? clampSlack(saved.lengthSlackSec) : defaults.lengthSlackSec,
    };
  } catch {
    return defaults;
  }
}

export const useAddons = create<AddonsState>()((set, get) => {
  const save = (patch: Partial<Settings>) => {
    set(patch);
    const { playFromAddons, directSourceStream, lengthSlackSec } = get();
    localStorage.setItem(SETTINGS_KEY, JSON.stringify({ playFromAddons, directSourceStream, lengthSlackSec }));
  };
  return {
    loaded: !config.desktop,
    sources: [],
    ...loadSettings(),
    setPlayFromAddons: (playFromAddons) => save({ playFromAddons }),
    setDirectSourceStream: (directSourceStream) => save({ directSourceStream }),
    setLengthSlackSec: (sec) => save({ lengthSlackSec: clampSlack(sec) }),
  };
});

/** The listener's length tolerance, in seconds. */
export const lengthSlackSec = () => useAddons.getState().lengthSlackSec;

// ── Clients: one per source, kept while its address and pick are unchanged ──────

const clients = new Map<string, { client: AddonClient | ModuleClient; baseUrl: string; picked: string | null }>();

export function clientFor(source: AddonConfig): AddonClient | ModuleClient {
  const held = clients.get(source.id);
  if (held && held.baseUrl === source.baseUrl && held.picked === source.pickedQuality) return held.client;
  held?.client.clear();
  const client = source.kind === 'module' ? new ModuleClient(source.baseUrl, source.pickedQuality) : new AddonClient(source.baseUrl, source.pickedQuality);
  clients.set(source.id, { client, baseUrl: source.baseUrl, picked: source.pickedQuality });
  return client;
}

/** The enabled addons, in the order they're asked. */
export function activeAddons(): AddonConfig[] {
  return useAddons.getState().sources.filter((s) => s.enabled && s.baseUrl);
}

export function addonById(id: string): AddonConfig | null {
  return useAddons.getState().sources.find((s) => s.id === id) ?? null;
}

/** "Unified (Quality First)", else the host. Never blank. */
export function addonName(source: AddonConfig): string {
  if (source.label.trim()) return source.label;
  try {
    return new URL(source.baseUrl).host;
  } catch {
    return 'Addon';
  }
}

// ── Loading and saving, through the desktop app ───────────────────────────────

async function waitForBridge(): Promise<ReturnType<typeof getBridge>> {
  for (let i = 0; i < 100; i++) {
    const bridge = getBridge();
    if (bridge) return bridge;
    await new Promise((r) => setTimeout(r, 100));
  }
  return null;
}

let loading: Promise<void> | null = null;

/** Reads the stored list once; every reader awaits this. */
export function ensureAddonsLoaded(): Promise<void> {
  if (!config.desktop) return Promise.resolve();
  loading ??= (async () => {
    try {
      const bridge = await waitForBridge();
      const answer = bridge ? await bridge.call('addon.loadSources', {}) : { sources: null };
      const sources = (answer.sources ?? []).flatMap((raw) => {
        const s = raw as Partial<AddonConfig>;
        return s && typeof s.id === 'string' && typeof s.baseUrl === 'string'
          ? [
              {
                id: s.id,
                label: s.label ?? '',
                baseUrl: s.baseUrl,
                kind: s.kind === 'module' ? ('module' as const) : ('addon' as const),
                enabled: s.enabled !== false,
                qualityOptions: Array.isArray(s.qualityOptions) ? s.qualityOptions : [],
                pickedQuality: s.pickedQuality ?? null,
                bitchordAuth: s.bitchordAuth ?? null,
              },
            ]
          : [];
      });
      useAddons.setState({ sources, loaded: true });
    } catch (error) {
      trackLog.w(`addons: couldn’t read the saved list: ${String(error)}`);
      useAddons.setState({ loaded: true });
    }
  })();
  return loading;
}

function publish(next: AddonConfig[]): void {
  const previous = useAddons.getState().sources;
  useAddons.setState({ sources: next });
  // A removed addon's answers describe a server that's no longer selected.
  for (const old of previous) {
    if (!next.some((s) => s.id === old.id)) {
      clients.get(old.id)?.client.clear();
      clients.delete(old.id);
    }
  }
  void getBridge()
    ?.call('addon.saveSources', { sources: next })
    .catch((error: unknown) => trackLog.w(`addons: couldn’t save the list: ${String(error)}`));
}

export const addonsEditor = {
  add(source: AddonConfig) {
    publish([...useAddons.getState().sources, source]);
  },
  update(source: AddonConfig) {
    publish(useAddons.getState().sources.map((s) => (s.id === source.id ? source : s)));
  },
  remove(id: string) {
    publish(useAddons.getState().sources.filter((s) => s.id !== id));
  },
  setEnabled(id: string, enabled: boolean) {
    publish(useAddons.getState().sources.map((s) => (s.id === id ? { ...s, enabled } : s)));
  },
  setPickedQuality(id: string, picked: string | null) {
    publish(useAddons.getState().sources.map((s) => (s.id === id ? { ...s, pickedQuality: picked } : s)));
  },
  /** Moves [id] one place up (-1) or down (+1): the order they're asked in. */
  move(id: string, by: -1 | 1) {
    const list = [...useAddons.getState().sources];
    const at = list.findIndex((s) => s.id === id);
    const to = at + by;
    if (at < 0 || to < 0 || to >= list.length) return;
    [list[at], list[to]] = [list[to]!, list[at]!];
    publish(list);
  },
};

/** Records what an addon's manifest said, when it changed (SourceRegistry.updatePolicy). */
export function recordPolicy(id: string, manifest: AddonManifest | null): void {
  const current = addonById(id);
  if (!current) return;
  const options = manifest ? qualityOptions(manifest) : current.qualityOptions;
  const auth = manifest ? manifest.requiresBitChordAuth : false;
  if (current.bitchordAuth === auth && JSON.stringify(current.qualityOptions) === JSON.stringify(options)) return;
  addonsEditor.update({ ...current, qualityOptions: options, bitchordAuth: auth });
}

// ── Adding: what is at a URL ──────────────────────────────────────────────────

/**
 * Works out what is at [url] and returns a config that speaks to it, or a
 * line for the user saying what was found instead (SourceFormats.identify).
 * The manifest first, then the pasted document itself, then a bare `/search`:
 * an addon that never published a manifest still works.
 */
export async function identifyAddon(raw: string, existing?: AddonConfig): Promise<AddonConfig> {
  let parsed: URL;
  try {
    parsed = new URL(raw.trim());
  } catch {
    throw new AddonRejected('That is not a web address BitChord can open');
  }
  if (parsed.protocol !== 'https:' && parsed.protocol !== 'http:') throw new AddonRejected('Addons are reached over HTTP(S)');
  const base = normalizeBase(raw);
  const probe = new AddonClient(base);
  const fromManifest = (manifest: AddonManifest): AddonConfig => {
    const options = qualityOptions(manifest);
    return {
      id: existing?.id ?? crypto.randomUUID(),
      label: displayNameOf(manifest),
      baseUrl: base,
      enabled: existing?.enabled ?? true,
      qualityOptions: options,
      // The address may now name a different addon, whose list this pick was never on.
      pickedQuality: options.some((o) => o.value === existing?.pickedQuality) ? existing!.pickedQuality : null,
      bitchordAuth: manifest.requiresBitChordAuth,
    };
  };
  const fromModuleIndex = (modules: SpineModuleDescriptor[]): AddonConfig => {
    const label = modules.length === 1 ? modules[0]!.name : `Module index (${modules.length})`;
    trackLog.d(`addons: ${redact(parsed.host)} is a module index (${modules.length} module(s))`);
    return {
      id: existing?.id ?? crypto.randomUUID(),
      label,
      // The index's own address, whole: its file name is how its modules are found.
      baseUrl: raw.trim(),
      kind: 'module',
      enabled: existing?.enabled ?? true,
      qualityOptions: [
        { value: 'LOSSLESS', label: 'FLAC (Lossless)' },
        { value: 'HIGH', label: '320kbps' },
        { value: 'LOW', label: '128kbps' },
      ],
      pickedQuality: ['LOSSLESS', 'HIGH', 'LOW'].includes(existing?.pickedQuality ?? '') ? existing!.pickedQuality : null,
      bitchordAuth: false,
    };
  };

  let firstFailure: unknown = null;

  // A document pasted by name (an addon manifest under another name, or a
  // module index): fetched once, then tried against both parsers. Guessing
  // the kind first and fetching again per guess cost two extra fetches of
  // the same file.
  const pasted = parsed.pathname.split('/').pop() ?? '';
  const isDocument = /\.json$/i.test(pasted) && pasted.toLowerCase() !== 'manifest.json';
  if (isDocument) {
    let document: unknown = null;
    try {
      document = await probe.fetchDocument(parsed.toString());
    } catch (error) {
      if (firstFailure === null) firstFailure = error;
    }
    if (document !== null) {
      try {
        const manifest = parseManifest(document);
        if (manifest.id && isPlayable(manifest)) return fromManifest(manifest);
      } catch {
        // Not an addon manifest; the module-index parse below decides.
      }
      try {
        const modules = parseModuleIndex(document);
        if (modules.length) return fromModuleIndex(modules);
        if (firstFailure === null) firstFailure = new AddonRejected('That JSON lists no module under a "category:" key');
      } catch {
        // An index the parser refused; the probes below say what did answer.
      }
    }
  } else {
    // The manifest first: a root paste points at a server, not a document.
    try {
      return fromManifest(await probe.manifest());
    } catch (error) {
      if (firstFailure === null) firstFailure = error;
    }
    // A module-index document: category keys naming JS plugins (modules/client.ts).
    // Any address is tried once — an index needn't end in .json — and an
    // HTML or odd answer just falls through to the search probe below.
    try {
      const moduleProbe = new ModuleClient(raw.trim());
      return fromModuleIndex(await moduleProbe.index());
    } catch {
      // Not an index, or briefly unreachable: falls through to the search
      // probe, whose failure is the one worth showing.
    }
  }
  try {
    await probe.probeSearch();
    trackLog.d(`addons: ${redact(base)} has no manifest, but /search answered`);
    return { ...fromManifest({ id: base, name: '', version: '', resources: ['search', 'stream'], settings: [], downloadsAllowed: true, requiresBitChordAuth: false }), bitchordAuth: false };
  } catch {
    // The manifest's failure says more than the probe's.
  }
  if (firstFailure instanceof AddonRejected || firstFailure instanceof AddonUnavailable) throw firstFailure;
  if (firstFailure instanceof AddonNotFound) {
    throw new AddonRejected(`Nothing at ${isDocument ? parsed.toString() : manifestUrl(base).replace(/\?.*$/, '')}`);
  }
  throw new AddonUnavailable('Nothing answered at that address');
}

/**
 * The address another configured addon already uses, or null. Scheme and host
 * compared without case; the path and query with it, since either can hold a
 * token and two tokens differing in case are two credentials.
 *
 * A named document (a module index, or a manifest published under its own
 * file name) compares whole: its file name is part of what it is, and an
 * addon on the same host must not shadow a module index sitting next to it.
 * An addon's own manifest.json is the server's standard name, so it still
 * compares equal to the bare root, as before.
 */
export function duplicateOf(raw: string, exceptId?: string): AddonConfig | null {
  const isNamedDocument = (value: string) => {
    try {
      const name = new URL(value.trim()).pathname.split('/').pop() ?? '';
      return /\.json$/i.test(name) && name.toLowerCase() !== 'manifest.json';
    } catch {
      return false;
    }
  };
  const canonical = (value: string) => {
    try {
      const u = new URL(isNamedDocument(value) ? value.trim() : normalizeBase(value));
      return `${u.protocol}//${u.host.toLowerCase()}${u.pathname.replace(/\/+$/, '')}${u.search}`;
    } catch {
      return value.trim();
    }
  };
  const wanted = canonical(raw);
  return useAddons.getState().sources.find((s) => s.id !== exceptId && canonical(s.baseUrl) === wanted) ?? null;
}

/**
 * Whether [source] is there and usable (AddonSource.health): the manifest
 * answers it, and for an addon asking for auth, whether this computer can be
 * verified. An addon with no manifest is healthy once its search answers.
 */
export async function checkHealth(source: AddonConfig): Promise<AddonHealth> {
  const client = clientFor(source);
  try {
    const manifest = await client.manifest();
    recordPolicy(source.id, manifest);
    if (manifest.requiresBitChordAuth && client instanceof AddonClient) {
      try {
        await client.checkAuth();
      } catch (error) {
        const reason = error instanceof Error ? error.message : String(error);
        return error instanceof AddonRejected ? { kind: 'rejected', reason } : { kind: 'unreachable', reason };
      }
    }
    // The name is the row's title already; the version is what's new here.
    return { kind: 'ok', detail: manifest.version ? `v${manifest.version}` : null };
  } catch (failure) {
    if (failure instanceof AddonRejected) recordPolicy(source.id, null);
    try {
      await client.probeSearch();
      return { kind: 'ok', detail: 'no manifest, search works' };
    } catch {
      // The manifest's failure is the one to show.
    }
    const reason = failure instanceof Error ? failure.message : 'Couldn’t reach the addon';
    return failure instanceof AddonRejected ? { kind: 'rejected', reason } : { kind: 'unreachable', reason };
  }
}
