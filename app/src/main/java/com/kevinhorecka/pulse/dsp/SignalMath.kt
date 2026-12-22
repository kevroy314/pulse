package com.kevinhorecka.pulse.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Small numeric helpers. Pure Kotlin, no Android, so all of it runs in unit tests. */
object SignalMath {

    fun mean(x: DoubleArray): Double = if (x.isEmpty()) 0.0 else x.sum() / x.size

    fun std(x: DoubleArray): Double {
        if (x.size < 2) return 0.0
        val m = mean(x)
        var s = 0.0
        for (v in x) s += (v - m) * (v - m)
        return sqrt(s / x.size)
    }

    fun median(x: DoubleArray): Double {
        if (x.isEmpty()) return Double.NaN
        val s = x.sortedArray()
        val n = s.size
        return if (n % 2 == 1) s[n / 2] else (s[n / 2 - 1] + s[n / 2]) / 2.0
    }

    /** Median absolute deviation (unscaled). */
    fun mad(x: DoubleArray): Double {
        if (x.isEmpty()) return Double.NaN
        val m = median(x)
        return median(DoubleArray(x.size) { abs(x[it] - m) })
    }

    /** Remove the least-squares straight line. Kills slow drift from pressure and warming. */
    fun detrend(x: DoubleArray): DoubleArray {
        val n = x.size
        if (n < 2) return x.copyOf()
        val tMean = (n - 1) / 2.0
        val xMean = mean(x)
        var num = 0.0
        var den = 0.0
        for (i in 0 until n) {
            val dt = i - tMean
            num += dt * (x[i] - xMean)
            den += dt * dt
        }
        val slope = if (den == 0.0) 0.0 else num / den
        return DoubleArray(n) { x[it] - (xMean + slope * (it - tMean)) }
    }

    /** Zero mean, unit standard deviation. Returns null if the signal is flat. */
    fun normalize(x: DoubleArray): DoubleArray? {
        val m = mean(x)
        val s = std(x)
        if (s < 1e-9) return null
        return DoubleArray(x.size) { (x[it] - m) / s }
    }

    /**
     * Linear interpolation of irregular samples (camera frames never arrive exactly on
     * time) onto a uniform grid at [fs] Hz, starting at times[0].
     */
    fun resample(times: DoubleArray, values: DoubleArray, fs: Double): DoubleArray {
        require(times.size == values.size)
        if (times.size < 2) return values.copyOf()
        val duration = times.last() - times.first()
        val n = (duration * fs).toInt() + 1
        val out = DoubleArray(n)
        var j = 0
        val t0 = times.first()
        for (i in 0 until n) {
            val t = t0 + i / fs
            while (j < times.size - 2 && times[j + 1] < t) j++
            val ta = times[j]
            val tb = times[j + 1]
            val f = if (tb > ta) ((t - ta) / (tb - ta)).coerceIn(0.0, 1.0) else 0.0
            out[i] = values[j] + f * (values[j + 1] - values[j])
        }
        return out
    }

    /**
     * Normalised autocorrelation for lags [minLag, maxLag], corrected for the shrinking
     * overlap so long lags are not penalised. r[0] would be 1.
     */
    fun autocorrelation(x: DoubleArray, minLag: Int, maxLag: Int): DoubleArray {
        val n = x.size
        var e = 0.0
        for (v in x) e += v * v
        e /= n
        val out = DoubleArray(maxLag - minLag + 1)
        if (e <= 0.0) return out
        for (k in minLag..maxLag) {
            if (k >= n) break
            var s = 0.0
            for (i in 0 until n - k) s += x[i] * x[i + k]
            out[k - minLag] = (s / (n - k)) / e
        }
        return out
    }

    /** Offset of the true peak from index i, by fitting a parabola through i-1, i, i+1. */
    fun parabolicOffset(y: DoubleArray, i: Int): Double {
        if (i <= 0 || i >= y.size - 1) return 0.0
        val a = y[i - 1]
        val b = y[i]
        val c = y[i + 1]
        val den = a - 2 * b + c
        if (den == 0.0) return 0.0
        return (0.5 * (a - c) / den).coerceIn(-0.5, 0.5)
    }

