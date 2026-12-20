import { ChevronRight } from 'lucide-react';
import { useState, type ComponentType } from 'react';
import { FaChrome, FaFirefoxBrowser } from 'react-icons/fa';
import { SiDiscord, SiSpotify, SiYoutubemusic } from 'react-icons/si';
import type { Capability } from '@bitchord/shared/bridge';
import { PageHeader } from '@/components/PageHeader';
import { config } from '@/config';
import { useExtension, type ExtensionStatus } from '@/extension/useExtension';
import { downloadUrl, useExtensionUpdate, usePublishedExtension, type PublishedExtension } from '@/extension/useExtensionUpdate';
import { useYtAuth, type YtAuthStatus } from '@/extension/useYtAuth';
import { useT } from '@/i18n';
import { PrefetchLink } from '@/components/PrefetchLink';
import { DiscordIntegration, SpotifyIntegration } from './IntegrationSettings';
import { settingsUi } from './settingsStyles';

type Browser = 'chrome' | 'firefox';

interface Download {
  browser: Browser;
  title: string;
  detail: string;
  href: string;
  Icon: ComponentType<{ size?: number; className?: string }>;
  steps: string[];
  updateSteps: string[];
}

/**
 * The two builds, as published (extension.json): the zip and the folder in it
 * carry the version, "bitchord-extension-chrome (0.4.3)". Before that file
 * has loaded, the configured URLs and the unversioned names stand in.
 */
type T = (key: string, params?: Record<string, string | number>) => string;

function downloadsFor(published: PublishedExtension | null, t: T): Download[] {
  const folder = (browser: Browser) => `bitchord-extension-${browser}${published ? ` (${published.version})` : ''}`;
  return [
    {
      browser: 'chrome',
      title: t('Download for Chrome'),
      detail: t('Chrome, Edge, Brave and other Chromium browsers'),
      href: published ? downloadUrl(published.files.chrome) : config.extensionChromeUrl,
      Icon: FaChrome,
      steps: [
        t('Extract the zip somewhere you’ll keep it. It holds one folder, {folder}.', { folder: folder('chrome') }),
        t('Open chrome://extensions and turn on Developer mode.'),
        t('Choose Load unpacked and select that folder.'),
        t('Come back to this page: the status above turns to Installed.'),
      ],
      updateSteps: [
        t('Extract the new zip. It holds {folder}.', { folder: folder('chrome') }),
        t('In chrome://extensions, choose Load unpacked and select that folder. It has the same ID, so it takes the old one’s place and keeps your settings.'),
        t('Delete the old folder, then come back to this page: the version above updates on its own.'),
      ],
    },
    {
      browser: 'firefox',
      title: t('Download for Firefox'),
      detail: t('Firefox 128 or newer'),
      href: published ? downloadUrl(published.files.firefox) : config.extensionFirefoxUrl,
      Icon: FaFirefoxBrowser,
      steps: [
        t('Extract the zip. It holds one folder, {folder}.', { folder: folder('firefox') }),
        t('Open about:debugging#/runtime/this-firefox and choose Load Temporary Add-on.'),
        t('Select manifest.json inside that folder.'),
        t('Firefox removes temporary add-ons when it quits; a signed version is coming.'),
      ],
      updateSteps: [
        t('Extract the new zip. It holds {folder}.', { folder: folder('firefox') }),
        t('In about:debugging, choose Load Temporary Add-on and select manifest.json in the new folder.'),
        t('Come back to this page: the version above updates on its own.'),
      ],
    },
  ];
}

/** The browser this page is open in, to put its download first. */
const currentBrowser: Browser = /firefox/i.test(navigator.userAgent) ? 'firefox' : 'chrome';

interface Integration {
  name: string;
  Icon: ComponentType<{ size?: number; className?: string }>;
  color: string;
  capability: Capability;
  /** What the row says when the extension serves this integration. */
  ready: string;
}

const INTEGRATIONS: Integration[] = [
  { name: 'YouTube Music', Icon: SiYoutubemusic, color: '#ff0033', capability: 'yt', ready: 'Playback ready · not signed in' },
  { name: 'Spotify', Icon: SiSpotify, color: '#1ed760', capability: 'spotify', ready: 'Not connected' },
  { name: 'Discord', Icon: SiDiscord, color: '#5865f2', capability: 'discord', ready: 'Off' },
];

/** YouTube Music's row: who requests act as, once the extension reports it. */
function youtubeStatus(auth: YtAuthStatus, t: T): string | null {
  if (auth.state !== 'ready') return null;
  const { browserSignedIn, connected, active } = auth.auth;
  if (!browserSignedIn) return t('Playback ready · not signed in');
  if (!connected) return t('Disconnected');
  return active ? t('Signed in as {name}', { name: active.name }) : t('Signed in · no account could be read');
}

/** One integration's state, honest about what this extension version can do. */
function integrationStatus(status: ExtensionStatus, integration: Integration, auth: YtAuthStatus, t: T): string {
  if (status.state === 'checking') return t('Checking…');
  if (status.state === 'missing') return t('Needs the extension');
  if (!status.extension.info.capabilities.includes(integration.capability)) return t('Not available in this version yet');
  return (integration.capability === 'yt' && youtubeStatus(auth, t)) || t(integration.ready);
}

