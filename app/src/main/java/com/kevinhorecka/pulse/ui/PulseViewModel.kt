package com.kevinhorecka.pulse.ui

import android.app.Application
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.kevinhorecka.pulse.camera.CameraCaps
import com.kevinhorecka.pulse.camera.CameraOption
import com.kevinhorecka.pulse.data.HistoryStore
import com.kevinhorecka.pulse.data.Reading
import com.kevinhorecka.pulse.dsp.FrameStats
import com.kevinhorecka.pulse.dsp.MeasurementResult
import com.kevinhorecka.pulse.dsp.MeasurementSession
import com.kevinhorecka.pulse.dsp.Phase
import com.kevinhorecka.pulse.dsp.SessionSnapshot
import com.kevinhorecka.pulse.dsp.SyntheticPpg
import com.kevinhorecka.pulse.dsp.Thumbnail
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class Screen { Measure, Result, History }

enum class Source { Camera, Simulated }

class PulseViewModel(app: Application) : AndroidViewModel(app) {
    val history = HistoryStore(app)

    private val _screen = MutableStateFlow(Screen.Measure)
    val screen: StateFlow<Screen> = _screen.asStateFlow()

    /** Non-null while measuring; says where frames come from. */
    private val _running = MutableStateFlow<Source?>(null)
    val running: StateFlow<Source?> = _running.asStateFlow()

    private val _snapshot = MutableStateFlow(SessionSnapshot.idle(TARGET_SECONDS))
    val snapshot: StateFlow<SessionSnapshot> = _snapshot.asStateFlow()

    private val _caps = MutableStateFlow<CameraCaps?>(null)
    val caps: StateFlow<CameraCaps?> = _caps.asStateFlow()

    /** The latest tiny camera picture, for the heart-shaped window. Null when not running. */
    private val _thumbnail = MutableStateFlow<Thumbnail?>(null)
    val thumbnail: StateFlow<Thumbnail?> = _thumbnail.asStateFlow()

    private val prefs = app.getSharedPreferences("pulse", android.content.Context.MODE_PRIVATE)

    /** The rear camera chosen with "Switch lens", remembered between launches. */
    private val _cameraKey = MutableStateFlow(prefs.getString(KEY_CAMERA, null))
    val cameraKey: StateFlow<String?> = _cameraKey.asStateFlow()

    /** Rear cameras found the last time the camera started, and the one in use. */
    private val _cameras = MutableStateFlow<List<CameraOption>>(emptyList())
    val cameras: StateFlow<List<CameraOption>> = _cameras.asStateFlow()
    private val _activeCamera = MutableStateFlow<CameraOption?>(null)
    val activeCamera: StateFlow<CameraOption?> = _activeCamera.asStateFlow()

    private val _result = MutableStateFlow<MeasurementResult?>(null)
    val result: StateFlow<MeasurementResult?> = _result.asStateFlow()

    private val lock = Any()
    private var session: MeasurementSession? = null
    private var finishedSession: MeasurementSession? = null
    private var simJob: Job? = null
    private val main = Handler(Looper.getMainLooper())

    init {
        viewModelScope.launch { history.load() }
    }

    fun start(source: Source) {
        synchronized(lock) { session = MeasurementSession(targetSeconds = TARGET_SECONDS) }
        _snapshot.value = SessionSnapshot.idle(TARGET_SECONDS)
        _result.value = null
        _running.value = source
        if (source == Source.Simulated) startSimulation()
    }

    /** Called from the camera thread for every frame. */
    fun onFrame(timestampNanos: Long, stats: FrameStats) = onFrame(timestampNanos / 1e9, stats)

    private fun onFrame(t: Double, stats: FrameStats) {
        val snap = synchronized(lock) { session?.onFrame(t, stats) } ?: return
        _snapshot.value = snap
        if (snap.phase == Phase.Done) main.post { finish() }
    }

    /** Called from the camera thread for every frame. */
    fun onThumbnail(thumb: Thumbnail) {
        if (_running.value != null) _thumbnail.value = thumb
    }

    fun onCameras(options: List<CameraOption>, active: CameraOption?) {
        _cameras.value = options
        _activeCamera.value = active
    }

    /** Move to the next rear camera. While measuring, the camera restarts on it. */
    fun nextCamera() {
        val next = CameraOption.next(_cameras.value, _activeCamera.value?.key ?: _cameraKey.value) ?: return
        _activeCamera.value = next
        _cameraKey.value = next.key
        prefs.edit().putString(KEY_CAMERA, next.key).apply()
    }

    fun onCaps(caps: CameraCaps) {
        _caps.value = caps
    }

    /** Stop button, or the 30 seconds are up. */
    fun finish() {
        val s = synchronized(lock) { session.also { session = null } } ?: return
        simJob?.cancel()
        _running.value = null
        _thumbnail.value = null
        _result.value = s.stop()
        finishedSession = s
        _screen.value = Screen.Result
    }

    /** Leaving mid-measurement (app backgrounded): drop it rather than keep the torch on. */
    fun cancel() {
        synchronized(lock) { session = null }
        simJob?.cancel()
        _running.value = null
        _thumbnail.value = null
        _snapshot.value = SessionSnapshot.idle(TARGET_SECONDS)
    }

    fun save(tag: String?, keepRaw: Boolean) {
        val r = _result.value ?: return
        val bpm = r.bpm ?: return
        val now = System.currentTimeMillis()
        val raw = if (keepRaw) finishedSession?.rawCsv() else null
        viewModelScope.launch {
            history.add(Reading(now, now, bpm, r.confidence, r.spread, r.measuredSeconds, tag))
            if (raw != null) saveRaw(raw, now, bpm)
        }
        discard()
    }

    /** Raw frames go where `adb pull` can reach them, for replaying in the unit tests. */
    private fun saveRaw(csv: String, now: Long, bpm: Int) {
        val dir = getApplication<Application>().getExternalFilesDir("recordings") ?: return
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(now))
        File(dir, "pulse-$stamp-app$bpm.csv").writeText(csv)
    }

    fun discard() {
        _result.value = null
        finishedSession = null
        _snapshot.value = SessionSnapshot.idle(TARGET_SECONDS)
        _screen.value = Screen.Measure
    }

    fun deleteReading(id: Long) {
        viewModelScope.launch { history.delete(id) }
    }

    fun show(screen: Screen) {
        _screen.value = screen
    }

    /** Debug builds only: a fake fingertip at 72 BPM, so the UI can be checked on an emulator. */
    private fun startSimulation() {
        _caps.value = CameraCaps(hasTorch = true, canLockExposure = true, fixedFps = 30)
        simJob?.cancel()
        simJob = viewModelScope.launch {
            val gen = SyntheticPpg(bpm = 72.0, seed = (System.nanoTime() % 1000).toInt())
            val t0 = System.nanoTime()
            while (true) {
                val t = (System.nanoTime() - t0) / 1e9
                val frame = if (t < 1.5) gen.roomFrame() else gen.fingerFrame(t)
                onFrame(t, frame)
                // Exaggerate the pulse so the simulated window visibly throbs.
                val r = if (t < 1.5) frame.r else 190 + (frame.r - 190) * 8
                onThumbnail(Thumbnail.solid(r, frame.g, frame.b))
                delay(33)
            }
        }
    }

    override fun onCleared() {
        simJob?.cancel()
    }

    companion object {
        const val TARGET_SECONDS = 30.0
        private const val KEY_CAMERA = "camera"
    }
}
