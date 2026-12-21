package com.kevinhorecka.pulse.dsp

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/**
 * Fake fingertip frames with a known heart rate. Drives the unit tests, and the debug
 * build's "simulated finger" mode so the whole UI can be exercised on an emulator.
 *
 * Each beat is a systolic bump plus a smaller dicrotic bump, as in a real PPG. Brightness
 * dips by [amplitude] at each beat on a background of [baseRed], with slow drift, sensor
 * noise, heart-rate variability, frame-time jitter and the odd dropped frame.
 */
class SyntheticPpg(
    private val bpm: Double = 72.0,
    private val fps: Double = 30.0,
    private val baseRed: Double = 190.0,
    private val amplitude: Double = 1.5,
    private val noise: Double = 0.3,
    private val driftPerSecond: Double = 0.4,
    private val hrvFraction: Double = 0.03,
    private val jitterSeconds: Double = 0.004,
    private val dropRate: Double = 0.02,
    seed: Int = 1,
) {
    private val rnd = Random(seed)
    private val beats = ArrayList<Double>()
    private var nextBeat = 0.2

    private fun ensureBeats(until: Double) {
        while (nextBeat < until + 2.0) {
            beats.add(nextBeat)
            val period = 60.0 / bpm * (1 + hrvFraction * (rnd.nextDouble() * 2 - 1))
            nextBeat += period
        }
    }

    /** Blood volume at time t, roughly 0..1. */
    fun pulse(t: Double): Double {
        ensureBeats(t)
        val period = 60.0 / bpm
        var v = 0.0
        for (b in beats) {
            val d = t - b
            if (d < -0.5 || d > 1.5) continue
            v += exp(-((d - 0.12 * period) / (0.09 * period)).let { it * it })
            v += 0.35 * exp(-((d - 0.45 * period) / (0.10 * period)).let { it * it })
        }
        return v
    }

    fun red(t: Double): Double =
        baseRed + driftPerSecond * t + 2.0 * sin(2 * PI * 0.1 * t) -
            amplitude * pulse(t) + noise * gaussian()

    private fun gaussian(): Double {
        // Box-Muller
        val u1 = rnd.nextDouble().coerceAtLeast(1e-12)
        val u2 = rnd.nextDouble()
        return kotlin.math.sqrt(-2 * kotlin.math.ln(u1)) * kotlin.math.cos(2 * PI * u2)
    }

    /** Stats for a finger-covered frame at time t. */
    fun fingerFrame(t: Double): FrameStats {
        val r = red(t)
        return FrameStats(r, 18.0 + noise * gaussian(), 12.0 + noise * gaussian(), 4.0, 3.0, 3.0, 0.0)
    }

    /** An ordinary room seen by the camera: no finger. */
    fun roomFrame(): FrameStats = FrameStats(110.0, 105.0, 100.0, 50.0, 48.0, 47.0, 0.0)

    /** Frame times over [seconds] seconds starting at [start], with jitter and drops. */
    fun frameTimes(seconds: Double, start: Double = 0.0): List<Double> {
        val out = ArrayList<Double>()
        var i = 0
        while (true) {
            val t = start + i / fps + jitterSeconds * (rnd.nextDouble() * 2 - 1)
            if (t - start > seconds) break
            if (rnd.nextDouble() >= dropRate) out.add(t)
            i++
        }
        return out
    }
}
