package com.kevinhorecka.pulse.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.foundation.Image
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kevinhorecka.pulse.BuildConfig
import com.kevinhorecka.pulse.camera.PpgCamera
import com.kevinhorecka.pulse.data.Reading
import com.kevinhorecka.pulse.dsp.MeasurementResult
import com.kevinhorecka.pulse.dsp.Phase
import com.kevinhorecka.pulse.dsp.SessionSnapshot
import com.kevinhorecka.pulse.dsp.Thumbnail
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private val Accent = Color(0xFFE5484D)
private val Muted = Color(0xFF9B95A3)
private val Card = Color(0xFF1E1A22)

private val colors = darkColorScheme(
    primary = Accent,
    onPrimary = Color.White,
    background = Color(0xFF121014),
    surface = Color(0xFF121014),
    surfaceVariant = Card,
    onSurface = Color(0xFFEDE9F0),
    onSurfaceVariant = Muted,
    secondaryContainer = Color(0xFF4A2326),
    onSecondaryContainer = Color.White,
)

@Composable
fun PulseApp(vm: PulseViewModel) {
    MaterialTheme(colorScheme = colors) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Box(Modifier.safeDrawingPadding()) {
                when (vm.screen.collectAsState().value) {
                    Screen.Measure -> MeasureScreen(vm)
                    Screen.Result -> ResultScreen(vm)
                    Screen.History -> HistoryScreen(vm)
                }
            }
        }
    }
}

// ------------------------------------------------------------------------ measure

@Composable
private fun MeasureScreen(vm: PulseViewModel) {
    val context = LocalContext.current
    val running by vm.running.collectAsState()
    val snap by vm.snapshot.collectAsState()
    val caps by vm.caps.collectAsState()
    val thumbnail by vm.thumbnail.collectAsState()
    val cameras by vm.cameras.collectAsState()
    val activeCamera by vm.activeCamera.collectAsState()
    val cameraKey by vm.cameraKey.collectAsState()
    var denied by remember { mutableStateOf(false) }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        denied = !ok
        if (ok) vm.start(Source.Camera)
    }
    fun startCamera() {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) vm.start(Source.Camera) else permission.launch(Manifest.permission.CAMERA)
    }

    if (running == Source.Camera) CameraBinding(vm, snap.lockExposure, cameraKey)
    val view = LocalView.current
    SideEffect { view.keepScreenOn = running != null }

    Column(
        Modifier.fillMaxSize().padding(horizontal = 20.dp).verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Pulse", fontSize = 22.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            TextButton(onClick = { vm.show(Screen.History) }, enabled = running == null) { Text("History") }
        }

        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(140.dp)) {
                HeartWindow(
                    thumbnail,
                    fingerPresent = running != null && snap.fingerPresent,
                    modifier = Modifier.size(width = 120.dp, height = 110.dp),
                )
                if (cameras.size > 1 && running != Source.Simulated) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        activeCamera?.label ?: "",
                        color = Muted, fontSize = 11.sp, textAlign = TextAlign.Center, maxLines = 1,
                    )
                    TextButton(onClick = { vm.nextCamera() }) { Text("Switch lens", fontSize = 13.sp) }
                }
            }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    snap.bpm?.toString() ?: "--",
                    fontSize = 96.sp,
                    fontWeight = FontWeight.Light,
                    color = if (snap.bpm != null) MaterialTheme.colorScheme.onSurface else Muted,
                )
                Text("BPM", color = Muted, fontSize = 14.sp)
            }
        }

        Spacer(Modifier.height(16.dp))
        Text(
            statusText(running != null, snap, denied),
            textAlign = TextAlign.Center,
            fontSize = 16.sp,
            modifier = Modifier.fillMaxWidth().height(72.dp),
        )

        Spacer(Modifier.height(8.dp))
        Waveform(snap, Modifier.fillMaxWidth().height(140.dp))

        Spacer(Modifier.height(16.dp))
        QualityRow(snap.confidence, show = snap.phase == Phase.Measuring && snap.waveform.isNotEmpty())

        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            LinearProgressIndicator(
                progress = { (snap.measuredSeconds / snap.targetSeconds).toFloat().coerceIn(0f, 1f) },
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(12.dp))
            Text("${snap.measuredSeconds.toInt()} / ${snap.targetSeconds.toInt()} s", color = Muted, fontSize = 13.sp)
        }

        Spacer(Modifier.height(24.dp))
        if (running == null) {
            Button(onClick = { startCamera() }, modifier = Modifier.fillMaxWidth().height(56.dp)) {
                Text("Start", fontSize = 18.sp)
            }
            if (BuildConfig.DEBUG) {
                TextButton(onClick = { vm.start(Source.Simulated) }) { Text("Simulated finger (debug build)") }
            }
        } else {
            OutlinedButton(onClick = { vm.finish() }, modifier = Modifier.fillMaxWidth().height(56.dp)) {
                Text("Stop", fontSize = 18.sp)
            }
        }

        Spacer(Modifier.height(16.dp))
        Diagnostics(running, snap, caps)
        Spacer(Modifier.height(16.dp))
        Text(
            "Not a medical device. A phone camera reads the pulse in your fingertip well " +
                "when you sit still with a warm hand: usually within a few beats per minute of a " +
                "chest strap. Moving, pressing hard, cold fingers or an irregular rhythm make it " +
                "less reliable. If a number matters, check it against a watch or by counting.",
            color = Muted,
            fontSize = 12.sp,
            lineHeight = 16.sp,
        )
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun CameraBinding(vm: PulseViewModel, lockExposure: Boolean, cameraKey: String?) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    // A new camera key means a new PpgCamera: the old one is released and the new one started.
    val camera = remember(cameraKey) {
        PpgCamera(context, owner, vm::onCaps, vm::onFrame, vm::onThumbnail, cameraKey, vm::onCameras)
    }
    DisposableEffect(camera) {
        camera.start()
        onDispose { camera.stop() }
    }
    LaunchedEffect(camera, lockExposure) { camera.setExposureLock(lockExposure) }
}

