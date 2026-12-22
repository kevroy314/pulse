package com.kevinhorecka.pulse.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.random.Random

class HeartRateTest {

    private fun window(gen: SyntheticPpg, seconds: Double): Pair<DoubleArray, DoubleArray> {
        val ts = gen.frameTimes(seconds)
        return ts.toDoubleArray() to ts.map { gen.red(it) }.toDoubleArray()
    }

    @Test
    fun estimatorRecoversKnownRatesAcrossTheRange() {
        val est = HeartRateEstimator()
        for (bpm in listOf(45.0, 55.0, 62.0, 72.0, 85.0, 100.0, 120.0, 145.0, 170.0, 190.0)) {
            for (seed in 1..12) {
                val (t, r) = window(SyntheticPpg(bpm = bpm, seed = seed), 8.0)
                val e = est.estimate(t, r)
                assertNotNull("no estimate at $bpm", e)
                assertEquals("bpm $bpm seed $seed (acf ${e!!.bpmAutocorr}, peaks ${e.bpmPeaks})", bpm, e.bpm, 3.0)
                // At 30 fps a fast beat is only ~10 frames long, so timing is coarser up there.
                assertTrue("confidence ${e.confidence} at $bpm", e.confidence > (if (bpm > 150) 0.5 else 0.6))
            }
        }
    }

    @Test
    fun noiseAloneGivesLowConfidence() {
        val est = HeartRateEstimator()
        val rnd = Random(7)
        var confident = 0
        repeat(20) {
            val t = DoubleArray(240) { it / 30.0 }
            val r = DoubleArray(240) { 180 + rnd.nextDouble() * 2 }
            val e = est.estimate(t, r)
            if (e != null && e.confidence >= 0.45) confident++
        }
        assertTrue("noise looked confident $confident/20 times", confident <= 1)
    }

    @Test
    fun flatSignalGivesNoEstimate() {
        val t = DoubleArray(240) { it / 30.0 }
        assertNull(HeartRateEstimator().estimate(t, DoubleArray(240) { 200.0 }))
    }

    @Test
    fun strongDriftDoesNotFoolIt() {
        val gen = SyntheticPpg(bpm = 66.0, driftPerSecond = 4.0, seed = 3)
        val (t, r) = window(gen, 8.0)
        val e = HeartRateEstimator().estimate(t, r)!!
        assertEquals(66.0, e.bpm, 3.0)
    }

    @Test
    fun weakPulseInNoiseStillWorks() {
        // Amplitude equal to the noise level: harder than a decent fingertip reading.
        val gen = SyntheticPpg(bpm = 78.0, amplitude = 0.6, noise = 0.3, seed = 9)
        val (t, r) = window(gen, 8.0)
        val e = HeartRateEstimator().estimate(t, r)!!
        assertEquals(78.0, e.bpm, 4.0)
    }

    @Test
    fun resampleIsExactForLines() {
        val t = doubleArrayOf(0.0, 0.031, 0.07, 0.1, 0.13)
        val v = DoubleArray(t.size) { 2 * t[it] + 1 }
        val u = SignalMath.resample(t, v, 30.0)
        for (i in u.indices) assertEquals(2 * (i / 30.0) + 1, u[i], 1e-9)
    }

    @Test
    fun peaksRespectMinimumDistance() {
        val x = doubleArrayOf(0.0, 1.0, 0.0, 0.9, 0.0, 0.0, 0.0, 1.2, 0.0)
        val p = SignalMath.findPeaks(x, 3, 0.5)
        assertTrue(p.contentEquals(intArrayOf(1, 7)))
    }

    // ---------------------------------------------------------------- finger detection

    @Test
    fun fingerDetectorNeedsSeveralFramesEachWay() {
        val gen = SyntheticPpg()
        val d = FingerDetector()
        repeat(3) { assertFalse(d.update(gen.fingerFrame(0.0))) }
        assertTrue(d.update(gen.fingerFrame(0.0)))
        repeat(5) { assertTrue(d.update(gen.roomFrame())) }
        assertFalse(d.update(gen.roomFrame()))
    }

    @Test
    fun brightRoomAndRedObjectsAreNotFingers() {
        val d = FingerDetector()
        assertFalse(d.looksLikeFinger(FrameStats(230.0, 220.0, 210.0, 20.0, 20.0, 20.0, 0.0))) // white wall
        assertFalse(d.looksLikeFinger(FrameStats(200.0, 60.0, 50.0, 60.0, 40.0, 40.0, 0.0)))   // textured red
        assertFalse(d.looksLikeFinger(FrameStats(20.0, 5.0, 5.0, 2.0, 2.0, 2.0, 0.0)))        // dark, no torch
        assertTrue(d.looksLikeFinger(FrameStats(210.0, 30.0, 15.0, 6.0, 4.0, 3.0, 0.0)))
    }

