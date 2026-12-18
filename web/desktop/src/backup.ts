import { app, BrowserWindow, dialog } from 'electron';
import { readFileSync, statSync, writeFileSync } from 'node:fs';
import { basename, join } from 'node:path';

/**
 * Backup & Restore's file half on the desktop (Backup.kt on Android). The
 * page builds the JSON and applies it — its settings live in its localStorage
 * — but a sandboxed page can't show a save sheet or touch the disk, so the
 * dialogs and the I/O happen here, over `bitchord-backup:*` (preload.ts).
 */

/** A backup is a few hundred KB at most; refuse anything far past that. */
const MAX_FILE_BYTES = 16 * 1024 * 1024;

const FILTER_NAME = 'BitChord Backup';

/** Keeps whatever the page suggested, minus anything that could escape Downloads. */
function safeName(name: string): string {
  const cleaned = basename(name).replace(/[\\/:*?"<>|]/g, '_').trim();
  return cleaned.endsWith('.json') ? cleaned : `${cleaned || 'bitchord-backup'}.json`;
}

export async function exportBackup(
  window: BrowserWindow | null,
  name: string,
  content: string,
): Promise<{ saved: boolean; path?: string } | null> {
  const options = {
    defaultPath: join(app.getPath('downloads'), safeName(name)),
    filters: [{ name: FILTER_NAME, extensions: ['json'] }],
  };
  const { canceled, filePath } = window ? await dialog.showSaveDialog(window, options) : await dialog.showSaveDialog(options);
  if (canceled || !filePath) return { saved: false };
  try {
    writeFileSync(filePath, content, 'utf8');
  } catch {
    return { saved: false };
  }
  return { saved: true, path: filePath };
}

export type ImportOutcome =
  /** The sheet was cancelled; nothing to say. */
  | { picked: false }
  /** The file's text, for the page to validate whole before applying any of it. */
  | { picked: true; content: string }
  | { picked: true; error: 'tooLarge' | 'unreadable' };

export async function importBackup(window: BrowserWindow | null): Promise<ImportOutcome> {
  const options = {
    filters: [{ name: FILTER_NAME, extensions: ['json'] }],
    properties: ['openFile'] as Array<'openFile'>,
  };
  const { canceled, filePaths } = window ? await dialog.showOpenDialog(window, options) : await dialog.showOpenDialog(options);
  const file = filePaths[0];
  if (canceled || !file) return { picked: false };
  try {
    if (statSync(file).size > MAX_FILE_BYTES) return { picked: true, error: 'tooLarge' };
    return { picked: true, content: readFileSync(file, 'utf8') };
  } catch {
    return { picked: true, error: 'unreadable' };
  }
}

/** Which build wrote the backup file — for the reader of it, not for any logic. */
export function appVersion(): string {
  return app.getVersion();
}
