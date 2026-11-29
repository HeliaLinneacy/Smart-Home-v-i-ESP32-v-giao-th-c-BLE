package com.example.ui.screens

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BluetoothDisabled
import androidx.compose.material.icons.filled.DeveloperBoard
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ble.ConnectionStatus
import com.example.ble.DiscoveredDevice
import com.example.ui.components.EmptyState
import com.example.ui.components.IconBadge
import com.example.ui.theme.LampOn
import com.example.ui.theme.StatusOnline
import com.example.viewmodel.MainViewModel

/** Danh sách quyền Bluetooth cần xin theo phiên bản Android. */
private fun blePermissions(): Array<String> =
  if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
    arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
  else
    arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)   // Android 11 trở xuống: quét BLE cần quyền vị trí

private fun hasPermissions(ctx: Context) = blePermissions().all {
  ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED
}

private fun bluetoothOn(ctx: Context): Boolean =
  (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter?.isEnabled == true

/**
 * Bảng kéo lên để chọn thiết bị BLE:
 *  1. Kiểm tra / xin quyền Bluetooth
 *  2. Kiểm tra Bluetooth đã bật chưa
 *  3. Tự quét khi mở, dừng quét khi đóng
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectSheet(vm: MainViewModel, onDismiss: () -> Unit) {
  val ctx = LocalContext.current
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  val devices by vm.devices.collectAsStateWithLifecycle()
  val status by vm.connectionStatus.collectAsStateWithLifecycle()

  var granted by remember { mutableStateOf(hasPermissions(ctx)) }
  var btOn by remember { mutableStateOf(bluetoothOn(ctx)) }

  // Trình xin quyền
  val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
    granted = hasPermissions(ctx)
    btOn = bluetoothOn(ctx)
  }
  // Trình yêu cầu bật Bluetooth
  val enableBtLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
    btOn = bluetoothOn(ctx)
  }

  // Mở bảng: chưa có quyền thì xin ngay
  LaunchedEffect(Unit) { if (!granted) permLauncher.launch(blePermissions()) }
  // Đủ điều kiện thì bắt đầu quét
  LaunchedEffect(granted, btOn) { if (granted && btOn) vm.startScan() }
  // Đóng bảng thì dừng quét để tiết kiệm pin
  DisposableEffect(Unit) { onDispose { vm.stopScan() } }

  ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
    Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
          Text("Chọn thiết bị", style = MaterialTheme.typography.titleLarge)
          Text("Nên kết nối Node S để vừa điều khiển đèn vừa nhận cảnh báo",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (status == ConnectionStatus.SCANNING) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
      }
      Spacer(Modifier.size(12.dp))

      when {
        // ---- Chưa có quyền
        !granted -> Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
          EmptyState(Icons.Filled.BluetoothDisabled, "Ứng dụng cần quyền Bluetooth để tìm thiết bị")
          Button(onClick = { permLauncher.launch(blePermissions()) }) { Text("Cấp quyền") }
        }
        // ---- Bluetooth đang tắt
        !btOn -> Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
          EmptyState(Icons.Filled.BluetoothDisabled, "Bluetooth đang tắt")
          Button(onClick = {
            try { enableBtLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
            catch (_: SecurityException) { permLauncher.launch(blePermissions()) }
          }) { Text("Bật Bluetooth") }
        }
        // ---- Danh sách thiết bị tìm thấy
        else -> {
          LazyColumn(
            modifier = Modifier.heightIn(max = 420.dp),
            contentPadding = PaddingValues(vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            if (devices.isEmpty()) {
              item { EmptyState(Icons.Filled.SearchOff, "Đang tìm... Hãy bật nguồn Node S / Node A") }
            } else {
              items(devices.sortedByDescending { it.rssi }) { d ->
                DeviceRow(d) { vm.connect(d); onDismiss() }
              }
            }
          }
          Spacer(Modifier.size(8.dp))
          Row {
            TextButton(onClick = { vm.stopScan(); vm.startScan() }) { Text("Quét lại") }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onDismiss) { Text("Đóng") }
          }
        }
      }
    }
  }
}

/** Một thiết bị trong danh sách: biểu tượng theo loại node, tên, mô tả, cường độ sóng. */
@Composable
private fun DeviceRow(d: DiscoveredDevice, onClick: () -> Unit) {
  val isS = d.name.contains("NODE_S", true)
  val isA = d.name.contains("NODE_A", true)
  val (icon, tint, desc) = when {
    isS -> Triple(Icons.Filled.Hub, StatusOnline, "Trung tâm · điều khiển đèn + nhận cảnh báo + đồng bộ CSDL")
    isA -> Triple(Icons.Filled.Lightbulb, LampOn, "Node đèn · chỉ điều khiển 4 LED")
    else -> Triple(Icons.Filled.DeveloperBoard, MaterialTheme.colorScheme.primary, "ESP32 khác")
  }
  Card(
    onClick = onClick,
    shape = RoundedCornerShape(16.dp),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
  ) {
    Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
      IconBadge(icon, tint, size = 42)
      Spacer(Modifier.width(12.dp))
      Column(Modifier.weight(1f)) {
        Text(d.name, style = MaterialTheme.typography.titleMedium)
        Text(desc, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(d.address, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
      Column(horizontalAlignment = Alignment.End) {
        Text(signalLabel(d.rssi), style = MaterialTheme.typography.labelLarge)
        Text("${d.rssi} dBm", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
    }
  }
}

/** Đổi RSSI ra chữ dễ hiểu. */
private fun signalLabel(rssi: Int) = when {
  rssi >= -60 -> "Mạnh"
  rssi >= -75 -> "Khá"
  rssi >= -90 -> "Yếu"
  else -> "Rất yếu"
}
