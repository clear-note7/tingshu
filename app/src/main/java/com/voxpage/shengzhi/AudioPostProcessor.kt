package com.voxpage.shengzhi

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * 情感电台/播客级离线人声母带处理器：
 * 1. 去除直流偏移与 70Hz 以下浑浊底噪
 * 2. 电容麦近讲温暖低中频润色（210Hz）+ 人声明亮透彻（2.9kHz）+ 柔化尖锐齿音（6.2kHz）+ 空气感气声细节
 * 3. 极轻微录音棚近场空间泛音（消除“干巴巴”的干声感，贴耳自然无回声）
 * 4. 柔和动态压缩与防破音饱和限幅 + 无咔哒淡入淡出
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

        // 2. Emotional studio condenser-mic EQ chain
        val hp = highPass(sampleRate, 70.0)
        val warmth = peakingEq(sampleRate, 210.0, 2.4, 0.85)
        val mudCut = peakingEq(sampleRate, 480.0, -0.9, 1.2)
        val presence = if (sampleRate >= 16000) {
            peakingEq(sampleRate, 2900.0, 1.8, 1.0)
        } else null
        val deEss = if (sampleRate >= 16000) {
            peakingEq(sampleRate, 6200.0, -2.0, 1.5)
        } else null
        val airSheen = if (sampleRate >= 24000) {
            peakingEq(sampleRate, 10500.0, 1.6, 0.75)
        } else null

        val eqBuf = DoubleArray(n)
        for (i in 0 until n) {
            var s = input[i] - mean
            s = hp.process(s)
            s = warmth.process(s)
            s = mudCut.process(s)
            if (presence != null) s = presence.process(s)
            if (deEss != null) s = deEss.process(s)
            if (airSheen != null) s = airSheen.process(s)
            eqBuf[i] = s
        }

        // 3. Subtle studio-booth micro-ambience (eliminates bone-dry robotic sound, warm & intimate)
        val d1 = ((sampleRate * 15) / 1000).coerceAtLeast(1)
        val d2 = ((sampleRate * 27) / 1000).coerceAtLeast(1)
        val d3 = ((sampleRate * 41) / 1000).coerceAtLeast(1)
        val lpAlpha = 0.35
        var dampState = 0.0

        val wetBuf = DoubleArray(n)
        var sumSq = 0.0
        var peak = 0.0
        for (i in 0 until n) {
            val dry = eqBuf[i]
            val r1 = if (i >= d1) eqBuf[i - d1] * 0.45 else 0.0
            val r2 = if (i >= d2) eqBuf[i - d2] * 0.32 else 0.0
            val r3 = if (i >= d3) eqBuf[i - d3] * 0.20 else 0.0
            val rawRefl = r1 + r2 + r3
            // Warm low-pass damping on early reflections so it sounds like wooden vocal booth, never metallic
            dampState += lpAlpha * (rawRefl - dampState)
            val mixed = dry * 0.94 + dampState * 0.085
            wetBuf[i] = mixed
            sumSq += mixed * mixed
            val ap = abs(mixed)
            if (ap > peak) peak = ap
        }

        val rms = sqrt(sumSq / n)
        if (rms < 1e-5 || peak < 1e-5) {
            return input
        }

        // 4. Gentle vocal broadcast compressor + target loudness (-14.5 dBFS RMS) + smooth limiter
        val targetRms = 0.185
        val baseGain = (targetRms / rms).coerceIn(0.65, 2.8)
        var env = rms * baseGain
        val attackCoeff = 1.0 - kotlin.math.exp(-1.0 / (sampleRate * 0.012))
        val releaseCoeff = 1.0 - kotlin.math.exp(-1.0 / (sampleRate * 0.120))

        val fadeIn = minOf((sampleRate * 8) / 1000, n / 4)
        val fadeOut = minOf((sampleRate * 14) / 1000, n / 4)

        val out = FloatArray(n)
        for (i in 0 until n) {
            var v = wetBuf[i] * baseGain
            val level = abs(v)
            val coeff = if (level > env) attackCoeff else releaseCoeff
            env += coeff * (level - env)

            // Soft-knee gentle vocal leveling (ratio ~2.2:1 above 0.28) keeps quiet emotional tails intimate
            if (env > 0.28) {
                val excess = env / 0.28
                val compGain = excess.pow(-0.55)
                v *= compGain
            }

            // Warm analog-style soft saturation ceiling above 0.80
            if (abs(v) > 0.80) {
                val sign = if (v >= 0.0) 1.0 else -1.0
                v = sign * (0.80 + 0.16 * tanh((abs(v) - 0.80) / 0.16))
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
