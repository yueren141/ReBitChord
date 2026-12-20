import { Download } from 'lucide-react';
import { PageHeader } from '@/components/PageHeader';
import { setDownloadSettings, useDownloadSettings, type DownloadQuality } from '@/playback/download';
import { Select } from '@/components/Select';
import { useT } from '@/i18n';
import { settingsUi } from './settingsStyles';

/** Downloads: which copy a saved song is. */
export default function DownloadsSettingsPage() {
  const quality = useDownloadSettings((s) => s.quality);
  const t = useT();
  const qualities = [
    { value: 'auto', label: t('Auto') },
    { value: 'high', label: t('High (YouTube)') },
    { value: 'lossless', label: t('Lossless (addons)') },
  ];

  return (
    <div className={settingsUi.centered}>
      <PageHeader title={t('Downloads')} back fallback="/settings" />
      <div className={settingsUi.body}>
        <section className={settingsUi.group}>
          <label className={settingsUi.controlRow}>
            <span className={settingsUi.rowIcon} aria-hidden="true">
              <Download size={18} />
            </span>
            <span className={settingsUi.rowLabel}>{t('Download Quality')}</span>
            <Select label={t('Download Quality')} value={quality} options={qualities} onChange={(value) => setDownloadSettings({ quality: value as DownloadQuality })} />
          </label>
        </section>
      </div>
    </div>
  );
}
