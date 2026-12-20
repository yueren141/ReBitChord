import { useQuery } from '@tanstack/react-query';
import { ChevronLeft, ChevronRight, Minus, MoreHorizontal, Plus } from 'lucide-react';
import { useCallback, useEffect, useState } from 'react';
import { useNavigate } from 'react-router';
import {
  AddToPlaylistIcon,
  AlbumIcon,
  ArtistIcon,
  AutomixIcon,
  CopyLogIcon,
  DislikeFilledIcon,
  DislikeIcon,
  DownloadIcon,
  HistoryIcon,
  InfoIcon,
  LikeFilledIcon,
  LikeIcon,
  MusicNoteIcon,
  PlayLastIcon,
  PlayNextIcon,
  RadioIcon,
  RemoveFromPlaylistIcon,
  ShareIcon,
  SleepTimerIcon,
  UpgradeIcon,
  VideoIcon,
} from '@/components/icons/MenuIcons';
import {
  Menu,
  MenuHeader,
  MenuItem,
  MenuQuickAction,
  MenuQuickActions,
  MenuSeparator,
  type MenuPlacement,
} from '@/components/Menu';
import {
  useAddToPlaylist,
  useLikeStatus,
  usePlaylistOptions,
  useRemoveFromHistory,
  useRemoveFromPlaylist,
  useSetDisliked,
  useSetLiked,
  useSignedIn,
} from '@/data/music/queries';
import type { Track } from '@/data/music/types';
import { ensureAddonsLoaded, useAddons } from '@/addons/store';
import { useUpgrades } from '@/addons/upgrade';
import { config } from '@/config';
import { useParty } from '@/party/listenTogether';
import { downloadTrack, useDownloads } from '@/playback/download';
import type { QueueSource } from '@/playback/queue/timeline';
import {
  cancelSleepTimer,
  CUSTOM_MAX,
  CUSTOM_MIN,
  CUSTOM_STEP,
  formatCountdown,
  setCustomMinutes,
  setSleepFadeOut,
  sleepAfterThisSong,
  sleepDuration,
  SLEEP_PRESETS,
  startSleepTimer,
  useSleepTimer,
} from '@/playback/sleepTimer';
import { useTrackLog } from '@/playback/trackLog';
import { useVersionSwitch, versionsOf } from '@/playback/versionSwitch';
import { t, useT } from '@/i18n';
import { describeStream } from '@/shell/NerdStats';
import { albumPageFor, artistPageFor } from '@/shell/nowPlayingLinks';
import { openSongInfo } from '@/shell/SongInfoDialog';
import { convertVersion, revertToOriginal, upgradeQuality, usePlayer } from '@/state/player';
import { copyText, toast } from '@/state/toast';
import { useUi } from '@/state/ui';

export type TrackMenuVariant = 'outside' | 'now-playing';

const isAddonKey = (videoId: string) => videoId.startsWith('src:');

/** The link YouTube Music's own Share gives. */
const shareUrl = (videoId: string) => `https://music.youtube.com/watch?v=${videoId}`;

function PlaylistChoices({ videoId, onDone, onBack }: { videoId: string; onDone: () => void; onBack: () => void }) {
  const t = useT();
  const options = usePlaylistOptions(videoId, true);
  const add = useAddToPlaylist();
  return (
    <>
      <MenuItem icon={<ChevronLeft size={14} />} onSelect={onBack}>
        {t('Back')}
      </MenuItem>
      <MenuSeparator />
      <MenuHeader>{t('Add to playlist')}</MenuHeader>
      {options.isPending && (
        <MenuItem disabled onSelect={() => {}}>
          {t('Loading…')}
        </MenuItem>
      )}
      {options.isError && (
        <MenuItem disabled onSelect={() => {}}>
          {t('Couldn’t load your playlists')}
        </MenuItem>
      )}
      {options.data?.length === 0 && (
        <MenuItem disabled onSelect={() => {}}>
          {t('No playlists yet')}
        </MenuItem>
      )}
      {options.data?.map((option) => (
        <MenuItem
          key={option.playlistId}
          onSelect={() => {
            add.mutate(
              { playlistId: option.playlistId, videoId },
              {
                onSuccess: () => toast(t('Added to {name}', { name: option.title })),
                onError: () => toast(t('Couldn’t add to {name}', { name: option.title })),
              },
            );
            onDone();
          }}
        >
          {option.title}
        </MenuItem>
      ))}
    </>
  );
}

