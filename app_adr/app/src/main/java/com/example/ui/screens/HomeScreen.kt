package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.BluetoothConnected
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.DirectionsRun
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ble.ConnectionStatus
import com.example.ui.components.IconBadge
import com.example.ui.components.InfoRow
import com.example.ui.components.SectionCard
import com.example.ui.components.StatusChip
import com.example.ui.components.formatTime
import com.example.ui.components.timeAgo
import com.example.ui.theme.LampOn
import com.example.ui.theme.StatusOffline
import com.example.ui.theme.StatusOnline
import com.example.ui.theme.StatusWarning
import com.example.viewmodel.LedUi
import com.example.viewmodel.MainViewModel
import com.example.voice.VoiceSpeaker
import com.example.wifi.ControlChannel
import kotlinx.coroutines.delay

/** Tab "Trang chủ": trạng thái kết nối, cảnh báo mới nhất, điều khiển 4 đèn và trạng thái đồng bộ. */
@Composable
fun HomeScreen(vm: MainViewModel, onOpenConnect: () -> Unit) {
  val status by vm.connectionStatus.collectAsStateWithLifecycle()
  val connectedName by vm.connectedName.collectAsStateWithLifecycle()
  val channel by vm.channel.collectAsStateWithLifecycle()
  val cloudSt by vm.cloudStatus.collectAsStateWithLifecycle()
  val nodeSOnline by vm.nodeSOnline.collectAsStateWithLifecycle()
  val reconnecting by vm.reconnecting.collectAsStateWithLifecycle()
  val leds by vm.leds.collectAsStateWithLifecycle()
  val alerts by vm.motionAlerts.collectAsStateWithLifecycle()
  val isOnline by vm.isOnline.collectAsStateWithLifecycle()
  val pending by vm.nodeSPending.collectAsStateWithLifecycle()
  val sync by vm.sync.collectAsStateWithLifecycle()
  val settings by vm.settings.collectAsStateWithLifecycle()

  // ---- Điều khiển bằng giọng nói
  val ctx = LocalContext.current
  var showVoice by remember { mutableStateOf(false) }
  var speaker by remember { mutableStateOf<VoiceSpeaker?>(null) }
  DisposableEffect(Unit) { onDispose { speaker?.shutdown() } }
  if (showVoice) {
    VoiceDialog(
      onDismiss = { showVoice = false },
      onCommand = { candidates -> vm.handleVoiceCommand(candidates) },
      onSpeak = { text, done ->
        val sp = speaker
        if (settings.voiceSpeak && sp != null) sp.speak(text, done) else done()
      }
    )
  }

  // Đồng hồ nội bộ: cập nhật mỗi giây để banner chuyển động / "x phút trước" tự đổi
  var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
  LaunchedEffect(Unit) { while (true) { delay(1000); now = System.currentTimeMillis() } }

  val latest = alerts.firstOrNull()
  val showMotion = latest != null && now - latest.time < 60_000   // Chỉ hiện banner trong 60 giây

  Column(
    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
    verticalArrangement = Arrangement.spacedBy(14.dp)
  ) {
    // ---- Lời chào / tiêu đề
    Column {
      Text("Nhà thông minh BLE", style = MaterialTheme.typography.headlineSmall)
      Text("Điều khiển đèn và theo dõi chuyển động", style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    }

    // ---- Banner chuyển động (chỉ hiện khi vừa có cảnh báo)
    AnimatedVisibility(visible = showMotion) {
      if (latest != null) MotionBanner(latest.id, latest.time, latest.source)
    }

    // ---- Thẻ kết nối
    ConnectionCard(
      status = status, name = connectedName, channel = channel,
      nodeSOnline = nodeSOnline, cloudReachable = cloudSt.reachable,
      reconnecting = reconnecting, onConnect = onOpenConnect, onDisconnect = vm::disconnect
    )

    // ---- Điều khiển đèn
    val canControl = channel != ControlChannel.NONE
    SectionCard(
      title = "Đèn (Node A)",
      icon = Icons.Filled.Lightbulb,
      action = {
        FilledTonalIconButton(onClick = {
          if (speaker == null) speaker = VoiceSpeaker(ctx)   // Khởi tạo giọng đọc sớm để kịp đọc xác nhận
          showVoice = true
        }) {
          Icon(Icons.Filled.Mic, contentDescription = "Điều khiển bằng giọng nói")
        }
        IconButton(onClick = vm::requestStatus, enabled = canControl) {
          Icon(Icons.Filled.Refresh, contentDescription = "Làm mới trạng thái")
        }
      }
    ) {
      leds.chunked(2).forEach { row ->
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(bottom = 12.dp)) {
          row.forEach { led ->
            LedTile(led, enabled = canControl, modifier = Modifier.weight(1f)) { vm.toggleLed(led.number) }
          }
        }
      }
      Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Button(onClick = { vm.setAll(true) }, enabled = canControl, modifier = Modifier.weight(1f)) {
          Text("Bật tất cả")
        }
        OutlinedButton(onClick = { vm.setAll(false) }, enabled = canControl, modifier = Modifier.weight(1f)) {
          Text("Tắt tất cả")
        }
      }
      if (!canControl) {
        Spacer(Modifier.height(8.dp))
        Text("Hãy kết nối Bluetooth hoặc bật Internet để điều khiển đèn.",
          style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
    }

    // ---- Tiện ích: đến gần tự bật đèn + sinh trắc học
    SmartCard(vm)

    // ---- Đồng bộ dữ liệu
    SectionCard(title = "Đồng bộ dữ liệu", icon = Icons.Filled.CloudSync) {
      InfoRow("Internet điện thoại", if (isOnline) "Đang có mạng" else "Mất mạng",
        if (isOnline) StatusOnline else StatusOffline)
      InfoRow("Node S qua Internet", when (nodeSOnline) {
        true -> "Trực tuyến"; false -> "Ngoại tuyến"; null -> "Chưa rõ"
      }, when (nodeSOnline) {
        true -> StatusOnline; false -> StatusOffline; null -> MaterialTheme.colorScheme.onSurfaceVariant
      })
      InfoRow("Log Node S chờ đẩy lên CSDL", when (val p = pending) {
        null -> "chưa rõ (cần nối BLE với Node S)"
        0 -> "0 – đã đồng bộ hết"
        else -> "$p bản ghi"
      }, if ((pending ?: 0) > 0) StatusWarning else MaterialTheme.colorScheme.onSurface)
      InfoRow("Tải nhật ký lần cuối", if (sync.isSyncing) "đang tải..." else timeAgo(sync.lastSuccess))
      sync.error?.let {
        Spacer(Modifier.height(4.dp))
        Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
      }
    }
    Spacer(Modifier.height(8.dp))
  }
}

/** Banner đỏ báo vừa phát hiện chuyển động. */
@Composable
private fun MotionBanner(id: Long, time: Long, source: String) {
  Card(
    shape = RoundedCornerShape(20.dp),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
  ) {
    Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
      IconBadge(Icons.Filled.DirectionsRun, StatusOffline, size = 44)
      Spacer(Modifier.width(12.dp))
      Column {
        Text("Phát hiện chuyển động!", style = MaterialTheme.typography.titleMedium, color = StatusOffline)
        Text("Mã #$id lúc ${formatTime(time)} · qua $source", style = MaterialTheme.typography.bodyMedium)
      }
    }
  }
}

