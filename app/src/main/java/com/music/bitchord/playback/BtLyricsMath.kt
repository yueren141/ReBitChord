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

/**
 * [REBITCHORD-PATCH] 蓝牙歌词提前量链路的纯计算部分，从 PlaybackService 抽出
 * 以便不依赖 Android 框架直接单测。只做量纲换算与钳制，不持状态。
 *
 * 两条时间轴的约定是这里全部存在的理由：
 *
 *  - **墙钟毫秒**（wall clock）：蓝牙传播与车机渲染的滞后、tick 被系统节流的
 *    迟到量、用户校准偏移，都按真实秒数发生；
 *  - **媒体毫秒**（media time）：歌词行的时间戳、播放进度，按曲目内位置计。
 *
 * 正常倍速（1x）下两条轴步调一致，混用无恙；倍速播放时媒体轴以 [speed] 倍速
 * 滑过——墙钟里过了一秒，媒体时间走过了 speed 秒。提前量的三个环节于是各有
 * 各的换算方向：取行进度要**乘**（墙钟提前量换成媒体提前量），发布延迟观测与
 * 换行节拍要**除**（媒体差折回墙钟）。
 */
object BtLyricsMath {

    /**
     * 倍速会被故意调到接近 0 吗——不会，但播放器 API 允许，防一手除零。
     * 低于此值按常速处理，宁可歌词不补偿也不抛异常。
     */
    const val MIN_EFFECTIVE_SPEED = 0.05f

    /** 低于有效下限的倍速一律按常速算，与 [divideWall] 的取舍一致。 */
    private fun effectiveSpeed(speed: Float): Float =
        if (speed >= MIN_EFFECTIVE_SPEED) speed else 1f

    /**
     * 取行进度（媒体毫秒）：进度加上「墙钟提前量 × 倍速」的媒体提前量。
     *
     * 推导：手机在墙钟 t 播到媒体位置 [positionMs]，车机要到墙钟 t+D 才渲染
     * 出手机此刻发出的行（D 是墙钟提前量 [leadWallMs]）；那时手机已播到
     * positionMs + D×speed。要让车机亮出的行恰好是它屏幕上正在唱的那行，
     * 手机此刻就该取「媒体时间越过了 positionMs + D×speed」的行。
     */
    fun aheadMediaMs(positionMs: Long, leadWallMs: Long, speed: Float): Long =
        positionMs + (leadWallMs * effectiveSpeed(speed)).toLong()

    /**
     * 发布延迟观测（墙钟毫秒）：一行理想发布拍与实际发布之间的差，取行时以
     * 媒体毫秒量到（进度越过了理想取行点多少媒体毫秒），除以倍速折回墙钟，
     * 才能与 [com.music.bitchord.playback.PlaybackService.noteBtTickGap] 的
     * tick 迟到 EMA 同量纲累计。
     */
    fun detectionWallMs(observedMediaMs: Long, speed: Float): Long =
        divideWall(observedMediaMs, speed)

    /**
     * 距下一拍的醒来时长（墙钟毫秒）：[mediaDeltaMs] 是「现在到下一个该醒来
     * 的事件」之间的媒体毫秒差，除以倍速折成墙钟后夹进 [minMs]..[maxMs]。
     * 倍速越大，同样的媒体间隔越快走完，醒得就要越勤。
     */
    fun beatDelayWallMs(mediaDeltaMs: Long, speed: Float, minMs: Long, maxMs: Long): Long =
        divideWall(mediaDeltaMs, speed).coerceIn(minMs, maxMs)

    /**
     * 总提前量（墙钟毫秒）：分档传播基线 + 用户校准偏移 + tick 迟到平滑值，
     * 夹进 0..[maxMs]。用户偏移可为负（车机歌词偏早时收回提前量），但总量
     * 不为负——提前量为负没有语义，钳到 0 等于关闭补偿。
     */
    fun leadWallMs(baseMs: Long, userOffsetMs: Long, lagEmaMs: Double, maxMs: Long): Long =
        (baseMs + userOffsetMs + lagEmaMs)
            .toLong()
            .coerceIn(0L, maxMs)

    private fun divideWall(mediaMs: Long, speed: Float): Long =
        if (speed >= MIN_EFFECTIVE_SPEED) (mediaMs / speed).toLong() else mediaMs
}
