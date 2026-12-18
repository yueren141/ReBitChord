import { desktop } from '@/desktop';

/**
 * Backup & Restore (data/stats/Backup.kt on Android): the app's whole
 * preference state as one JSON file the user owns — for moving to a new
 * computer, and for being able to see exactly what is being kept.
 *
 * ## What is in it
 *
 * Every preference the page keeps, which is its localStorage — the desktop
 * counterpart of Android's "every preference except credentials". Sources
 * with their tokens live in the desktop app's encrypted store, so — as on
 * the phone — a backup never contains any login information; sources are
 * re-added by hand after a restore. The `listening` field is always empty
 * here (the desktop has no Replay yet): a phone backup imports with its
 * listening untouched rather than half-read.
 *
 * ## All-or-nothing
 *
 * Everything is parsed and checked before anything is written — a half-
 * applied import would leave settings from two machines mixed together.
 * Applied entries take effect through a page reload, which re-reads every
 * store from scratch.
 */

const APP_TAG = 'bitchord';

/**
 * Bump when the shape below stops being readable by an older build. A file
 * from a *newer* schema is refused rather than partially read; one from an
 * older schema is read as-is, since every field has a default.
 */
const SCHEMA_VERSION = 1;

/** Every app preference lives under this namespace, plus two legacy bare keys. */
const NAMESPACE = 'bitchord:';
const BARE_KEYS = new Set(['quality', 'atmos']);

/** Session-live state a restore shouldn't carry between machines. */
const EXCLUDED = new Set(['bitchord:party-session', 'bitchord:party-kicked', 'bitchord:debug:clients']);

/** Whether a storage key is a backed-up preference (and an import may set it). */
export function isBackedUpKey(key: string): boolean {
  if (EXCLUDED.has(key)) return false;
  return key.startsWith(NAMESPACE) || BARE_KEYS.has(key);
}

/** A dated filename, so successive exports don't collide. */
export function suggestedName(): string {
  return `bitchord-backup-${new Date().toISOString().slice(0, 10)}.json`;
}

/** One preference, with the type it must be restored as (Backup.kt's PrefValue). */
export interface PrefValue {
  type: string;
  value?: string;
  values?: string[];
}

export interface BackupFile {
  app: string;
  version: number;
  /** Which build wrote it — for the reader, not for any logic here. */
  versionName: string;
  exportedAt: string;
  settings: Record<string, PrefValue>;
  listening: unknown[];
}

export interface ImportSummary {
  months: number;
  applied: number;
  skipped: number;
  from: string;
  at: string;
}

export type ImportResult = ImportSummary | { error: string };

type StorageLike = Pick<Storage, 'length' | 'key' | 'getItem'>;

/** Reads the backed-up preferences off a storage (localStorage in the page). */
export function collectSettings(storage: StorageLike): Record<string, PrefValue> {
  const entries: Record<string, PrefValue> = {};
  for (let i = 0; i < storage.length; i++) {
    const key = storage.key(i);
    if (!key || !isBackedUpKey(key)) continue;
    const value = storage.getItem(key);
    if (value !== null) entries[key] = { type: 'string', value };
  }
  return entries;
}

/** Builds the file: pretty, for one someone may open and read. */
export function buildBackup(versionName: string, storage: StorageLike, now: Date = new Date()): { name: string; content: string } {
  const file: BackupFile = {
    app: APP_TAG,
    version: SCHEMA_VERSION,
    versionName,
    exportedAt: now.toISOString(),
    settings: collectSettings(storage),
    listening: [],
  };
  return { name: suggestedName(), content: JSON.stringify(file, null, 2) };
}

/**
 * Parses and checks the whole file before anything is written. The reason a
 * bad file is refused *whole* — not skipped line by line — is the same one
 * Backup.kt gives: a half-applied import is worse than a refused one.
 */
export function parseBackup(text: string): BackupFile {
  let file: unknown;
  try {
    file = JSON.parse(text);
  } catch {
    throw new Error('not-json');
  }
  if (!file || typeof file !== 'object' || Array.isArray(file)) throw new Error('not-json');
  const candidate = file as BackupFile;
  if (candidate.app !== APP_TAG) throw new Error('other-app');
  if (!candidate.settings || typeof candidate.settings !== 'object' || Array.isArray(candidate.settings)) throw new Error('not-json');
  if (typeof candidate.version !== 'number') throw new Error('not-json');
  if (candidate.version > SCHEMA_VERSION) throw new Error('newer-version');
  // An entry's *type* is not policed here: a phone backup's booleans and
  // numbers are legitimate PrefValues (Backup.kt) this build reads nothing
  // from — they are skipped at apply-time, not treated as corruption.
  for (const pref of Object.values(candidate.settings)) {
    if (!pref || typeof pref !== 'object') throw new Error('not-json');
  }
  return candidate;
}

/**
 * The entries an import may write: desktop keys, and only the `string` type
 * the desktop writes. A phone backup's booleans and numbers can't drive this
 * build, so they are reported as skipped rather than dumped into storage.
 */
export function applicableSettings(file: BackupFile): Record<string, string> {
  const applied: Record<string, string> = {};
  for (const [key, pref] of Object.entries(file.settings)) {
    if (isBackedUpKey(key) && pref.type === 'string' && typeof pref.value === 'string') applied[key] = pref.value;
  }
  return applied;
}

/** The whole export: build the file, then hand it to the save dialog. */
export async function exportBackup(): Promise<string | null> {
  const api = desktop?.backup;
  if (!api) return null;
  const versionName = await api.version().catch(() => '');
  const { name, content } = buildBackup(versionName, localStorage);
  const answer = await api.export(name, content).catch(() => null);
  return answer?.saved ? answer.path ?? name : null;
}

/** The whole import: pick a file, validate it whole, write it, report. */
export async function importBackup(): Promise<ImportResult | 'cancelled'> {
  const api = desktop?.backup;
  if (!api) return { error: 'unreadable' };
  const answer = await api.import().catch(() => null);
  if (!answer || !('picked' in answer) || !answer.picked) return 'cancelled';
  if ('error' in answer) return { error: answer.error };
  let file: BackupFile;
  try {
    file = parseBackup(answer.content);
  } catch (error) {
    return { error: (error as Error).message };
  }
  const applied = applicableSettings(file);
  for (const [key, value] of Object.entries(applied)) localStorage.setItem(key, value);
  return {
    months: Array.isArray(file.listening) ? file.listening.length : 0,
    applied: Object.keys(applied).length,
    skipped: Object.keys(file.settings).length - Object.keys(applied).length,
    from: file.versionName,
    at: file.exportedAt,
  };
}
