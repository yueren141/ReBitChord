import { useEffect, useReducer, useState } from 'react';
import { useUpgrades } from '@/addons/upgrade';
import { t, useT } from '@/i18n';
import { useParty } from '@/party/listenTogether';
import type { AutoDJSnapshot } from '@/playback/automix';
import type { analyzer as Analyzer } from '@/playback/automix/analysis/analyzer';
import type { NowPlaying } from '@/state/player';
import { usePlayer } from '@/state/player';

/**
 * Stats for nerds, under the artist in the full-screen player (the phone's
 * SleeveNerdStats): the stream as it plays, and under it, dimmer, what
 * Automix is doing. Nothing at all while the setting is off.
 */
export function NerdStats() {
  const t = useT();
  const show = usePlayer((s) => s.showNerdStats);
  const nowPlaying = usePlayer((s) => s.nowPlaying);
  const automix = usePlayer((s) => s.automix);
  const upgrading = useUpgrades((s) => !!nowPlaying && s.upgrading.includes(nowPlaying.videoId));
  if (!show || !nowPlaying) return null;
  const stream = describeStream(nowPlaying);
  return (
    // The phone's shadow: free on the dark mesh, and what keeps it legible over a bright music video.
    <div className="mt-1 flex min-w-0 flex-col gap-px type-[500_11px/14px] tabular-nums [text-shadow:0_1px_4px_rgb(0_0_0/0.55)]">
      <span className="truncate text-secondary">
        {stream ?? t('Measuring the stream…')}
        {/* The phone's "Upgrading Quality": a second look is running on the addons. */}
        {upgrading && ` · ${t('Upgrading quality')}…`}
      </span>
      {automix && <AutomixLine videoId={nowPlaying.videoId} />}
    </div>
  );
}

/** "Opus · 48 kHz · 141 kbps · Stereo · itag 251 · VISIONOS direct", as much as is known. */
export function describeStream(np: NowPlaying): string | null {
  const s = np.stream;
  if (!s) return null;
  const parts = [
    s.codec,
    s.bitDepth ? t('{n}-bit', { n: s.bitDepth }) : null,
    s.sampleRateHz ? `${+(s.sampleRateHz / 1000).toFixed(1)} kHz` : null,
    s.bitrateKbps ? `${s.bitrateKbps} kbps` : null,
    s.channels ? ({ 1: t('Mono'), 2: t('Stereo') } as Record<number, string>)[s.channels] ?? t('{n} channels', { n: s.channels }) : null,
    s.itag ? `itag ${s.itag}` : null,
    // An addon by name ("Unified addon"); YouTube by client and mode ("VISIONOS direct").
    s.mode === 'addon' ? `${s.client} ${t('addon')}` : `${s.client} ${s.mode}`,
  ];
  return parts.filter(Boolean).join(' · ');
}

/** Automix's line: both songs' analysis while it waits, the blend once one is planned. Both sides always named. */
function AutomixLine({ videoId }: { videoId: string }) {
  const t = useT();
  const state = usePlayer((s) => s.automixState);
  const nextInQueue = usePlayer((s) => s.queue[s.index + 1]?.track.videoId ?? null);
  const inParty = useParty((s) => !!s.code);
  const analyzer = useAnalyzer();

  let text: string;
  if (inParty) text = t('Automix: stopped in Listen Together');
  else if (state?.state === 'scheduled' && state.plan) text = describeBlend(state);
  else if (state?.loop) text = t('Automix · loop mix ready · {plan}', { plan: describeLoop(state) });
  else {
    // This song is read where it will be mixed out (its ending's grid), the next where it comes in (its opening's).
    const label = (id: string | null, outgoing: boolean) => {
      if (!id || !analyzer) return t('waiting');
      const a = analyzer.get(id);
      if (a) {
        const g = outgoing && a.tailGrid !== undefined ? a.tailGrid : a.bpm ? { bpm: a.bpm, gridConfidence: a.gridConfidence } : null;
        const key = a.camelot ? ` ${a.camelot.num}${a.camelot.letter}` : '';
        const video = a.musicVideo ? t(', music video: no loop') : '';
        if (!g) return t('analysed (no beat{key}{video})', { key, video });
        const grid = g.gridConfidence >= 0.2 ? t('grid {confidence}', { confidence: g.gridConfidence.toFixed(2) }) : t('weak grid {confidence}', { confidence: g.gridConfidence.toFixed(2) });
        return t('analysed ({bpm} BPM{key}, {grid}{video})', { bpm: Math.round(g.bpm), key, grid, video });
      }
      const status = analyzer.statusOf(id);
      return status === 'analyzing' ? t('analysing…') : status === 'error' ? t('failed') : t('waiting');
    };
    const next = state?.nextKey ?? nextInQueue;
    text = t('Automix · this song: {this} · next: {next}', { this: label(videoId, true), next: next ? label(next, false) : t('none') });
  }
  // Dimmer than the stream line: that one describes the audio, this one the app.
  return <span className="truncate text-tertiary">{text}</span>;
}

