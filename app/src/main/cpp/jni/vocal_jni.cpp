/*
 * Ported from Orchard (https://github.com/SFG5453/Orchard).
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

// JNI bridge to the vocal-separation front end.
//
// Unlike the mel front end this one is stereo and linear-frequency, because
// that is what open-unmix was trained on. The layout it produces is bin-major
// rather than frame-major specifically so it matches the model's tensor shape
// [1, 2, bins, frames] with no transpose on the Kotlin side.

#include <jni.h>

#include <vector>

#include "analyzer/vocal_spectrogram.h"

extern "C" {

// Takes the two channels as separate arrays rather than one interleaved one,
// mirroring the planar layout the front end wants and avoiding a deinterleave
// on either side of the boundary.
JNIEXPORT jfloatArray JNICALL
Java_com_music_bitchord_playback_smart_VocalSpectrogram_nativeCompute(
    JNIEnv* env,
    jclass /* clazz */,
    jfloatArray left,
    jfloatArray right,
    jdouble sample_rate) {
  if (left == nullptr || right == nullptr) return nullptr;
  const jsize left_count = env->GetArrayLength(left);
  const jsize right_count = env->GetArrayLength(right);

  std::vector<std::vector<float>> channels(2);
  channels[0].resize(static_cast<size_t>(left_count));
  channels[1].resize(static_cast<size_t>(right_count));
  if (left_count > 0) env->GetFloatArrayRegion(left, 0, left_count, channels[0].data());
  if (right_count > 0) env->GetFloatArrayRegion(right, 0, right_count, channels[1].data());

  const bitchord::smart::VocalSpectrogram spectrogram =
      bitchord::smart::ComputeVocalSpectrogram(channels, sample_rate);

  const jsize produced = static_cast<jsize>(spectrogram.values.size());
  jfloatArray result = env->NewFloatArray(produced);
  if (result == nullptr) return nullptr;
  if (produced > 0) {
    env->SetFloatArrayRegion(result, 0, produced, spectrogram.values.data());
  }
  return result;
}

// Complex STFT in the same [channel][bin][frame] layout, with re/im
// interleaved so a mask can be applied before iSTFT reconstruction.
JNIEXPORT jfloatArray JNICALL
Java_com_music_bitchord_playback_smart_VocalSpectrogram_nativeComputeComplex(
    JNIEnv* env,
    jclass /* clazz */,
    jfloatArray left,
    jfloatArray right,
    jdouble sample_rate) {
  if (left == nullptr || right == nullptr) return nullptr;
  const jsize left_count = env->GetArrayLength(left);
  const jsize right_count = env->GetArrayLength(right);
  std::vector<std::vector<float>> channels(2);
  channels[0].resize(static_cast<size_t>(left_count));
  channels[1].resize(static_cast<size_t>(right_count));
  if (left_count > 0) env->GetFloatArrayRegion(left, 0, left_count, channels[0].data());
  if (right_count > 0) env->GetFloatArrayRegion(right, 0, right_count, channels[1].data());

  const bitchord::smart::ComplexVocalSpectrogram spectrogram =
      bitchord::smart::ComputeComplexVocalSpectrogram(channels, sample_rate);
  const jsize produced = static_cast<jsize>(spectrogram.values.size());
  jfloatArray result = env->NewFloatArray(produced);
  if (result == nullptr) return nullptr;
  if (produced > 0) env->SetFloatArrayRegion(result, 0, produced, spectrogram.values.data());
  return result;
}

// Inverse STFT: returns planar stereo concatenated as [left..., right...].
JNIEXPORT jfloatArray JNICALL
Java_com_music_bitchord_playback_smart_VocalSpectrogram_nativeReconstruct(
    JNIEnv* env,
    jclass /* clazz */,
    jfloatArray complex_values,
    jint frames,
    jdouble sample_rate) {
  if (complex_values == nullptr || frames <= 0) return nullptr;
  const jsize count = env->GetArrayLength(complex_values);
  std::vector<float> values(static_cast<size_t>(count));
  if (count > 0) env->GetFloatArrayRegion(complex_values, 0, count, values.data());

  std::vector<std::vector<float>> out;
  if (!bitchord::smart::ReconstructFromComplexSpectrogram(
          values, static_cast<size_t>(frames), sample_rate, out)) {
    return nullptr;
  }
  const size_t per_channel = out.front().size();
  jfloatArray result = env->NewFloatArray(static_cast<jsize>(per_channel * 2));
  if (result == nullptr) return nullptr;
  if (per_channel > 0) {
    env->SetFloatArrayRegion(result, 0, static_cast<jsize>(per_channel), out[0].data());
    env->SetFloatArrayRegion(result, static_cast<jsize>(per_channel),
                             static_cast<jsize>(per_channel), out[1].data());
  }
  return result;
}

JNIEXPORT jint JNICALL
Java_com_music_bitchord_playback_smart_VocalSpectrogram_nativeBins(
    JNIEnv* /* env */, jclass /* clazz */) {
  return static_cast<jint>(bitchord::smart::kVocalSpectrogramBins);
}

JNIEXPORT jdouble JNICALL
Java_com_music_bitchord_playback_smart_VocalSpectrogram_nativeSampleRate(
    JNIEnv* /* env */, jclass /* clazz */) {
  return bitchord::smart::kVocalSpectrogramSampleRate;
}

JNIEXPORT jint JNICALL
Java_com_music_bitchord_playback_smart_VocalSpectrogram_nativeHop(
    JNIEnv* /* env */, jclass /* clazz */) {
  return static_cast<jint>(bitchord::smart::kVocalSpectrogramHop);
}

JNIEXPORT jint JNICALL
Java_com_music_bitchord_playback_smart_VocalSpectrogram_nativeFftSize(
    JNIEnv* /* env */, jclass /* clazz */) {
  return static_cast<jint>(bitchord::smart::kVocalSpectrogramFft);
}

}  // extern "C"