private fun statusText(running: Boolean, s: SessionSnapshot, denied: Boolean): String = when {
    denied -> "Pulse needs the camera to see the light through your fingertip. Allow it in Settings."
    !running -> "Rest a fingertip lightly over the rear camera and flash, then tap Start."
    s.phase == Phase.NoFinger -> "Cover the camera and flash until the heart glows evenly red. Rest your fingertip lightly, without pressing."
    s.phase == Phase.Settling -> "Hold still. Adjusting the camera…"
    s.clipped -> "Too bright. Ease off the pressure a little."
    s.bpm == null -> "Reading your pulse. Keep still…"
    else -> "Keep still."
}

@Composable
private fun QualityRow(confidence: Double, show: Boolean) {
    val (label, color) = qualityLabel(confidence)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Signal", color = Muted, fontSize = 13.sp, modifier = Modifier.width(56.dp))
        LinearProgressIndicator(
            progress = { if (show) confidence.toFloat() else 0f },
            color = if (show) color else Muted,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(12.dp))
        Text(if (show) label else "–", color = if (show) color else Muted, fontSize = 13.sp, modifier = Modifier.width(44.dp))
    }
}

private fun qualityLabel(c: Double): Pair<String, Color> = when {
    c >= 0.75 -> "good" to Color(0xFF46A758)
    c >= 0.5 -> "fair" to Color(0xFFF5A524)
    else -> "poor" to Accent
}

/**
 * The live trace: one new point per camera frame, newest on the right. Gray where no
 * fingertip was detected, red where it was.
 */
@Composable
private fun Waveform(s: SessionSnapshot, modifier: Modifier) {
    Canvas(modifier.background(Card, RoundedCornerShape(12.dp)).padding(8.dp)) {
        val w = s.live
        val mid = size.height / 2
        if (w.size < 2) {
            drawLine(Muted.copy(alpha = 0.4f), Offset(0f, mid), Offset(size.width, mid), strokeWidth = 2f)
            return@Canvas
        }
        // Scale to the most recent 2.5 s so the trace recovers quickly after a jolt.
        // The floor keeps sensor noise from being blown up into fake beats.
        var max = 0.15f
        for (i in (w.size - 75).coerceAtLeast(0) until w.size) max = maxOf(max, kotlin.math.abs(w[i]))
        val capacity = s.liveCapacity.coerceAtLeast(w.size)
        val dx = size.width / (capacity - 1)
        val x0 = size.width - (w.size - 1) * dx
        fun y(v: Float) = mid - (v / (max * 1.15f)).coerceIn(-1f, 1f) * (size.height / 2)
        val stroke = Stroke(width = 4f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        var start = 0
        while (start < w.size - 1) {
            val on = s.liveFinger[start]
            var end = start
            while (end < w.size - 1 && s.liveFinger[end + 1] == on) end++
            val path = Path()
            path.moveTo(x0 + start * dx, y(w[start]))
            for (i in start + 1..(end + 1).coerceAtMost(w.size - 1)) path.lineTo(x0 + i * dx, y(w[i]))
            drawPath(path, if (on) Accent else Muted.copy(alpha = 0.6f), style = stroke)
            start = end + 1
        }
        drawCircle(if (s.liveFinger.last()) Accent else Muted, 6f, Offset(x0 + (w.size - 1) * dx, y(w.last())))
    }
}

/** The outline of a heart, filling its box. Lobes at the top, point at the bottom. */
private object HeartShape : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Generic(heartPath(size))
}