/** "12:04 left", ticking while the submenu is open. */
function useSleepRemaining(): number | null {
  const endsAt = useSleepTimer((s) => s.endsAt);
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    if (endsAt === null) return;
    const id = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(id);
  }, [endsAt]);
  return endsAt === null ? null : endsAt - now;
}

/** Android's SleepTimerPicker: presets, After this song, Custom, Fade out, and Turn off while one runs. */
function SleepTimerChoices({ onBack, onDone }: { onBack: () => void; onDone: () => void }) {
  const t = useT();
  const afterTrack = useSleepTimer((s) => s.afterTrack);
  const fadeOut = useSleepTimer((s) => s.fadeOut);
  const customMinutes = useSleepTimer((s) => s.customMinutes);
  const remaining = useSleepRemaining();
  const running = remaining !== null || afterTrack;
  const choose = (minutes: number) => {
    startSleepTimer(minutes);
    toast(t('Sleep timer set for {time}', { time: sleepDuration(minutes) }));
    onDone();
  };

  return (
    <>
      <MenuItem icon={<ChevronLeft size={14} />} onSelect={onBack}>
        {t('Back')}
      </MenuItem>
      <MenuSeparator />
      <MenuHeader>
        {remaining !== null
          ? t('Sleep timer · {time} left', { time: formatCountdown(remaining) })
          : afterTrack
            ? t('Sleep timer · after this song')
            : t('Sleep timer')}
      </MenuHeader>
      <MenuItem
        checked={afterTrack}
        onSelect={() => {
          sleepAfterThisSong();
          toast(t('Playback will stop after this song'));
          onDone();
        }}
      >
        {t('After this song')}
      </MenuItem>
      {SLEEP_PRESETS.map((minutes) => (
        <MenuItem key={minutes} checked={false} onSelect={() => choose(minutes)}>
          {sleepDuration(minutes)}
        </MenuItem>
      ))}
      <div className="flex items-center gap-2 rounded-[9px] px-2 py-1">
        <span className="inline-grid w-3.5 flex-none" />
        <button
          className="min-w-0 flex-1 truncate rounded-[7px] py-0.5 text-start type-body text-primary hover:bg-quinary"
          onClick={() => choose(customMinutes)}
        >
          {t('Custom · {time}', { time: sleepDuration(customMinutes) })}
        </button>
        <button
          className="grid size-6 flex-none place-items-center rounded-full text-secondary hover:bg-quinary hover:text-primary disabled:opacity-40"
          aria-label={t('Shorter')}
          disabled={customMinutes <= CUSTOM_MIN}
          onClick={() => setCustomMinutes(customMinutes - CUSTOM_STEP)}
        >
          <Minus size={13} />
        </button>
        <button
          className="grid size-6 flex-none place-items-center rounded-full text-secondary hover:bg-quinary hover:text-primary disabled:opacity-40"
          aria-label={t('Longer')}
          disabled={customMinutes >= CUSTOM_MAX}
          onClick={() => setCustomMinutes(customMinutes + CUSTOM_STEP)}
        >
          <Plus size={13} />
        </button>
      </div>
      <MenuSeparator />
      <MenuItem checked={fadeOut} description={t('Lowers the volume over the last 30 seconds')} onSelect={() => setSleepFadeOut(!fadeOut)}>
        {t('Fade out')}
      </MenuItem>
      {running && (
        <MenuItem
          destructive
          onSelect={() => {
            cancelSleepTimer();
            toast(t('Sleep timer off'));
            onDone();
          }}
        >
          {t('Turn off timer')}
        </MenuItem>
      )}
    </>
  );
}

