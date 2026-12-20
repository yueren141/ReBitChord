import { Music } from 'lucide-react';
import { PageHeader } from '@/components/PageHeader';
import { usePlayer } from '@/state/player';
import { useT } from '@/i18n';
import { Toggle } from './IntegrationSettings';
import { settingsUi } from './settingsStyles';

/** Content preference: music-only playback. */
export default function ContentSettingsPage() {
  const preferMusicOnly = usePlayer((s) => s.preferMusicOnly);
  const setPreferMusicOnly = usePlayer.getState().setPreferMusicOnly;
  const t = useT();

  return (
    <div className={settingsUi.centered}>
      <PageHeader title={t('Content Preference')} back fallback="/settings" />
      <div className={settingsUi.body}>
        <section className={settingsUi.group}>
          <Toggle
            label={t('Prefer Music Only')}
            detail={t('Music videos play their catalogue song, without the picture. Off in Listen Together, where everyone hears the same cut.')}
            icon={<Music size={18} />}
            checked={preferMusicOnly}
            onChange={setPreferMusicOnly}
          />
        </section>
      </div>
    </div>
  );
}