    @Test
    fun yuvStatsRecoverAUniformColor() {
        // A fingertip-ish color: R≈200, G≈40, B≈20 in BT.601 full range.
        val (r, g, b) = Triple(200.0, 40.0, 20.0)
        val yv = 0.299 * r + 0.587 * g + 0.114 * b
        val uv = (b - yv) / 1.772 + 128
        val vv = (r - yv) / 1.402 + 128
        val w = 64; val h = 48
        val y = ByteBuffer.wrap(ByteArray(w * h) { yv.toInt().toByte() })
        val u = ByteBuffer.wrap(ByteArray(w * h / 4) { Math.round(uv).toInt().toByte() })
        val v = ByteBuffer.wrap(ByteArray(w * h / 4) { Math.round(vv).toInt().toByte() })
        val s = YuvStats.compute(w, h, y, w, 1, u, v, w / 2, 1)
        assertEquals(r, s.r, 3.0)
        assertEquals(g, s.g, 3.0)
        assertEquals(b, s.b, 3.0)
        assertEquals(0.0, s.gStd, 1e-6)
        assertTrue(FingerDetector().looksLikeFinger(s))
    }

    // ---------------------------------------------------------------- whole sessions

    private fun run(session: MeasurementSession, frames: List<Pair<Double, FrameStats>>): List<SessionSnapshot> =
        frames.map { (t, s) -> session.onFrame(t, s) }

    @Test
    fun fullSessionReportsTheRateAndWaitsBeforeShowingIt() {
        val gen = SyntheticPpg(bpm = 64.0, seed = 4)
        val frames = gen.frameTimes(2.0).map { it to gen.roomFrame() } +
            gen.frameTimes(40.0, start = 2.0).map { it to gen.fingerFrame(it) }
        val session = MeasurementSession()
        val snaps = run(session, frames)

        val firstNumber = frames.indices.first { snaps[it].bpm != null }
        // 2 s without finger + 2 s settling + at least 5 s of signal.
        assertTrue("number shown at ${frames[firstNumber].first}s", frames[firstNumber].first >= 9.0)
        assertTrue("number took until ${frames[firstNumber].first}s", frames[firstNumber].first <= 14.0)
        assertTrue(snaps.take(60).all { it.phase == Phase.NoFinger })

        val done = snaps.first { it.phase == Phase.Done }
        val result = done.result!!
        assertEquals(64.0, result.bpm!!.toDouble(), 2.0)
        assertTrue(result.confidence > 0.6)
        assertTrue(result.stableFraction > 0.6)
        assertEquals(30.0, result.measuredSeconds, 0.2)
        // Exposure is locked before the signal is used.
        assertTrue(snaps.filter { it.phase == Phase.Measuring }.all { it.lockExposure })
    }

    @Test
    fun liftingTheFingerPausesAndResumes() {
        val gen = SyntheticPpg(bpm = 95.0, seed = 5)
        val frames = gen.frameTimes(15.0).map { it to gen.fingerFrame(it) } +
            gen.frameTimes(3.0, start = 15.0).map { it to gen.roomFrame() } +
            gen.frameTimes(40.0, start = 18.0).map { it to gen.fingerFrame(it) }
        val session = MeasurementSession()
        val snaps = run(session, frames)
        val lifted = snaps.indices.filter { frames[it].first in 15.5..17.9 }
        assertTrue(lifted.all { snaps[it].phase == Phase.NoFinger && snaps[it].bpm == null && !snaps[it].lockExposure })
        val result = snaps.last().result!!
        assertEquals(95.0, result.bpm!!.toDouble(), 2.0)
    }

    @Test
    fun noPulseMeansNoNumber() {
        // Finger-colored frames but only noise: never show a number, and say so at the end.
        val rnd = Random(11)
        val session = MeasurementSession()
        var shown = false
        var t = 0.0
        while (!session.isDone && t < 60) {
            val snap = session.onFrame(t, FrameStats(190 + rnd.nextDouble() * 2, 20.0, 10.0, 4.0, 3.0, 3.0, 0.0))
            if (snap.bpm != null) shown = true
            t += 1 / 30.0
        }
        assertFalse(shown)
        assertNull(session.stop().bpm)
    }

    @Test
    fun stopEarlyStillGivesAResult() {
        val gen = SyntheticPpg(bpm = 70.0, seed = 6)
        val session = MeasurementSession()
        run(session, gen.frameTimes(15.0).map { it to gen.fingerFrame(it) })
        val r = session.stop()
        assertEquals(70.0, r.bpm!!.toDouble(), 2.0)
        assertTrue(r.measuredSeconds in 12.0..13.5)
    }

