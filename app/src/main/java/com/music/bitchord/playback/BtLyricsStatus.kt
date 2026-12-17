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
 * 开关没开（Off）、这首歌没有同步歌词（NoLyrics）、歌词在推但蓝牙音频没连上
 * （ActiveNoBt——互联歌词卡仍有效，只差 AVRCP 标题替换）、全部生效中
 * （Active）。
 *
 * 进程内单例：PlaybackService 与设置页同进程，直接读静态 StateFlow 即可。
 * 服务销毁时 [reset]，避免设置页留下「生效中」的陈旧状态。
 */
sealed interface BtLyricsStatus {

    /** 蓝牙歌词开关关着。 */
    data object Off : BtLyricsStatus

    /** 开关开着，但当前歌曲没拿到同步歌词。 */
    data object NoLyrics : BtLyricsStatus

    /** 歌词行在推（互联歌词卡/会话 extras 已供数），但蓝牙音频未连接，
     *  AVRCP 标题替换暂不生效——连上车机/耳机蓝牙即自动恢复。 */
    data object ActiveNoBt : BtLyricsStatus

    /**
     * 正在把歌词行顶进 AVRCP 标题。[line] 是当前推送的那一行；[leadMs] 是
     * 当前的取行提前量——固定传播补偿基线加上后台节流的自动适配增量（见
     * PlaybackService.noteBtTickGap），退后台被系统拖慢时这个值会涨，回前台
     * 几秒内回落。[detectionMs] 是发布延迟的实测均值——理想发布拍与实际发布
     * 时刻的差，手机端可测的那半段延迟；它接近 0 说明手机侧没拖后腿，剩下的
     * 滞后都在蓝牙传播/车机渲染那半段。设置页把两者展示出来，自适应是在
     * 工作而不是猜。
     */
    data class Active(
        val line: String?,
        val leadMs: Long = 0,
        val detectionMs: Long = 0,
    ) : BtLyricsStatus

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
