import type { DiscordPresenceOptions } from '@bitchord/shared/bridge';
import { Clapperboard, Image, Sparkles } from 'lucide-react';
import type { ReactNode } from 'react';
import { APPLE_ORIGINS, useAppleAccess } from '@/data/apple/artistArt';
import { useAppleSettings } from '@/data/apple/motionArt';
import { useHostAccess } from '@/extension/useHostAccess';
import { LYRIC_EXTENSION_ORIGINS } from '@/lyrics/http';
import { useSpotifySettings } from '@/data/spotify/canvas';
import {
  useDiscord,
  useDiscordConnect,
  useDiscordDisconnect,
  useDiscordEnabled,
  useDiscordOptions,
  type DiscordStatus,
} from '@/extension/useDiscord';
import {
  openSpotifySignIn,
  useRefreshSpotifyAuth,
  useSetSpotifyConnected,
  useSpotifyAuth,
  type SpotifyAuthStatus,
} from '@/extension/useSpotifyAuth';
import { settingsUi } from './settingsStyles';
import { LiquidSwitch } from '@/components/LiquidSwitch';
import { Select } from '@/components/Select';
import { useT } from '@/i18n';

/** Allowed, or an Allow button that opens the extension's permission page. */
function HostAccessValue({ access, request }: ReturnType<typeof useHostAccess>) {
  const t = useT();
  const text = { checking: t('Checking…'), unavailable: t('Needs the extension'), granted: t('Allowed'), needed: t('Not allowed') }[access];
  return (
    <span className={settingsUi.value}>
      <span>{text}</span>
      {access === 'needed' && (
        <button className={settingsUi.inlineButton} onClick={request}>
          {t('Allow')}
        </button>
      )}
    </span>
  );
}

/** The Apple Music section's access row: one grant covers artist art and animated artwork. */
export function AppleMusicIntegration() {
  return <HostAccessValue {...useAppleAccess()} />;
}

/** The Apple Music section's switches. Neither needs an Apple Music account. */
export function AppleMusicToggles() {
  const t = useT();
  const { artistArt, motion, setArtistArt, setMotion } = useAppleSettings();
  return (
    <>
      <Toggle
        label={t('Artist Art')}
        detail={t('Artist pages take Apple Music’s photo, logo and colour.')}
        icon={<Image size={18} />}
        checked={artistArt}
        onChange={setArtistArt}
      />
      <Toggle
        label={t('Animated Artwork')}
        detail={t('Apple Music’s moving covers in the full-screen player and on album pages. Not on metered connections or with reduced motion.')}
        icon={<Sparkles size={18} />}
        checked={motion}
        onChange={setMotion}
      />
    </>
  );
}

/**
 * The lyric sources a page can't ask itself (KuGou, Genius…), as in the
 * Lyrics dialog. Apple's hosts are granted under Apple Music, so they aren't
 * asked for twice.
 */
const LYRIC_ONLY_ORIGINS = LYRIC_EXTENSION_ORIGINS.filter((o) => !APPLE_ORIGINS.includes(o));
export function LyricSourcesAccess() {
  return <HostAccessValue {...useHostAccess(LYRIC_ONLY_ORIGINS)} />;
}

/** The Spotify row's words and button (SpotifyLibraryScreen's states). */
export function SpotifyIntegration() {
  const t = useT();
  const auth = useSpotifyAuth();
  const connect = useSetSpotifyConnected();
  const retry = useRefreshSpotifyAuth();
  if (auth.state !== 'ready') return <span className={settingsUi.value}>{spotifyText(auth, t)}</span>;
  const { browserSignedIn, connected, signedIn } = auth.auth;
  const action = !browserSignedIn
    ? { label: t('Sign In'), run: openSpotifySignIn }
    : !connected
      ? { label: t('Connect'), run: () => connect.mutate(true) }
      : !signedIn
        ? { label: t('Retry'), run: () => retry.mutate() }
        : { label: t('Disconnect'), run: () => connect.mutate(false) };
  return (
    <span className={settingsUi.value}>
      <span title={auth.auth.problem ?? undefined}>{spotifyText(auth, t)}</span>
      <button className={settingsUi.inlineButton} onClick={action.run} disabled={connect.isPending || retry.isPending}>
        {action.label}
      </button>
    </span>
  );
}

function spotifyText(auth: SpotifyAuthStatus, t: (key: string, params?: Record<string, string | number>) => string): string {
  if (auth.state === 'checking') return t('Checking…');
  if (auth.state === 'unavailable') return t('Not available in this version yet');
  const { browserSignedIn, connected, signedIn, user } = auth.auth;
  if (!browserSignedIn) return t('Not signed in in this browser');
  if (!connected) return t('Disconnected');
  return signedIn ? t('Signed in as {name}', { name: user?.name ?? t('your account') }) : t('Couldn’t read your account');
}

export function DiscordIntegration() {
  const t = useT();
  const status = useDiscord();
  const connect = useDiscordConnect();
  const disconnect = useDiscordDisconnect();
  const text = discordText(status, t);
  if (status.state !== 'ready' || !status.discord.available) return <span className={settingsUi.value}>{text}</span>;
  const connected = status.discord.connected;
  return (
    <span className={settingsUi.value}>
      <span title={status.discord.problem ?? undefined}>{text}</span>
      <button
        className={settingsUi.inlineButton}
        onClick={() => (connected ? disconnect.mutate() : connect.mutate())}
        disabled={connect.isPending || disconnect.isPending}
      >
        {connected ? t('Disconnect') : t('Connect')}
      </button>
    </span>
  );
}

