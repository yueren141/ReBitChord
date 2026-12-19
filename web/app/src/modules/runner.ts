import { getBridge } from '@/extension/bridge';
import { trackLog } from '@/playback/trackLog';

/**
 * Runs a module's JS and calls its exported functions (QuickJsExecutor.kt).
 *
 * The desktop has no QuickJS to sandbox code in, and doesn't need one: the
 * page already runs inside an Electron renderer, whose engine is complete
 * where QuickJS needed polyfills (Promise.any, atob, URL — all native here).
 * What must be reproduced is the *contract* the phone gives a module:
 *
 * - CommonJS-style loading: `export` keywords stripped, the code evaluated
 *   inside an IIFE against a `module.exports` object (preprocessModuleCode).
 * - A `fetch()` whose requests leave through the desktop app's main process
 *   (`addon.fetch`), so a module can reach backends that answer the Android
 *   app and would refuse a browser's cross-site request (CORS).
 * - A `console` routed to the track log, so a module's own words are readable.
 * - One compile per module kept alive across calls: modules stash session or
 *   auth state in top-level variables at load time, and expect it to survive
 *   from `searchTracks()` to `getTrackStreamUrl()` — the exact reason the
 *   phone's executor keeps engines resident instead of re-evaluating.
 *
 * One compile serves every caller: the page is single-threaded, so there is
 * no QuickJS-style "two callers interleave inside one interpreter" hazard.
 */

/** The phone's cap (ModuleSandboxPolicy.MAX_MODULE_BYTES): a module is small. */
const MAX_MODULE_BYTES = 2 * 1024 * 1024;
/** Wall clock for one export call. A module makes several fetches inside one. */
const CALL_TIMEOUT_MS = 120_000;

// ── Code preparation ─────────────────────────────────────────────────────────

/**
 * Strips ES-module `export` keywords so the code runs inside an IIFE that
 * wraps it in a CommonJS-style `module.exports` object (QuickJsExecutor's
 * preprocessModuleCode, including the template-literal export format some
 * Spine sources use: `export const x = \`…actual JS…\``).
 */
function preprocessModuleCode(jsCode: string): string {
  const code = jsCode.trim();

  const exportPattern = /^export\s+const\s+\w+\s*=\s*`/;
  const exportMatch = exportPattern.exec(code);
  if (exportMatch) {
    const contentStart = exportMatch[0].length;
    let i = contentStart;
    while (i < code.length) {
      if (code[i] === '\\' && i + 1 < code.length) {
        i += 2;
        continue;
      }
      if (code[i] === '`') return code.substring(contentStart, i).trim();
      i++;
    }
    trackLog.w('modules: template literal not closed, falling through to regex preprocess');
  }

  let result = code;
  result = result.replace(/\bexport\s+default\s+(?=function|class|const|let|var|async)/g, '');
  result = result.replace(/\bexport\s+(const|let|var|function|class|async)\b/g, '$1');
  result = result.replace(/\bexport\s*\{[^}]*\}\s*;?/g, '');
  return result;
}

// ── The fetch surface a module sees ──────────────────────────────────────────

type HeadersInit = Record<string, string> | [string, string][] | { get(name: string): string | null } | undefined;

function flattenHeaders(init: HeadersInit): Record<string, string> {
  if (!init) return {};
  if (Array.isArray(init)) return Object.fromEntries(init.map(([k, v]) => [k, String(v)]));
  if (typeof (init as { get?: unknown }).get === 'function') {
    const out: Record<string, string> = {};
    const entries = (init as unknown as { entries?: () => [string, string][] }).entries?.() ?? [];
    for (const [k, v] of entries) out[k] = v;
    return out;
  }
  const out: Record<string, string> = {};
  for (const [k, v] of Object.entries(init as Record<string, unknown>)) out[k] = String(v);
  return out;
}

/**
 * One request through the main process, shaped like the phone's fetch surface
 * (QuickJsExecutor's `fetch` binding): `{ok, status, statusText, json(),
 * text(), headers.get}`. Response headers aren't forwarded — no module the
 * protocol describes reads one — matching the phone's constant-null `get`.
 */
async function spineFetch(url: string, options?: { method?: string; headers?: HeadersInit; body?: unknown }): Promise<unknown> {
  const bridge = getBridge();
  if (!bridge) throw new Error('Module sources need the BitChord desktop app');
  const method = (options?.method ?? 'GET').toUpperCase();
  if (method !== 'GET' && method !== 'POST' && method !== 'HEAD') {
    throw new Error(`Module fetch: ${method} isn't available on the desktop app`);
  }
  let body: string | undefined;
  if (options?.body !== undefined && options.body !== null) {
    body = typeof options.body === 'string' ? options.body : JSON.stringify(options.body);
  }
  const response = await bridge.call(
    'addon.fetch',
    { url, method, headers: flattenHeaders(options?.headers), ...(body !== undefined ? { body } : {}) },
    { timeoutMs: 50_000 },
  );
  const ok = response.status >= 200 && response.status < 300;
  const text = () => Promise.resolve(response.body);
  return {
    ok,
    status: response.status,
    statusText: ok ? 'OK' : 'Error',
    url: response.url,
    text,
    json: () => {
      try {
        return Promise.resolve(JSON.parse(response.body));
      } catch {
        return Promise.reject(new Error(`Invalid JSON: ${response.body.substring(0, 200)}`));
      }
    },
    arrayBuffer: () => Promise.reject(new Error('Module fetch: arrayBuffer is not available on the desktop app')),
    clone() {
      return this;
    },
    headers: { get: () => null },
  };
}

