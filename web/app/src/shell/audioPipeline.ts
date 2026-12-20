import { t } from '@/i18n';
import { qualityOf } from '@/shell/quality';
import type { AudioPipelineRuntime, NowPlaying } from '@/state/player';

export interface PipelineRow {
  label: string;
  value: string;
  accent?: 'good' | 'muted';
}

export type PipelineStageId = 'track' | 'decoder' | 'resampler' | 'dsp' | 'output';

export interface PipelineStage {
  id: PipelineStageId;
  title: string;
  rows: PipelineRow[];
}

export interface AudioPipelineModel {
  subtitle: string;
  stages: PipelineStage[];
}

export interface AudioPipelineInput {
  nowPlaying: Pick<NowPlaying, 'title' | 'stream' | 'format' | 'loudnessDb'> | null;
  upgrading: boolean;
  runtime: AudioPipelineRuntime;
  volume: number;
  muted: boolean;
  crossfadeSec: number;
  automix: boolean;
  automixBars: number;
  mixing: boolean;
  outputDeviceLabel: string | null;
  platform: string | null;
  isDesktop: boolean;
}

const LOSSLESS_CODECS = new Set(['FLAC', 'ALAC', 'WAV', 'PCM', 'AIFF', 'DSD', 'MLP', 'TRUEHD']);

export function formatSampleRate(hz: number | null | undefined): string {
  if (!hz || !Number.isFinite(hz) || hz <= 0) return '—';
  const khz = hz / 1000;
  return Number.isInteger(khz) ? `${khz}.0 kHz` : `${khz.toFixed(1)} kHz`;
}

export function formatChannels(channels: number | null | undefined): string {
  if (!channels || !Number.isFinite(channels) || channels <= 0) return '—';
  if (channels === 1) return t('Mono');
  if (channels === 2) return t('Stereo');
  return `${channels} ${t('(Surround)')}`;
}

function isLosslessCodec(codec: string | null | undefined, bitDepth: number | null | undefined): boolean {
  if (typeof bitDepth === 'number' && bitDepth > 0) return true;
  if (!codec) return false;
  return LOSSLESS_CODECS.has(codec.trim().toUpperCase());
}

function transportLabel(isDesktop: boolean, platform: string | null): string {
  if (!isDesktop) return t('Browser Audio');
  switch (platform) {
    case 'win32':
      return 'Electron · Windows';
    case 'darwin':
      return 'Electron · macOS';
    case 'linux':
      return 'Electron · Linux';
    default:
      return platform ? `Electron · ${platform}` : t('Electron Desktop');
  }
}

function qualitySubtitle(input: AudioPipelineInput): string {
  const { nowPlaying, upgrading } = input;
  const stream = nowPlaying?.stream ?? null;
  if (upgrading && !stream) return t('Upgrading quality…');
  if (!stream) return t('Playback signal path');

  const tier = qualityOf(stream, upgrading);
  const tierName =
    tier === 'upgrading'
      ? t('Upgrading quality')
      : tier === 'dolby'
        ? t('Dolby Atmos')
        : tier === 'hi-res'
          ? t('Hi-Res Lossless')
          : tier === 'lossless'
            ? t('Lossless')
            : tier === 'high'
              ? t('High quality')
              : (stream.codec ?? t('Audio'));

  const details: string[] = [];
  if (stream.bitDepth) details.push(t('{n}-bit', { n: stream.bitDepth }));
  else if (stream.codec && tierName !== stream.codec) details.push(stream.codec);
  if (stream.sampleRateHz) details.push(formatSampleRate(stream.sampleRateHz));

  return details.length > 0 ? `${tierName} · ${details.join(' · ')}` : tierName;
}

