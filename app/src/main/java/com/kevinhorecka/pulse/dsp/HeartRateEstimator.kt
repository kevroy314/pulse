package com.kevinhorecka.pulse.dsp

import kotlin.math.abs
import kotlin.math.roundToInt

/** One heart-rate estimate over a window of signal. */
data class Estimate(
    /** Final estimate. */
    val bpm: Double,
    /** From the autocorrelation peak. */
    val bpmAutocorr: Double,
    /** From the median beat-to-beat interval, or NaN if too few beats were found. */
    val bpmPeaks: Double,
    /** 0..1: how periodic, regular and self-consistent the window looked. */
    val confidence: Double,
    /** The band-passed, normalised window the estimate came from (for drawing). */
    val filtered: DoubleArray,
    /** Indices of detected beats in [filtered]. */
    val peaks: IntArray,
)

/**
 * Turns a few seconds of raw red-channel brightness into a heart rate.
 *
 * Steps: resample to a uniform rate, flip (more blood absorbs more light, so a beat is a
 * dip in brightness), remove the linear trend, band-pass 0.7–4 Hz (42–240 BPM; the top edge sits above 200 so it does not drag fast rates down), then
 * estimate the period two independent ways: the autocorrelation peak, and the median
 * interval between detected beats. Agreement between them is part of the confidence.
 */
class HeartRateEstimator(
    val fs: Double = 30.0,
    private val lowHz: Double = 0.7,
    private val highHz: Double = 4.0,
    private val minBpm: Double = 40.0,
    private val maxBpm: Double = 200.0,
) {
    private val bandPass = BandPass(lowHz, highHz, fs)

    /**
     * [times] in seconds (increasing), [red] the mean red value of each frame.
     * Returns null when there is too little or no usable signal.
     */
    fun estimate(times: DoubleArray, red: DoubleArray): Estimate? {
        if (times.size < 2 || times.last() - times.first() < 4.0) return null
        val uniform = SignalMath.resample(times, red, fs)
        for (i in uniform.indices) uniform[i] = -uniform[i]
        val filtered = SignalMath.normalize(bandPass.filtfilt(SignalMath.detrend(uniform))) ?: return null
        return estimateFiltered(filtered)
    }

    /** Estimation on an already band-passed, normalised, uniformly sampled signal. */
    fun estimateFiltered(x: DoubleArray): Estimate? {
        // Search one lag beyond each end: a peak needs a neighbour on both sides to count,
        // and without the margin a rate right at the limit (190 BPM is ~9.5 frames) is lost.
        val minLag = (fs * 60.0 / maxBpm).toInt().minus(1).coerceAtLeast(1)
        val maxLag = (fs * 60.0 / minBpm).toInt() + 1
        if (x.size < maxLag * 2) return null

        // --- autocorrelation ---------------------------------------------------------
        val acf = SignalMath.autocorrelation(x, minLag, maxLag)
        val localMax = ArrayList<Int>()
        for (i in 1 until acf.size - 1) {
            if (acf[i] > 0 && acf[i] >= acf[i - 1] && acf[i] > acf[i + 1]) localMax.add(i)
        }
        if (localMax.isEmpty()) return null
        // Peak heights and positions between samples, by parabolic interpolation: at fast
        // rates the true period falls between two lags and the raw samples undersell it.
        fun lagOf(i: Int) = minLag + i + SignalMath.parabolicOffset(acf, i)
        fun heightOf(i: Int): Double {
            val d = SignalMath.parabolicOffset(acf, i)
            return acf[i] - 0.25 * (acf[i - 1] - acf[i + 1]) * d
        }
        val best = localMax.maxBy { heightOf(it) }
        val bestHeight = heightOf(best)
        // Multiples of the true period (2T, 3T) correlate well too, and band-passed noise
        // has a negative lobe near 0.3 s that drags the true peak down at fast rates. So
        // prefer the shortest lag that is nearly as good as the best one, or that has a
        // strong partner at twice its lag (a real slow rhythm has a trough there, not a peak).
        fun partnerAtDouble(i: Int): Int? = localMax.firstOrNull { n ->
            abs(lagOf(n) - 2 * lagOf(i)) <= 0.1 * 2 * lagOf(i) && heightOf(n) >= 0.7 * bestHeight
        }
        val chosen = localMax.firstOrNull { m ->
            heightOf(m) >= 0.7 * bestHeight || (heightOf(m) >= 0.25 && partnerAtDouble(m) != null)
        } ?: best
        // How periodic the window is: the stronger of the period and its double, since the
        // noise lobe can understate the first.
        val acfValue = maxOf(heightOf(chosen), partnerAtDouble(chosen)?.let { heightOf(it) } ?: 0.0)
        val lag = lagOf(chosen)
        val bpmAcf = 60.0 * fs / lag

        // --- beat detection ----------------------------------------------------------
        // Beats can't be closer than ~60% of the period the autocorrelation found; that
        // stops the dicrotic notch (the small second bump in each pulse) counting as a beat.
        val minDistance = (lag * 0.6).roundToInt().coerceAtLeast(minLag)
        val peaks = SignalMath.findPeaks(x, minDistance, 0.0)
        // Keep intervals near the autocorrelation period: a missed beat makes a double-length
        // interval and an extra one makes a short one, and either would bias the median.
        val period = lag / fs
        val minIbi = maxOf(60.0 / maxBpm, 0.7 * period)
        val maxIbi = minOf(60.0 / minBpm, 1.4 * period)
        val ibis = ArrayList<Double>()
        for (k in 1 until peaks.size) {
            val a = peaks[k - 1] + SignalMath.parabolicOffset(x, peaks[k - 1])
            val b = peaks[k] + SignalMath.parabolicOffset(x, peaks[k])
            val ibi = (b - a) / fs
            if (ibi in minIbi..maxIbi) ibis.add(ibi)
        }
        var bpmPeaks = Double.NaN
        var regularity = 0.0
        if (ibis.size >= 3) {
            val arr = ibis.toDoubleArray()
            val med = SignalMath.median(arr)
            bpmPeaks = 60.0 / med
            val relSpread = SignalMath.mad(arr) / med
            regularity = (1.0 - relSpread / 0.15).coerceIn(0.0, 1.0)
        }

        // --- combine -----------------------------------------------------------------
        val agreement = if (bpmPeaks.isNaN()) 0.0 else {
            val rel = abs(bpmPeaks - bpmAcf) / bpmAcf
            (1.0 - rel / 0.10).coerceIn(0.0, 1.0)
        }
        val acfScore = ((acfValue - 0.2) / 0.6).coerceIn(0.0, 1.0)
        val confidence = 0.5 * acfScore + 0.3 * regularity + 0.2 * agreement
        // The reported rate is the autocorrelation's: it uses every sample in the window, so
        // it is not tied to whole-frame peak timing (at 190 BPM a beat is ~9.5 frames) and
        // shrugs off a missed beat. Beat intervals are an independent check: their
        // regularity and their agreement with it go into the confidence.
        val bpm = bpmAcf

        return Estimate(bpm, bpmAcf, bpmPeaks, confidence, x, peaks)
    }
}