private fun heartPath(size: Size): Path {
    // The Material "favorite" heart, whose bounds are x 2..22 and y 3..21.35, stretched to fit.
    fun x(v: Float) = (v - 2f) / 20f * size.width
    fun y(v: Float) = (v - 3f) / 18.35f * size.height
    return Path().apply {
        moveTo(x(12f), y(21.35f))
        lineTo(x(10.55f), y(20.03f))
        cubicTo(x(5.4f), y(15.36f), x(2f), y(12.28f), x(2f), y(8.5f))
        cubicTo(x(2f), y(5.42f), x(4.42f), y(3f), x(7.5f), y(3f))
        cubicTo(x(9.24f), y(3f), x(10.91f), y(3.81f), x(12f), y(5.09f))
        cubicTo(x(13.09f), y(3.81f), x(14.76f), y(3f), x(16.5f), y(3f))
        cubicTo(x(19.58f), y(3f), x(22f), y(5.42f), x(22f), y(8.5f))
        cubicTo(x(22f), y(12.28f), x(18.6f), y(15.36f), x(13.45f), y(20.04f))
        close()
    }
}

/**
 * What the camera sees right now, in a heart-shaped window. A well-placed fingertip turns
 * it an even, glowing red. Dark patches or visible room mean the lens or flash is uncovered.
 */
@Composable
private fun HeartWindow(thumb: Thumbnail?, fingerPresent: Boolean, modifier: Modifier) {
    Box(modifier) {
        val image = remember(thumb) {
            thumb?.let {
                android.graphics.Bitmap.createBitmap(it.pixels, it.width, it.height, android.graphics.Bitmap.Config.ARGB_8888)
                    .asImageBitmap()
            }
        }
        if (image != null) {
            Image(
                image,
                contentDescription = "Live camera view",
                contentScale = ContentScale.Crop,
                filterQuality = FilterQuality.Medium,
                modifier = Modifier.fillMaxSize().clip(HeartShape),
            )
        } else {
            Box(Modifier.fillMaxSize().clip(HeartShape).background(Card))
        }
        Canvas(Modifier.fillMaxSize()) {
            drawPath(
                heartPath(size),
                if (fingerPresent) Color(0xFF46A758) else Muted.copy(alpha = 0.7f),
                style = Stroke(width = 3.dp.toPx(), join = StrokeJoin.Round),
            )
        }
    }
}

@Composable
private fun Diagnostics(running: Source?, s: SessionSnapshot, caps: com.kevinhorecka.pulse.camera.CameraCaps?) {
    if (running == null && caps == null) return
    val parts = mutableListOf<String>()
    if (running == Source.Simulated) parts += "simulated"
    if (caps != null) {
        parts += if (caps.hasTorch) "torch on" else "no torch on this camera"
        parts += when {
            !caps.canLockExposure -> "exposure lock unsupported"
            s.lockExposure -> "exposure locked"
            else -> "exposure auto"
        }
        caps.fixedFps?.let { parts += "$it fps" }
    }
    s.stats?.let { parts += "R ${it.r.roundToInt()} G ${it.g.roundToInt()} B ${it.b.roundToInt()}" }
    Text(parts.joinToString(" · "), color = Muted, fontSize = 11.sp, textAlign = TextAlign.Center)
}

// ------------------------------------------------------------------------ result