function QuickActionsGroup({ track, signedIn, nowPlaying }: { track: Track; signedIn: boolean; nowPlaying: boolean }) {
  const t = useT();
  const ownSong = !isAddonKey(track.videoId);
  const status = useLikeStatus(signedIn && ownSong ? track.videoId : null);
  const setLiked = useSetLiked();
  const setDisliked = useSetDisliked();
  const liked = status.data === 'LIKE';
  const disliked = status.data === 'DISLIKE';
  const rated = signedIn && ownSong;

  return (
    <MenuQuickActions>
      {rated && (
        <MenuQuickAction
          icon={liked ? <LikeFilledIcon size={20} /> : <LikeIcon size={20} />}
          label={liked ? t('Liked') : t('Like')}
          active={liked}
          disabled={status.isPending || setLiked.isPending}
          onSelect={() =>
            setLiked.mutate(
              { videoId: track.videoId, liked: !liked },
              { onError: () => toast(t('Couldn’t update your likes')) },
            )
          }
        />
      )}
      {rated && (
        <MenuQuickAction
          icon={disliked ? <DislikeFilledIcon size={20} /> : <DislikeIcon size={20} />}
          label={disliked ? t('Disliked') : t('Dislike')}
          active={disliked}
          disabled={status.isPending || setDisliked.isPending}
          onSelect={() => {
            setDisliked.mutate(
              { videoId: track.videoId, disliked: !disliked },
              { onError: () => toast(t('Couldn’t update your rating')) },
            );
            // The phone's rule: disliking the song that's playing moves on from it.
            if (!disliked && nowPlaying && usePlayer.getState().nowPlaying?.videoId === track.videoId) {
              usePlayer.getState().next();
            }
          }}
        />
      )}
      <MenuQuickAction
        icon={<ShareIcon size={20} />}
        label={t('Share')}
        disabled={!ownSong}
        onSelect={() => void copyText(shareUrl(track.videoId), t('Link copied'))}
      />
    </MenuQuickActions>
  );
}

/**
 * The playing song's own rows: which copy ("Revert to Original" over an
 * addon's, "Upgrade Quality" over YouTube's) and which cut ("Convert to Audio"
 * / "Convert to Video").
 */
