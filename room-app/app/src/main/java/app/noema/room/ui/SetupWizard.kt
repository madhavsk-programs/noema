package app.noema.room.ui

import androidx.compose.foundation.layout.fillMaxHeight
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.BatteryManager
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.noema.room.vision.VisionPipeline
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

private val Orange = Color(0xFFF28C28)
private val Cream = Color(0xFFFFF8EE)
private val Ink = Color(0xFF14110F)
private val Good = Color(0xFF4CAF50)
private val Warn = Color(0xFFFFC107)

/**
 * First-time setup: shows the camera with live checks so the phone is placed well
 * (baby or doll in view, enough light, a quiet-enough room, charging). Nothing is sent anywhere.
 */
@Composable
fun SetupWizard(onDone: () -> Unit) {
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var babyInView by remember { mutableStateOf(false) }
    var brightness by remember { mutableStateOf(-1.0) }
    var noiseDb by remember { mutableStateOf(-1.0) }
    var charging by remember { mutableStateOf(isCharging(ctx)) }
    val executor = remember { Executors.newSingleThreadExecutor() }
    val detector = remember {
        runCatching {
            ObjectDetector.createFromOptions(ctx, ObjectDetector.ObjectDetectorOptions.builder()
                .setBaseOptions(BaseOptions.builder().setModelAssetPath(VisionPipeline.MODEL).build())
                .setRunningMode(RunningMode.IMAGE).setScoreThreshold(0.35f).setMaxResults(5).build())
        }.getOrNull()
    }
    var providerRef by remember { mutableStateOf<ProcessCameraProvider?>(null) }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            measureNoise { noiseDb = it }
        }
    }
    LaunchedEffect(Unit) {
        while (isActive) {
            charging = isCharging(ctx)
            delay(2000)
        }
    }

    // Landscape (the room phone lies on its side): the camera on the left, the checklist and Start on the right.
    androidx.compose.foundation.layout.Row(Modifier.fillMaxSize().padding(20.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp)) {
    Column(Modifier.weight(1.3f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Set up the room phone", color = Orange, fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Text("Place it 1 to 1.5 m from the cot, a little above it, looking down at the whole cot.", color = Cream)
        AndroidView(
            modifier = Modifier.fillMaxWidth().weight(1f).clip(MaterialTheme.shapes.large),
            factory = { c ->
                val view = PreviewView(c)
                val future = ProcessCameraProvider.getInstance(c)
                future.addListener({
                    val provider = future.get()
                    providerRef = provider
                    val preview = Preview.Builder().build().also { it.surfaceProvider = view.surfaceProvider }
                    var lastDetect = 0L
                    val analysis = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                    analysis.setAnalyzer(executor) { image ->
                        val y = image.planes[0]
                        var sum = 0L
                        var n = 0
                        for (row in 0 until image.height step 16) for (col in 0 until image.width step 16) {
                            sum += y.buffer.get(row * y.rowStride + col * y.pixelStride).toInt() and 0xFF
                            n++
                        }
                        brightness = sum.toDouble() / max(1, n)
                        val now = System.currentTimeMillis()
                        if (detector != null && now - lastDetect > 500) {
                            lastDetect = now
                            val bmp = image.toBitmap()
                            val rot = image.imageInfo.rotationDegrees
                            val upright = if (rot == 0) bmp else android.graphics.Bitmap.createBitmap(
                                bmp, 0, 0, bmp.width, bmp.height, android.graphics.Matrix().apply { postRotate(rot.toFloat()) }, true)
                            val res = detector.detect(BitmapImageBuilder(upright).build())
                            babyInView = res.detections().any { d ->
                                d.categories().firstOrNull()?.categoryName() in (if (app.noema.room.vision.BABY_IS_TOY) app.noema.room.vision.TOY_CLASSES else app.noema.room.vision.TOY_CLASSES + "person")
                            }
                        }
                        image.close()
                    }
                    provider.unbindAll()
                    provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                }, ContextCompat.getMainExecutor(c))
                view
            },
        )
    }
    Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(androidx.compose.foundation.rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Check(if (app.noema.room.vision.BABY_IS_TOY) "Baby (the plush) is in view" else "Baby (or doll) is in view", babyInView, if (babyInView) "Found" else "Point the camera at the cot")
        Check("Enough light", brightness in 35.0..230.0,
            when {
                brightness < 0 -> "Checking..."
                brightness < 35 -> "Too dark: switch on a small lamp, or night mode will be blurry"
                brightness > 230 -> "Too bright: avoid pointing at a window"
                else -> "Good"
            })
        Check("Room is quiet enough to hear crying", noiseDb in 0.0..60.0,
            if (noiseDb < 0) "Listening..." else "${noiseDb.toInt()} dB${if (noiseDb > 60) ": move the phone away from the TV or fan" else ""}")
        Check("Phone is charging", charging, if (charging) "Good" else "Plug it in: monitoring runs all day")
        Spacer(Modifier.height(4.dp))
        Button(
            onClick = {
                runCatching { providerRef?.unbindAll() }
                onDone()
            },
            modifier = Modifier.fillMaxWidth().height(56.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Orange, contentColor = Ink),
        ) { Text("Start monitoring", fontSize = 18.sp) }
    }
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { providerRef?.unbindAll() }
            executor.shutdown()
            detector?.close()
        }
    }
}

@Composable
private fun Check(title: String, ok: Boolean, detail: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(16.dp).clip(CircleShape).background(if (ok) Good else Warn))
        Spacer(Modifier.size(12.dp))
        Column {
            Text(title, color = Cream, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text(detail, color = Cream.copy(alpha = 0.7f), fontSize = 13.sp)
        }
    }
}

private fun isCharging(ctx: Context): Boolean {
    val b = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    return (b?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
}

/** Measures room loudness for ~1 minute (same scale as the monitor). Stops when the wizard closes. */
@SuppressLint("MissingPermission")
private suspend fun measureNoise(onLevel: (Double) -> Unit) {
    val rate = 16_000
    val size = max(AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT), 8000 * 4)
    val rec = runCatching {
        AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT, size)
    }.getOrNull() ?: return
    if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); return }
    val buf = FloatArray(8000)
    try {
        rec.startRecording()
        repeat(120) {
            val n = rec.read(buf, 0, buf.size, AudioRecord.READ_BLOCKING)
            if (n > 0) {
                var s = 0.0
                for (i in 0 until n) s += buf[i] * buf[i]
                onLevel((20 * log10(max(sqrt(s / n), 1e-6)) + 94).coerceIn(0.0, 130.0))
            }
            delay(1)
        }
    } finally {
        rec.stop()
        rec.release()
    }
}
