package com.example.ui.screens

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.pm.PackageManager
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.theme.StatusOffline
import com.example.ui.theme.StatusOnline
import com.example.viewmodel.VoiceOutcome
import com.example.voice.VoiceRecognizer
import com.example.voice.VoiceState
import kotlinx.coroutines.delay

/**
 * Hộp thoại điều khiển bằng giọng nói.
 * Mở ra là bắt đầu nghe ngay; người dùng nói "Bật đèn", "Tắt đèn 2"...
 * onCommand nhận các phương án câu chữ, thực hiện lệnh và trả về kết quả để hiển thị.
 */
@Composable
fun VoiceDialog(
  onDismiss: () -> Unit,
  onCommand: (List<String>) -> VoiceOutcome,
  onSpeak: (String) -> Unit
) {
  val ctx = LocalContext.current
  val recognizer = remember { VoiceRecognizer(ctx) }
  val state by recognizer.state.collectAsStateWithLifecycle()
  var outcome by remember { mutableStateOf<VoiceOutcome?>(null) }

  // ---- Quyền micro
  var micGranted by remember {
    mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
  }
  val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
    micGranted = ok
    if (ok) { outcome = null; recognizer.start() }
  }

  // ---- Phương án dự phòng: hộp thoại giọng nói của Google
  val systemDialog = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
    val list = res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS).orEmpty()
    if (res.resultCode == Activity.RESULT_OK && list.isNotEmpty()) {
      outcome = onCommand(list)
    }
  }
  fun openSystemDialog() {
    try {
      recognizer.cancel()
      systemDialog.launch(VoiceRecognizer.buildIntent(ctx, withPrompt = true))
    } catch (_: ActivityNotFoundException) {
      outcome = VoiceOutcome(false, "", "Máy không có hộp thoại nhận dạng giọng nói của Google.")
    }
  }

  fun listen() {
    outcome = null
    if (micGranted) recognizer.start() else micLauncher.launch(Manifest.permission.RECORD_AUDIO)
  }

  LaunchedEffect(Unit) { listen() }
  DisposableEffect(Unit) { onDispose { recognizer.destroy() } }

  // ---- Có kết quả nhận dạng -> thực hiện lệnh
  LaunchedEffect(state) {
    val s = state
    if (s is VoiceState.Result) {
      outcome = onCommand(s.candidates)
      recognizer.reset()
    }
  }
  // ---- Thành công: đọc xác nhận rồi tự đóng
  LaunchedEffect(outcome) {
    val o = outcome ?: return@LaunchedEffect
    if (o.success) {
      onSpeak(o.message)
      delay(1600)
      onDismiss()
    }
  }

  Dialog(onDismissRequest = { recognizer.cancel(); onDismiss() }) {
    Surface(shape = RoundedCornerShape(24.dp), tonalElevation = 6.dp) {
      Column(
        Modifier.fillMaxWidth().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp)
      ) {
        Text("Điều khiển bằng giọng nói", style = MaterialTheme.typography.titleLarge)

        val o = outcome
        val s = state
        val listening = s is VoiceState.Listening
        val level = (s as? VoiceState.Listening)?.level ?: 0f

        // ---- Nút micro lớn: vòng ngoài phồng theo độ to giọng nói
        MicBubble(
          listening = listening,
          busy = s is VoiceState.Preparing || s is VoiceState.Processing,
          level = level,
          color = when {
            o?.success == true -> StatusOnline
            o != null || s is VoiceState.Error -> StatusOffline
            else -> MaterialTheme.colorScheme.primary
          },
          icon = when {
            o?.success == true -> Icons.Filled.CheckCircle
            o != null || s is VoiceState.Error -> Icons.Filled.ErrorOutline
            !micGranted -> Icons.Filled.MicOff
            else -> Icons.Filled.Mic
          },
          onClick = { if (listening) recognizer.stop() else listen() }
        )

        // ---- Dòng trạng thái
        val status = when {
          o != null -> o.message
          !micGranted -> "Cần quyền Micro để nghe lệnh."
          s is VoiceState.Preparing -> "Đang mở micro..."
          s is VoiceState.Listening -> if (s.speaking) "Đang nghe..." else "Mời bạn nói"
          s is VoiceState.Processing -> "Đang xử lý..."
          s is VoiceState.Error -> s.message
          else -> "Bấm micro để nói"
        }
        Text(status, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
          fontWeight = if (o != null) FontWeight.SemiBold else FontWeight.Normal,
          color = when {
            o?.success == true -> StatusOnline
            o != null || s is VoiceState.Error -> StatusOffline
            else -> MaterialTheme.colorScheme.onSurface
          })

        // ---- Câu đã nghe được
        val heard = when {
          o != null -> o.heard
          s is VoiceState.Listening -> s.partial
          s is VoiceState.Processing -> s.partial
          else -> ""
        }
        if (heard.isNotBlank()) {
          Text("“$heard”", style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        // ---- Gợi ý câu lệnh
        if (o == null && s !is VoiceState.Error) {
          Text("Ví dụ: \"Bật đèn\" · \"Tắt đèn\" · \"Bật đèn 2\" · \"Tắt đèn 1 và đèn 3\" · \"Tắt tất cả\"",
            style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        // ---- Nút
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
          OutlinedButton(onClick = { recognizer.cancel(); onDismiss() }) { Text("Đóng") }
          when {
            listening -> Button(onClick = { recognizer.stop() }) { Text("Xong") }
            !micGranted -> Button(onClick = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) }) { Text("Cấp quyền Micro") }
            o?.success == true -> Unit
            o != null || s is VoiceState.Error -> Button(onClick = { listen() }) { Text("Nói lại") }
            else -> Unit
          }
        }
        if (s is VoiceState.Error && s.canUseSystemDialog) {
          TextButton(onClick = { openSystemDialog() }) { Text("Dùng hộp thoại giọng nói của Google") }
        }
      }
    }
  }
}

/** Nút micro tròn với vòng sóng phồng theo âm lượng. */
@Composable
private fun MicBubble(
  listening: Boolean,
  busy: Boolean,
  level: Float,
  color: Color,
  icon: androidx.compose.ui.graphics.vector.ImageVector,
  onClick: () -> Unit
) {
  val pulse = rememberInfiniteTransition(label = "pulse")
  val breathe by pulse.animateFloat(
    initialValue = 1f, targetValue = 1.12f,
    animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "breathe"
  )
  val ring by animateFloatAsState(targetValue = if (listening) 1f + 0.45f * level else 1f, label = "ring")

  Box(Modifier.size(150.dp), contentAlignment = Alignment.Center) {
    if (listening) {
      Box(Modifier.size(110.dp).scale(maxOf(ring, breathe)).clip(CircleShape).background(color.copy(alpha = 0.18f)))
    }
    Box(
      Modifier.size(88.dp).clip(CircleShape).background(color).clickable(onClick = onClick),
      contentAlignment = Alignment.Center
    ) {
      if (busy) CircularProgressIndicator(color = Color.White, strokeWidth = 3.dp, modifier = Modifier.size(40.dp))
      else Icon(icon, contentDescription = "Micro", tint = Color.White, modifier = Modifier.size(44.dp))
    }
  }
  Spacer(Modifier.height(2.dp))
}