/** Thẻ trạng thái kết nối BLE + kênh điều khiển đang dùng. */
@Composable
private fun ConnectionCard(
  status: ConnectionStatus,
  name: String?,
  channel: ControlChannel,
  nodeSOnline: Boolean?,
  cloudReachable: Boolean,
  reconnecting: Boolean,
  onConnect: () -> Unit,
  onDisconnect: () -> Unit
) {
  val (label, color) = when (status) {
    ConnectionStatus.CONNECTED -> "Đã kết nối" to StatusOnline
    ConnectionStatus.CONNECTING, ConnectionStatus.DISCOVERING_SERVICES -> "Đang kết nối..." to StatusWarning
    ConnectionStatus.SCANNING -> "Đang quét..." to StatusWarning
    ConnectionStatus.DISCONNECTED -> (if (reconnecting) "Đang thử kết nối lại..." else "Chưa kết nối") to
      (if (reconnecting) StatusWarning else StatusOffline)
  }
  val connected = status == ConnectionStatus.CONNECTED
  SectionCard(
    title = "Kết nối",
    icon = if (connected) Icons.Filled.BluetoothConnected else Icons.Filled.Bluetooth
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Column(Modifier.weight(1f)) {
        StatusChip(label, color)
        Spacer(Modifier.height(6.dp))
        Text(if (connected) (name ?: "Thiết bị BLE") else "Chọn Node S (khuyên dùng) hoặc Node A",
          style = MaterialTheme.typography.bodyLarge)
      }
      if (status == ConnectionStatus.CONNECTING || status == ConnectionStatus.DISCOVERING_SERVICES) {
        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
      }
    }
    Spacer(Modifier.height(10.dp))
    InfoRow("Kênh điều khiển", channel.label,
      when (channel) {
        ControlChannel.BLE -> StatusOnline
        ControlChannel.CLOUD -> MaterialTheme.colorScheme.primary
        ControlChannel.NONE -> StatusOffline
      })
    InfoRow("Supabase (Wi-Fi)", when {
      !cloudReachable -> "Không truy cập được"
      nodeSOnline == true -> "Node S trực tuyến"
      nodeSOnline == false -> "Node S ngoại tuyến"
      else -> "Đã kết nối"
    })
    Spacer(Modifier.height(10.dp))
    if (connected) {
      OutlinedButton(onClick = onDisconnect, modifier = Modifier.fillMaxWidth()) { Text("Ngắt kết nối") }
    } else {
      FilledTonalButton(onClick = onConnect, modifier = Modifier.fillMaxWidth()) {
        Icon(Icons.Filled.Bluetooth, contentDescription = null)
        Spacer(Modifier.width(8.dp))
        Text("Kết nối thiết bị")
      }
    }
  }
}

