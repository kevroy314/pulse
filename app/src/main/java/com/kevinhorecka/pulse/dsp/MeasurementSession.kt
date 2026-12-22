package com.kevinhorecka.pulse.dsp

import kotlin.math.abs
import kotlin.math.roundToInt

enum class Phase {
    /** No fingertip on the lens. */
    NoFinger,
    /** Finger just arrived: exposure settles and gets locked; the signal is discarded. */
    Settling,
    /** Collecting signal; a number appears once it is stable. */
    Measuring,
    Done,
}

/** The outcome of a whole measurement. [bpm] is null if no stable reading was ever reached. */
data class MeasurementResult(
    val bpm: Int?,
    /** Half the interquartile range of the accepted estimates, in BPM. */
    val spread: Double,
    val confidence: Double,
    /** Seconds of finger-on signal that went into the measurement. */
    val measuredSeconds: Double,
    /** Fraction of that time during which the reading was stable enough to count. */
    val stableFraction: Double,
)

/** What the screen needs, once per frame. */
data class SessionSnapshot(
    val phase: Phase,
    val fingerPresent: Boolean,
    /** True when the camera should hold exposure and white balance where they are. */
    val lockExposure: Boolean,
    val measuredSeconds: Double,
    val targetSeconds: Double,
    /** Only non-null once the signal has been stable for a while. */
    val bpm: Int?,
    val confidence: Double,
    val waveform: FloatArray,
    val peaks: IntArray,
    /** Most of the frame is clipped white-red: pressing too hard or too much light. */
    val clipped: Boolean,
    val stats: FrameStats?,
    val result: MeasurementResult?,
    /** The last few seconds, one point per frame, for drawing. See [LiveTrace]. */
    val live: FloatArray = FloatArray(0),
    /** Whether a fingertip was detected at each point of [live]. */
    val liveFinger: BooleanArray = BooleanArray(0),
    /** How many points [live] holds once full, so a short trace can be drawn at the right. */
    val liveCapacity: Int = 0,
) {
    companion object {
        fun idle(target: Double) = SessionSnapshot(
            Phase.NoFinger, false, false, 0.0, target, null, 0.0,
            FloatArray(0), IntArray(0), false, null, null,
        )
    }
}

/** One raw sample, kept so a measurement can be saved and replayed in tests. */
data class RawSample(val tSeconds: Double, val stats: FrameStats, val finger: Boolean)

/**
 * The whole measurement as a state machine fed one frame at a time. It knows nothing about
 * cameras or screens, so recorded or synthetic frames drive it exactly as the phone does.
 */
