/*
 * Copyright (C) 2026 BitChord Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 */

package com.music.bitchord.playback

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * [REBITCHORD-PATCH] 蓝牙歌词的实时诊断状态。PlaybackService 在歌词 tick 里
 * 写入，设置页的蓝牙歌词行下面据此显示一句话，让用户不用猜手机端卡在哪一步：
 * 开关没开（Off）、蓝牙音频没连上（NoBluetooth）、这首歌没有同步歌词
 * （NoLyrics）、还是已经把歌词行顶进了 AVRCP 标题（Active）。
 *
 * 进程内单例：PlaybackService 与设置页同进程，直接读静态 StateFlow 即可。
 * 服务销毁时 [reset]，避免设置页留下「生效中」的陈旧状态。
 */
sealed interface BtLyricsStatus {

    /** 蓝牙歌词开关关着。 */
    data object Off : BtLyricsStatus

    /** 开关开着，但手机当前没有蓝牙音频输出连接。 */
    data object NoBluetooth : BtLyricsStatus

    /** 开关开着、蓝牙已连，但当前歌曲没拿到同步歌词。 */
    data object NoLyrics : BtLyricsStatus

    /** 正在把歌词行顶进 AVRCP 标题。[line] 是当前推送的那一行。 */
    data class Active(val line: String?) : BtLyricsStatus

    companion object {
        private val _state = MutableStateFlow<BtLyricsStatus>(Off)

        val state: StateFlow<BtLyricsStatus> = _state.asStateFlow()

        fun update(value: BtLyricsStatus) {
            _state.value = value
        }

        fun reset() {
            _state.value = Off
        }
    }
}
