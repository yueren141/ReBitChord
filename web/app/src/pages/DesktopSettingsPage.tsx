import { DatabaseBackup, Download, Monitor, Upload } from 'lucide-react';
import { useState } from 'react';
import { ConfirmDialog } from '@/components/ConfirmDialog';
import { PageHeader } from '@/components/PageHeader';
import { Select } from '@/components/Select';
import { desktop, useDesktopSettings, useSetDesktopSettings } from '@/desktop';
import { exportBackup, importBackup } from '@/data/backup';
import { setLanguage, useLanguage, useT, type Language } from '@/i18n';
import { Toggle } from './IntegrationSettings';
import { settingsUi } from './settingsStyles';

/** Why an import was refused, as the reader-facing line (Backup.kt's wording). */
const IMPORT_ERRORS: Record<string, string> = {
  'not-json': 'That doesn’t look like a BitChord backup.',
  'other-app': 'That backup is from another app.',
  'newer-version': 'That backup was written by a newer version of BitChord.',
  tooLarge: 'That file couldn’t be read.',
  unreadable: 'That file couldn’t be read.',
};

/** Desktop app window behaviour — and, while it is the desktop's own page, the app language and Backup & Restore. */
export default function DesktopSettingsPage() {
  const settings = useDesktopSettings();
  const set = useSetDesktopSettings();
  const mac = desktop?.platform === 'darwin';
  const t = useT();
  const language = useLanguage();

  // A backup is the one action here whose outcome nobody can miss, so it is
  // a line on the page rather than a toast (SettingsSheet.kt's reasoning).
  const [status, setStatus] = useState<string | null>(null);
  const [confirming, setConfirming] = useState(false);

  const onExport = async () => {
    setStatus(null);
    const path = await exportBackup();
    if (path) setStatus(t('Backup saved to {path}', { path }));
  };

  const onImport = async () => {
    setStatus(null);
    const result = await importBackup();
    if (result === 'cancelled') return;
    if ('error' in result) {
      setStatus(t(IMPORT_ERRORS[result.error] ?? 'That file couldn’t be read.'));
      return;
    }
    if (result.applied === 0) {
      setStatus(t('No preferences in that backup apply to the desktop.'));
      return;
    }
    setStatus(
      t('Applied {applied} preferences from {from}. Reloading…', {
        applied: String(result.applied),
        from: result.from || t('an earlier backup'),
      }),
    );
    setTimeout(() => window.location.reload(), 1400);
  };

  return (
    <div className={settingsUi.centered}>
      <PageHeader title={t('Desktop')} back fallback="/settings" />
      <div className={settingsUi.body}>
        <section className={settingsUi.group}>
          <Toggle
            label={t(mac ? 'Keep in Menu Bar When Closed' : 'Keep in System Tray When Closed')}
            detail={t(
              mac
                ? 'Closing the window keeps the music playing. Quit from the menu bar icon or with ⌘Q.'
                : 'Closing the window keeps the music playing. Quit from the tray icon.',
            )}
            icon={<Monitor size={18} />}
            checked={settings.data?.closeToTray ?? true}
            onChange={(on) => set.mutate({ closeToTray: on })}
          />
          <div className={settingsUi.integrationPlain}>
            <span className={settingsUi.integrationName}>{t('App Language')}</span>
            <Select<Language>
              value={language}
              onChange={(picked) => setLanguage(picked)}
              label={t('App Language')}
              options={[
                { value: 'en', label: 'English' },
                { value: 'zh', label: '简体中文' },
              ]}
            />
          </div>
        </section>

        {desktop?.backup && (
          <>
            <section className={settingsUi.group} aria-label={t('Backup & Restore')}>
              <div className={settingsUi.integrationPlain}>
                <span className={settingsUi.integrationName}>
                  <DatabaseBackup size={18} className="inline-block align-[-3px] me-2" />
                  {t('Backup & Restore')}
                </span>
                <div className="flex gap-2">
                  <button
                    className="rounded-pill bg-key px-3.5 py-1.5 type-callout-emphasized text-white"
                    onClick={() => void onExport()}
                  >
                    <Download size={14} className="inline-block align-[-2px] me-1.5" />
                    {t('Export')}
                  </button>
                  <button
                    className="rounded-pill px-3.5 py-1.5 type-callout-emphasized text-key transition-colors hover:bg-quinary"
                    onClick={() => setConfirming(true)}
                  >
                    <Upload size={14} className="inline-block align-[-2px] me-1.5" />
                    {t('Import')}
                  </button>
                </div>
              </div>
            </section>
            <p className={settingsUi.footer}>
              {t('Every preference as one JSON file you own. Like on the phone, it never contains sources or sign-ins.')}
            </p>
            {status && <p className={settingsUi.footer}>{status}</p>}
            {confirming && (
              <ConfirmDialog
                title={t('Import this backup?')}
                confirmLabel={t('Import')}
                cancelLabel={t('Cancel')}
                onCancel={() => setConfirming(false)}
                onConfirm={() => {
                  setConfirming(false);
                  void onImport();
                }}
              >
                <p>{t('Importing replaces every preference on this computer with the backup’s. This can’t be undone.')}</p>
              </ConfirmDialog>
            )}
          </>
        )}
      </div>
    </div>
  );
}