/** Ô điều khiển 1 đèn: bấm để bật/tắt; sáng màu vàng khi đèn đang bật. */
@Composable
private fun LedTile(led: LedUi, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
  val on = led.isOn == true
  val bg by animateColorAsState(
    if (on) LampOn.copy(alpha = 0.22f) else MaterialTheme.colorScheme.surfaceVariant, label = "ledBg"
  )
  Card(
    onClick = onClick,
    enabled = enabled,                        // Không khoá ô khi đang chờ: bấm liên tục được
    modifier = modifier.height(116.dp),
    shape = RoundedCornerShape(18.dp),
    colors = CardDefaults.cardColors(containerColor = bg, disabledContainerColor = bg),
    border = if (on) BorderStroke(1.5.dp, LampOn) else null
  ) {
    Column(Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.SpaceBetween) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
          if (on) Icons.Filled.Lightbulb else Icons.Outlined.Lightbulb,
          contentDescription = null,
          tint = if (on) LampOn else MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.size(30.dp)
        )
        Spacer(Modifier.weight(1f))
        if (led.isPending) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
      }
      Column {
        Text("Đèn ${led.number}", style = MaterialTheme.typography.titleMedium)
        Text(
          when (led.isOn) { true -> "Đang bật"; false -> "Đang tắt"; null -> "Chưa rõ" } + " · GPIO ${led.gpio}",
          style = MaterialTheme.typography.bodyMedium,
          color = if (on) Color(0xFFB45309) else MaterialTheme.colorScheme.onSurfaceVariant
        )
      }
    }
  }
}