    // ---------------------------------------------------------------- recordings

    private fun parseCsv(text: String): List<Pair<Double, FrameStats>> =
        text.lineSequence().drop(1).filter { it.isNotBlank() }.map { line ->
            val c = line.split(',').map { it.toDouble() }
            c[0] to FrameStats(c[1], c[2], c[3], c[4], c[5], c[6], c[7])
        }.toList()

    @Test
    fun savedRecordingsReplayToTheSameResult() {
        val gen = SyntheticPpg(bpm = 82.0, seed = 8)
        val original = MeasurementSession()
        run(original, gen.frameTimes(36.0).map { it to gen.fingerFrame(it) })
        val expected = original.stop()

        val replay = MeasurementSession()
        run(replay, parseCsv(original.rawCsv()))
        assertEquals(expected.bpm, replay.stop().bpm)
    }

    /**
     * Real recordings exported from the app (Result screen → "Keep raw signal") go in
     * app/src/test/resources/recordings/, named like `resting_watch-61.csv`: the number
     * after the last '-' is the reference heart rate from a watch or chest strap.
     */
    @Test
    fun realRecordingsMatchTheirReference() {
        val dir = File("src/test/resources/recordings")
        val files = dir.listFiles { f -> f.name.endsWith(".csv") }.orEmpty()
        for (f in files) {
            val reference = f.nameWithoutExtension.substringAfterLast('-').toDoubleOrNull() ?: continue
            val session = MeasurementSession()
            run(session, parseCsv(f.readText()))
            val r = session.stop()
            println("${f.name}: got ${r.bpm} (conf %.2f), reference $reference".format(r.confidence))
            assertNotNull("${f.name}: no reading", r.bpm)
            assertTrue("${f.name}: ${r.bpm} vs $reference", abs(r.bpm!! - reference) <= 5)
        }
    }

    @Test
    fun liveTraceFollowsThePulseFrameByFrame() {
        val trace = LiveTrace(fs = 30.0, seconds = 5.0)
        // A steady fingertip shows a flat line straight away: no start-up jump.
        repeat(10) { trace.push(190.0, true) }
        assertTrue(trace.values().all { abs(it) < 1e-6 })
        // 1.2 Hz, amplitude 1: brightness dips at each beat, which the trace draws as a peak.
        for (i in 0 until 300) trace.push(190.0 - kotlin.math.sin(2 * Math.PI * 1.2 * i / 30.0), true)
        val v = trace.values()
        assertEquals(150, v.size)
        val amp = v.maxOf { abs(it) }
        assertTrue("amplitude $amp", amp in 0.7f..1.3f)
        // One point per frame: the newest point reflects the newest sample.
        trace.push(190.0, false)
        assertEquals(150, trace.values().size)
        assertFalse(trace.fingerFlags().last())
    }

    @Test
    fun thumbnailIsTurnedUpright() {
        // A 4x2 sensor frame, gray, whose brightness is 10 * (x + 4y). Chroma is neutral.
        val w = 4
        val h = 2
        val y = ByteBuffer.wrap(ByteArray(w * h) { i -> (10 * i).toByte() })
        val uv = ByteBuffer.wrap(ByteArray(w * h) { 128.toByte() })
        val t = YuvThumbnail.compute(w, h, y, w, 1, uv, uv, w, 1, rotationDegrees = 90, outWidth = 2)
        assertEquals(2, t.width)
        assertEquals(4, t.height)
        fun gray(x: Int, yy: Int) = t.pixels[yy * t.width + x] and 0xFF
        // Turned clockwise, the sensor's bottom-left corner (x 0, y 1) ends up top-left.
        assertEquals(40, gray(0, 0))
        assertEquals(0, gray(1, 0))
        assertEquals(70, gray(0, 3))
        assertEquals(30, gray(1, 3))
    }

    @Test
    fun cameraOptionsAreLabeledAndCycle() {
        val main = com.kevinhorecka.pulse.camera.CameraOption("0", null, null)
        val wide = com.kevinhorecka.pulse.camera.CameraOption(
            "0", "2", com.kevinhorecka.pulse.camera.CameraOption.equivalentFocal(2.2f, 6.4f),
        )
        assertEquals("0/2", wide.key)
        assertEquals("Lens 2 (ultra-wide 12 mm)", wide.label)
        val all = listOf(main, wide)
        assertEquals(wide, com.kevinhorecka.pulse.camera.CameraOption.next(all, "0"))
        assertEquals(main, com.kevinhorecka.pulse.camera.CameraOption.next(all, "0/2"))
        // A remembered camera that no longer exists starts from the first one.
        assertEquals(main, com.kevinhorecka.pulse.camera.CameraOption.next(all, "9"))
    }
}