function NowPlayingItems({ track, onClose }: { track: Track; onClose: () => void }) {
  const t = useT();
  const stream = usePlayer((s) => (s.nowPlaying?.videoId === track.videoId ? s.nowPlaying.stream : null));
  const current = usePlayer((s) => s.nowPlaying?.videoId === track.videoId);
  const addonsOn = useAddons((s) => s.playFromAddons && s.sources.some((source) => source.enabled));
  const upgrading = useUpgrades((s) => s.upgrading.includes(track.videoId));
  const noBetter = useUpgrades((s) => s.noBetter?.videoId === track.videoId);
  const inParty = useParty((s) => !!s.code);
  const ownSong = !isAddonKey(track.videoId);
  // The addon list loads lazily; the row needs it to know addons are set up.
  useEffect(() => void ensureAddonsLoaded(), []);
  const versions = useQuery({
    queryKey: ['versions', track.videoId],
    queryFn: () => versionsOf(track),
    enabled: current && ownSong && !inParty,
    staleTime: Infinity,
    retry: false,
  });
  const switching = useVersionSwitch((s) => s.switching === track.videoId);
  const missing = useVersionSwitch((s) => s.missing.includes(track.videoId));
  if (!current || !ownSong) return null;

  const isVideo = versions.data?.isVideo ?? !track.album;
  const onAddon = stream?.mode === 'addon';
  const copyRow = config.desktop && (addonsOn || onAddon);
  const versionRow = !inParty;
  if (!copyRow && !versionRow) return null;

  const upgrade = async () => {
    onClose();
    toast(t('Looking for a better copy…'));
    const upgraded = await upgradeQuality();
    if (upgraded === true) toast(t('Upgraded to the addon’s copy'));
    else if (upgraded === false) toast(t('No better copy found'));
    else toast(t('Nothing to upgrade right now'));
  };

  return (
    <>
      <MenuSeparator />
      {copyRow &&
        (onAddon ? (
          <MenuItem
            icon={<UpgradeIcon size={17} />}
            description={stream?.client ? t('Playing from {source}', { source: stream.client }) : null}
            onSelect={() => {
              onClose();
              toast(revertToOriginal() ? t('Back to YouTube’s original') : t('Couldn’t revert right now'));
            }}
          >
            {t('Revert to Original')}
          </MenuItem>
        ) : (
          <MenuItem
            icon={<UpgradeIcon size={17} />}
            description={isVideo ? t('Music videos play from YouTube') : stream ? null : t('Waiting for the stream…')}
            disabled={upgrading || noBetter || isVideo || !stream}
            onSelect={() => void upgrade()}
          >
            {upgrading ? t('Upgrading Quality…') : noBetter ? t('No Better Copy Found') : t('Upgrade Quality')}
          </MenuItem>
        ))}
      {versionRow && (
        <MenuItem
          icon={isVideo ? <MusicNoteIcon size={17} /> : <VideoIcon size={17} />}
          disabled={versions.isPending || switching || missing}
          onSelect={() => (onClose(), void convertVersion())}
        >
          {switching
            ? t('Converting…')
            : missing
              ? isVideo
                ? t('No Audio Version')
                : t('No Video Version')
              : isVideo
                ? t('Convert to Audio')
                : t('Convert to Video')}
        </MenuItem>
      )}
    </>
  );
}

/** The phone's Copy log: this track's log lines, then its stats for nerds. */
function copyLog(track: Track) {
  const np = usePlayer.getState().nowPlaying;
  const ids = new Set([track.videoId, ...(np?.videoId === track.videoId ? (np.aliasVideoIds ?? []) : [])]);
  const lines = useTrackLog.getState().lines.filter((line) => line.about && ids.has(line.about));
  const text = [
    `${track.title} — ${track.artists.map((a) => a.name).join(', ')} (${track.videoId})`,
    ...lines.map((line) => `+${(line.t / 1000).toFixed(3)}s ${line.level.toUpperCase()[0]} ${line.message}`),
  ];
  if (np && np.videoId === track.videoId) {
    text.push('', '— Stats for nerds —');
    const stream = describeStream(np);
    if (stream) text.push(`Stream: ${stream}`);
    if (np.streamInfo) text.push(`Info: ${np.streamInfo}`);
    if (np.format) text.push(`Format: ${np.format}`);
    if (np.loudnessDb != null) text.push(`Loudness: ${np.loudnessDb.toFixed(1)} dB`);
  }
  void copyText(text.join('\n'), t('Copied {n} log lines', { n: lines.length }));
}