function bitExactVerdict(input: AudioPipelineInput): string {
  const { nowPlaying, runtime, volume, muted, mixing } = input;
  const stream = nowPlaying?.stream ?? null;
  if (!stream) return '—';
  if (!isLosslessCodec(stream.codec, stream.bitDepth)) {
    return t('No — lossy compressed source');
  }
  if (muted) return t('No — output muted');
  const volumePct = Math.round(Math.min(1, Math.max(0, volume)) * 100);
  if (volumePct < 100) return t('No — digital volume ({pct}%)', { pct: volumePct });
  if (mixing || runtime.deckGain < 0.999) return t('No — active mix gain');
  if (runtime.playbackRate != null && Math.abs(runtime.playbackRate - 1) > 0.001) {
    return t('No — phase-lock rate nudge');
  }
  if (
    runtime.outputSampleRateHz != null &&
    stream.sampleRateHz != null &&
    runtime.outputSampleRateHz !== stream.sampleRateHz
  ) {
    return t('No — resampled ({from} → {to})', {
      from: formatSampleRate(stream.sampleRateHz),
      to: formatSampleRate(runtime.outputSampleRateHz),
    });
  }
  return runtime.webAudioActive ? t('No — Chromium Float32 OS mixer') : t('No — shared OS audio mixer');
}

