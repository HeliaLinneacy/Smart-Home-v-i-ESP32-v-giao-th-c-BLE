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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.theme.StatusOffline
import com.example.ui.theme.StatusOnline
import com.example.viewmodel.VoiceOutcome
import com.example.voice.VoiceRecognizer
import com.example.voice.VoiceState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Số lần im lặng liên tiếp thì tự tạm dừng nghe (tránh micro bật mãi, tốn pin). */
private const val MAX_SILENT_ROUNDS = 6

/**
 * Hộp thoại điều khiển bằng giọng nói – chế độ nghe liên tục.
 * Mở ra là nghe ngay; nói xong một lệnh thì thực hiện, đọc xác nhận rồi tự nghe tiếp.
 * Hộp thoại chỉ đóng khi người dùng bấm "Đóng".
 *
 * onCommand: nhận các phương án câu chữ, thực hiện lệnh, trả về kết quả.
 * onSpeak:   đọc câu xác nhận, gọi done() khi đọc xong (để micro không nghe lại tiếng của loa).
 */
@Composable
fun VoiceDialog(
  onDismiss: () -> Unit,
  onCommand: (List<String>) -> VoiceOutcome,
  onSpeak: (String, () -> Unit) -> Unit
) {
  val ctx = LocalContext.current
  val scope = rememberCoroutineScope()
  val recognizer = remember { VoiceRecognizer(ctx) }
  val state by recognizer.state.collectAsStateWithLifecycle()

  val history = remember { mutableStateListOf<VoiceOutcome>() }   // Lệnh gần nhất đứng đầu
  var showingResult by remember { mutableStateOf<VoiceOutcome?>(null) } // Đang hiện/đọc kết quả vừa xong
  var paused by remember { mutableStateOf(false) }
  var pauseReason by remember { mutableStateOf<String?>(null) }
  var silentRounds by remember { mutableIntStateOf(0) }

  var micGranted by remember {
    mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
  }

  fun startListening() {
    if (paused) return
    recognizer.start()
  }

  val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
    micGranted = ok
    if (ok) { paused = false; pauseReason = null; startListening() }
  }

  /** Bắt đầu / tiếp tục nghe (nút micro, nút "Nghe tiếp"). */
  fun resume() {
    paused = false
    pauseReason = null
    silentRounds = 0
    showingResult = null
    if (micGranted) startListening() else micLauncher.launch(Manifest.permission.RECORD_AUDIO)
  }

  /** Tạm dừng nghe nhưng vẫn giữ hộp thoại. */
  fun pause(reason: String? = null) {
    paused = true
    pauseReason = reason
    recognizer.cancel()
  }

  /** Thực hiện lệnh, hiện + đọc kết quả, rồi tự nghe tiếp. */
  fun handle(candidates: List<String>, autoContinue: Boolean) {
    val o = onCommand(candidates)
    history.add(0, o)
    while (history.size > 5) history.removeAt(history.lastIndex)
    showingResult = o
    silentRounds = 0
    val next: () -> Unit = {
      scope.launch {
        delay(if (o.success) 350 else 1500)
        showingResult = null
        if (autoContinue) startListening()
      }
    }
    if (o.success) onSpeak(o.message, next) else next()
  }

  // ---- Phương án dự phòng: hộp thoại giọng nói của Google
  val systemDialog = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
    val list = res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS).orEmpty()
    if (res.resultCode == Activity.RESULT_OK && list.isNotEmpty()) handle(list, autoContinue = false)
  }
  fun openSystemDialog() {
    pause()
    try {
      systemDialog.launch(VoiceRecognizer.buildIntent(ctx, withPrompt = true))
    } catch (_: ActivityNotFoundException) {
      pauseReason = "Máy không có hộp thoại nhận dạng giọng nói của Google."
    }
  }

  LaunchedEffect(Unit) { resume() }
  DisposableEffect(Unit) { onDispose { recognizer.destroy() } }

  // ---- Theo dõi trạng thái nhận dạng
  LaunchedEffect(state) {
    when (val s = state) {
      is VoiceState.Result -> {
        recognizer.reset()
        handle(s.candidates, autoContinue = true)
      }
      is VoiceState.Listening -> if (s.speaking) silentRounds = 0
      is VoiceState.Error -> {
        recognizer.reset()
        if (s.retryable && !paused) {
          silentRounds++
          if (silentRounds >= MAX_SILENT_ROUNDS) {
            pause("Đã tạm dừng nghe vì không có lệnh. Bấm micro để nói tiếp.")
          } else {
            // Im lặng / không rõ: nghe lại luôn. Dùng scope riêng vì reset() đổi state
            // làm LaunchedEffect này bị huỷ.
            scope.launch { delay(300); startListening() }
          }
        } else if (!s.retryable) {
          paused = true
          pauseReason = s.message
          if (s.canUseSystemDialog) pauseReason = s.message + "\n(Có thể dùng hộp thoại giọng nói của Google bên dưới.)"
        }
      }
      else -> Unit
    }
  }

  Dialog(
    onDismissRequest = { recognizer.cancel(); onDismiss() },
    // Bấm ra ngoài không đóng: chỉ đóng bằng nút "Đóng" hoặc nút Back
    properties = DialogProperties(dismissOnClickOutside = false)
  ) {
    Surface(shape = RoundedCornerShape(24.dp), tonalElevation = 6.dp) {
      Column(
        Modifier.fillMaxWidth().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
      ) {
        Text("Điều khiển bằng giọng nói", style = MaterialTheme.typography.titleLarge)

        val s = state
        val r = showingResult
        val listening = s is VoiceState.Listening
        val busy = r == null && !paused && (s is VoiceState.Preparing || s is VoiceState.Processing)
        val resultColor = if (r?.success == true) StatusOnline else StatusOffline
        val pr = pauseReason
        val pausedByError = paused && pr != null && !pr.startsWith("Đã tạm dừng")

        MicBubble(
          listening = listening && r == null,
          busy = busy,
          level = (s as? VoiceState.Listening)?.level ?: 0f,
          color = when {
            r != null -> resultColor
            pausedByError -> StatusOffline
            paused -> MaterialTheme.colorScheme.outline
            else -> MaterialTheme.colorScheme.primary
          },
          icon = when {
            r?.success == true -> Icons.Filled.CheckCircle
            r != null -> Icons.Filled.ErrorOutline
            !micGranted -> Icons.Filled.MicOff
            paused -> Icons.Filled.PauseCircle
            else -> Icons.Filled.Mic
          },
          onClick = {
            when {
              listening -> recognizer.stop()       // Nói xong rồi: xử lý ngay, không chờ tự ngắt
              r != null -> Unit
              else -> resume()
            }
          }
        )

        // ---- Dòng trạng thái
        val status = when {
          r != null -> r.message
          !micGranted -> "Cần quyền Micro để nghe lệnh."
          paused -> pr ?: "Đã tạm dừng nghe."
          s is VoiceState.Preparing -> "Đang mở micro..."
          s is VoiceState.Listening -> if (s.speaking) "Đang nghe..." else "Mời bạn nói"
          s is VoiceState.Processing -> "Đang xử lý..."
          else -> "Mời bạn nói"
        }
        Text(
          status, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
          fontWeight = if (r != null) FontWeight.SemiBold else FontWeight.Normal,
          color = when {
            r != null -> resultColor
            pausedByError -> StatusOffline
            else -> MaterialTheme.colorScheme.onSurface
          }
        )

        // ---- Câu đang nghe / vừa nghe
        val heard = when {
          r != null -> r.heard
          s is VoiceState.Listening -> s.partial
          s is VoiceState.Processing -> s.partial
          else -> ""
        }
        if (heard.isNotBlank()) {
          Text("“$heard”", style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        // ---- Lịch sử lệnh trong phiên, hoặc gợi ý khi chưa có lệnh nào
        if (history.isEmpty()) {
          Text("Ví dụ: \"Bật đèn\" · \"Tắt đèn\" · \"Bật đèn 2\" · \"Tắt đèn 1 và đèn 3\" · \"Tắt tất cả\"",
            style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
          HorizontalDivider()
          Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Lệnh vừa nói", style = MaterialTheme.typography.labelLarge,
              color = MaterialTheme.colorScheme.onSurfaceVariant)
            history.forEach { h ->
              Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                  if (h.success) Icons.Filled.CheckCircle else Icons.Filled.ErrorOutline, contentDescription = null,
                  tint = if (h.success) StatusOnline else StatusOffline, modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                  if (h.success) h.message else "“${h.heard}” – chưa hiểu",
                  style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
              }
            }
          }
        }

        // ---- Nút
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
          OutlinedButton(onClick = { recognizer.cancel(); onDismiss() }) { Text("Đóng") }
          when {
            !micGranted -> Button(onClick = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) }) { Text("Cấp quyền Micro") }
            paused -> Button(onClick = { resume() }) { Text("Nghe tiếp") }
            else -> Button(onClick = { pause() }) { Text("Tạm dừng") }
          }
        }
        if (paused && pr?.contains("hộp thoại giọng nói của Google") == true) {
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
  icon: ImageVector,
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