function moduleConsole(moduleId: string): { log: (...args: unknown[]) => void; info: (...args: unknown[]) => void; warn: (...args: unknown[]) => void; error: (...args: unknown[]) => void } {
  const line = (args: unknown[]) => args.map((a) => (typeof a === 'string' ? a : JSON.stringify(a) ?? String(a))).join(' ');
  return {
    log: (...args) => trackLog.d(`[${moduleId}] ${line(args)}`),
    info: (...args) => trackLog.d(`[${moduleId}] ${line(args)}`),
    warn: (...args) => trackLog.w(`[${moduleId}] ${line(args)}`),
    error: (...args) => trackLog.w(`[${moduleId}] ${line(args)}`),
  };
}

// ── Compile and call ─────────────────────────────────────────────────────────

/** A module's compiled exports, kept resident across calls (QuickJsExecutor's pool, one per module). */
interface Resident {
  id: string;
  codeLength: number;
  exports: Record<string, unknown>;
}

/**
 * Compiled modules, by source then module id (QuickJsExecutor's pool). The
 * namespace is the source's own identity (its index URL): two module sources
 * can each ship a module under the same id — two "netease" wrappers are the
 * normal case in the LX ecosystem — and one source's load must never replace
 * the other's compiled code, or a stream asked of source A runs source B's
 * export.
 */
const residents = new Map<string, Map<string, Resident>>();

/** Compiles [jsCode] into a resident module, or throws why it can't. */
export function loadModule(namespace: string, moduleId: string, jsCode: string): void {
  if (jsCode.length > MAX_MODULE_BYTES) {
    throw new Error(`Module ${moduleId} is ${(jsCode.length / 1024 / 1024).toFixed(1)} MB; the limit is 2 MB`);
  }
  const held = residents.get(namespace)?.get(moduleId);
  if (held && held.codeLength === jsCode.length) return;
  const cleanCode = preprocessModuleCode(jsCode);
  let exports: Record<string, unknown>;
  try {
    const factory = new Function(
      'module',
      'exports',
      'console',
      'fetch',
      `${cleanCode}\n;return (module.exports && (module.exports.searchTracks || module.exports.getTrackStreamUrl)) ? module.exports : {};`,
    );
    const moduleObject: { exports: Record<string, unknown> } = { exports: {} };
    exports = factory(moduleObject, moduleObject.exports, moduleConsole(moduleId), spineFetch) as Record<string, unknown>;
  } catch (error) {
    throw new Error(`Module init error (${moduleId}): ${error instanceof Error ? error.message : String(error)}`);
  }
  const names = Object.keys(exports).join(', ');
  trackLog.d(`modules: loaded ${moduleId} (${jsCode.length} chars), exports: [${names}]`);
  let pool = residents.get(namespace);
  if (!pool) {
    pool = new Map();
    residents.set(namespace, pool);
  }
  pool.set(moduleId, { id: moduleId, codeLength: jsCode.length, exports });
}

export function isLoaded(namespace: string, moduleId: string): boolean {
  return residents.get(namespace)?.has(moduleId) ?? false;
}

/** Every module id this source holds, for dropping them when their source goes. */
export function residentIds(namespace: string): string[] {
  return [...(residents.get(namespace)?.keys() ?? [])];
}

export function unload(namespace: string, moduleId: string): void {
  const pool = residents.get(namespace);
  if (!pool) return;
  pool.delete(moduleId);
  // An emptied source leaves no husk behind.
  if (pool.size === 0) residents.delete(namespace);
}

export function unloadAll(): void {
  residents.clear();
}

/** Whatever a module export returned, as the runner hands it to the client: object or string, as-is. */
export async function callExport(namespace: string, moduleId: string, functionName: string, args: unknown[]): Promise<unknown> {
  const resident = residents.get(namespace)?.get(moduleId);
  if (!resident) throw new Error(`Module ${moduleId} is not loaded`);
  const fn = resident.exports[functionName];
  if (typeof fn !== 'function') throw new Error(`${functionName} is not a function on module ${moduleId}`);
  // The timeout's timer must die with the race: a fast answer otherwise leaves
  // it running for the full window (one leaked timer per call).
  let timer: ReturnType<typeof setTimeout> | undefined;
  try {
    return await Promise.race([
      Promise.resolve(fn(...args)),
      new Promise<never>((_, reject) => {
        timer = setTimeout(() => reject(new Error(`Module ${moduleId}.${functionName} didn't answer in time`)), CALL_TIMEOUT_MS);
      }),
    ]);
  } finally {
    clearTimeout(timer);
  }
}
