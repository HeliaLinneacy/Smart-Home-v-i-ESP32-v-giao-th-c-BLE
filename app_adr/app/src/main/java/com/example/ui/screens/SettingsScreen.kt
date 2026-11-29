package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Slider
import kotlin.math.roundToInt
import com.example.proximity.ProximityDetector
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.AppSettings
import com.example.ui.components.InfoRow
import com.example.ui.components.SectionCard
import com.example.viewmodel.MainViewModel

/** Tab "Cài đặt": Bluetooth, thông báo, cấu hình Blynk / Supabase, xoá dữ liệu, giới thiệu. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: MainViewModel) {
  val s by vm.settings.collectAsStateWithLifecycle()
  var confirmClear by remember { mutableStateOf(false) }

  // Bản nháp các ô nhập: chỉ lưu khi bấm "Lưu cấu hình"
  var blynkHost by remember(s.blynkHost) { mutableStateOf(s.blynkHost) }
  var blynkToken by remember(s.blynkToken) { mutableStateOf(s.blynkToken) }
  var supaUrl by remember(s.supabaseUrl) { mutableStateOf(s.supabaseUrl) }
  var supaKey by remember(s.supabaseKey) { mutableStateOf(s.supabaseKey) }
  val dirty = blynkHost != s.blynkHost || blynkToken != s.blynkToken ||
    supaUrl != s.supabaseUrl || supaKey != s.supabaseKey

  Column(
    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
    verticalArrangement = Arrangement.spacedBy(14.dp)
  ) {
    Text("Cài đặt", style = MaterialTheme.typography.headlineSmall)

    // ---- Bluetooth
    SectionCard(title = "Bluetooth", icon = Icons.Filled.Bluetooth) {
      InfoRow("Thiết bị gần nhất", s.lastDeviceName.ifBlank { "chưa có" })
      SwitchRow("Tự kết nối lại khi bị rớt", "Thử lại tối đa 6 lần, mỗi lần cách 10 giây", s.autoReconnect) { v ->
        vm.updateSettings { it.copy(autoReconnect = v) }
      }
      SwitchRow("Thông báo khi có chuyển động", "Hiện thông báo hệ thống kể cả khi app chạy nền", s.motionNotification) { v ->
        vm.updateSettings { it.copy(motionNotification = v) }
      }
    }

    // ---- Tiện ích thông minh
    SectionCard(title = "Tiện ích thông minh", icon = Icons.Filled.AutoAwesome) {
      SwitchRow("Đến gần tự bật đèn", "Chỉ hoạt động khi app đang mở", s.proximityEnabled) { vm.setProximityEnabled(it) }
      Spacer(Modifier.height(6.dp))
      // Ngưỡng RSSI: kéo sang phải = phải đứng gần hơn mới bật
      var threshold by remember(s.proximityThreshold) { mutableStateOf(s.proximityThreshold.toFloat()) }
      val th = threshold.roundToInt()
      Text("Ngưỡng \"ở gần\": $th dBm (${ProximityDetector.distanceLabel(th.toDouble())})",
        style = MaterialTheme.typography.bodyLarge)
      Slider(
        value = threshold,
        onValueChange = { threshold = it },                                   // Kéo: chỉ đổi hiển thị
        onValueChangeFinished = { vm.updateSettings { it.copy(proximityThreshold = th) } }, // Thả tay: lưu
        valueRange = -90f..-45f,
        steps = 44
      )
      Text("Mẹo: đứng ở vị trí muốn đèn bật, xem RSSI ở Trang chủ rồi đặt ngưỡng thấp hơn khoảng 3–5 dBm.",
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
      Spacer(Modifier.height(10.dp))
      Text("Đèn bật khi đến gần", style = MaterialTheme.typography.bodyLarge)
      TargetChips(s.proximityTarget) { t -> vm.updateSettings { it.copy(proximityTarget = t) } }
      Spacer(Modifier.height(10.dp))
      Text("Đèn bật sau khi quét mặt / vân tay", style = MaterialTheme.typography.bodyLarge)
      TargetChips(s.bioTarget) { t -> vm.updateSettings { it.copy(bioTarget = t) } }
    }

    // ---- Cloud
    SectionCard(title = "Kết nối Cloud", icon = Icons.Filled.Cloud) {
      OutlinedTextField(blynkHost, { blynkHost = it.trim() }, label = { Text("Máy chủ Blynk") },
        singleLine = true, modifier = Modifier.fillMaxWidth())
      Spacer(Modifier.height(8.dp))
      SecretField("Blynk Auth Token", blynkToken) { blynkToken = it.trim() }
      Spacer(Modifier.height(8.dp))
      OutlinedTextField(supaUrl, { supaUrl = it.trim() }, label = { Text("Supabase URL") },
        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        modifier = Modifier.fillMaxWidth())
      Spacer(Modifier.height(8.dp))
      SecretField("Supabase anon key", supaKey) { supaKey = it.trim() }
      Spacer(Modifier.height(12.dp))
      Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedButton(onClick = {
          // Khôi phục giá trị mặc định (trùng với cấu hình trong node_s)
          val d = AppSettings()
          blynkHost = d.blynkHost; blynkToken = d.blynkToken; supaUrl = d.supabaseUrl; supaKey = d.supabaseKey
        }, modifier = Modifier.weight(1f)) { Text("Mặc định") }
        Button(onClick = {
          vm.updateSettings { it.copy(blynkHost = blynkHost, blynkToken = blynkToken, supabaseUrl = supaUrl, supabaseKey = supaKey) }
          vm.refreshCloudLogs()
        }, enabled = dirty, modifier = Modifier.weight(1f)) { Text("Lưu cấu hình") }
      }
    }

    // ---- Dữ liệu trong máy
    SectionCard(title = "Dữ liệu trong máy", icon = Icons.Filled.Storage) {
      Text("Nhật ký cloud được lưu đệm trong máy để xem khi mất mạng. Sự kiện BLE được lưu ngay khi nhận.",
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
      Spacer(Modifier.height(10.dp))
      OutlinedButton(onClick = { confirmClear = true }, modifier = Modifier.fillMaxWidth()) {
        Icon(Icons.Filled.DeleteForever, contentDescription = null, tint = MaterialTheme.colorScheme.error)
        Text("  Xoá dữ liệu lưu trong máy", color = MaterialTheme.colorScheme.error)
      }
    }

    // ---- Giới thiệu
    SectionCard(title = "Giới thiệu", icon = Icons.Filled.Info) {
      InfoRow("Đề tài", "Ứng dụng BLE trong IoT")
      InfoRow("Sinh viên", "Bùi Thế Vinh")
      InfoRow("Thiết bị", "3 × ESP32-S3 (Node A, B, S)")
      InfoRow("Phiên bản", "3.0")
    }
    Spacer(Modifier.height(8.dp))
  }

  if (confirmClear) {
    AlertDialog(
      onDismissRequest = { confirmClear = false },
      title = { Text("Xoá toàn bộ dữ liệu trong máy?") },
      text = { Text("Lịch sử sự kiện và bản lưu đệm nhật ký sẽ bị xoá. Dữ liệu trên Supabase không bị ảnh hưởng.") },
      confirmButton = { TextButton(onClick = { vm.clearLocalData(); confirmClear = false }) { Text("Xoá") } },
      dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Huỷ") } }
    )
  }
}

/** Hàng chip chọn đèn: Tất cả / Đèn 1..4 (cuộn ngang nếu màn hình hẹp). */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun TargetChips(selected: Int, onSelect: (Int) -> Unit) {
  Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    (0..4).forEach { t ->
      FilterChip(selected = selected == t, onClick = { onSelect(t) },
        label = { Text(if (t == 0) "Tất cả" else "Đèn $t") })
    }
  }
}

/** Dòng có công tắc bật/tắt kèm mô tả. */
@Composable
private fun SwitchRow(title: String, desc: String, checked: Boolean, onChange: (Boolean) -> Unit) {
  Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f)) {
      Text(title, style = MaterialTheme.typography.bodyLarge)
      Text(desc, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Switch(checked = checked, onCheckedChange = onChange)
  }
}

/** Ô nhập khoá bí mật: mặc định ẩn, bấm con mắt để xem. */
@Composable
private fun SecretField(label: String, value: String, onChange: (String) -> Unit) {
  var visible by remember { mutableStateOf(false) }
  OutlinedTextField(
    value = value, onValueChange = onChange, label = { Text(label) }, singleLine = true,
    visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
    trailingIcon = {
      IconButton(onClick = { visible = !visible }) {
        Icon(if (visible) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, contentDescription = "Hiện/ẩn")
      }
    },
    modifier = Modifier.fillMaxWidth()
  )
}