export function buildAudioPipeline(input: AudioPipelineInput): AudioPipelineModel {
  const { nowPlaying, runtime, volume, muted, crossfadeSec, automix, automixBars, mixing } = input;
  const stream = nowPlaying?.stream ?? null;
  const lossless = isLosslessCodec(stream?.codec, stream?.bitDepth);

  const sourceValue = !stream
    ? '—'
    : stream.mode === 'addon'
      ? stream.client
      : `YouTube (${stream.client})`;

  const formatValue = !stream
    ? '—'
    : stream.codec && stream.itag
      ? `${stream.codec} (itag ${stream.itag})`
      : (stream.codec ?? nowPlaying?.format ?? '—');

  const bitDepthValue = lossless && stream?.bitDepth ? t('{n}-bit', { n: stream.bitDepth }) : '—';
  const sampleRateValue = formatSampleRate(stream?.sampleRateHz);
  const bitrateValue = stream?.bitrateKbps ? `${stream.bitrateKbps} kbps` : '—';
  const pcmRateValue =
    stream?.sampleRateHz && stream?.bitDepth && stream?.channels
      ? `${Math.round((stream.sampleRateHz * stream.bitDepth * stream.channels) / 1000)} kbps`
      : '—';
  const channelsValue = formatChannels(stream?.channels);

  const decoderValue = !stream
    ? '—'
    : stream.mode === 'SABR'
      ? 'Shaka SABR / Chromium'
      : stream.mode === 'direct'
        ? 'Shaka DASH / Chromium'
        : 'Chromium Media Engine';
  const decoderOutValue = !stream ? '—' : runtime.webAudioActive ? 'Float32 PCM' : 'System PCM';

  const inRate = formatSampleRate(stream?.sampleRateHz);
  const outRate = runtime.outputSampleRateHz
    ? formatSampleRate(runtime.outputSampleRateHz)
      : stream
        ? t('System default rate')
        : '—';
  const ioRateValue = !stream ? '—' : `${inRate} → ${outRate}`;
  const bothRatesKnown = Boolean(stream?.sampleRateHz && runtime.outputSampleRateHz);
  const ratesMatch = bothRatesKnown && stream!.sampleRateHz === runtime.outputSampleRateHz;
  const resamplerType = !stream
    ? '—'
    : !runtime.webAudioActive
      ? t('OS Audio Mixer')
      : ratesMatch
        ? t('None (Passthrough)')
        : 'Web Audio SRC';
  const resamplerQuality = !stream || !bothRatesKnown ? '—' : ratesMatch ? t('Passthrough') : t('Resampled');

  const dspFormat = !stream ? '—' : runtime.webAudioActive ? 'Float32 PCM' : t('System Mixer');
  const loudnessValue =
    nowPlaying?.loudnessDb != null
      ? t('{db} dB (source)', { db: `${nowPlaying.loudnessDb >= 0 ? '+' : ''}${nowPlaying.loudnessDb.toFixed(1)}` })
      : t('Flat');
  const blendValue = mixing
    ? t('AutoMix Loop Mix')
    : runtime.deckGain < 0.999
      ? t('Crossfade Active')
      : automix
        ? t('AutoMix ({bars} bars)', { bars: automixBars })
        : crossfadeSec > 0
          ? t('Crossfade ({sec}s)', { sec: crossfadeSec })
          : t('Bypassed');
  const gainValue = muted ? t('Muted (0%)') : `${Math.round(Math.min(1, Math.max(0, volume)) * 100)}%`;
  const latencyTotalMs =
    runtime.outputLatencyMs != null || runtime.baseLatencyMs != null
      ? (runtime.outputLatencyMs ?? 0) + (runtime.baseLatencyMs ?? 0)
      : null;
  const latencyValue =
    latencyTotalMs != null
      ? `${latencyTotalMs} ms`
      : runtime.bufferedAheadSec != null
        ? t('{sec}s buffered', { sec: runtime.bufferedAheadSec.toFixed(1) })
        : '—';
  const outputApi = runtime.webAudioActive ? 'Web Audio API' : 'HTMLAudioElement';

  const outputRateParts = [
    runtime.outputSampleRateHz ? formatSampleRate(runtime.outputSampleRateHz) : null,
    stream?.channels ? formatChannels(stream.channels) : null,
  ].filter(Boolean);

  return {
    subtitle: qualitySubtitle(input),
    stages: [
      {
        id: 'track',
        title: t('Track Info'),
        rows: [
          { label: t('Source'), value: sourceValue },
          { label: t('Format'), value: formatValue },
          { label: t('Bit depth'), value: bitDepthValue },
          { label: t('Sample rate'), value: sampleRateValue },
          { label: t('Bitrate'), value: bitrateValue },
          { label: t('PCM rate'), value: pcmRateValue },
          { label: t('Channels'), value: channelsValue },
        ],
      },
      {
        id: 'decoder',
        title: t('Decoder'),
        rows: [
          { label: t('Decoder'), value: decoderValue },
          { label: t('Output'), value: decoderOutValue },
        ],
      },
      {
        id: 'resampler',
        title: t('Resampler'),
        rows: [
          { label: t('I / O rate'), value: ioRateValue },
          { label: t('Type'), value: resamplerType },
          { label: t('Resampler quality'), value: resamplerQuality, accent: ratesMatch ? 'good' : undefined },
        ],
      },
      {
        id: 'dsp',
        title: t('DSP & Mixer'),
        rows: [
          { label: t('Format'), value: dspFormat },
          { label: t('Sample rate'), value: runtime.outputSampleRateHz ? formatSampleRate(runtime.outputSampleRateHz) : '—' },
          { label: t('Loudness'), value: loudnessValue },
          { label: t('Blend / FX'), value: blendValue },
          { label: t('Output gain'), value: gainValue },
          { label: t('Latency'), value: latencyValue },
          { label: t('Output API'), value: outputApi },
          { label: t('Bit-exact'), value: bitExactVerdict(input), accent: 'muted' },
        ],
      },
      {
        id: 'output',
        title: t('Output Device'),
        rows: [
          { label: t('Device'), value: input.outputDeviceLabel || t('System Default') },
          { label: t('Transport'), value: transportLabel(input.isDesktop, input.platform) },
          { label: t('Mixer out'), value: outputRateParts.length > 0 ? outputRateParts.join(' · ') : t('System Default') },
        ],
      },
    ],
  };
}

/** Smooth cosine stage glow matching Android's AudioPipelineDialog pulse activation. */
export function calculateStageActivation(
  nodeCenterY: number,
  firstCenterY: number,
  lastCenterY: number,
  progress: number,
  pulseAlpha: number,
): number {
  if (pulseAlpha <= 0 || lastCenterY <= firstCenterY) return 0;
  let headY = -1;
  let strength = 0;
  if (progress <= 0.85) {
    const s = progress / 0.85;
    headY = firstCenterY + (lastCenterY - firstCenterY) * s;
    strength = 1;
  } else if (progress <= 0.95) {
    headY = lastCenterY;
    strength = 1 - (progress - 0.85) / 0.1;
  }
  if (headY < 0 || strength <= 0) return 0;

  const interactionRadius = 24;
  const dist = Math.abs(nodeCenterY - headY);
  const p = Math.max(0, Math.min(1, 1 - dist / interactionRadius));
  const bell = 0.5 - 0.5 * Math.cos(p * Math.PI);
  return bell * pulseAlpha * strength;
}
