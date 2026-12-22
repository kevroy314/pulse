package com.kevinhorecka.pulse.dsp

/**
 * The pulse trace drawn on screen, updated on every frame.
 *
 * This is only for the eye (mainly to help place the fingertip). The heart rate itself
 * comes from [HeartRateEstimator], which works on whole windows with a zero-delay filter.
 * Here a causal band-pass (about 0.5 to 3.5 Hz) runs sample by sample, so each new frame
 * adds one point at the right-hand end straight away. The trace is inverted, like the
 * estimator's, so each heartbeat points up.
 */
class LiveTrace(fs: Double = 30.0, seconds: Double = 5.0) {
    private val hp = Biquad.highPass(0.5, fs).Stream()
    private val lp = Biquad.lowPass(3.5, fs).Stream()
    private val size = (fs * seconds).toInt()

    /** How many points a full trace holds. */
    val capacity get() = size
    private val values = FloatArray(size)
    private val finger = BooleanArray(size)
    private var head = 0
    private var count = 0
    private var lastFinger: Boolean? = null

    fun push(red: Double, fingerOn: Boolean) {
        if (fingerOn != lastFinger) {
            // Covering or uncovering the lens is a huge step in brightness: start the
            // filter afresh rather than draw its ringing for the next few seconds.
            hp.prime(red)
            lp.prime(0.0)
            lastFinger = fingerOn
        }
        val v = -lp.next(hp.next(red))
        values[head] = v.toFloat()
        finger[head] = fingerOn
        head = (head + 1) % size
        if (count < size) count++
    }

    /** Oldest first. */
    fun values(): FloatArray = FloatArray(count) { values[(head - count + it + size) % size] }

    fun fingerFlags(): BooleanArray = BooleanArray(count) { finger[(head - count + it + size) % size] }

    fun clear() {
        head = 0
        count = 0
        lastFinger = null
    }
}