private val TAGS = listOf("Resting", "After workout", "Morning", "Before bed", "Stressed")

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ResultScreen(vm: PulseViewModel) {
    val r = vm.result.collectAsState().value
    BackHandler { vm.discard() }
    if (r == null) {
        LaunchedEffect(Unit) { vm.discard() }
        return
    }
    var tag by rememberSaveable { mutableStateOf<String?>(null) }
    var keepRaw by rememberSaveable { mutableStateOf(false) }

    Column(
        Modifier.fillMaxSize().padding(20.dp).verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Result", fontSize = 22.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(32.dp))
        if (r.bpm == null) {
            Text("No steady reading", fontSize = 28.sp)
            Spacer(Modifier.height(12.dp))
            Text(
                "The signal never settled enough to trust a number. Try again with your hand " +
                    "resting on a table, the fingertip covering both lens and flash, and no pressing.",
                color = Muted, textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(32.dp))
            Button(onClick = { vm.discard() }, modifier = Modifier.fillMaxWidth().height(56.dp)) { Text("Try again") }
            return@Column
        }

        Text(r.bpm.toString(), fontSize = 96.sp, fontWeight = FontWeight.Light)
        Text("BPM" + if (r.spread >= 0.5) "  ± ${r.spread.roundToInt()}" else "", color = Muted)
        Spacer(Modifier.height(20.dp))
        ResultDetails(r)

        Spacer(Modifier.height(24.dp))
        Text("Tag (optional)", color = Muted, fontSize = 13.sp, modifier = Modifier.fillMaxWidth())
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TAGS.forEach { t ->
                FilterChip(selected = tag == t, onClick = { tag = if (tag == t) null else t }, label = { Text(t) })
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(
            Modifier.fillMaxWidth().clickable { keepRaw = !keepRaw },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = keepRaw, onCheckedChange = { keepRaw = it })
            Text("Also keep the raw signal file (for checking accuracy)", fontSize = 13.sp, color = Muted)
        }

        Spacer(Modifier.height(24.dp))
        Button(onClick = { vm.save(tag, keepRaw) }, modifier = Modifier.fillMaxWidth().height(56.dp)) { Text("Save") }
        TextButton(onClick = { vm.discard() }) { Text("Discard") }
    }
}

@Composable
private fun ResultDetails(r: MeasurementResult) {
    val (label, color) = qualityLabel(r.confidence)
    Column(Modifier.fillMaxWidth().background(Card, RoundedCornerShape(12.dp)).padding(16.dp)) {
        Row {
            Text("Signal quality", color = Muted, modifier = Modifier.weight(1f))
            Text("$label (${(r.confidence * 100).roundToInt()}%)", color = color)
        }
        Spacer(Modifier.height(6.dp))
        Row {
            Text("Measured for", color = Muted, modifier = Modifier.weight(1f))
            Text("${r.measuredSeconds.roundToInt()} s")
        }
        Spacer(Modifier.height(6.dp))
        Row {
            Text("Steady for", color = Muted, modifier = Modifier.weight(1f))
            Text("${(r.stableFraction * 100).roundToInt()}% of it")
        }
        if (r.confidence < 0.5) {
            Spacer(Modifier.height(10.dp))
            Text("Low quality: treat this number as a rough guide only.", color = Accent, fontSize = 13.sp)
        }
    }
}

// ------------------------------------------------------------------------ history

@Composable
private fun HistoryScreen(vm: PulseViewModel) {
    val readings by vm.history.readings.collectAsState()
    var confirm by remember { mutableStateOf<Reading?>(null) }
    BackHandler { vm.show(Screen.Measure) }

    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("History", fontSize = 22.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            TextButton(onClick = { vm.show(Screen.Measure) }) { Text("Done") }
        }
        if (readings.isEmpty()) {
            Spacer(Modifier.height(48.dp))
            Text("No readings yet.", color = Muted, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
            return@Column
        }
        Summary(readings)
        LazyColumn(Modifier.fillMaxSize()) {
            items(readings, key = { it.id }) { r ->
                HistoryRow(r, onDelete = { confirm = r })
                HorizontalDivider(color = Card)
            }
        }
    }

    confirm?.let { r ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("Delete this reading?") },
            text = { Text("${r.bpm} BPM, ${formatTime(r.timestampMillis)}") },
            confirmButton = {
                TextButton(onClick = { vm.deleteReading(r.id); confirm = null }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Keep") } },
        )
    }
}

@Composable
private fun Summary(readings: List<Reading>) {
    val resting = readings.filter { it.tag == "Resting" }.take(7)
    if (resting.size < 2) return
    Text(
        "Last ${resting.size} resting readings average ${resting.map { it.bpm }.average().roundToInt()} BPM",
        color = Muted, fontSize = 13.sp, modifier = Modifier.padding(vertical = 8.dp),
    )
}

@Composable
private fun HistoryRow(r: Reading, onDelete: () -> Unit) {
    val (label, color) = qualityLabel(r.confidence)
    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(r.bpm.toString(), fontSize = 28.sp, modifier = Modifier.width(64.dp))
        Column(Modifier.weight(1f)) {
            Text(formatTime(r.timestampMillis), fontSize = 14.sp)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).background(color, RoundedCornerShape(4.dp)))
                Spacer(Modifier.width(6.dp))
                Text(listOfNotNull(r.tag, "$label signal").joinToString(" · "), color = Muted, fontSize = 13.sp)
            }
        }
        TextButton(onClick = onDelete, colors = ButtonDefaults.textButtonColors(contentColor = Muted)) { Text("Delete") }
    }
}

private fun formatTime(ms: Long): String =
    SimpleDateFormat("EEE d MMM, HH:mm", Locale.getDefault()).format(Date(ms))
