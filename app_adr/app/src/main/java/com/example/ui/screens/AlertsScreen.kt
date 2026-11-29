package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.DirectionsRun
import androidx.compose.material.icons.filled.NotificationsNone
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.components.EmptyState
import com.example.ui.components.IconBadge
import com.example.ui.components.formatTime
import com.example.ui.theme.StatusOffline
import com.example.viewmodel.MainViewModel

/** Tab "Cảnh báo": thống kê và danh sách các lần Node B phát hiện chuyển động. */
@Composable
fun AlertsScreen(vm: MainViewModel) {
  val alerts by vm.motionAlerts.collectAsStateWithLifecycle()
  var confirmClear by remember { mutableStateOf(false) }
  val today = vm.countToday(alerts)

  LazyColumn(
    modifier = Modifier.fillMaxSize(),
    contentPadding = PaddingValues(16.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp)
  ) {
    // ---- Tiêu đề + nút xoá lịch sử
    item {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
          Text("Cảnh báo chuyển động", style = MaterialTheme.typography.headlineSmall)
          Text("Từ cảm biến PIR ở Node B", style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TextButton(onClick = { confirmClear = true }, enabled = alerts.isNotEmpty()) { Text("Xoá") }
      }
    }
    // ---- Hai ô thống kê
    item {
      Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        StatBox("Hôm nay", today.toString(), Modifier.weight(1f))
        StatBox("Lần gần nhất", alerts.firstOrNull()?.let { formatTime(it.time) } ?: "--", Modifier.weight(1f))
      }
    }
    // ---- Danh sách cảnh báo (mới nhất ở trên)
    if (alerts.isEmpty()) {
      item { EmptyState(Icons.Filled.NotificationsNone, "Chưa có cảnh báo chuyển động nào") }
    } else {
      items(alerts) { a ->
        Card(
          shape = RoundedCornerShape(16.dp),
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
          Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBadge(Icons.Filled.DirectionsRun, StatusOffline)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
              Text("Chuyển động #${a.id}", style = MaterialTheme.typography.titleMedium)
              Text("Nguồn: ${a.source}", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(formatTime(a.time), style = MaterialTheme.typography.labelLarge)
          }
        }
      }
    }
  }

  // ---- Hộp thoại xác nhận xoá (chỉ xoá lịch sử trong máy, không xoá trên Supabase)
  if (confirmClear) {
    AlertDialog(
      onDismissRequest = { confirmClear = false },
      icon = { androidx.compose.material3.Icon(Icons.Filled.DeleteSweep, contentDescription = null) },
      title = { Text("Xoá lịch sử cảnh báo?") },
      text = { Text("Chỉ xoá các cảnh báo lưu trong điện thoại. Dữ liệu trên Supabase vẫn được giữ nguyên.") },
      confirmButton = { TextButton(onClick = { vm.clearMotionHistory(); confirmClear = false }) { Text("Xoá") } },
      dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Huỷ") } }
    )
  }
}

/** Ô số liệu thống kê nhỏ. */
@Composable
private fun StatBox(label: String, value: String, modifier: Modifier = Modifier) {
  Card(
    modifier = modifier,
    shape = RoundedCornerShape(16.dp),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
  ) {
    Column(Modifier.padding(14.dp)) {
      Text(label, style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onPrimaryContainer)
      Text(value, style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.onPrimaryContainer)
    }
  }
}
