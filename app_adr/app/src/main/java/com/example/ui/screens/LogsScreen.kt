package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.DirectionsRun
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.TaskAlt
import androidx.compose.material.icons.filled.Inbox
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.components.EmptyState
import com.example.ui.components.IconBadge
import com.example.ui.components.StatusChip
import com.example.ui.components.formatTime
import com.example.ui.components.timeAgo
import com.example.ui.theme.LampOn
import com.example.ui.theme.StatusOffline
import com.example.ui.theme.StatusOnline
import com.example.viewmodel.MainViewModel

/** Bộ lọc nhật ký */
private enum class LogFilter(val label: String) { ALL("Tất cả"), LED("Đèn"), MOTION("Chuyển động") }

/** Một dòng hiển thị chung cho cả log cloud và log trong máy */
private data class LogRow(val time: Long, val title: String, val subtitle: String, val icon: ImageVector, val color: Color)

/**
 * Tab "Nhật ký":
 *  - "Cloud": bảng system_logs trên Supabase (được lưu đệm trong Room nên mất mạng vẫn xem được)
 *  - "Trong máy": sự kiện điện thoại nhận trực tiếp qua BLE
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogsScreen(vm: MainViewModel) {
  val cloud by vm.cloudLogs.collectAsStateWithLifecycle()
  val local by vm.localEvents.collectAsStateWithLifecycle()
  val isOnline by vm.isOnline.collectAsStateWithLifecycle()
  val sync by vm.sync.collectAsStateWithLifecycle()
  var tab by remember { mutableIntStateOf(0) }
  var filter by remember { mutableStateOf(LogFilter.ALL) }

  // Chuyển dữ liệu về dạng LogRow và áp dụng bộ lọc
  val rows: List<LogRow> = if (tab == 0) {
    cloud.filter {
      when (filter) {
        LogFilter.ALL -> true
        LogFilter.LED -> it.nodeName.contains("NODE_A", true)
        LogFilter.MOTION -> it.eventType.contains("MOTION", true)
      }
    }.map {
      val motion = it.eventType.contains("MOTION", true)
      LogRow(
        it.displayTime, it.message.ifBlank { it.eventType }, "${it.nodeName} · ${it.eventType}",
        if (motion) Icons.Filled.DirectionsRun else Icons.Filled.Lightbulb,
        if (motion) StatusOffline else LampOn
      )
    }
  } else {
    local.filter {
      when (filter) {
        LogFilter.ALL -> true
        LogFilter.LED -> it.type != "MOTION"
        LogFilter.MOTION -> it.type == "MOTION"
      }
    }.map {
      val (icon, color) = when (it.type) {
        "MOTION" -> Icons.Filled.DirectionsRun to StatusOffline
        "ACK" -> Icons.Filled.TaskAlt to StatusOnline
        "ERROR" -> Icons.Filled.ErrorOutline to StatusOffline
        else -> Icons.Filled.Send to MaterialTheme.colorScheme.primary
      }
      LogRow(it.timestamp, it.message, "${it.type}${if (it.source.isNotBlank()) " · ${it.source}" else ""}", icon, color)
    }
  }

  Column(Modifier.fillMaxSize()) {
    // ---- Tiêu đề + trạng thái mạng + nút tải lại
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 16.dp),
      verticalAlignment = Alignment.CenterVertically) {
      Column(Modifier.weight(1f)) {
        Text("Nhật ký hệ thống", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
          StatusChip(if (isOnline) "Trực tuyến" else "Ngoại tuyến", if (isOnline) StatusOnline else StatusOffline)
          Spacer(Modifier.width(8.dp))
          Text("Đồng bộ: ${timeAgo(sync.lastSuccess)}", style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
      }
      if (sync.isSyncing) {
        CircularProgressIndicator(Modifier.size(24.dp).padding(end = 8.dp), strokeWidth = 2.dp)
      } else {
        IconButton(onClick = { vm.refreshCloudLogs() }, enabled = isOnline) {
          Icon(Icons.Filled.Refresh, contentDescription = "Tải lại")
        }
      }
    }
    if (!isOnline && tab == 0) {
      Text("Đang hiển thị dữ liệu lưu tạm trong máy. Sẽ tự cập nhật khi có mạng.",
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
    }

    // ---- Chọn nguồn nhật ký
    TabRow(selectedTabIndex = tab, modifier = Modifier.padding(top = 8.dp)) {
      Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Cloud (${cloud.size})") })
      Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Trong máy (${local.size})") })
    }

    // ---- Bộ lọc
    Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      LogFilter.entries.forEach { f ->
        FilterChip(selected = filter == f, onClick = { filter = f }, label = { Text(f.label) })
      }
    }

    // ---- Danh sách
    LazyColumn(
      contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
      if (rows.isEmpty()) {
        item {
          EmptyState(
            if (tab == 0 && !isOnline) Icons.Filled.CloudOff else Icons.Filled.Inbox,
            if (tab == 0) "Chưa có nhật ký trên cloud" else "Chưa có sự kiện nào trong máy"
          )
        }
      } else {
        items(rows) { r -> LogItem(r) }
      }
    }
  }
}

/** Thẻ hiển thị một dòng nhật ký */
@Composable
private fun LogItem(r: LogRow) {
  Card(
    shape = RoundedCornerShape(14.dp),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
  ) {
    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
      IconBadge(r.icon, r.color, size = 34)
      Spacer(Modifier.width(12.dp))
      Column(Modifier.weight(1f)) {
        Text(r.title, style = MaterialTheme.typography.bodyLarge)
        Text(r.subtitle, style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
      Spacer(Modifier.width(8.dp))
      Text(formatTime(r.time), style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
  }
}
