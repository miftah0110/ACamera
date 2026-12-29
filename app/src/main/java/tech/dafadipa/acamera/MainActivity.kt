package tech.dafadipa.acamera

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.hardware.*
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.os.Bundle
import android.provider.MediaStore
import android.util.Range
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.*
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.*
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.atan2

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); setContent { ACameraApp() } }
}

@OptIn(ExperimentalCamera2Interop::class)
@Composable
fun ACameraApp() {
    val ctx = LocalContext.current; val owner = LocalLifecycleOwner.current
    var granted by remember { mutableStateOf(false) }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted = it.values.all { v -> v } }
    LaunchedEffect(Unit) { permLauncher.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)) }

    var mode by remember { mutableStateOf("FOTO") }; var targetZoom by remember { mutableFloatStateOf(1.0f) }
    val smoothZoom by animateFloatAsState(targetValue = targetZoom, animationSpec = spring(dampingRatio = 0.85f, stiffness = 220f), label = "z")
    var minZoom by remember { mutableFloatStateOf(0.6f) }; var maxZoom by remember { mutableFloatStateOf(4.0f) }
    var isFront by remember { mutableStateOf(false) }; var flashOn by remember { mutableStateOf(false) }; var nightOn by remember { mutableStateOf(false) }
    var liveOn by remember { mutableStateOf(true) }; var aiPlusOn by remember { mutableStateOf(true) }; var is4K by remember { mutableStateOf(false) }
    var fps by remember { mutableIntStateOf(60) }; var showDrawer by remember { mutableStateOf(false) }; var showGrid by remember { mutableStateOf(false) }
    var ratioIdx by remember { mutableIntStateOf(0) }; var bokehF by remember { mutableFloatStateOf(2.0f) }; var evVal by remember { mutableFloatStateOf(0f) }
    var isoVal by remember { mutableFloatStateOf(200f) }; var shutterVal by remember { mutableFloatStateOf(120f) }; var lutName by remember { mutableStateOf("Standard") }
    var isRec by remember { mutableStateOf(false) }; var isPaused by remember { mutableStateOf(false) }; var recSec by remember { mutableIntStateOf(0) }
    var wheelOpen by remember { mutableStateOf(false) }; var rollDeg by remember { mutableFloatStateOf(0f) }
    var cameraCtrl by remember { mutableStateOf<CameraControl?>(null) }; var cam2Ctrl by remember { mutableStateOf<Camera2CameraControl?>(null) }
    var imgCap by remember { mutableStateOf<ImageCapture?>(null) }; var vidCap by remember { mutableStateOf<VideoCapture<Recorder>?>(null) }; var activeRec by remember { mutableStateOf<Recording?>(null) }
    val previewView = remember { PreviewView(ctx).apply { scaleType = PreviewView.ScaleType.FILL_CENTER } }
    DisposableEffect(Unit) {
        val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val l = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) { rollDeg = (atan2(e.values[0], e.values[1]) * 180.0 / Math.PI).toFloat() }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        sm.registerListener(l, sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER), SensorManager.SENSOR_DELAY_UI)
        onDispose { sm.unregisterListener(l) }
    }
    LaunchedEffect(isRec, isPaused) { while (isRec && !isPaused) { delay(1000); recSec++ } }
    LaunchedEffect(granted, isFront, is4K, fps) {
        if (!granted) return@LaunchedEffect
        val provider = ProcessCameraProvider.getInstance(ctx).get(); provider.unbindAll()
        val selector = if (isFront) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
        val ic = ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).build()
        val recorder = Recorder.Builder().setQualitySelector(QualitySelector.from(if (is4K) Quality.UHD else Quality.FHD)).setTargetVideoEncodingBitRate(if (is4K) 40_000_000 else 14_000_000).build()
        val vc = VideoCapture.Builder(recorder).setTargetFrameRate(Range(fps, fps)).build()
        val cam = provider.bindToLifecycle(owner, selector, preview, ic, vc)
        cameraCtrl = cam.cameraControl; cam2Ctrl = Camera2CameraControl.from(cam.cameraControl); imgCap = ic; vidCap = vc
        val zRange = Camera2CameraInfo.from(cam.cameraInfo).getCameraCharacteristic(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
        if (zRange != null) { minZoom = zRange.lower; maxZoom = minOf(zRange.upper, 4.0f) }
    }
    LaunchedEffect(smoothZoom, nightOn, mode, isoVal, shutterVal) {
        val c2 = cam2Ctrl ?: return@LaunchedEffect
        val b = CaptureRequestOptions.Builder().setCaptureRequestOption(CaptureRequest.CONTROL_ZOOM_RATIO, smoothZoom.coerceIn(minZoom, maxZoom))
        if (nightOn) b.setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(24, 24))
        if (mode == "PRO") { b.setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF); b.setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, isoVal.toInt()); b.setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, (1_000_000_000L / shutterVal.toLong())) }
        c2.setCaptureRequestOptions(b.build())
    }
    if (!granted) { Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) { Text("Izinkan Kamera & Mikrofon...", color = Color.White) }; return }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView({ previewView }, Modifier.fillMaxSize())
        Box(Modifier.align(Alignment.Center).rotate(-rollDeg).width(96.dp).height(1.5.dp).background(if (abs(rollDeg) < 1.8f) Color(0xFFFFD60A) else Color.White.copy(0.45f)))
        if (showGrid) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.SpaceEvenly) { Box(Modifier.width(1.dp).fillMaxHeight().background(Color.White.copy(0.25f))); Box(Modifier.width(1.dp).fillMaxHeight().background(Color.White.copy(0.25f))) }
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceEvenly) { Box(Modifier.height(1.dp).fillMaxWidth().background(Color.White.copy(0.25f))); Box(Modifier.height(1.dp).fillMaxWidth().background(Color.White.copy(0.25f))) }
        }
        if (ratioIdx == 2 || mode == "CINEMATIC") { Column(Modifier.fillMaxSize()) { Box(Modifier.fillMaxWidth().height(64.dp).background(Color.Black)); Spacer(Modifier.weight(1f)); Box(Modifier.fillMaxWidth().height(64.dp).background(Color.Black)) } }
        Column(Modifier.fillMaxSize().padding(vertical = 10.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IconButton(onClick = { flashOn = !flashOn; cameraCtrl?.enableTorch(flashOn) }, modifier = Modifier.size(34.dp).background(if (flashOn) Color(0xFFFFD60A) else Color.White.copy(0.15f), CircleShape)) { Icon(if (flashOn) Icons.Default.FlashOn else Icons.Default.FlashOff, null, tint = if (flashOn) Color.Black else Color.White, modifier = Modifier.size(16.dp)) }
                IconButton(onClick = { nightOn = !nightOn; fps = if (nightOn) 24 else 60 }, modifier = Modifier.size(34.dp).background(if (nightOn) Color(0xFFFFD60A) else Color.White.copy(0.15f), CircleShape)) { Icon(Icons.Default.NightsStay, null, tint = if (nightOn) Color.Black else Color.White, modifier = Modifier.size(16.dp)) }
                Box(Modifier.size(34.dp).clip(CircleShape).background(if (aiPlusOn) Color(0xFFFFD60A) else Color.White.copy(0.15f)).clickable { aiPlusOn = !aiPlusOn }, contentAlignment = Alignment.Center) { Text("AI+", fontSize = 11.sp, fontWeight = FontWeight.Black, color = if (aiPlusOn) Color.Black else Color.White) }
                if (mode == "FOTO" || mode == "PORTRAIT") { IconButton(onClick = { liveOn = !liveOn }, modifier = Modifier.size(34.dp).background(if (liveOn) Color(0xFFFFD60A) else Color.White.copy(0.15f), CircleShape)) { Icon(Icons.Default.MotionPhotosOn, null, tint = if (liveOn) Color.Black else Color.White, modifier = Modifier.size(16.dp)) } }
                Spacer(Modifier.weight(1f))
                if (isRec) { Text("%02d:%02d".format(recSec / 60, recSec % 60), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.background(Color.Red, RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 4.dp)) }
                Spacer(Modifier.weight(1f))
                Text(if (is4K) "4K" else "HD", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(Color.White.copy(0.18f)).clickable { is4K = !is4K }.padding(horizontal = 9.dp, vertical = 5.dp))
                Text("$fps", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(Color.White.copy(0.18f)).clickable { fps = if (fps == 60) 30 else 60 }.padding(horizontal = 9.dp, vertical = 5.dp))
                IconButton(onClick = { showDrawer = !showDrawer }, modifier = Modifier.size(34.dp).background(Color.White.copy(0.15f), CircleShape)) { Icon(if (showDrawer) Icons.Default.KeyboardArrowDown else Icons.Default.KeyboardArrowUp, null, tint = Color.White) }
            }
            Column(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(0.92f)))).padding(horizontal = 14.dp, vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (showDrawer) {
                    Column(Modifier.fillMaxWidth().background(Color(0xFF1C1C1E).copy(0.88f), RoundedCornerShape(18.dp)).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround) {
                            Text("Grid", color = if (showGrid) Color(0xFFFFD60A) else Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.clickable { showGrid = !showGrid })
                            Text(listOf("16:9", "4:3", "2.39:1")[ratioIdx], color = if (ratioIdx == 2) Color(0xFFFFD60A) else Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.clickable { ratioIdx = (ratioIdx + 1) % 3 })
                            Text("f/${"%.1f".format(bokehF)}", color = Color(0xFFFFD60A), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf("Standard", "AI Color Splash", "Cinema Halation", "Teal & Orange", "Kodak Gold", "Moody Dark", "Apple Log").forEach { l ->
                                Text(l, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = if (lutName == l) Color.Black else Color.White, modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(if (lutName == l) Color(0xFFFFD60A) else Color.White.copy(0.12f)).clickable { lutName = l }.padding(horizontal = 10.dp, vertical = 5.dp))
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) { Text("EV", color = Color(0xFFFFD60A), fontSize = 11.sp); Slider(value = evVal, onValueChange = { evVal = it; cameraCtrl?.setExposureCompensationIndex((it * 6).toInt()) }, valueRange = -2f..2f, modifier = Modifier.weight(1f)) }
                    }
                }
                if (mode == "CINEMATIC" && !showDrawer) { Row(Modifier.fillMaxWidth().background(Color.White.copy(0.14f), RoundedCornerShape(16.dp)).padding(horizontal = 14.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) { Text("f/${"%.1f".format(bokehF)}", color = Color(0xFFFFD60A), fontSize = 12.sp, fontWeight = FontWeight.Bold); Slider(value = bokehF, onValueChange = { bokehF = it }, valueRange = 1.4f..8.0f, modifier = Modifier.weight(1f)) } }
                if (mode == "PRO") {
                    Column(Modifier.fillMaxWidth().background(Color.White.copy(0.14f), RoundedCornerShape(14.dp)).padding(horizontal = 12.dp, vertical = 4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) { Text("ISO ${isoVal.toInt()}", color = Color.White, fontSize = 11.sp); Slider(value = isoVal, onValueChange = { isoVal = it }, valueRange = 50f..3200f, modifier = Modifier.weight(1f)) }
                        Row(verticalAlignment = Alignment.CenterVertically) { Text("1/${shutterVal.toInt()}s", color = Color.White, fontSize = 11.sp); Slider(value = shutterVal, onValueChange = { shutterVal = it }, valueRange = 24f..500f, modifier = Modifier.weight(1f)) }
                    }
                }
                Row(Modifier.clip(RoundedCornerShape(24.dp)).background(Color.White.copy(0.15f)).border(1.dp, Color.White.copy(0.25f), RoundedCornerShape(24.dp)).pointerInput(Unit) { detectDragGestures(onDragStart = { wheelOpen = true }, onDragEnd = { wheelOpen = false }) { change, drag -> change.consume(); targetZoom = (targetZoom - drag.x / 90f).coerceIn(minZoom, maxZoom) } }.padding(horizontal = 10.dp, vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (wheelOpen) { Text("◀  ${"%.1f".format(smoothZoom)}x  ▶", color = Color(0xFFFFD60A), fontSize = 14.sp, fontWeight = FontWeight.Black, modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp)) }
                    else { listOf(0.6f, 1.0f, 2.0f, 3.5f).forEach { z -> val act = abs(targetZoom - z) < 0.2f; Box(Modifier.size(36.dp).clip(CircleShape).background(if (act) Color.White.copy(0.25f) else Color.Transparent).clickable { targetZoom = z.coerceIn(minZoom, maxZoom) }, contentAlignment = Alignment.Center) { Text(if (act) "${"%.1f".format(smoothZoom).replace(".0", "")}x" else (if (z == 0.6f) "0.6" else if (z == 3.5f) "3.5" else "${z.toInt()}"), color = if (act) Color(0xFFFFD60A) else Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold) } } }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) { listOf("FOTO", "PORTRAIT", "CINEMATIC", "VIDEO", "DUAL", "PRO").forEach { m -> Text(m, fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = if (mode == m) Color(0xFFFFD60A) else Color.White.copy(0.6f), modifier = Modifier.clickable { mode = m; showDrawer = false }) } }
                Row(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 4.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(Color.White.copy(0.15f)), contentAlignment = Alignment.Center) { Icon(Icons.Default.PhotoLibrary, null, tint = Color.White) }
                    Box(Modifier.size(72.dp).border(3.5.dp, Color.White, CircleShape).clickable {
                        if (mode == "FOTO" || mode == "PORTRAIT") {
                            val cv = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, "ACam_${System.currentTimeMillis()}"); put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg") }
                            imgCap?.takePicture(ImageCapture.OutputFileOptions.Builder(ctx.contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv).build(), Executors.newSingleThreadExecutor(), object : ImageCapture.OnImageSavedCallback { override fun onImageSaved(r: ImageCapture.OutputFileResults) { ctx.mainExecutor.execute { Toast.makeText(ctx, "Foto HD Tersimpan!", Toast.LENGTH_SHORT).show() } }; override fun onError(e: ImageCaptureException) {} })
                        } else {
                            if (!isRec) {
                                val cv = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, "ACam_${System.currentTimeMillis()}"); put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4") }
                                activeRec = vidCap?.output?.prepareRecording(ctx, MediaStoreOutputOptions.Builder(ctx.contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI).setContentValues(cv).build())?.withAudioEnabled()?.start(ContextCompat.getMainExecutor(ctx)) { ev -> if (ev is VideoRecordEvent.Finalize) { isRec = false; isPaused = false; recSec = 0; Toast.makeText(ctx, "MP4 Anti-Blur WA Tersimpan!", Toast.LENGTH_SHORT).show() } }
                                isRec = true
                            } else { activeRec?.stop(); activeRec = null }
                        }
                    }, contentAlignment = Alignment.Center) { Box(Modifier.size(if (isRec) 28.dp else 58.dp).clip(if (isRec) RoundedCornerShape(8.dp) else CircleShape).background(if (mode == "FOTO" || mode == "PORTRAIT") Color.White else Color.Red)) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (isRec) { IconButton(onClick = { isPaused = !isPaused; if (isPaused) activeRec?.pause() else activeRec?.resume() }, modifier = Modifier.size(44.dp).background(Color.White.copy(0.18f), CircleShape)) { Icon(if (isPaused) Icons.Default.PlayArrow else Icons.Default.Pause, null, tint = Color(0xFFFFD60A)) } }
                        IconButton(onClick = { isFront = !isFront; targetZoom = 1.0f }, modifier = Modifier.size(44.dp).background(Color.White.copy(0.18f), CircleShape)) { Icon(Icons.Default.Cameraswitch, null, tint = Color.White) }
                    }
                }
            }
        }
    }
}
