import { useEffect, useState, type ComponentType, type ReactNode } from 'react';
import { ChevronRight, Download, Monitor, Palette, PlayCircle, Puzzle, Search, User, Users, Video, X } from 'lucide-react';
import { ensureAddonsLoaded, useAddons } from '@/addons/store';
import { config } from '@/config';
import { desktop } from '@/desktop';
import { PageHeader } from '@/components/PageHeader';
import { PrefetchLink } from '@/components/PrefetchLink';
import { useParty } from '@/party/useParty';
import { useT } from '@/i18n';
import { settingsUi } from './settingsStyles';

export function Glyph({ Icon, color, ink }: { Icon: ComponentType<{ size?: number }>; color: string; ink?: string }) {
  return (
    <span className={settingsUi.integrationIcon} style={{ backgroundColor: color, ...(ink && { color: ink }) }}>
      <Icon size={15} />
    </span>
  );
}

export function LinkRow({ to, icon, title, value }: { to: string; icon?: ReactNode; title: string; value?: string | null }) {
  return (
    <PrefetchLink to={to} className={`${icon ? settingsUi.integration : settingsUi.integrationPlain} ${settingsUi.linkRow}`}>
      {icon}
      <span className={settingsUi.integrationName}>{title}</span>
      <span className={settingsUi.value}>
        {value}
        <ChevronRight size={16} />
      </span>
    </PrefetchLink>
  );
}

/** A grouped card of navigation rows. */
function Card({ children, className = 'mb-4' }: { children: ReactNode; className?: string }) {
  return <section className={`${settingsUi.group} ${className}`.trim()}>{children}</section>;
}

/** Settings -> Addons, with how many are on. */
function AddonsLinkRow() {
  const t = useT();
  const sources = useAddons((s) => s.sources);
  const loaded = useAddons((s) => s.loaded);
  useEffect(() => void ensureAddonsLoaded(), []);
  const on = sources.filter((s) => s.enabled).length;
  const value = !loaded ? null : sources.length === 0 ? t('None') : on === 1 ? t('1 on') : t('{n} on', { n: on });
  return <LinkRow to="/settings/addons" icon={<Puzzle size={20} />} title={t('Addons')} value={value} />;
}

/** Main settings page, mirroring the Android SettingsSheet layout. */
export default function SettingsPage() {
  const t = useT();
  const party = useParty();
  const [query, setQuery] = useState('');
  const q = query.trim().toLowerCase();
  // Search matches the English and translated titles, so either language finds a row.
  const match = (title: string) => !q || title.toLowerCase().includes(q) || t(title).toLowerCase().includes(q);
  const accountMatch = match('Accounts') || match('Account & Integrations');
  const addonsMatch = config.desktop && (match('Addons') || match('Sources'));
  const desktopMatch = config.desktop && (match('Desktop') || match('Tray') || match('Menu Bar'));
  const generalMatch =
    addonsMatch || desktopMatch || ['Downloads', 'Playback', 'Content Preference', 'Appearance'].some((title) => match(title));

  return (
    <div className={settingsUi.centered}>
      <PageHeader title={t('Settings')} />
      <div className={settingsUi.body}>
        <div className="relative mb-3">
          <form className="relative flex items-center" role="search" onSubmit={(e) => e.preventDefault()}>
            <Search size={15} strokeWidth={2.4} className="pointer-events-none absolute left-2.5 text-secondary" aria-hidden="true" />
            <input
              className="h-[38px] w-full rounded-pill border border-search-border bg-page pt-1.5 pr-[30px] pb-[5px] pl-7 type-body text-primary placeholder:text-tertiary [&::-webkit-search-cancel-button]:hidden"
              type="search"
              value={query}
              placeholder={t('Search settings')}
              aria-label={t('Search settings')}
              autoComplete="off"
              spellCheck={false}
              onChange={(e) => setQuery(e.currentTarget.value)}
            />
            {query && (
              <button
                type="button"
                className="absolute right-[9px] grid size-4 place-items-center rounded-full bg-tertiary text-page"
                aria-label={t('Clear')}
                onClick={() => setQuery('')}
              >
                <X size={12} strokeWidth={3} />
              </button>
            )}
          </form>
        </div>

        {/* Accounts */}
        {(accountMatch || match('Listen Together')) && (
          <>
            <h2 className={settingsUi.sectionHeaderFirst}>{t('Accounts')}</h2>
            <Card>
              {accountMatch && (
                <LinkRow to="/settings/account" icon={<User size={20} />} title={t('Account & Integrations')} value={t('YouTube Music, Spotify, Discord and more')} />
              )}
              {match('Listen Together') && (
                <LinkRow to="/settings/listen-together" icon={<Users size={20} />} title={t('Listen Together')} value={party.code ? t('In party {code}', { code: party.code }) : t('Listen in sync with friends')} />
              )}
            </Card>
          </>
        )}


        {/* General settings */}
        {generalMatch && (
          <Card>
            {addonsMatch && <AddonsLinkRow />}
            {match('Downloads') && (
              <LinkRow to="/settings/downloads" icon={<Download size={20} />} title={t('Downloads')} value={t('Offline playback')} />
            )}
            {match('Playback') && (
              <LinkRow to="/settings/playback" icon={<PlayCircle size={20} />} title={t('Playback')} value={t('Autoplay, crossfade, Automix')} />
            )}
            {match('Content Preference') && (
              <LinkRow to="/settings/content" icon={<Video size={20} />} title={t('Content Preference')} value={t('Music-only playback')} />
            )}
            {match('Appearance') && (
              <LinkRow to="/settings/appearance" icon={<Palette size={20} />} title={t('Appearance')} value={t('Theme and artwork')} />
            )}
            {desktopMatch && (
              <LinkRow to="/settings/desktop" icon={<Monitor size={20} />} title={t('Desktop')} value={desktop?.platform === 'darwin' ? t('Menu bar') : t('System tray')} />
            )}
          </Card>
        )}
      </div>
    </div>
  );
}