    /**
     * Local maxima above [minHeight], at least [minDistance] samples apart. Taller peaks win
     * when two are too close (a dicrotic notch loses to the systolic peak).
     */
    fun findPeaks(x: DoubleArray, minDistance: Int, minHeight: Double): IntArray {
        val candidates = ArrayList<Int>()
        for (i in 1 until x.size - 1) {
            if (x[i] > minHeight && x[i] >= x[i - 1] && x[i] > x[i + 1]) candidates.add(i)
        }
        candidates.sortByDescending { x[it] }
        val taken = BooleanArray(x.size)
        val accepted = ArrayList<Int>()
        for (c in candidates) {
            val lo = maxOf(0, c - minDistance + 1)
            val hi = minOf(x.size - 1, c + minDistance - 1)
            var clash = false
            for (k in lo..hi) if (taken[k]) { clash = true; break }
            if (!clash) {
                taken[c] = true
                accepted.add(c)
            }
        }
        accepted.sort()
        return accepted.toIntArray()
    }
}

/** A second-order IIR section (RBJ cookbook), transposed direct form II. */
class Biquad private constructor(
    private val b0: Double, private val b1: Double, private val b2: Double,
    private val a1: Double, private val a2: Double,
) {
    fun apply(x: DoubleArray): DoubleArray {
        val y = DoubleArray(x.size)
        var z1 = 0.0
        var z2 = 0.0
        for (i in x.indices) {
            val v = x[i]
            val out = b0 * v + z1
            z1 = b1 * v - a1 * out + z2
            z2 = b2 * v - a2 * out
            y[i] = out
        }
        return y
    }

    /** The same filter, one sample at a time, for drawing a live trace. */
    inner class Stream {
        private var z1 = 0.0
        private var z2 = 0.0

        /** Set the state as if [x] had been the input forever, so there is no start-up jump. */
        fun prime(x: Double) {
            val out = x * (b0 + b1 + b2) / (1 + a1 + a2)
            z2 = b2 * x - a2 * out
            z1 = out - b0 * x
        }

        fun next(x: Double): Double {
            val out = b0 * x + z1
            z1 = b1 * x - a1 * out + z2
            z2 = b2 * x - a2 * out
            return out
        }
    }

    companion object {
        private const val Q = 0.7071067811865476 // Butterworth

        fun lowPass(cutoffHz: Double, fs: Double): Biquad {
            val w0 = 2 * PI * cutoffHz / fs
            val c = cos(w0)
            val alpha = sin(w0) / (2 * Q)
            val a0 = 1 + alpha
            return Biquad((1 - c) / 2 / a0, (1 - c) / a0, (1 - c) / 2 / a0, -2 * c / a0, (1 - alpha) / a0)
        }

        fun highPass(cutoffHz: Double, fs: Double): Biquad {
            val w0 = 2 * PI * cutoffHz / fs
            val c = cos(w0)
            val alpha = sin(w0) / (2 * Q)
            val a0 = 1 + alpha
            return Biquad((1 + c) / 2 / a0, -(1 + c) / a0, (1 + c) / 2 / a0, -2 * c / a0, (1 - alpha) / a0)
        }
    }
}

/**
 * Butterworth band-pass (a high-pass and a low-pass section), run forwards and backwards
 * so it adds no phase delay. Odd-reflection padding at both ends keeps the start-up
 * transient out of the part of the window we actually use.
 */
class BandPass(lowHz: Double, highHz: Double, private val fs: Double) {
    private val hp = Biquad.highPass(lowHz, fs)
    private val lp = Biquad.lowPass(highHz, fs)

    private fun once(x: DoubleArray) = lp.apply(hp.apply(x))

    fun filtfilt(x: DoubleArray): DoubleArray {
        val n = x.size
        if (n < 4) return x.copyOf()
        val pad = minOf(n - 1, (fs * 2).toInt())
        val padded = DoubleArray(n + 2 * pad)
        for (i in 0 until pad) padded[i] = 2 * x[0] - x[pad - i]
        for (i in 0 until n) padded[pad + i] = x[i]
        for (i in 0 until pad) padded[pad + n + i] = 2 * x[n - 1] - x[n - 2 - i]
        val fwd = once(padded)
        fwd.reverse()
        val back = once(fwd)
        back.reverse()
        return back.copyOfRange(pad, pad + n)
    }
}
