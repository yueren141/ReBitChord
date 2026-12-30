/*
 * Ported from Orchard (https://github.com/SFG5453/Orchard), whose native STFT
 * front end this file is adapted from almost unchanged.
 *
 * Copyright (C) 2026 SFG545 (original Orchard implementation)
 * Copyright (C) 2026 Kushagra Singh (BitChord adaptation)
 *
 * Orchard's original source is licensed under the GNU Affero General Public
 * License, version 3 or later. Per AGPLv3 section 13, this file is combined
 * here into BitChord -- a work licensed under the GNU General Public
 * License, version 3 or later -- and remains itself governed by the AGPLv3
 * as part of that combination.
 *
 * This program is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU Affero
 * General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */

#include "vocal_spectrogram.h"

#include <algorithm>
#include <cmath>
#include <complex>
#include <vector>

namespace bitchord::smart {
namespace {

constexpr double kPi = 3.14159265358979323846;

// Unnormalized in-place radix-2 FFT. kVocalSpectrogramFft is a power of two,
// so no generic padding is performed. Private to this file, matching the
// existing convention (tempo_analysis.cpp and mel_spectrogram.cpp each carry
// their own copy rather than sharing one across translation units).
void Fft(std::vector<std::complex<double>>& values, bool inverse = false) {
  const size_t size = values.size();
  for (size_t index = 1, swapped = 0; index < size; ++index) {
    size_t bit = size >> 1;
    for (; swapped & bit; bit >>= 1) swapped ^= bit;
    swapped ^= bit;
    if (index < swapped) std::swap(values[index], values[swapped]);
  }
  for (size_t length = 2; length <= size; length <<= 1) {
    const double angle = (inverse ? 2.0 : -2.0) * kPi / static_cast<double>(length);
    const std::complex<double> root = std::polar(1.0, angle);
    for (size_t start = 0; start < size; start += length) {
      std::complex<double> weight(1, 0);
      for (size_t offset = 0; offset < length / 2; ++offset) {
        const auto even = values[start + offset];
        const auto odd = values[start + offset + length / 2] * weight;
        values[start + offset] = even + odd;
        values[start + offset + length / 2] = even - odd;
        weight *= root;
      }
    }
  }
}

// Periodic Hann, matching torch.hann_window(periodic=True) -- the divisor is
// the window length, not length - 1. transforms.py's TorchSTFT uses this via
// `nn.Parameter(torch.hann_window(n_fft))`.
std::vector<double> HannWindow(size_t size) {
  std::vector<double> window(size);
  for (size_t index = 0; index < size; ++index) {
    window[index] = 0.5 - 0.5 * std::cos(2.0 * kPi * static_cast<double>(index) / size);
  }
  return window;
}

// torch.stft(center=True, pad_mode="reflect") centres frame f on sample
// f * hop, matching the mel front end's identical padding.
bool ReflectPad(const std::vector<std::vector<float>>& channels,
                std::vector<std::vector<float>>& padded) {
  if (channels.size() != kVocalSpectrogramChannels) return false;
  const size_t input_length = channels.front().size();
  if (channels[1].size() != input_length) return false;
  const size_t pad = kVocalSpectrogramFft / 2;
  if (input_length <= pad + 1) return false;
  padded.resize(kVocalSpectrogramChannels);
  for (size_t channel = 0; channel < kVocalSpectrogramChannels; ++channel) {
    auto& out = padded[channel];
    const auto& in = channels[channel];
    out.reserve(input_length + 2 * pad);
    for (size_t index = pad; index >= 1; --index) out.push_back(in[index]);
    out.insert(out.end(), in.begin(), in.end());
    for (size_t index = 1; index <= pad; ++index) out.push_back(in[input_length - 1 - index]);
  }
  return padded.front().size() >= kVocalSpectrogramFft;
}

size_t FrameCount(size_t padded_length) {
  return (padded_length - kVocalSpectrogramFft) / kVocalSpectrogramHop + 1;
}

// Sum of squared Hann windows over the overlapping frames that cover one
// interior sample (torch.istft's envelope normalization). With periodic Hann
// and a quarter FFT hop this is constant across the whole interior: 1.5.
// Sampling every hop across the full window covers the same four frame
// offsets (0, hop, 2*hop, 3*hop) without indexing past the window's end.
double WindowEnvelope(const std::vector<double>& window) {
  double sum = 0.0;
  for (size_t index = 0; index < window.size(); index += kVocalSpectrogramHop) {
    sum += window[index] * window[index];
  }
  return sum > 0.0 ? sum : 1.0;
}

}  // namespace

ComplexVocalSpectrogram ComputeComplexVocalSpectrogram(
  const std::vector<std::vector<float>>& channels,
  double sample_rate
) {
  ComplexVocalSpectrogram result;
  if (std::abs(sample_rate - kVocalSpectrogramSampleRate) > 1.0) return result;
  std::vector<std::vector<float>> padded;
  if (!ReflectPad(channels, padded)) return result;

  const auto window = HannWindow(kVocalSpectrogramFft);
  const size_t frames = FrameCount(padded.front().size());
  const size_t cells = kVocalSpectrogramChannels * kVocalSpectrogramBins * frames;
  result.frames = frames;
  result.values.assign(cells * 2, 0.0f);

  std::vector<std::complex<double>> spectrum(kVocalSpectrogramFft);
  for (size_t channel = 0; channel < kVocalSpectrogramChannels; ++channel) {
    const auto& source = padded[channel];
    for (size_t frame = 0; frame < frames; ++frame) {
      const size_t start = frame * kVocalSpectrogramHop;
      for (size_t index = 0; index < kVocalSpectrogramFft; ++index) {
        spectrum[index] = std::complex<double>(source[start + index] * window[index], 0.0);
      }
      Fft(spectrum);

      // torch.stft is called with normalized=False: the raw DFT magnitude,
      // with no additional 1/sqrt(win_length) scaling. That is the one
      // difference from the Beat This mel front end's `normalized=True`
      // convention, and getting it backwards would feed the model a
      // spectrogram scaled by sqrt(4096) ~= 64x too loud.
      //
      // Written bin-major (stride `frames` apart) rather than contiguously,
      // to land directly in the [channel][bin][frame] layout the ONNX tensor
      // needs; the FFT still produces one whole frame's bins at a time, only
      // where each one is stored differs.
      const size_t channel_base = channel * kVocalSpectrogramBins * frames;
      for (size_t bin = 0; bin < kVocalSpectrogramBins; ++bin) {
        const size_t out = (channel_base + bin * frames + frame) * 2;
        result.values[out] = static_cast<float>(spectrum[bin].real());
        result.values[out + 1] = static_cast<float>(spectrum[bin].imag());
      }
    }
  }
  return result;
}

VocalSpectrogram ComputeVocalSpectrogram(
  const std::vector<std::vector<float>>& channels,
  double sample_rate
) {
  const ComplexVocalSpectrogram complex = ComputeComplexVocalSpectrogram(channels, sample_rate);
  VocalSpectrogram result;
  result.frames = complex.frames;
  result.values.resize(complex.values.size() / 2);
  for (size_t i = 0; i < result.values.size(); ++i) {
    const double re = complex.values[i * 2];
    const double im = complex.values[i * 2 + 1];
    result.values[i] = static_cast<float>(std::sqrt(re * re + im * im));
  }
  return result;
}

bool ReconstructFromComplexSpectrogram(
  const std::vector<float>& complex_values,
  size_t frames,
  double sample_rate,
  std::vector<std::vector<float>>& out_channels
) {
  if (std::abs(sample_rate - kVocalSpectrogramSampleRate) > 1.0 || frames == 0) return false;
  const size_t cells = kVocalSpectrogramChannels * kVocalSpectrogramBins * frames;
  if (complex_values.size() != cells * 2) return false;

  const size_t padded_length = (frames - 1) * kVocalSpectrogramHop + kVocalSpectrogramFft;
  const size_t pad = kVocalSpectrogramFft / 2;
  if (padded_length <= 2 * pad) return false;
  const size_t input_length = padded_length - 2 * pad;

  const auto window = HannWindow(kVocalSpectrogramFft);
  const double envelope = WindowEnvelope(window);

  out_channels.assign(kVocalSpectrogramChannels, std::vector<float>(input_length, 0.0f));
  std::vector<std::complex<double>> spectrum(kVocalSpectrogramFft);
  std::vector<double> accumulated(padded_length, 0.0);

  for (size_t channel = 0; channel < kVocalSpectrogramChannels; ++channel) {
    std::fill(accumulated.begin(), accumulated.end(), 0.0);
    const size_t channel_base = channel * kVocalSpectrogramBins * frames;
    for (size_t frame = 0; frame < frames; ++frame) {
      for (size_t bin = 0; bin < kVocalSpectrogramBins; ++bin) {
        const size_t in = (channel_base + bin * frames + frame) * 2;
        const std::complex<double> value(complex_values[in], complex_values[in + 1]);
        spectrum[bin] = value;
        // Hermitian completion for a real time-domain signal.
        if (bin > 0 && bin < kVocalSpectrogramFft / 2) {
          spectrum[kVocalSpectrogramFft - bin] = std::conj(value);
        }
      }
      Fft(spectrum, /*inverse=*/true);
      const double scale = 1.0 / static_cast<double>(kVocalSpectrogramFft);
      const size_t start = frame * kVocalSpectrogramHop;
      for (size_t index = 0; index < kVocalSpectrogramFft; ++index) {
        accumulated[start + index] += spectrum[index].real() * scale * window[index];
      }
    }
    auto& out = out_channels[channel];
    for (size_t index = 0; index < input_length; ++index) {
      out[index] = static_cast<float>(accumulated[pad + index] / envelope);
    }
  }
  return true;
}

}  // namespace bitchord::smart
