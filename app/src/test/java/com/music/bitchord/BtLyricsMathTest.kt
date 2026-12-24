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

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [REBITCHORD-PATCH] 蓝牙歌词提前量链路的量纲换算。墙钟毫秒（传播滞后、
 * tick 迟到、用户偏移）与媒体毫秒（歌词时间戳、播放进度）只差一个倍速
 * 因子——1x 时两者数值相等，任何倍速下混用都会让歌词错位。
 */
class BtLyricsMathTest {

    @Test
    fun `at 1x the ahead equals position plus the wall lead`() {
        assertEquals(12_000L, BtLyricsMath.aheadMediaMs(positionMs = 10_000, leadWallMs = 2_000, speed = 1f))
    }

    @Test
    fun `at 2x the same wall lag is twice as much media time`() {
        // 墙钟里 7s 的传播滞后，2x 下媒体轴已走过 14s——取行要按 14s 提前。
        assertEquals(24_000L, BtLyricsMath.aheadMediaMs(positionMs = 10_000, leadWallMs = 7_000, speed = 2f))
    }

    @Test
    fun `at half speed the media lead shrinks`() {
        assertEquals(13_500L, BtLyricsMath.aheadMediaMs(positionMs = 10_000, leadWallMs = 7_000, speed = 0.5f))
    }

    @Test
    fun `an absurd speed is treated as normal speed instead of dividing by zero`() {
        assertEquals(12_000L, BtLyricsMath.aheadMediaMs(positionMs = 10_000, leadWallMs = 2_000, speed = 0f))
    }

    @Test
    fun `detection lag folds back to wall time by the speed`() {
        // 2x 下量到 6s 的媒体差，墙钟只过了 3s——观测不折算会把 EMA 抬高一倍。
        assertEquals(3_000L, BtLyricsMath.detectionWallMs(observedMediaMs = 6_000, speed = 2f))
        assertEquals(6_000L, BtLyricsMath.detectionWallMs(observedMediaMs = 6_000, speed = 1f))
        assertEquals(12_000L, BtLyricsMath.detectionWallMs(observedMediaMs = 6_000, speed = 0.5f))
    }

    @Test
    fun `beat delay divides the media delta by the speed`() {
        // 下一行还有 2s 媒体时间，2x 下墙钟 1s 就要走完；maxMs 放宽，
        // 单测除法本身（生产里的 250ms 上限在下一个用例覆盖）。
        assertEquals(1_000L, BtLyricsMath.beatDelayWallMs(mediaDeltaMs = 2_000, speed = 2f, minMs = 30, maxMs = 2_000))
    }

    @Test
    fun `beat delay clamps into the tick window`() {
        assertEquals(250L, BtLyricsMath.beatDelayWallMs(mediaDeltaMs = 2_000, speed = 1f, minMs = 30, maxMs = 250))
        assertEquals(30L, BtLyricsMath.beatDelayWallMs(mediaDeltaMs = -5_000, speed = 1f, minMs = 30, maxMs = 250))
    }

    @Test
    fun `lead is baseline plus user offset plus lag`() {
        assertEquals(6_500L, BtLyricsMath.leadWallMs(baseMs = 4_000, userOffsetMs = 1_000, lagEmaMs = 1_500.0, maxMs = 12_000))
    }

    @Test
    fun `a negative user offset can pull the lead below the baseline`() {
        assertEquals(1_500L, BtLyricsMath.leadWallMs(baseMs = 4_000, userOffsetMs = -2_500, lagEmaMs = 0.0, maxMs = 12_000))
    }

    @Test
    fun `the lead never goes negative no matter the offset`() {
        assertEquals(0L, BtLyricsMath.leadWallMs(baseMs = 4_000, userOffsetMs = -10_000, lagEmaMs = 0.0, maxMs = 12_000))
    }

    @Test
    fun `the lead is capped at the maximum`() {
        assertEquals(12_000L, BtLyricsMath.leadWallMs(baseMs = 4_000, userOffsetMs = 10_000, lagEmaMs = 8_000.0, maxMs = 12_000))
    }
}