function TrackMenuItems({
  track,
  variant,
  source,
  onClose,
}: {
  track: Track;
  variant: TrackMenuVariant;
  source?: QueueSource | null;
  onClose: () => void;
}) {
  const t = useT();
  const [view, setView] = useState<'main' | 'playlists' | 'sleep-timer'>('main');
  const signedIn = useSignedIn();
  const automix = usePlayer((s) => s.automix);
  const sleepEndsAt = useSleepTimer((s) => s.endsAt);
  const sleepAfterTrack = useSleepTimer((s) => s.afterTrack);
  const downloading = useDownloads((s) => s.active[track.videoId]);
  const navigate = useNavigate();
  const removeFromPlaylist = useRemoveFromPlaylist();
  const removeFromHistory = useRemoveFromHistory();

  if (view === 'playlists') {
    return <PlaylistChoices videoId={track.videoId} onDone={onClose} onBack={() => setView('main')} />;
  }
  if (view === 'sleep-timer') {
    return <SleepTimerChoices onBack={() => setView('main')} onDone={onClose} />;
  }

  const { playNext, addToQueue, startRadio } = usePlayer.getState();
  const nowPlaying = variant === 'now-playing';
  const isAddonTrack = isAddonKey(track.videoId);
  const removal = !nowPlaying && signedIn && !isAddonTrack ? (track.removal ?? null) : null;
  const historyToken =
    !nowPlaying && signedIn && !isAddonTrack && (track.historyToken ?? null) && (!source || source.type === 'library')
      ? track.historyToken!
      : null;
  const showPlaylistGroup = (signedIn && !isAddonTrack) || !!removal;
  const artistNames = track.artists.map((a) => a.name).filter(Boolean).join(', ');
  const showAlbum = !isAddonTrack && Boolean(track.album?.id || track.album?.name || nowPlaying);
  const showArtist = !isAddonTrack && track.artists.length > 0;
  const fallbackQuery = [track.title, artistNames].filter(Boolean).join(' ');

  /** Opens a page whose address may need a lookup first; the full player closes as the route changes. */
  const go = (resolve: () => Promise<string>) => {
    onClose();
    resolve()
      .then((href) => {
        useUi.getState().setFullScreen(false);
        navigate(href);
      })
      .catch(() => toast(t('Couldn’t open that page')));
  };

  return (
    <>
      <QuickActionsGroup track={track} signedIn={signedIn} nowPlaying={nowPlaying} />

      {nowPlaying && <NowPlayingItems track={track} onClose={onClose} />}

      {showPlaylistGroup && (
        <>
          <MenuSeparator />
          {signedIn && !isAddonTrack && (
            <MenuItem
              icon={<AddToPlaylistIcon size={17} />}
              trailing={<ChevronRight size={14} />}
              onSelect={() => setView('playlists')}
            >
              {t('Add to playlist')}
            </MenuItem>
          )}
          {removal && (
            <MenuItem
              icon={<RemoveFromPlaylistIcon size={17} />}
              onSelect={() => {
                onClose();
                removeFromPlaylist.mutate(
                  { playlistId: removal.playlistId, videoId: track.videoId, setVideoId: removal.setVideoId },
                  {
                    onSuccess: () => toast(t('Removed from playlist')),
                    onError: () => toast(t('Couldn’t remove it from the playlist')),
                  },
                );
              }}
            >
              {t('Remove from this playlist')}
            </MenuItem>
          )}
        </>
      )}

      <MenuSeparator />
      {!isAddonTrack && (
        <MenuItem
          icon={<RadioIcon size={17} />}
          onSelect={() => {
            onClose();
            startRadio(track).catch(() => toast(t('Couldn’t start a radio for this song')));
          }}
        >
          {t('Start radio')}
        </MenuItem>
      )}
      <MenuItem icon={<PlayNextIcon size={17} />} onSelect={() => (onClose(), playNext([track]), toast(t('Playing next')))}>
        {t('Play next')}
      </MenuItem>
      <MenuItem icon={<PlayLastIcon size={17} />} onSelect={() => (onClose(), addToQueue([track]), toast(t('Added to queue')))}>
        {t('Add to queue')}
      </MenuItem>
      <MenuItem
        icon={<DownloadIcon size={17} />}
        disabled={downloading !== undefined}
        description={downloading !== undefined ? t('Downloading… {percent}%', { percent: Math.round(downloading * 100) }) : null}
        onSelect={() => (onClose(), void downloadTrack(track))}
      >
        {t('Download')}
      </MenuItem>
      {historyToken && (
        <MenuItem
          icon={<HistoryIcon size={17} />}
          onSelect={() => {
            onClose();
            removeFromHistory.mutate({ token: historyToken }, {
              onSuccess: () => toast(t('Removed from history')),
              onError: () => toast(t('Couldn’t remove it from history')),
            });
          }}
        >
          {t('Remove from history')}
        </MenuItem>
      )}

      <MenuSeparator />
      {showAlbum && (
        <MenuItem
          icon={<AlbumIcon size={17} />}
          description={track.album?.name ?? null}
          onSelect={() => go(() => albumPageFor(track.videoId, track.album, fallbackQuery))}
        >
          {t('Open album')}
        </MenuItem>
      )}
      {showArtist && (
        <MenuItem
          icon={<ArtistIcon size={17} />}
          description={artistNames || null}
          onSelect={() => go(() => artistPageFor(track.videoId, track.artists[0]!))}
        >
          {t('Open artist')}
        </MenuItem>
      )}
      <MenuItem icon={<InfoIcon size={17} />} onSelect={() => (onClose(), openSongInfo(track))}>
        {t('Song Info')}
      </MenuItem>

      {nowPlaying && (
        <>
          <MenuSeparator />
          <MenuItem
            icon={<SleepTimerIcon size={17} />}
            description={sleepEndsAt !== null ? t('On') : sleepAfterTrack ? t('After this song') : null}
            trailing={<ChevronRight size={14} />}
            onSelect={() => setView('sleep-timer')}
          >
            {t('Sleep timer')}
          </MenuItem>
          {automix && (
            <MenuItem icon={<AutomixIcon size={17} />} onSelect={() => (onClose(), useUi.getState().setAudioPipelineOpen(true))}>
              {t('Automix overview')}
            </MenuItem>
          )}
          <MenuItem icon={<CopyLogIcon size={17} />} onSelect={() => (onClose(), copyLog(track))}>
            {t('Copy log')}
          </MenuItem>
        </>
      )}
    </>
  );
}

