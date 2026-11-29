package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.face.FaceAnalyzer
import com.example.face.FaceEmbedder
import com.example.face.FaceModelProvider
import com.example.face.FaceMode
import com.example.face.FaceProfileStore
import com.example.face.FaceSession
import com.example.face.FaceUi
import com.example.ui.theme.StatusOffline
import com.example.ui.theme.StatusOnline
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Màn hình quét khuôn mặt bằng camera trước (toàn màn hình).
 *  - ENROLL: đăng ký khuôn mặt chủ nhà (lấy 5 mẫu) rồi lưu vào máy.
 *  - VERIFY: so với khuôn mặt đã đăng ký + bắt chớp mắt để chống dùng ảnh chụp.
 * Kết quả trả qua onResult(thànhCông, thôngBáo).
 */
@Composable
fun FaceScanDialog(
  mode: FaceMode,
  threshold: Float,
  title: String,
  onDismiss: () -> Unit,
  onResult: (Boolean, String) -> Unit
) {
  val ctx = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val store = remember { FaceProfileStore(ctx) }

  // ---- Quyền camera
  var camGranted by remember {
    mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
  }
  val camLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { camGranted = it }
  LaunchedEffect(Unit) { if (!camGranted) camLauncher.launch(Manifest.permission.CAMERA) }

  // ---- Nạp model nhận diện trên luồng nền (assets hoặc model đã tải về)
  var embedder by remember { mutableStateOf<FaceEmbedder?>(null) }
  var modelMissing by remember { mutableStateOf(false) }
  var modelVersion by remember { mutableIntStateOf(0) }          // Tăng lên khi vừa tải/nhập model xong -> nạp lại
  var downloading by remember { mutableStateOf(false) }
  var downloadText by remember { mutableStateOf("") }
  val scope = rememberCoroutineScope()

  // Tải model từ Internet (thử nhiều nguồn)
  fun startDownload() {
    if (downloading) return
    downloading = true
    downloadText = "Đang chuẩn bị tải model..."
    scope.launch {
      val name = FaceModelProvider.download(ctx) { msg -> downloadText = msg }
      downloading = false
      if (name != null) { downloadText = "Đã tải $name"; modelVersion++ }
      else downloadText = "Không tải được model từ Internet. Hãy kiểm tra mạng rồi thử lại, hoặc chọn file .tflite có sẵn trong máy."
    }
  }
  // Chọn file .tflite trong máy
  val pickModel = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    if (uri != null) scope.launch {
      downloading = true
      downloadText = "Đang kiểm tra file..."
      val name = FaceModelProvider.importFrom(ctx, uri)
      downloading = false
      if (name != null) { downloadText = "Đã nhập $name"; modelVersion++ }
      else downloadText = "File không phải model nhận diện khuôn mặt TFLite hợp lệ"
    }
  }

  LaunchedEffect(modelVersion) {
    val e = withContext(Dispatchers.IO) { FaceEmbedder.load(ctx) }
    if (e == null) {
      modelMissing = true
      if (modelVersion == 0) startDownload()        // Lần đầu thiếu model: tự tải luôn
    } else {
      modelMissing = false
      embedder = e
    }
  }

  // ---- Trạng thái quét (cập nhật từ luồng phân tích camera)
  val uiFlow = remember { MutableStateFlow(FaceUi("Đang mở camera...")) }
  val ui by uiFlow.collectAsStateWithLifecycle()
  var session by remember { mutableStateOf<FaceSession?>(null) }
  var timedOut by remember { mutableStateOf(false) }

  // ---- Mở camera khi đã có quyền và model
  val previewView = remember {
    PreviewView(ctx).apply {
      implementationMode = PreviewView.ImplementationMode.COMPATIBLE   // TextureView -> cắt được hình tròn
      scaleType = PreviewView.ScaleType.FILL_CENTER
    }
  }
  val emb = embedder
  // Đóng model khi thoát màn hình (khai báo TRƯỚC hiệu ứng camera để được huỷ SAU camera)
  DisposableEffect(emb) { onDispose { emb?.close() } }

  DisposableEffect(camGranted, emb) {
    if (!camGranted || emb == null) return@DisposableEffect onDispose { }
    val enrolled = store.load(emb.modelName)
    val s = FaceSession(mode, enrolled, threshold)
    session = s
    if (mode == FaceMode.VERIFY && enrolled.isEmpty()) {
      uiFlow.value = FaceUi("Chưa đăng ký khuôn mặt", done = true, success = false)
      return@DisposableEffect onDispose { }
    }
    val executor = Executors.newSingleThreadExecutor()
    val analyzer = FaceAnalyzer(emb) { obs ->
      if (!s.finished && !timedOut) uiFlow.value = s.onObservation(obs, System.currentTimeMillis())
    }
    val providerFuture = ProcessCameraProvider.getInstance(ctx)
    providerFuture.addListener({
      try {
        val provider = providerFuture.get()
        val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
        val analysis = ImageAnalysis.Builder()
          .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)    // Bận thì bỏ khung cũ
          .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
          .build()
          .also { it.setAnalyzer(executor, analyzer) }
        provider.unbindAll()
        provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_FRONT_CAMERA, preview, analysis)
      } catch (e: Exception) {
        uiFlow.value = FaceUi("Không mở được camera trước: ${e.message}", done = true)
      }
    }, ContextCompat.getMainExecutor(ctx))

    onDispose {
      try { providerFuture.get().unbindAll() } catch (_: Exception) {}
      executor.shutdown()
      try { executor.awaitTermination(500, TimeUnit.MILLISECONDS) } catch (_: Exception) {}  // Chờ khung đang xử lý xong
      analyzer.close()
    }
  }

  // ---- Giới hạn 20 giây
  LaunchedEffect(emb, camGranted) {
    if (emb == null || !camGranted) return@LaunchedEffect
    delay(20_000)
    if (!uiFlow.value.done) {
      timedOut = true
      uiFlow.value = FaceUi("Hết thời gian, vui lòng thử lại", done = true)
    }
  }

  // ---- Kết thúc: lưu mẫu (đăng ký) và báo kết quả
  LaunchedEffect(ui.done) {
    if (!ui.done) return@LaunchedEffect
    if (ui.success && mode == FaceMode.ENROLL) {
      val s = session; val e = embedder
      if (s != null && e != null) store.save(s.samples.toList(), e.modelName)
    }
    delay(if (ui.success) 700 else 1500)
    onResult(ui.success, ui.message)
  }

  Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
      Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
      ) {
        Text(title, style = MaterialTheme.typography.headlineSmall)
        Text(
          if (mode == FaceMode.ENROLL) "Đăng ký khuôn mặt chủ nhà" else "Nhìn vào camera và chớp mắt",
          style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(28.dp))

        when {
          !camGranted -> StatusBlock(Icons.Filled.CameraAlt, "Cần quyền Camera để quét khuôn mặt") {
            Button(onClick = { camLauncher.launch(Manifest.permission.CAMERA) }) { Text("Cấp quyền Camera") }
          }
          modelMissing -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
            // Chưa có model: tải tự động / chọn file
            if (downloading) {
              CircularProgressIndicator(Modifier.size(56.dp))
              Spacer(Modifier.height(16.dp))
              Text("Lần đầu dùng: đang tải model nhận diện khuôn mặt", style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center)
              Spacer(Modifier.height(6.dp))
              Text(downloadText, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
              StatusBlock(Icons.Filled.ErrorOutline, downloadText.ifBlank { "Chưa có model nhận diện khuôn mặt" }) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                  Button(onClick = { startDownload() }) { Text("Tải model (cần Internet)") }
                  Spacer(Modifier.height(8.dp))
                  OutlinedButton(onClick = { pickModel.launch(arrayOf("*/*")) }) { Text("Chọn file .tflite trong máy") }
                }
              }
            }
          }
          emb == null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(Modifier.size(56.dp))
            Spacer(Modifier.height(12.dp))
            Text("Đang nạp model nhận diện...", style = MaterialTheme.typography.bodyMedium)
          }
          else -> {
            // Khung camera tròn + vòng tiến trình
            val ringColor = when {
              ui.done && ui.success -> StatusOnline
              ui.done -> StatusOffline
              else -> MaterialTheme.colorScheme.primary
            }
            Box(contentAlignment = Alignment.Center) {
              CircularProgressIndicator(
                progress = { ui.progress },
                modifier = Modifier.size(292.dp),
                color = ringColor,
                strokeWidth = 6.dp
              )
              AndroidView(
                factory = { previewView },
                modifier = Modifier.size(264.dp).clip(CircleShape).border(BorderStroke(2.dp, ringColor), CircleShape)
              )
              if (ui.done) {
                Icon(
                  if (ui.success) Icons.Filled.CheckCircle else Icons.Filled.ErrorOutline,
                  contentDescription = null, tint = ringColor, modifier = Modifier.size(96.dp)
                )
              }
            }
            Spacer(Modifier.height(24.dp))
            Text(ui.message, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            Spacer(Modifier.height(6.dp))
            if (mode == FaceMode.VERIFY) {
              Text(
                (if (ui.blinkDone) "✓ Đã chớp mắt" else "○ Chưa chớp mắt") +
                  (ui.score?.let { "   ·   Độ giống ${String.format(Locale.US, "%.2f", it)} / ${String.format(Locale.US, "%.2f", threshold)}" } ?: ""),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
              )
            }
          }
        }

        Spacer(Modifier.height(28.dp))
        OutlinedButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth(0.6f)) { Text("Huỷ") }
      }
    }
  }
}

/** Khối thông báo lỗi / thiếu quyền ở giữa màn hình. */
@Composable
private fun StatusBlock(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, action: @Composable () -> Unit) {
  Column(horizontalAlignment = Alignment.CenterHorizontally) {
    Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(72.dp))
    Spacer(Modifier.height(12.dp))
    Text(text, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
    Spacer(Modifier.height(16.dp))
    action()
  }
}