function discordText(status: DiscordStatus, t: (key: string, params?: Record<string, string | number>) => string): string {
  if (status.state === 'checking') return t('Checking…');
  if (status.state === 'unavailable') return t('Not in this build of the extension');
  const { available, connected, enabled, user, gateway, problem } = status.discord;
  if (!available) return t('Not in this build of the extension');
  if (!connected || !user) return t('Not connected');
  if (!enabled) return t('{name} · presence off', { name: user.name });
  if (gateway === 'error') return problem ?? t('Couldn’t connect');
  if (gateway === 'ready') return t('{name} · showing what you play', { name: user.name });
  if (gateway === 'connecting') return t('{name} · connecting…', { name: user.name });
  return t('{name} · on', { name: user.name });
}

export function Toggle({
  label,
  detail,
  icon,
  checked,
  onChange,
  disabled = false,
}: {
  label: string;
  detail?: string;
  icon?: ReactNode;
  checked: boolean;
  onChange: (on: boolean) => void;
  disabled?: boolean;
}) {
  return (
    <label className={`${settingsUi.controlRow} ${disabled ? 'opacity-50' : ''}`}>
      {icon && (
        <span className={settingsUi.rowIcon} aria-hidden="true">
          {icon}
        </span>
      )}
      <span className={settingsUi.rowText}>
        <span>{label}</span>
        {detail && <span className={settingsUi.rowDetail}>{detail}</span>}
      </span>
      <LiquidSwitch checked={checked} disabled={disabled} onChange={onChange} />
    </label>
  );
}

/** Spotify Canvas behind the lyrics; only offered once signed in to Spotify. */
export function CanvasToggle() {
  const t = useT();
  const auth = useSpotifyAuth();
  const canvas = useSpotifySettings((s) => s.canvas);
  const setCanvas = useSpotifySettings((s) => s.setCanvas);
  if (auth.state !== 'ready' || !auth.auth.signedIn) return null;
  return (
    <Toggle
      label={t('Spotify Canvas')}
      detail={t('Spotify’s looping clip behind the lyrics. Not on metered connections or with reduced motion.')}
      icon={<Clapperboard size={18} />}
      checked={canvas}
      onChange={setCanvas}
    />
  );
}

const ACTIVITY_TYPES: { value: DiscordPresenceOptions['activityType']; label: string }[] = [
  { value: 'listening', label: 'Listening to' },
  { value: 'playing', label: 'Playing' },
  { value: 'watching', label: 'Watching' },
  { value: 'competing', label: 'Competing in' },
];

const STATUSES: { value: DiscordPresenceOptions['status']; label: string }[] = [
  { value: 'online', label: 'Online' },
  { value: 'idle', label: 'Idle' },
  { value: 'dnd', label: 'Do Not Disturb' },
  { value: 'invisible', label: 'Invisible' },
];

/** Discord presence (prompt §7.3): opt-in, with the one-line warning, then how the card reads. */
export function DiscordSettings() {
  const t = useT();
  const status = useDiscord();
  const setEnabled = useDiscordEnabled();
  const options = useDiscordOptions((s) => s.options);
  const set = useDiscordOptions((s) => s.set);
  const activityTypes = ACTIVITY_TYPES.map((o) => ({ ...o, label: t(o.label) }));
  const statuses = STATUSES.map((o) => ({ ...o, label: t(o.label) }));
  if (status.state !== 'ready' || !status.discord.available || !status.discord.connected) return null;
  const on = status.discord.enabled;
  return (
    <>
      <section className={settingsUi.group}>
        <Toggle label={t('Show what you’re playing')} checked={on} onChange={(v) => setEnabled.mutate(v)} />
        {on && (
          <>
            <label className={settingsUi.controlRow}>
              <span>{t('Activity')}</span>
              <Select
                label={t('Activity')}
                value={options.activityType}
                options={activityTypes}
                onChange={(activityType) => set({ activityType })}
              />
            </label>
            <label className={settingsUi.controlRow}>
              <span>{t('Name')}</span>
              <input
                className={settingsUi.input}
                placeholder="BitChord"
                value={options.activityName}
                onChange={(e) => set({ activityName: e.currentTarget.value })}
              />
            </label>
            <label className={settingsUi.controlRow}>
              <span>{t('Status')}</span>
              <Select label={t('Status')} value={options.status} options={statuses} onChange={(status) => set({ status })} />
            </label>
            <Toggle
              label={t('Lead with the song')}
              detail={t('Member lists show the song title instead of the artist.')}
              checked={options.useDetails}
              onChange={(v) => set({ useDetails: v })}
            />
            <Toggle label={t('Listen button')} checked={options.button1Visible} onChange={(v) => set({ button1Visible: v })} />
            {options.button1Visible && (
              <label className={settingsUi.controlRow}>
                <span>{t('Listen button text')}</span>
                <input
                  className={settingsUi.input}
                  placeholder={t('Listen on YouTube Music')}
                  value={options.button1Text}
                  onChange={(e) => set({ button1Text: e.currentTarget.value })}
                />
              </label>
            )}
            <Toggle label={t('BitChord button')} checked={options.button2Visible} onChange={(v) => set({ button2Visible: v })} />
            {options.button2Visible && (
              <label className={settingsUi.controlRow}>
                <span>{t('BitChord button text')}</span>
                <input
                  className={settingsUi.input}
                  placeholder={t('Visit BitChord')}
                  value={options.button2Text}
                  onChange={(e) => set({ button2Text: e.currentTarget.value })}
                />
              </label>
            )}
          </>
        )}
      </section>
      <p className={settingsUi.footer}>
        {t('This uses your Discord account’s own token, which Discord’s terms don’t allow. Button text can use {song_name}, {artist_name} and {album_name}.')}
      </p>
    </>
  );
}