/**
 * The ⋯ button for a track: `'now-playing'` (miniplayer & full-screen player)
 * or `'outside'` (track rows, cards, and search results), matching Android's
 * SongActionsMenu without "Remove from cache" or "Lyrics offset".
 */
export function TrackMenu({
  track,
  className,
  placement,
  variant = 'outside',
  source,
  onOpenChange,
}: {
  track: Track;
  className?: string;
  /** Where the menu opens from the button; the player's sit at the bottom of the window. */
  placement?: MenuPlacement;
  /** Now Playing (PlayerBar + FullScreenPlayer) vs Outside Playing Now (rows/cards/search). */
  variant?: TrackMenuVariant;
  /** Optional container context for playlist/history-specific actions. */
  source?: QueueSource | null;
  /** Told when the menu opens and closes; most mounts don't need to know. */
  onOpenChange?: (open: boolean) => void;
}) {
  const [anchor, setAnchor] = useState<HTMLElement | null>(null);
  const t = useT();
  const close = useCallback(() => setAnchor(null), []);
  useEffect(() => {
    onOpenChange?.(anchor !== null);
  }, [anchor, onOpenChange]);

  return (
    <>
      <button
        className={className}
        aria-label={t('More options for {name}', { name: track.title })}
        aria-haspopup="menu"
        aria-expanded={anchor !== null}
        data-open={anchor !== null || undefined}
        onClick={(event) => {
          event.stopPropagation();
          setAnchor(anchor ? null : event.currentTarget);
        }}
        onDoubleClick={(event) => event.stopPropagation()}
      >
        <MoreHorizontal size={18} strokeWidth={2} />
      </button>
      {anchor && (
        <Menu
          anchor={anchor}
          placement={placement}
          onClose={close}
          label={track.title}
          panelClassName="w-[252px]"
        >
          <TrackMenuItems track={track} variant={variant} source={source} onClose={close} />
        </Menu>
      )}
    </>
  );
}
