package com.kevinhorecka.pulse.dsp

import java.nio.ByteBuffer

/** A tiny upright color picture of the camera frame, ARGB pixels row by row. */
class Thumbnail(val width: Int, val height: Int, val pixels: IntArray) {
    companion object {
        /** A plain frame of one color, for the simulated fingertip. */
        fun solid(r: Double, g: Double, b: Double, width: Int = 24, height: Int = 32): Thumbnail {
            val c = argb(r, g, b)
            return Thumbnail(width, height, IntArray(width * height) { c })
        }

        fun argb(r: Double, g: Double, b: Double): Int =
            (0xFF shl 24) or (r.toInt().coerceIn(0, 255) shl 16) or
                (g.toInt().coerceIn(0, 255) shl 8) or b.toInt().coerceIn(0, 255)
    }
}

object YuvThumbnail {
    /**
     * Shrink a YUV_420_888 frame to about [outWidth] pixels across (after turning it
     * upright by [rotationDegrees], clockwise), picking the nearest pixel. Only for showing
     * where the fingertip sits, so speed matters more than quality.
     */
    fun compute(
        width: Int,
        height: Int,
        y: ByteBuffer, yRowStride: Int, yPixelStride: Int,
        u: ByteBuffer, v: ByteBuffer, uvRowStride: Int, uvPixelStride: Int,
        rotationDegrees: Int,
        outWidth: Int = 96,
    ): Thumbnail {
        val rot = ((rotationDegrees % 360) + 360) % 360
        val sideways = rot == 90 || rot == 270
        val uprightW = if (sideways) height else width
        val uprightH = if (sideways) width else height
        val ow = outWidth.coerceAtMost(uprightW)
        val oh = (uprightH.toLong() * ow / uprightW).toInt().coerceAtLeast(1)
        val out = IntArray(ow * oh)
        for (oy in 0 until oh) {
            val uy = oy * uprightH / oh
            for (ox in 0 until ow) {
                val ux = ox * uprightW / ow
                // Upright (ux, uy) back to the sensor's (sx, sy).
                val sx: Int
                val sy: Int
                when (rot) {
                    90 -> { sx = uy; sy = height - 1 - ux }
                    180 -> { sx = width - 1 - ux; sy = height - 1 - uy }
                    270 -> { sx = width - 1 - uy; sy = ux }
                    else -> { sx = ux; sy = uy }
                }
                val yy = (y.get(sy * yRowStride + sx * yPixelStride).toInt() and 0xFF).toDouble()
                val uvIndex = (sy / 2) * uvRowStride + (sx / 2) * uvPixelStride
                val uu = (u.get(uvIndex).toInt() and 0xFF) - 128.0
                val vv = (v.get(uvIndex).toInt() and 0xFF) - 128.0
                out[oy * ow + ox] = Thumbnail.argb(
                    yy + 1.402 * vv,
                    yy - 0.344136 * uu - 0.714136 * vv,
                    yy + 1.772 * uu,
                )
            }
        }
        return Thumbnail(ow, oh, out)
    }
}