export default function ExtensionPage() {
  const t = useT();
  const status = useExtension();
  const update = useExtensionUpdate();
  const DOWNLOADS = downloadsFor(usePublishedExtension(), t);
  const auth = useYtAuth();
  const [chosen, setChosen] = useState<Browser | null>(null);
  const [updating, setUpdating] = useState(false);
  const downloads = [...DOWNLOADS].sort((a, b) => Number(b.browser === currentBrowser) - Number(a.browser === currentBrowser));
  const installedBrowser: Browser | null =
    status.state === 'present' ? (status.extension.info.browser === 'firefox' ? 'firefox' : 'chrome') : null;
  const forUpdate = DOWNLOADS.find((d) => d.browser === (installedBrowser ?? currentBrowser))!;
  const steps = DOWNLOADS.find((d) => d.browser === chosen)?.steps;

  return (
    <div className={settingsUi.centered}>
      <PageHeader title="BitChord Extension" back fallback="/settings" />
      <div className={settingsUi.body}>
        <section className={settingsUi.group} aria-live="polite">
          <div className={settingsUi.row}>
            <span>{t('Status')}</span>
            <span className={settingsUi.value}>
              {status.state === 'checking' && t('Checking…')}
              {status.state === 'missing' && t('Not installed')}
              {status.state === 'present' && (
                <>
                  <span className={settingsUi.dot} aria-hidden="true" />
                  {t('Installed')} · v{status.extension.info.version}
                </>
              )}
            </span>
          </div>
          {update.state !== 'unknown' && (
            <div className={settingsUi.row}>
              <span>{t('Latest')}</span>
              <span className={settingsUi.value}>
                v{update.latest.version}
                {update.state === 'current' && t(' · Up to date')}
              </span>
            </div>
          )}
          {status.state === 'present' && (
            <div className={settingsUi.row}>
              <span>{t('Connection')}</span>
              <span className={settingsUi.value}>
                {status.extension.bridge.transport === 'external' ? t('Direct') : t('Page relay')} ·{' '}
                {status.extension.info.browser === 'firefox' ? 'Firefox' : 'Chromium'}
              </span>
            </div>
          )}
        </section>
        {update.state === 'available' && (
          <>
            <a
              className={`${settingsUi.group} ${settingsUi.download} mt-3`}
              href={forUpdate.href}
              download
              onClick={() => setUpdating(true)}
            >
              <span className={settingsUi.updateDot} aria-hidden="true" />
              <span className={settingsUi.downloadText}>
                <span className={settingsUi.downloadTitle}>{t('Update to v{version}', { version: update.latest.version })}</span>
                <span className={settingsUi.downloadDetail}>
                  {t('You have v{installed}. Download the new {browser} build, then reload the extension.', {
                    installed: update.installed,
                    browser: forUpdate.browser === 'firefox' ? 'Firefox' : 'Chrome',
                  })}
                </span>
              </span>
              <ChevronRight size={16} strokeWidth={2.4} className={settingsUi.chevron} />
            </a>
            {updating && (
              <ol className={settingsUi.steps}>
                {forUpdate.updateSteps.map((step) => (
                  <li key={step}>{step}</li>
                ))}
              </ol>
            )}
          </>
        )}
        <p className={settingsUi.footer}>
          {t('The extension does the networking and sign-in work a web page isn’t allowed to do. Addons and most lyric providers work without it.')}
        </p>

        <h2 className={settingsUi.sectionHeader}>{t('Get the extension')}</h2>
        <section className={settingsUi.group}>
          {downloads.map(({ browser, title, detail, href, Icon }) => (
            <a
              key={browser}
              className={settingsUi.download}
              href={href}
              download
              onClick={() => setChosen(browser)}
            >
              <Icon size={28} className="text-primary" />
              <span className={settingsUi.downloadText}>
                <span className={settingsUi.downloadTitle}>{title}</span>
                <span className={settingsUi.downloadDetail}>
                  {detail}
                  {browser === currentBrowser && t(' · This browser')}
                </span>
              </span>
              <ChevronRight size={16} strokeWidth={2.4} className={settingsUi.chevron} />
            </a>
          ))}
        </section>
        {steps ? (
          <ol className={settingsUi.steps}>
            {steps.map((step) => (
              <li key={step}>{step}</li>
            ))}
          </ol>
        ) : (
          <p className={settingsUi.footer}>{t('Pick your browser to download the extension and see how to install it.')}</p>
        )}

        <h2 className={settingsUi.sectionHeader}>{t('Integrations')}</h2>
        <section className={settingsUi.group}>
          {INTEGRATIONS.map((integration) => (
            <div key={integration.name} className={settingsUi.integration}>
              <span className={settingsUi.integrationIcon} style={{ backgroundColor: integration.color }}>
                <integration.Icon size={15} />
              </span>
              <span className={settingsUi.integrationName}>{integration.name}</span>
              {status.state === 'present' && integration.capability === 'spotify' ? (
                <SpotifyIntegration />
              ) : status.state === 'present' && integration.capability === 'discord' ? (
                <DiscordIntegration />
              ) : (
                <span className={settingsUi.value}>{integrationStatus(status, integration, auth, t)}</span>
              )}
            </div>
          ))}
        </section>
        {auth.state === 'ready' && auth.auth.problem && (
          <p className={settingsUi.footer}>{t('YouTube Music: {problem}.', { problem: auth.auth.problem })}</p>
        )}
        <p className={settingsUi.footer}>
          {t('Sign-ins stay inside the extension: this page only ever sees results, never your cookies or tokens.')}
        </p>
        <p className={settingsUi.footer}>
          {t('Spotify Canvas, Discord presence and Listen Together are in')}{' '}
          <PrefetchLink to="/settings" className={settingsUi.inlineLink}>
            {t('Settings')}
          </PrefetchLink>
          {t('.')}
        </p>
      </div>
    </div>
  );
}