/** "out 4-bar loop, clear by lyrics · in 2-bar, clear by mask · 111 → 85 BPM over 11 bars". */
function describeLoop(state: AutoDJSnapshot): string {
  const l = state.loop!;
  const from = Math.round(l.out.bpm);
  const to = Math.round(l.in.bpm / l.fold);
  const tempo = from === to ? `${from} BPM` : t('{from} → {to} BPM over {bars} bars', { from, to, bars: l.rampBars });
  const fold = l.fold === 1 ? '' : l.fold > 1 ? t(' (next in double time)') : t(' (next in half time)');
  const checkedBy = { lyrics: t('lyrics'), mask: t('the vocal mask') } as Record<string, string>;
  const side = (p: typeof l.out) => t('{bars}-bar, clear by {by}', { bars: p.bars, by: checkedBy[p.checkedBy] ?? p.checkedBy });
  return t('out {out} · in {in} · {tempo}{fold}', { out: side(l.out), in: side(l.in), tempo, fold });
}

function describeBlend(state: AutoDJSnapshot): string {
  const plan = state.plan!;
  const when = state.startsInSec !== null && state.startsInSec > 0 ? t('in {n} s', { n: Math.ceil(state.startsInSec) }) : t('now');
  if (plan.style === 'loop' && state.loop) {
    return t('Automix · {phase} · {plan}', {
      phase: state.startsInSec !== null && state.startsInSec > 0 ? t('loop mix {when}', { when }) : t('looping'),
      plan: describeLoop(state),
    });
  }
  if (plan.style === 'crossfade')
    return t('Automix · crossfading {when} · {sec} s · {reason}', {
      when,
      sec: Math.round(plan.durationSec),
      reason: plan.reason ?? t('no beat match'),
    });
  const bars = state.beatSec ? Math.round(plan.durationSec / (4 * state.beatSec)) : null;
  if (plan.style === 'filter')
    return t('Automix · filter mix {when} · {length} · {reason}', {
      when,
      length: bars ? t('{bars} bars', { bars }) : t('{sec} s', { sec: plan.durationSec.toFixed(1) }),
      reason: plan.reason ?? t('no beat match'),
    });
  const stretch = Math.abs(plan.rate - 1) < 0.0005 ? t('same tempo') : t('next at {rate}×', { rate: plan.rate.toFixed(3) });
  return t('Automix · mixing {when} · {length} · {stretch}', {
    when,
    length: bars ? t('{bars} bars', { bars }) : t('{sec} s', { sec: plan.durationSec.toFixed(1) }),
    stretch,
  });
}

/** The analysis queue, once the Automix code is loaded; re-renders as its statuses change. */
function useAnalyzer(): typeof Analyzer | null {
  const [instance, setInstance] = useState<typeof Analyzer | null>(null);
  const [, bump] = useReducer((n: number) => n + 1, 0);
  useEffect(() => {
    let unsubscribe: (() => void) | undefined;
    let live = true;
    void import('@/playback/automix/analysis/analyzer').then(({ analyzer }) => {
      if (!live) return;
      setInstance(analyzer);
      unsubscribe = analyzer.subscribe(bump);
    });
    return () => {
      live = false;
      unsubscribe?.();
    };
  }, []);
  return instance;
}

/**
 * The stretch of the seek bar the next Automix blend covers (the phone's
 * transitionWindow): brighter than the unplayed track, under the played
 * fill, feathered at both ends because a blend has no hard edge in time.
 * Once the blend runs it steps aside for the fill's own beat pulse
 * (useScrubber). Place it inside the bar's track, before the fill.
 */
export function MixWindowHighlight() {
  const mix = usePlayer((s) => s.automixState?.window ?? null);
  const startsIn = usePlayer((s) => s.automixState?.startsInSec ?? null);
  const videoId = usePlayer((s) => s.nowPlaying?.videoId);
  const duration = usePlayer((s) => s.nowPlaying?.durationSec ?? 0);
  const automix = usePlayer((s) => s.automix);
  // The last window stays drawn while it fades out.
  const [shown, setShown] = useState(mix);
  useEffect(() => {
    if (mix) setShown(mix);
  }, [mix]);
  const visible = automix && !!mix && mix.videoId === videoId && duration > 0;
  const w = shown;
  if (!w || duration <= 0) return null;
  const left = Math.max(0, Math.min(1, w.startSec / duration));
  const right = Math.max(left, Math.min(1, w.endSec / duration));
  // once the blend runs, the bar's own fill covers it and breathes on the beat (useScrubber)
  const blending = startsIn !== null && startsIn <= 0;
  return (
    <div
      className="pointer-events-none absolute inset-y-0 transition-opacity duration-500"
      style={{ left: `${left * 100}%`, width: `${(right - left) * 100}%`, opacity: visible && !blending ? 1 : 0 }}
      aria-hidden="true"
    >
      <div
        className="size-full bg-tertiary"
        style={{
          maskImage: 'linear-gradient(to right, transparent, #000 30%, #000 70%, transparent)',
        }}
      />
    </div>
  );
}
