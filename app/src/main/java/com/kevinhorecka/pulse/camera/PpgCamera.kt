package com.kevinhorecka.pulse.camera

import android.content.Context
import android.hardware.camera2.CameraManager
import android.os.Build
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.util.Log
import android.util.Range
import android.util.Size
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.kevinhorecka.pulse.dsp.FrameStats
import com.kevinhorecka.pulse.dsp.Thumbnail
import com.kevinhorecka.pulse.dsp.YuvStats
import com.kevinhorecka.pulse.dsp.YuvThumbnail
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** What this phone's rear camera can do, reported honestly on screen. */
data class CameraCaps(
    val hasTorch: Boolean,
    val canLockExposure: Boolean,
    val fixedFps: Int?,
)

/**
 * The rear camera with its torch on, delivering a color summary of every frame.
 *
 * There is no separate preview stream. Instead each analyzed frame is also shrunk to a
 * tiny picture ([onThumbnail]) so the screen can show where the fingertip sits. Frames are
 * small (about 320x240) because only the average color matters. When asked, it locks
 * auto-exposure and white balance, so the camera stops "correcting" the very brightness
 * changes that are the pulse.
 */
@OptIn(ExperimentalCamera2Interop::class)
class PpgCamera(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val onCaps: (CameraCaps) -> Unit,
    private val onFrame: (timestampNanos: Long, stats: FrameStats) -> Unit,
    private val onThumbnail: (Thumbnail) -> Unit = {},
    /** Which rear camera to use ([CameraOption.key]); null means the phone's default. */
    private val preferredKey: String? = null,
    /** The rear cameras found, and the one actually in use. */
    private val onCameras: (options: List<CameraOption>, active: CameraOption?) -> Unit = { _, _ -> },
) {
    private var executor: ExecutorService? = null
    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var analysis: ImageAnalysis? = null
    private var caps = CameraCaps(false, false, null)
    private var locked: Boolean? = null
    private var wantLock = false
    private var stopped = false

    fun start() {
        val exec = Executors.newSingleThreadExecutor().also { executor = it }
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            if (stopped) return@addListener
            try {
                val p = future.get()
                provider = p
                val options = listCameras(p)
                val chosen = options.firstOrNull { it.key == preferredKey } ?: options.firstOrNull()
                onCameras(options, chosen)
                val builder = ImageAnalysis.Builder()
                    .setResolutionSelector(
                        ResolutionSelector.Builder()
                            .setResolutionStrategy(
                                ResolutionStrategy(Size(320, 240), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
                            )
                            .build()
                    )
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                if (chosen?.physicalId != null && Build.VERSION.SDK_INT >= 28) {
                    Camera2Interop.Extender(builder).setPhysicalCameraId(chosen.physicalId)
                }
                val a = builder.build()
                a.setAnalyzer(exec) { image -> analyze(image) }
                analysis = a
                p.unbindAll()
                val selector = if (chosen == null) CameraSelector.DEFAULT_BACK_CAMERA else
                    CameraSelector.Builder()
                        .addCameraFilter { infos -> infos.filter { idOf(it) == chosen.logicalId } }
                        .build()
                val cam = p.bindToLifecycle(lifecycleOwner, selector, a)
                camera = cam
                configure(cam)
            } catch (e: Exception) {
                Log.e(TAG, "camera start failed", e)
                onCaps(CameraCaps(false, false, null))
            }
        }, ContextCompat.getMainExecutor(context))
    }

    private fun idOf(info: CameraInfo): String = Camera2CameraInfo.from(info).cameraId

    /** Every rear camera, then each separate lens behind it where the phone exposes them. */
    private fun listCameras(p: ProcessCameraProvider): List<CameraOption> {
        val manager = context.getSystemService(CameraManager::class.java)
        val out = ArrayList<CameraOption>()
        for (info in p.availableCameraInfos) {
            if (info.lensFacing != CameraSelector.LENS_FACING_BACK) continue
            val id = idOf(info)
            try {
                val ch = manager.getCameraCharacteristics(id)
                out += CameraOption(id, null, equivalent(ch))
                if (Build.VERSION.SDK_INT >= 28) {
                    for (phys in ch.physicalCameraIds.sorted()) {
                        out += CameraOption(id, phys, equivalent(manager.getCameraCharacteristics(phys)))
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "could not read camera $id", e)
                out += CameraOption(id, null, null)
            }
        }
        return out
    }

    private fun equivalent(ch: CameraCharacteristics): Double? = CameraOption.equivalentFocal(
        ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull(),
        ch.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.width,
    )

    private fun configure(cam: Camera) {
        val info = Camera2CameraInfo.from(cam.cameraInfo)
        val hasTorch = cam.cameraInfo.hasFlashUnit()
        val aeLock = info.getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE) == true
        val ranges = info.getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
        // A fixed frame rate keeps sample spacing even. 30 is the norm; take the best fixed one.
        val fixed = ranges?.filter { it.lower == it.upper && it.upper <= 30 }?.maxByOrNull { it.upper }
        caps = CameraCaps(hasTorch, aeLock, fixed?.upper)
        onCaps(caps)

        if (fixed != null) {
            Camera2CameraControl.from(cam.cameraControl).addCaptureRequestOptions(
                CaptureRequestOptions.Builder()
                    .setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(fixed.lower, fixed.upper))
                    .build()
            )
        }
        if (hasTorch) cam.cameraControl.enableTorch(true)
        locked = null
        setExposureLock(wantLock)
    }

    /** Hold exposure and white balance (true) or let the camera adjust again (false). */
    fun setExposureLock(lock: Boolean) {
        wantLock = lock
        val cam = camera ?: return
        if (locked == lock) return
        locked = lock
        if (!caps.canLockExposure && lock) return
        Camera2CameraControl.from(cam.cameraControl).addCaptureRequestOptions(
            CaptureRequestOptions.Builder()
                .setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, lock)
                .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, lock)
                .build()
        )
    }

    private fun analyze(image: ImageProxy) {
        try {
            val planes = image.planes
            val stats = YuvStats.compute(
                image.width, image.height,
                planes[0].buffer, planes[0].rowStride, planes[0].pixelStride,
                planes[1].buffer, planes[2].buffer, planes[1].rowStride, planes[1].pixelStride,
            )
            onFrame(image.imageInfo.timestamp, stats)
            onThumbnail(
                YuvThumbnail.compute(
                    image.width, image.height,
                    planes[0].buffer, planes[0].rowStride, planes[0].pixelStride,
                    planes[1].buffer, planes[2].buffer, planes[1].rowStride, planes[1].pixelStride,
                    image.imageInfo.rotationDegrees,
                )
            )
        } catch (e: Exception) {
            Log.w(TAG, "frame skipped", e)
        } finally {
            image.close()
        }
    }

    fun stop() {
        stopped = true
        try {
            camera?.cameraControl?.enableTorch(false)
        } catch (_: Exception) {
        }
        analysis?.clearAnalyzer()
        provider?.unbindAll()
        camera = null
        analysis = null
        executor?.shutdown()
        executor = null
    }

    companion object {
        private const val TAG = "PpgCamera"
    }
}
