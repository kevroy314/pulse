package com.kevinhorecka.pulse.dsp

import java.nio.ByteBuffer
import kotlin.math.sqrt

/** Color summary of the center of one camera frame, 0..255 per channel. */
data class FrameStats(
    val r: Double,
    val g: Double,
    val b: Double,
    /** Spatial standard deviation across the sampled pixels. A fingertip is uniform. */
    val rStd: Double,
    val gStd: Double,
    val bStd: Double,
    /** Fraction of sampled pixels whose red is clipped at the top. */
    val redClipped: Double,
)

object YuvStats {
    /**
     * Mean and spread of R, G and B over the central [cropFraction] of a YUV_420_888
     * frame, sampling every [step]th pixel. Converts each sampled pixel with the BT.601
     * full-range matrix the camera uses for JPEG-style YUV.
     */
    fun compute(
        width: Int,
        height: Int,
        y: ByteBuffer, yRowStride: Int, yPixelStride: Int,
        u: ByteBuffer, v: ByteBuffer, uvRowStride: Int, uvPixelStride: Int,
        cropFraction: Double = 0.5,
        step: Int = 2,
    ): FrameStats {
        val cw = (width * cropFraction).toInt().coerceAtLeast(2)
        val ch = (height * cropFraction).toInt().coerceAtLeast(2)
        val x0 = (width - cw) / 2
        val y0 = (height - ch) / 2
        var n = 0
        var sr = 0.0; var sg = 0.0; var sb = 0.0
        var qr = 0.0; var qg = 0.0; var qb = 0.0
        var clipped = 0
        var row = y0
        while (row < y0 + ch) {
            var col = x0
            while (col < x0 + cw) {
                val yy = (y.get(row * yRowStride + col * yPixelStride).toInt() and 0xFF).toDouble()
                val uvIndex = (row / 2) * uvRowStride + (col / 2) * uvPixelStride
                val uu = (u.get(uvIndex).toInt() and 0xFF) - 128.0
                val vv = (v.get(uvIndex).toInt() and 0xFF) - 128.0
                val r = (yy + 1.402 * vv).coerceIn(0.0, 255.0)
                val g = (yy - 0.344136 * uu - 0.714136 * vv).coerceIn(0.0, 255.0)
                val b = (yy + 1.772 * uu).coerceIn(0.0, 255.0)
                sr += r; sg += g; sb += b
                qr += r * r; qg += g * g; qb += b * b
                if (r >= 250.0) clipped++
                n++
                col += step
            }
            row += step
        }
        val mr = sr / n; val mg = sg / n; val mb = sb / n
        fun sd(q: Double, m: Double) = sqrt((q / n - m * m).coerceAtLeast(0.0))
        return FrameStats(mr, mg, mb, sd(qr, mr), sd(qg, mg), sd(qb, mb), clipped.toDouble() / n)
    }
}

/**
 * Is a fingertip covering the lens, with the torch shining through it?
 *
 * That looks like: bright red, very little green or blue (blood absorbs them), and an
 * almost uniform frame (no edges or texture). A few frames of agreement are needed to
 * switch state either way, so one odd frame doesn't flicker the prompt.
 */
class FingerDetector(
    private val minRed: Double = 70.0,
    private val redDominance: Double = 1.6,
    private val maxGreenBlueStd: Double = 22.0,
    private val framesToEnter: Int = 4,
    private val framesToLeave: Int = 6,
) {
    var present = false
        private set
    private var streak = 0

    fun looksLikeFinger(s: FrameStats): Boolean =
        s.r >= minRed &&
            s.r >= redDominance * s.g &&
            s.r >= redDominance * s.b &&
            s.gStd <= maxGreenBlueStd &&
            s.bStd <= maxGreenBlueStd

    fun update(s: FrameStats): Boolean {
        val raw = looksLikeFinger(s)
        if (raw == present) {
            streak = 0
        } else {
            streak++
            if (streak >= (if (raw) framesToEnter else framesToLeave)) {
                present = raw
                streak = 0
            }
        }
        return present
    }

    fun reset() {
        present = false
        streak = 0
    }
}
