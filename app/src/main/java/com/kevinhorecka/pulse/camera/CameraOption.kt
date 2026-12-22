package com.kevinhorecka.pulse.camera

import kotlin.math.roundToInt

/**
 * One rear camera the app can read from.
 *
 * Phones with several rear lenses often show apps a single "logical" camera that switches
 * between them by itself, and that is not always the lens next to the flash. Where the
 * phone allows it, each lens behind the logical camera is offered too ([physicalId]).
 */
data class CameraOption(
    val logicalId: String,
    val physicalId: String?,
    /** 35 mm-equivalent focal length, if the camera reports enough to work it out. */
    val equivalentMm: Double?,
) {
    /** Stable across launches, for remembering the choice. */
    val key: String get() = if (physicalId == null) logicalId else "$logicalId/$physicalId"

    val label: String
        get() {
            val kind = when {
                equivalentMm == null -> "lens"
                equivalentMm < 20 -> "ultra-wide"
                equivalentMm <= 35 -> "main"
                equivalentMm < 50 -> "wide"
                else -> "telephoto"
            }
            val mm = equivalentMm?.let { " ${it.roundToInt()} mm" } ?: ""
            return if (physicalId == null) "Camera $logicalId ($kind$mm)" else "Lens $physicalId ($kind$mm)"
        }

    companion object {
        /** From the lens focal length and the sensor's physical width, both in mm. */
        fun equivalentFocal(focalMm: Float?, sensorWidthMm: Float?): Double? {
            if (focalMm == null || sensorWidthMm == null || sensorWidthMm <= 0f) return null
            return focalMm * 36.0 / sensorWidthMm
        }

        /** The option after [currentKey], wrapping round. */
        fun next(options: List<CameraOption>, currentKey: String?): CameraOption? {
            if (options.isEmpty()) return null
            val i = options.indexOfFirst { it.key == currentKey }
            return options[(i + 1) % options.size]
        }
    }
}
