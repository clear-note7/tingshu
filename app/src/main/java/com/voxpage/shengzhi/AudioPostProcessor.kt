package com.voxpage.shengzhi

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * 广播级离线人声母带后处理：
 * 1. 去除直流偏移，防止段间爆音
 * 2. 75Hz 高通滤波（清理低频浑浊）+ 3.2kHz 人声明亮度微润色 + 高频柔顺平滑
 * 3. 目标响度归一化 + 柔和饱和限幅（不破音、饱满贴耳）
 * 4. 8ms 淡入 / 12ms 淡出，消除切段咔哒声
 */
object AudioPostProcessor {

    private class Biquad(
        val b0: Double,
        val b1: Double,
        val b2: Double,
        val a1: Double,
        val a2: Double
    ) {
        private var z1 = 0.0
        private var z2 = 0.0

        fun process(x: Double): Double {
            val out = b0 * x + z1
            z1 = b1 * x - a1 * out + z2
            z2 = b2 * x - a2 * out
            return out
        }
    }

    private fun highPass(sampleRate: Int, freqHz: Double, q: Double = 0.707): Biquad {
        val w0 = 2.0 * PI * freqHz / sampleRate
        val cosW = cos(w0)
        val alpha = sin(w0) / (2.0 * q)
        val a0 = 1.0 + alpha
        return Biquad(
            b0 = ((1.0 + cosW) / 2.0) / a0,
            b1 = (-(1.0 + cosW)) / a0,
            b2 = ((1.0 + cosW) / 2.0) / a0,
            a1 = (-2.0 * cosW) / a0,
            a2 = (1.0 - alpha) / a0
        )
    }

    private fun peakingEq(sampleRate: Int, freqHz: Double, gainDb: Double, q: Double = 1.0): Biquad {
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * freqHz / sampleRate
        val cosW = cos(w0)
        val alpha = sin(w0) / (2.0 * q)
        val a0 = 1.0 + alpha / a
        return Biquad(
            b0 = (1.0 + alpha * a) / a0,
            b1 = (-2.0 * cosW) / a0,
            b2 = (1.0 - alpha * a) / a0,
            a1 = (-2.0 * cosW) / a0,
            a2 = (1.0 - alpha / a) / a0
        )
    }

    fun enhanceSpeech(input: FloatArray, sampleRate: Int): FloatArray {
        val n = input.size
        if (n < 64) return input

        // 1. Remove DC offset
        var mean = 0.0
        for (i in 0 until n) mean += input[i]
        mean /= n

        // 2. Studio broadcast vocal EQ chain
        val hp = highPass(sampleRate, 75.0)
        val warmth = peakingEq(sampleRate, 240.0, 1.4, 0.9)
        val presence = if (sampleRate >= 16000) {
            peakingEq(sampleRate, 3100.0, 1.6, 1.1)
        } else {
            null
        }
        val deEss = if (sampleRate >= 22000) {
            peakingEq(sampleRate, 7200.0, -1.2, 1.4)
        } else {
            null
        }

        val buf = DoubleArray(n)
        var sumSq = 0.0
        var peak = 0.0
        for (i in 0 until n) {
            var s = input[i] - mean
            s = hp.process(s)
            s = warmth.process(s)
            if (presence != null) s = presence.process(s)
            if (deEss != null) s = deEss.process(s)
            buf[i] = s
            sumSq += s * s
            val ap = abs(s)
            if (ap > peak) peak = ap
        }

        val rms = sqrt(sumSq / n)
        if (rms < 1e-5 || peak < 1e-5) {
            return input
        }

        // 3. Target rich broadcast loudness (-15 dBFS RMS) with soft tanh ceiling
        val targetRms = 0.175
        val gain = (targetRms / rms).coerceIn(0.65, 2.8)

        val fadeIn = minOf((sampleRate * 8) / 1000, n / 4)
        val fadeOut = minOf((sampleRate * 12) / 1000, n / 4)

        val out = FloatArray(n)
        for (i in 0 until n) {
            var v = buf[i] * gain
            // Soft knee limiter above 0.82 to prevent any digital clipping
            if (abs(v) > 0.82) {
                v = 0.82 * (if (v >= 0.0) 1.0 else -1.0) + 0.15 * tanh((v - (if (v >= 0.0) 0.82 else -0.82)) / 0.15)
            }
            if (fadeIn > 0 && i < fadeIn) {
                v *= (i.toDouble() / fadeIn)
            } else if (fadeOut > 0 && i >= n - fadeOut) {
                v *= ((n - 1 - i).toDouble() / fadeOut)
            }
            out[i] = v.toFloat().coerceIn(-0.98f, 0.98f)
        }
        return out
    }
}
