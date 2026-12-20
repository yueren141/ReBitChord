import { config } from '@/config';
import { PageHeader } from '@/components/PageHeader';
import { useDiscord } from '@/extension/useDiscord';
import { useT } from '@/i18n';
import { DiscordIntegration, DiscordSettings } from './IntegrationSettings';
import { settingsUi } from './settingsStyles';

/** Discord rich presence (DiscordScreen on the phone): the account, then how the card reads. */
export default function DiscordSettingsPage() {
  const status = useDiscord();
  const t = useT();
  return (
    <div className={settingsUi.centered}>
      <PageHeader title="Discord" back fallback="/settings" />
      <div className={settingsUi.body}>
        <section className={settingsUi.group}>
          <div className={settingsUi.integrationPlain}>
            <span className={settingsUi.integrationName}>{t('Account')}</span>
            <DiscordIntegration />
          </div>
        </section>
        {status.state === 'ready' && !status.discord.connected && (
          <p className={settingsUi.footer}>
            {config.desktop
              ? t('Connect opens discord.com in a BitChord window and reads your session there, once you’re signed in.')
              : t('Connect opens a page from the extension that reads your Discord session from a discord.com tab. The web player never sees it.')}{' '}
            {t('This uses your account’s own token, which Discord’s terms don’t allow.')}
          </p>
        )}
        {status.state === 'ready' && status.discord.connected && (
          <>
            <h2 className={settingsUi.sectionHeader}>{t('Presence')}</h2>
            <DiscordSettings />
          </>
        )}
      </div>
    </div>
  );
}