class MeasurementSession(
    private val targetSeconds: Double = 30.0,
    private val lockAfterSeconds: Double = 1.0,
    private val settleSeconds: Double = 2.0,
    private val windowSeconds: Double = 8.0,
    private val minSignalSeconds: Double = 5.0,
    private val estimateEverySeconds: Double = 0.5,
    private val minConfidence: Double = 0.45,
    private val stableToleranceBpm: Double = 5.0,
    private val displaySeconds: Double = 5.0,
    val estimator: HeartRateEstimator = HeartRateEstimator(),
    val detector: FingerDetector = FingerDetector(),
    private val keepRaw: Boolean = true,
) {
    private val times = ArrayList<Double>()
    private val reds = ArrayList<Double>()
    val raw = ArrayList<RawSample>()
    private val trace = LiveTrace(estimator.fs)

    private var startTime = Double.NaN
    private var lastTime = Double.NaN
    private var fingerSince = Double.NaN
    private var measured = 0.0
    private var stableTime = 0.0
    private var lastEstimateAt = Double.NEGATIVE_INFINITY
    private val recent = ArrayDeque<Estimate>()
    private val accepted = ArrayList<Pair<Double, Double>>() // bpm, confidence
    private var stable = false
    private var shownBpm: Int? = null
    private var lastEstimate: Estimate? = null
    private var result: MeasurementResult? = null

    val isDone get() = result != null

    fun onFrame(timestampNanos: Long, stats: FrameStats): SessionSnapshot =
        onFrame(timestampNanos / 1e9, stats)

    fun onFrame(t: Double, stats: FrameStats): SessionSnapshot {
        result?.let { return snapshot(Phase.Done, stats) }
        if (startTime.isNaN()) startTime = t
        val dt = if (lastTime.isNaN()) 0.0 else (t - lastTime).coerceIn(0.0, 0.2)
        lastTime = t

        val finger = detector.update(stats)
        if (keepRaw && raw.size < 30 * 60 * 5) raw.add(RawSample(t - startTime, stats, finger))
        trace.push(stats.r, finger)

        if (!finger) {
            fingerSince = Double.NaN
            clearSignal()
            return snapshot(Phase.NoFinger, stats)
        }
        if (fingerSince.isNaN()) fingerSince = t
        val onFor = t - fingerSince
        if (onFor < settleSeconds) return snapshot(Phase.Settling, stats)

        measured += dt
        times.add(t)
        reds.add(stats.r)
        trim(t)

        if (t - lastEstimateAt >= estimateEverySeconds && times.last() - times.first() >= minSignalSeconds - 0.01) {
            lastEstimateAt = t
            update()
        }
        if (stable) stableTime += dt

        if (measured >= targetSeconds) {
            finish()
            return snapshot(Phase.Done, stats)
        }
        return snapshot(Phase.Measuring, stats)
    }

    /** End now (the stop button) and work out a result from what was collected. */
    fun stop(): MeasurementResult {
        result?.let { return it }
        return finish()
    }

    private fun finish(): MeasurementResult {
        val r = if (accepted.isEmpty()) {
            MeasurementResult(null, 0.0, 0.0, measured, 0.0)
        } else {
            val bpms = accepted.map { it.first }.toDoubleArray()
            val sorted = bpms.sortedArray()
            val q1 = sorted[(sorted.size - 1) / 4]
            val q3 = sorted[(3 * (sorted.size - 1)) / 4]
            val fraction = if (measured > 0) (stableTime / measured).coerceIn(0.0, 1.0) else 0.0
            val conf = accepted.map { it.second }.average() * (0.5 + 0.5 * fraction)
            MeasurementResult(
                SignalMath.median(bpms).roundToInt(),
                (q3 - q1) / 2.0,
                conf.coerceIn(0.0, 1.0),
                measured,
                fraction,
            )
        }
        result = r
        return r
    }

    private fun clearSignal() {
        times.clear()
        reds.clear()
        recent.clear()
        stable = false
        shownBpm = null
        lastEstimate = null
        lastEstimateAt = Double.NEGATIVE_INFINITY
    }

    private fun trim(now: Double) {
        var drop = 0
        while (drop < times.size && now - times[drop] > windowSeconds) drop++
        if (drop > 0) {
            times.subList(0, drop).clear()
            reds.subList(0, drop).clear()
        }
    }

    private fun update() {
        val est = estimator.estimate(times.toDoubleArray(), reds.toDoubleArray())
        lastEstimate = est
        if (est == null) {
            stable = false
            return
        }
        recent.addLast(est)
        while (recent.size > 5) recent.removeFirst()

        // Stable: the last three estimates (1.5 s) are confident and agree with each other.
        val last3 = recent.takeLast(3)
        stable = last3.size == 3 &&
            last3.all { it.confidence >= minConfidence } &&
            last3.maxOf { it.bpm } - last3.minOf { it.bpm } <= stableToleranceBpm

        if (stable) {
            accepted.add(est.bpm to est.confidence)
            val good = recent.filter { it.confidence >= minConfidence }.map { it.bpm }.toDoubleArray()
            shownBpm = SignalMath.median(good).roundToInt()
        } else if (shownBpm != null && abs(est.bpm - shownBpm!!) > 2 * stableToleranceBpm) {
            // The number on screen no longer matches the signal: take it away.
            shownBpm = null
        }
    }

    private fun snapshot(phase: Phase, stats: FrameStats): SessionSnapshot {
        val est = lastEstimate
        var wave = FloatArray(0)
        var peaks = IntArray(0)
        if (est != null && phase == Phase.Measuring) {
            val n = (displaySeconds * estimator.fs).toInt().coerceAtMost(est.filtered.size)
            val from = est.filtered.size - n
            wave = FloatArray(n) { est.filtered[from + it].toFloat() }
            peaks = est.peaks.filter { it >= from }.map { it - from }.toIntArray()
        }
        val lock = phase == Phase.Measuring ||
            (phase == Phase.Settling && !fingerSince.isNaN() && lastTime - fingerSince >= lockAfterSeconds)
        return SessionSnapshot(
            phase = phase,
            fingerPresent = detector.present,
            lockExposure = lock,
            measuredSeconds = measured,
            targetSeconds = targetSeconds,
            bpm = shownBpm,
            confidence = est?.confidence ?: 0.0,
            waveform = wave,
            peaks = peaks,
            clipped = stats.redClipped > 0.5,
            stats = stats,
            result = result,
            live = trace.values(),
            liveFinger = trace.fingerFlags(),
            liveCapacity = trace.capacity,
        )
    }

    /** CSV of the raw frames, for replaying a real measurement in the unit tests. */
    fun rawCsv(): String = buildString {
        append("t,r,g,b,r_std,g_std,b_std,r_clipped,finger\n")
        for (s in raw) {
            val f = s.stats
            append("%.4f,%.3f,%.3f,%.3f,%.3f,%.3f,%.3f,%.4f,%d\n".format(
                java.util.Locale.US, s.tSeconds, f.r, f.g, f.b, f.rStd, f.gStd, f.bStd, f.redClipped,
                if (s.finger) 1 else 0,
            ))
        }
    }
}
