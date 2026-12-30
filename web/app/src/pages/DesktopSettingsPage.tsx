import { DatabaseBackup, Download, Monitor, RefreshCw, Upload } from 'lucide-react';
import { useEffect, useState } from 'react';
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
  const [update, setUpdate] = useState<{
    checking: boolean;
    version: string | null;
    latest: string | null;
    available: boolean;
    url: string | null;
    error: boolean;
  }>({ checking: false, version: null, latest: null, available: false, url: null, error: false });

  const checkUpdate = async () => {
    const updater = desktop?.updater;
    if (!updater) return;
    setUpdate((u) => ({ ...u, checking: true, error: false }));
    const result = await updater.check().catch(() => null);
    if (!result || !result.ok) {
      setUpdate((u) => ({ ...u, checking: false, error: true }));
      return;
    }
    setUpdate({
      checking: false,
      version: result.info.current,
      latest: result.info.latest,
      available: result.info.updateAvailable,
      url: result.info.downloadUrl ?? result.info.pageUrl,
      error: false,
    });
  };

  useEffect(() => {
    void checkUpdate();
  }, []);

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

        {desktop?.updater && (
          <>
            <section className={settingsUi.group} aria-label={t('App Updates')}>
              <div className={settingsUi.integrationPlain}>
                <span className={settingsUi.integrationName}>
                  <RefreshCw size={18} className="inline-block align-[-3px] me-2" />
                  {t('App Updates')}
                </span>
                <div className="flex gap-2">
                  {update.available && update.url && (
                    <button
                      className={settingsUi.primaryButton}
                      onClick={() => void desktop?.updater?.download(update.url!)}
                    >
                      <Download size={14} className="inline-block align-[-2px] me-1.5" />
                      {t('Download v{version}', { version: update.latest ?? '' })}
                    </button>
                  )}
                  <button
                    className={settingsUi.secondaryButton}
                    disabled={update.checking}
                    onClick={() => void checkUpdate()}
                  >
                    {update.checking ? t('Checking…') : t('Check for Updates')}
                  </button>
                </div>
              </div>
            </section>
            <p className={settingsUi.footer}>
              {update.error
                ? t('Could not check for updates right now.')
                : update.available && update.latest
                  ? t('Version {latest} is available (installed: {version}).', {
                      latest: update.latest,
                      version: update.version ?? '',
                    })
                  : update.latest
                    ? t('Up to date (version {version}).', { version: update.version ?? update.latest })
                    : t('Installed version {version}. ReBitChord checks GitHub for updates when it starts.', {
                        version: update.version ?? '…',
                      })}
            </p>
          </>
        )}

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
