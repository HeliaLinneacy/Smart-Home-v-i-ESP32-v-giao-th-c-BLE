package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.DoorFront
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.example.face.FaceMode
import com.example.face.FaceProfileStore
import androidx.compose.material.icons.filled.NearMe
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.proximity.Zone
import com.example.security.BioAction
import com.example.security.BiometricHelper
import com.example.security.findFragmentActivity
import com.example.ui.components.IconBadge
import com.example.ui.components.SectionCard
import com.example.ui.components.StatusChip
import com.example.ui.theme.StatusOffline
import com.example.ui.theme.StatusOnline
import com.example.ui.theme.StatusWarning
import com.example.viewmodel.MainViewModel

/**
 * Thẻ "Tiện ích thông minh" trên Trang chủ:
 *  1. Đến gần tự bật đèn (dựa vào RSSI của Node S / Node A)
 *  2. Quét khuôn mặt bằng camera trước (nhận diện trong app) để bật đèn hoặc mở cửa (mở cửa: phát triển sau)
 *     + vân tay hệ thống làm phương án dự phòng
 */
@Composable
fun SmartCard(vm: MainViewModel) {
  val ctx = LocalContext.current
  val prox by vm.proximity.collectAsStateWithLifecycle()
  val s by vm.settings.collectAsStateWithLifecycle()
  val faceStore = remember { FaceProfileStore(ctx) }
  var faceEnrolled by remember { mutableStateOf(faceStore.isEnrolled()) }
  var faceRequest by remember { mutableStateOf<Pair<FaceMode, BioAction>?>(null) }   // Đang mở màn quét mặt

  // Gọi hộp thoại sinh trắc học của hệ điều hành
  fun runBiometric(action: BioAction) {
    val activity = ctx.findFragmentActivity()
    if (activity == null) { vm.onBiometricError("Không mở được hộp thoại xác thực"); return }
    BiometricHelper.authenticate(activity, action,
      onSuccess = { vm.onBiometricSuccess(action) },
      onError = { vm.onBiometricError(it) })
  }

  SectionCard(title = "Tiện ích thông minh", icon = Icons.Filled.AutoAwesome) {
    // ---- 1. Đến gần tự bật đèn
    Row(verticalAlignment = Alignment.CenterVertically) {
      IconBadge(Icons.Filled.NearMe, MaterialTheme.colorScheme.secondary)
      Spacer(Modifier.width(12.dp))
      Column(Modifier.weight(1f)) {
        Text("Đến gần tự bật đèn", style = MaterialTheme.typography.bodyLarge)
        Text(
          if (s.proximityEnabled) "Bật ${if (s.proximityTarget in 1..4) "đèn ${s.proximityTarget}" else "tất cả đèn"} khi RSSI ≥ ${s.proximityThreshold} dBm"
          else "Tắt",
          style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
      }
      Switch(checked = s.proximityEnabled, onCheckedChange = vm::setProximityEnabled)
    }
    if (s.proximityEnabled) {
      Spacer(Modifier.height(10.dp))
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val zoneColor = when (prox.zone) {
          Zone.NEAR -> StatusOnline
          Zone.MIDDLE -> StatusWarning
          Zone.FAR -> StatusOffline
          Zone.UNKNOWN -> MaterialTheme.colorScheme.onSurfaceVariant
        }
        StatusChip(prox.zone.label, zoneColor)
        Text(
          prox.rssi?.let { "$it dBm · ${prox.distance}" } ?: "Chưa thấy thiết bị",
          style = MaterialTheme.typography.bodyMedium
        )
      }
      // Thanh cường độ sóng: -100 dBm (rỗng) .. -40 dBm (đầy)
      val level = prox.rssi?.let { ((it + 100) / 60f).coerceIn(0f, 1f) } ?: 0f
      Spacer(Modifier.height(8.dp))
      LinearProgressIndicator(progress = { level }, modifier = Modifier.fillMaxWidth())
      Spacer(Modifier.height(4.dp))
      Text(
        if (prox.armed) "Sẵn sàng: lần đến gần tới sẽ bật đèn"
        else "Đã bật đèn. Rời xa ≥ 30 giây để kích hoạt lại",
        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant
      )
    }

    HorizontalDivider(Modifier.padding(vertical = 14.dp))

    // ---- 2. Quét khuôn mặt (nhận diện ngay trong app bằng camera trước)
    Row(verticalAlignment = Alignment.CenterVertically) {
      IconBadge(Icons.Filled.Face, MaterialTheme.colorScheme.primary)
      Spacer(Modifier.width(12.dp))
      Column(Modifier.weight(1f)) {
        Text("Quét khuôn mặt", style = MaterialTheme.typography.bodyLarge)
        Text(
          if (faceEnrolled) "Đã đăng ký khuôn mặt chủ nhà" else "Chưa đăng ký – bấm nút bên dưới để đăng ký",
          style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
      }
    }
    Spacer(Modifier.height(10.dp))
    if (!faceEnrolled) {
      Button(onClick = { faceRequest = FaceMode.ENROLL to BioAction.LIGHT }, modifier = Modifier.fillMaxWidth()) {
        Icon(Icons.Filled.Face, contentDescription = null)
        Spacer(Modifier.width(6.dp))
        Text("Đăng ký khuôn mặt")
      }
    } else {
      Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Button(onClick = { faceRequest = FaceMode.VERIFY to BioAction.LIGHT }, modifier = Modifier.weight(1f)) {
          Icon(Icons.Filled.Face, contentDescription = null)
          Spacer(Modifier.width(6.dp))
          Text("Bật đèn")
        }
        // Mở cửa: luồng quét mặt đã có, phần điều khiển khoá cửa sẽ làm sau
        OutlinedButton(onClick = { faceRequest = FaceMode.VERIFY to BioAction.DOOR }, modifier = Modifier.weight(1f)) {
          Icon(Icons.Filled.DoorFront, contentDescription = null)
          Spacer(Modifier.width(6.dp))
          Text("Mở cửa")
        }
      }
    }
    // Phương án dự phòng: vân tay của hệ thống (BiometricPrompt)
    TextButton(onClick = { runBiometric(BioAction.LIGHT) }) {
      Icon(Icons.Filled.Fingerprint, contentDescription = null)
      Spacer(Modifier.width(6.dp))
      Text("Dùng vân tay để bật đèn")
    }
  }

  // ---- Màn hình quét mặt
  faceRequest?.let { (mode, action) ->
    FaceScanDialog(
      mode = mode,
      threshold = s.faceThreshold,
      title = if (mode == FaceMode.ENROLL) "Đăng ký khuôn mặt" else if (action == BioAction.DOOR) "Quét mặt để mở cửa" else "Quét mặt để bật đèn",
      onDismiss = { faceRequest = null },
      onResult = { ok, msg ->
        faceRequest = null
        faceEnrolled = faceStore.isEnrolled()
        when {
          mode == FaceMode.ENROLL -> vm.showMessage(if (ok) "Đã đăng ký khuôn mặt. Bấm \"Bật đèn\" để thử" else msg)
          ok -> vm.onBiometricSuccess(action, method = "khuôn mặt")
          else -> vm.showMessage(msg)
        }
      }
    )
  }
}
