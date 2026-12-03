package com.example.viewmodel

import com.example.voice.VoiceAction
import com.example.voice.VoiceCommandParser
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.ble.BleManager
import com.example.ble.ConnectionStatus
import com.example.ble.DiscoveredDevice
import com.example.data.AppSettings
import com.example.data.MotionNotifier
import com.example.data.NetworkMonitor
import com.example.data.SettingsStore
import com.example.data.local.AppDatabase
import com.example.data.local.CloudLog
import com.example.data.local.LocalEvent
import com.example.data.remote.SupabaseApi
import com.example.proximity.ProximityDetector
import com.example.proximity.Zone
import com.example.security.BioAction
import com.example.wifi.CloudControl
import com.example.wifi.CloudStatus
import com.example.wifi.ControlChannel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/** Thông tin một đèn để vẽ lên giao diện. */
data class LedUi(
  val number: Int,          // 1..4
  val gpio: Int,            // Chân GPIO trên Node A
  val isOn: Boolean?,       // null = chưa biết trạng thái
  val isPending: Boolean    // Đang chờ thiết bị xác nhận lệnh
)

/** Một lần phát hiện chuyển động (gộp từ BLE và từ nhật ký đám mây). */
data class MotionAlert(val id: Long, val time: Long, val source: String)

/** Kết quả một lệnh giọng nói: heard = câu đã nghe được, message = câu xác nhận / lỗi. */
data class VoiceOutcome(val success: Boolean, val heard: String, val message: String)

/** Trạng thái đồng bộ nhật ký từ Supabase về điện thoại. */
/** Trạng thái chức năng "đến gần tự bật đèn" để hiển thị. */
data class ProximityUi(
  val enabled: Boolean = false,
  val rssi: Int? = null,            // RSSI đã làm mượt (dBm); null = không thấy thiết bị
  val zone: Zone = Zone.UNKNOWN,
  val armed: Boolean = true,        // true = lần đến gần tới sẽ bật đèn
  val distance: String = ""         // Khoảng cách ước lượng
)

data class SyncUi(
  val isSyncing: Boolean = false,
  val lastSuccess: Long = 0L,
  val error: String? = null
)

/**
 * ViewModel duy nhất của app: giữ trạng thái, nhận dữ liệu BLE, gọi Supabase (nhật ký + điều khiển qua Internet).
 * Giao diện chỉ đọc StateFlow và gọi các hàm public bên dưới.
 */
class MainViewModel(application: Application) : AndroidViewModel(application) {
  // ---------------------------------------------------------------- thành phần
  private val db = AppDatabase.getDatabase(application)
  private val localDao = db.localEventDao()
  private val cloudDao = db.cloudLogDao()
  private val settingsStore = SettingsStore(application)
  private val network = NetworkMonitor(application)
  private val notifier = MotionNotifier(application)
  private val supabase = SupabaseApi()
  private val cloud = CloudControl()          // Điều khiển qua Internet (bảng device_states)
  val bleManager = BleManager(application)

  // ---------------------------------------------------------------- trạng thái chung
  val settings: StateFlow<AppSettings> = settingsStore.settings
  val isOnline: StateFlow<Boolean> = network.isOnline
  val connectionStatus: StateFlow<ConnectionStatus> = bleManager.connectionStatus
  val connectedName: StateFlow<String?> = bleManager.connectedDeviceName

  /**
   * Thứ tự CỐ ĐỊNH của thiết bị trong danh sách: gán 1 lần khi thấy thiết bị lần đầu
   * (Node S trước, rồi Node A, rồi ESP32 khác; cùng loại thì theo thứ tự tìm thấy).
   * RSSI thay đổi KHÔNG làm thiết bị nhảy vị trí -> dễ bấm.
   */
  private val deviceOrder = mutableMapOf<String, Long>()
  private var deviceSeq = 0L
  private fun orderOf(d: DiscoveredDevice): Long = deviceOrder.getOrPut(d.address.uppercase()) {
    val group = when {
      d.name.contains("NODE_S", true) -> 0L
      d.name.contains("NODE_A", true) -> 1L
      else -> 2L
    }
    group * 1_000_000L + deviceSeq++
  }

  /** Chỉ những thiết bị KẾT NỐI ĐƯỢC của đề tài (Node S, Node A, ESP32); bỏ Node B (chỉ phát quảng bá). */
  val devices: StateFlow<List<DiscoveredDevice>> = bleManager.discoveredDevices
    .map { list ->
      list.filter { it.connectable && (it.isEsp32 || isProjectNode(it.name)) && !it.name.contains("NODE_B", true) }
        .sortedBy { orderOf(it) }
    }
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

  /** Toàn bộ thiết bị BLE quét được (dùng khi bật "Hiện tất cả" – phòng khi ESP chưa có tên). */
  val allDevices: StateFlow<List<DiscoveredDevice>> = bleManager.discoveredDevices
    .map { list -> list.filter { it.connectable }.sortedBy { orderOf(it) } }
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

  private val _ledStates = MutableStateFlow<List<Boolean?>>(listOf(null, null, null, null))
  private val _pending = MutableStateFlow<Set<Int>>(emptySet())   // Đèn đang có lệnh chờ xác nhận (chỉ để hiện vòng xoay)
  private val outstanding = IntArray(4)                             // Số lệnh chưa được xác nhận của từng đèn
  private var ackTimeoutJob: Job? = null
  private var lastCloudWrite = 0L
  val leds: StateFlow<List<LedUi>> = combine(_ledStates, _pending) { states, pending ->
    LED_GPIOS.mapIndexed { i, gpio -> LedUi(i + 1, gpio, states[i], (i + 1) in pending) }
  }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

  private val _cloudStatus = MutableStateFlow(CloudStatus())
  val cloudStatus: StateFlow<CloudStatus> = _cloudStatus.asStateFlow()

  private val _nodeSPending = MutableStateFlow<Int?>(null)   // Số log Node S chưa đẩy được lên CSDL
  val nodeSPending: StateFlow<Int?> = _nodeSPending.asStateFlow()

  /** Wi-Fi của Node S do chính Node S báo qua BLE ("WIFI:1/0"); null = chưa biết (không nối BLE với Node S). */
  private val _nodeSWifi = MutableStateFlow<Boolean?>(null)

  /**
   * Node S có đang trực tuyến qua Internet không:
   *  - Đang nối BLE với Node S và nhận được "WIFI:" -> tin trực tiếp từ Node S (chính xác nhất)
   *  - Ngược lại -> dựa vào cột last_seen trên Supabase (Node S ghi mỗi 30 s)
   */
  val nodeSOnline: StateFlow<Boolean?> = combine(_nodeSWifi, _cloudStatus) { wifi, cs ->
    wifi ?: cs.deviceOnline
  }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

  private val _reconnecting = MutableStateFlow(false)
  val reconnecting: StateFlow<Boolean> = _reconnecting.asStateFlow()

  /** Kênh điều khiển đang dùng: ưu tiên BLE, không có BLE thì qua Internet (Supabase). */
  val channel: StateFlow<ControlChannel> = combine(connectionStatus, _cloudStatus, settings) { st, cs, s ->
    when {
      st == ConnectionStatus.CONNECTED -> ControlChannel.BLE
      s.supabaseUrl.isNotBlank() && cs.reachable -> ControlChannel.CLOUD
      else -> ControlChannel.NONE
    }
  }.stateIn(viewModelScope, SharingStarted.Eagerly, ControlChannel.NONE)

  // ---------------------------------------------------------------- nhật ký
  val cloudLogs: StateFlow<List<CloudLog>> = cloudDao.observeRecent(300)
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
  val localEvents: StateFlow<List<LocalEvent>> = localDao.observeRecent(300)
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

  private val _sync = MutableStateFlow(SyncUi())
  val sync: StateFlow<SyncUi> = _sync.asStateFlow()

  /** Danh sách cảnh báo: gộp cảnh báo BLE và bản ghi MOTION_DETECTED trên đám mây, bỏ trùng. */
  val motionAlerts: StateFlow<List<MotionAlert>> =
    combine(localDao.observeMotions(200), cloudDao.observeRecent(500)) { local, cloud ->
      val all = local.map { MotionAlert(it.refId, it.timestamp, "Bluetooth") } +
        cloud.filter { it.eventType == "MOTION_DETECTED" }
          .map { MotionAlert(parseRefId(it.message), it.displayTime, "Đám mây") }
      val merged = ArrayList<MotionAlert>()
      for (a in all.sortedByDescending { it.time }) {
        // Cùng mã sự kiện và cách nhau dưới 10 phút => cùng một lần chuyển động
        if (merged.none { it.id == a.id && abs(it.time - a.time) < 10 * 60_000L }) merged.add(a)
      }
      merged
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

  private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
  val messages: SharedFlow<String> = _messages.asSharedFlow()   // Thông báo ngắn (Snackbar)

  private var userDisconnected = false

  // ---- Đến gần tự bật đèn
  private val detector = ProximityDetector()
  private val _proximity = MutableStateFlow(ProximityUi())
  val proximity: StateFlow<ProximityUi> = _proximity.asStateFlow()
  private var lastSeenAt = 0L               // Lần cuối nhận được RSSI của thiết bị
  private var lastProximityConnect = 0L     // Chống gọi kết nối dồn dập khi quét thấy thiết bị
  private var pendingProximity = false      // Đã phát hiện đến gần nhưng chưa kết nối xong để gửi lệnh
  private var reconnectJob: Job? = null
  private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

  init {
    // 1. Nhận dữ liệu BLE (Notify) từ Node A / Node S
    viewModelScope.launch {
      bleManager.incomingPackets.collect { packet ->
        if (packet.direction == "RX") packet.text.split('\n', '\r').forEach { handleLine(it.trim()) }
      }
    }
    // 2. Theo dõi trạng thái kết nối: vừa kết nối thì hỏi trạng thái, bị rớt thì tự kết nối lại
    viewModelScope.launch {
      var previous = ConnectionStatus.DISCONNECTED
      connectionStatus.collect { now ->
        if (now == ConnectionStatus.CONNECTED && previous != ConnectionStatus.CONNECTED) onConnected()
        if (now == ConnectionStatus.DISCONNECTED && previous == ConnectionStatus.CONNECTED) onDisconnected()
        previous = now
      }
    }
    // 3. Đọc bảng device_states mỗi 3 s: Node S có trực tuyến không, trạng thái đèn (khi không dùng BLE)
    viewModelScope.launch {
      while (isActive) {
        pollCloud()
        delay(3000)
      }
    }
    // 4. Có Internet trở lại thì đồng bộ nhật ký ngay
    viewModelScope.launch {
      isOnline.collect { online -> if (online) refreshCloudLogs(silent = true) }
    }
    // 5. Đến gần tự bật đèn: RSSI khi đang kết nối
    viewModelScope.launch { bleManager.connectedRssi.collect { onProximityRssi(it) } }
    // 6. Đến gần tự bật đèn: RSSI khi quét (lúc chưa kết nối) – chỉ xét đúng thiết bị đã dùng gần nhất
    viewModelScope.launch {
      bleManager.scanRssi.collect { (addr, rssi) ->
        val s = settings.value
        if (s.proximityEnabled && addr.equals(s.lastDeviceAddress, ignoreCase = true)) {
          onProximityRssi(rssi)
          connectForProximity()
        }
      }
    }
    // 7. Vòng lặp 1,5 s: đang kết nối thì đọc RSSI, chưa kết nối thì quét định kỳ để tìm thiết bị
    viewModelScope.launch {
      var lastScan = 0L
      while (isActive) {
        val s = settings.value
        if (s.proximityEnabled && s.lastDeviceAddress.isNotBlank()) {
          detector.nearThreshold = s.proximityThreshold
          val now = System.currentTimeMillis()
          when (connectionStatus.value) {
            ConnectionStatus.CONNECTED -> bleManager.readRssi()
            ConnectionStatus.DISCONNECTED ->
              if (!_reconnecting.value && now - lastScan > 20_000) { lastScan = now; bleManager.startScan() }
            else -> Unit
          }
          // Quá 8 s không nhận được RSSI -> coi như đang ở xa
          if (now - lastSeenAt > 8_000) { detector.onLost(now); publishProximity() }
        }
        delay(1500)
      }
    }
    // 8. Đồng bộ nhật ký định kỳ mỗi 30 s
    viewModelScope.launch {
      while (isActive) {
        delay(30_000)
        if (isOnline.value) refreshCloudLogs(silent = true)
      }
    }
  }

  // ================================================================ BLE: kết nối
  fun startScan() = bleManager.startScan()
  fun stopScan() = bleManager.stopScan()

  /** Kết nối một thiết bị: chọn đúng UUID theo loại node rồi kết nối, lưu lại để tự kết nối lần sau. */
  fun connect(device: DiscoveredDevice) {
    userDisconnected = false
    reconnectJob?.cancel()                 // Người dùng tự chọn thiết bị -> dừng vòng tự kết nối lại cũ
    _reconnecting.value = false
    applyUuidsFor(device.name)
    settingsStore.update { it.copy(lastDeviceName = device.name, lastDeviceAddress = device.address) }
    bleManager.connect(device)
  }

  /** Người dùng chủ động ngắt kết nối: không tự kết nối lại. */
  fun disconnect() {
    userDisconnected = true
    reconnectJob?.cancel()
    _reconnecting.value = false
    bleManager.disconnect()
  }

  /** Đặt UUID Service/Characteristic tương ứng Node A hoặc Node S. */
  private fun applyUuidsFor(name: String) {
    when {
      name.contains("NODE_S", true) -> bleManager.setCustomUuids(SERVICE_S, CHAR_S, CHAR_S)
      name.contains("NODE_A", true) -> bleManager.setCustomUuids(SERVICE_A, CHAR_A, CHAR_A)
    }
  }

  /** Vừa kết nối xong: hỏi trạng thái 4 đèn (và số log chờ nếu là Node S). */
  private fun onConnected() {
    reconnectJob?.cancel()
    _reconnecting.value = false
    viewModelScope.launch {
      delay(600)                                   // Chờ bật Notify xong
      bleManager.send("STATUS\n")
      // Một số máy bật Notify chậm -> chưa nhận được trạng thái thì hỏi lại 1 lần
      delay(1500)
      if (connectionStatus.value == ConnectionStatus.CONNECTED && _ledStates.value.all { it == null }) {
        bleManager.send("STATUS\n")
      }
      // Kết nối được là nhờ phát hiện đến gần -> gửi lệnh bật đèn đang chờ
      if (pendingProximity) {
        delay(800)
        pendingProximity = false
        turnOnTarget(settings.value.proximityTarget)
      }
    }
    _messages.tryEmit("Đã kết nối ${connectedName.value ?: "thiết bị"}")
  }

  /** Bị rớt kết nối ngoài ý muốn: thử kết nối lại tối đa 6 lần, mỗi lần cách 10 s. */
  private fun onDisconnected() {
    outstanding.fill(0)
    _nodeSWifi.value = null
    _nodeSPending.value = null
    _pending.value = emptySet()
    val s = settings.value
    if (userDisconnected || !s.autoReconnect || s.lastDeviceAddress.isBlank()) return
    _messages.tryEmit("Mất kết nối Bluetooth, đang thử kết nối lại...")
    reconnectJob?.cancel()
    reconnectJob = viewModelScope.launch {
      _reconnecting.value = true
      repeat(6) {
        delay(3000)
        if (connectionStatus.value == ConnectionStatus.CONNECTED) return@launch
        if (connectionStatus.value == ConnectionStatus.DISCONNECTED) {
          applyUuidsFor(s.lastDeviceName)
          bleManager.connectByAddress(s.lastDeviceName, s.lastDeviceAddress)
        }
        delay(7000)
      }
      _reconnecting.value = false
      if (connectionStatus.value != ConnectionStatus.CONNECTED) {
        _messages.tryEmit("Không kết nối lại được, hãy bấm Kết nối để thử lại")
      }
    }
  }

  // ================================================================ BLE: dữ liệu nhận
  /** Xử lý một dòng Notify: STATE / OK / ERR / ALERT:MOTION / SYNC */
  private fun handleLine(line: String) {
    when {
      line.startsWith("STATE:") -> {
        val bits = line.removePrefix("STATE:")
        _ledStates.value = _ledStates.value.mapIndexed { i, old ->
          // Đèn còn lệnh mới hơn đang chờ (bấm liên tục) -> giữ trạng thái đang hiển thị, tránh nháy qua lại
          if (outstanding[i] > 0) old
          else when (bits.getOrNull(i)) { '1' -> true; '0' -> false; else -> old }
        }
      }
      line.startsWith("OK:") -> applyCommandResult(line.removePrefix("OK:"))
      line.startsWith("ERR:") -> {
        val cmd = line.removePrefix("ERR:")
        outstanding.fill(0)
        publishPending()
        _messages.tryEmit("Lệnh $cmd chưa thực hiện được")
        logLocal("ERROR", "Lệnh $cmd không tới được Node A")
        bleManager.send("STATUS\n")               // Hỏi lại trạng thái thật để sửa giao diện
      }
      line.startsWith("ALERT:MOTION:") -> {
        val id = line.removePrefix("ALERT:MOTION:").toLongOrNull() ?: 0L
        logLocal("MOTION", "Phát hiện chuyển động #$id", refId = id)
        if (settings.value.motionNotification) notifier.show(id, timeFmt.format(Date()))
        _messages.tryEmit("Phát hiện chuyển động #$id")
      }
      line.startsWith("SYNC:") -> _nodeSPending.value = line.removePrefix("SYNC:").toIntOrNull()
      line.startsWith("WIFI:") -> _nodeSWifi.value = line.removePrefix("WIFI:").trim() == "1"
    }
  }

  /** Các đèn mà một lệnh tác động: ALL_* -> 1..4, LEDn_* -> n. */
  private fun ledsOf(cmd: String): List<Int> = when {
    cmd == "ALL_ON" || cmd == "ALL_OFF" -> listOf(1, 2, 3, 4)
    cmd.startsWith("LED") && cmd.length >= 7 -> listOfNotNull(cmd[3].digitToIntOrNull()?.takeIf { it in 1..4 })
    else -> emptyList()
  }

  /**
   * Thiết bị xác nhận "OK:<lệnh>": giảm số lệnh đang chờ của đèn đó.
   * Nếu đèn không có lệnh nào đang chờ (lệnh đến từ nơi khác) thì cập nhật theo lệnh.
   */
  private fun applyCommandResult(cmd: String) {
    val on = cmd.endsWith("_ON")
    val states = _ledStates.value.toMutableList()
    for (n in ledsOf(cmd)) {
      if (outstanding[n - 1] > 0) outstanding[n - 1]-- else states[n - 1] = on
    }
    _ledStates.value = states
    publishPending()
  }

  private fun publishPending() {
    _pending.value = (1..4).filter { outstanding[it - 1] > 0 }.toSet()
  }

  // ================================================================ điều khiển đèn
  fun toggleLed(number: Int) {
    val current = _ledStates.value.getOrNull(number - 1) ?: false
    setLed(number, !current)
  }

  /** Bật/tắt một đèn qua kênh đang có (BLE hoặc Internet). */
  fun setLed(number: Int, on: Boolean) {
    sendLedCommand("LED${number}_${if (on) "ON" else "OFF"}", listOf(number), on)
  }

  /** Bật/tắt cả 4 đèn. */
  fun setAll(on: Boolean) {
    sendLedCommand(if (on) "ALL_ON" else "ALL_OFF", listOf(1, 2, 3, 4), on)
  }

  /**
   * Gửi lệnh đèn. Giao diện đổi NGAY khi bấm (không khoá ô đèn), thiết bị xác nhận sau.
   * Bấm liên tục: mỗi lần bấm là 1 lệnh mới, không phải chờ lệnh trước.
   */
  private fun sendLedCommand(cmd: String, numbers: List<Int>, on: Boolean) {
    val ch = channel.value
    if (ch == ControlChannel.NONE) {
      _messages.tryEmit("Chưa có kết nối: hãy kết nối Bluetooth hoặc kiểm tra Internet")
      return
    }
    _ledStates.value = _ledStates.value.mapIndexed { i, old -> if ((i + 1) in numbers) on else old }

    when (ch) {
      ControlChannel.BLE -> {
        numbers.forEach { outstanding[it - 1]++ }
        publishPending()
        bleManager.send("$cmd\n")
        logLocal("COMMAND", "Gửi $cmd qua Bluetooth", source = connectedName.value ?: "")
        // Quá 4 s chưa xác nhận: bỏ đếm chờ và hỏi lại trạng thái thật (không chặn người dùng)
        ackTimeoutJob?.cancel()
        ackTimeoutJob = viewModelScope.launch {
          delay(4000)
          if (outstanding.any { it > 0 }) {
            outstanding.fill(0)
            publishPending()
            if (connectionStatus.value == ConnectionStatus.CONNECTED) bleManager.send("STATUS\n")
          }
        }
      }
      ControlChannel.CLOUD -> {
        lastCloudWrite = System.currentTimeMillis()
        _pending.value = _pending.value + numbers
        val s = settings.value
        viewModelScope.launch {
          val ok = cloud.writeLeds(s.supabaseUrl, s.supabaseKey, numbers, on)
          lastCloudWrite = System.currentTimeMillis()
          _pending.value = _pending.value - numbers.toSet()
          if (ok) {
            logLocal("COMMAND", "Gửi $cmd qua Internet (Supabase)", source = "Supabase")
          } else {
            _messages.tryEmit("Gửi lệnh qua Internet thất bại")
            pollCloud(force = true)
          }
        }
      }
      ControlChannel.NONE -> Unit
    }
  }

  /** Yêu cầu thiết bị gửi lại trạng thái (nút làm mới). */
  fun requestStatus() {
    if (connectionStatus.value == ConnectionStatus.CONNECTED) bleManager.send("STATUS\n")
    else viewModelScope.launch { pollCloud(force = true) }
  }

  // ================================================================ tiện ích: đến gần / sinh trắc học
  /** Bật đèn theo lựa chọn: 0 = tất cả, 1..4 = đèn tương ứng. */
  private fun turnOnTarget(target: Int) {
    if (target in 1..4) setLed(target, true) else setAll(true)
  }

  private fun targetLabel(target: Int) = if (target in 1..4) "đèn $target" else "tất cả đèn"

  /** Nhận 1 mẫu RSSI (khi kết nối hoặc khi quét); đủ điều kiện "đến gần" thì bật đèn. */
  private fun onProximityRssi(rssi: Int) {
    if (!settings.value.proximityEnabled) return
    val now = System.currentTimeMillis()
    lastSeenAt = now
    detector.nearThreshold = settings.value.proximityThreshold
    if (detector.onRssi(rssi, now)) fireProximity()
    publishProximity()
  }

  /** Vừa phát hiện người dùng đến gần. */
  private fun fireProximity() {
    val target = settings.value.proximityTarget
    _messages.tryEmit("Bạn đã đến gần – bật ${targetLabel(target)}")
    logLocal("COMMAND", "Đến gần (RSSI ${detector.smoothed?.toInt()} dBm) -> bật ${targetLabel(target)}", source = "Proximity")
    if (connectionStatus.value == ConnectionStatus.CONNECTED) {
      turnOnTarget(target)
      return
    }
    // Chưa kết nối BLE: kết nối rồi gửi trong onConnected; quá 12 s vẫn chưa được thì gửi qua Internet
    pendingProximity = true
    connectForProximity(force = true)
    viewModelScope.launch {
      delay(12_000)
      if (pendingProximity && channel.value == ControlChannel.CLOUD) {
        pendingProximity = false
        turnOnTarget(target)
      }
    }
  }

  /** Quét thấy thiết bị quen khi đang chưa kết nối -> kết nối luôn để theo dõi RSSI chính xác hơn. */
  private fun connectForProximity(force: Boolean = false) {
    val s = settings.value
    val now = System.currentTimeMillis()
    val idle = connectionStatus.value == ConnectionStatus.DISCONNECTED || connectionStatus.value == ConnectionStatus.SCANNING
    if (!idle || _reconnecting.value || s.lastDeviceAddress.isBlank()) return
    if (userDisconnected && !force) return               // Người dùng chủ động ngắt thì chỉ kết nối khi thật sự đến gần
    if (now - lastProximityConnect < 10_000) return
    lastProximityConnect = now
    bleManager.stopScan()
    applyUuidsFor(s.lastDeviceName)
    bleManager.connectByAddress(s.lastDeviceName, s.lastDeviceAddress)
  }

  private fun publishProximity() {
    val avg = detector.smoothed
    _proximity.value = ProximityUi(
      enabled = settings.value.proximityEnabled,
      rssi = avg?.toInt(),
      zone = detector.zone,
      armed = detector.armed,
      distance = avg?.let { ProximityDetector.distanceLabel(it) } ?: ""
    )
  }

  /** Bật/tắt chức năng đến gần tự bật đèn. */
  fun setProximityEnabled(on: Boolean) {
    settingsStore.update { it.copy(proximityEnabled = on) }
    detector.reset()
    lastSeenAt = 0L
    pendingProximity = false
    publishProximity()
    if (on && settings.value.lastDeviceAddress.isBlank()) {
      _messages.tryEmit("Hãy kết nối Node S hoặc Node A một lần để app ghi nhớ thiết bị")
    }
  }

  /** Quét khuôn mặt / vân tay thành công. */
  /** Xác thực (khuôn mặt trong app hoặc vân tay) thành công -> thực hiện hành động. */
  fun onBiometricSuccess(action: BioAction, method: String = "Vân tay") {
    when (action) {
      BioAction.LIGHT -> {
        val target = settings.value.bioTarget
        logLocal("COMMAND", "Xác thực $method -> bật ${targetLabel(target)}", source = method)
        _messages.tryEmit("Xác thực $method thành công – bật ${targetLabel(target)}")
        turnOnTarget(target)
      }
      BioAction.DOOR -> {
        // TODO (phát triển sau): gửi lệnh mở cửa có ký HMAC + mã chống phát lại, ví dụ "DOOR_OPEN:<nonce>|<hmac>"
        logLocal("COMMAND", "Xác thực $method -> yêu cầu mở cửa", source = method)
        _messages.tryEmit("Xác thực thành công. Chức năng mở cửa đang được phát triển")
      }
    }
  }

  fun onBiometricError(message: String) { _messages.tryEmit(message) }

  // ================================================================ điều khiển bằng giọng nói
  /**
   * Xử lý kết quả nhận dạng giọng nói. Thử lần lượt các phương án câu chữ (tốt nhất trước),
   * phương án đầu tiên hiểu được thì thực hiện. Trả về kết quả để hộp thoại hiển thị / đọc lên.
   */
  fun handleVoiceCommand(candidates: List<String>): VoiceOutcome {
    val heard = candidates.firstOrNull().orEmpty()
    val target = settings.value.voiceTarget
    var matched: Pair<String, List<VoiceAction>>? = null
    for (c in candidates) {
      val actions = VoiceCommandParser.parse(c, target)
      if (actions.isNotEmpty()) { matched = c to actions; break }
    }
    if (matched == null) {
      return VoiceOutcome(false, heard, "Chưa hiểu lệnh. Hãy nói, ví dụ: \"Bật đèn\", \"Tắt đèn 2\", \"Tắt tất cả\".")
    }
    if (channel.value == ControlChannel.NONE) {
      return VoiceOutcome(false, matched.first, "Chưa có kết nối: hãy kết nối Bluetooth hoặc bật Internet.")
    }
    val (text, actions) = matched
    actions.forEach { a ->
      if (a.leds.size == 4) setAll(a.on) else a.leds.forEach { setLed(it, a.on) }
    }
    val summary = VoiceCommandParser.describe(actions)
    logLocal("COMMAND", "Giọng nói \"$text\" -> $summary", source = "Giọng nói")
    return VoiceOutcome(true, text, "Đã ${summary.replaceFirstChar { it.lowercase() }}")
  }

  /** Hiện một thông báo ngắn (Snackbar). */
  fun showMessage(message: String) { _messages.tryEmit(message) }

  // ================================================================ Internet (Supabase device_states)
  /** Đọc bảng device_states: Node S có trực tuyến không; khi không dùng BLE thì lấy trạng thái đèn từ bảng. */
  private suspend fun pollCloud(force: Boolean = false) {
    val s = settings.value
    if (s.supabaseUrl.isBlank() || !isOnline.value) {
      _cloudStatus.value = CloudStatus(error = if (s.supabaseUrl.isBlank()) "Chưa nhập Supabase URL" else "Không có Internet")
      return
    }
    val snap = cloud.read(s.supabaseUrl, s.supabaseKey)
    _cloudStatus.value = CloudStatus(
      reachable = snap.reachable,
      deviceOnline = snap.online,
      lastSeen = snap.lastSeen,
      lastChecked = System.currentTimeMillis(),
      error = snap.error
    )
    val useCloudStates = connectionStatus.value != ConnectionStatus.CONNECTED &&
      _pending.value.isEmpty() && System.currentTimeMillis() - lastCloudWrite > 2500
    if (snap.reachable && (useCloudStates || force)) {
      _ledStates.value = _ledStates.value.mapIndexed { i, old -> snap.leds.getOrNull(i) ?: old }
    }
  }

  // ================================================================ nhật ký đám mây
  /** Tải nhật ký mới nhất từ Supabase, lưu vào máy. Lỗi thì giữ nguyên dữ liệu đã lưu. */
  fun refreshCloudLogs(silent: Boolean = false) {
    if (_sync.value.isSyncing) return
    viewModelScope.launch {
      _sync.value = _sync.value.copy(isSyncing = true)
      val s = settings.value
      supabase.fetchLogs(s.supabaseUrl, s.supabaseKey)
        .onSuccess { logs ->
          cloudDao.upsertAll(logs)
          cloudDao.trim(500)
          _sync.value = SyncUi(lastSuccess = System.currentTimeMillis())
          if (!silent) _messages.tryEmit("Đã đồng bộ ${logs.size} bản ghi")
        }
        .onFailure { e ->
          _sync.value = _sync.value.copy(isSyncing = false, error = e.localizedMessage ?: "Lỗi đồng bộ")
          if (!silent) _messages.tryEmit("Không đồng bộ được: ${e.localizedMessage}")
        }
    }
  }

  // ================================================================ tiện ích
  private fun logLocal(type: String, message: String, refId: Long = 0L, source: String = "") {
    viewModelScope.launch {
      localDao.insert(LocalEvent(type = type, message = message, refId = refId, source = source))
    }
  }

  fun clearMotionHistory() = viewModelScope.launch { localDao.clearMotions() }
  fun clearLocalData() = viewModelScope.launch {
    localDao.clearAll()
    cloudDao.clearAll()
    _messages.tryEmit("Đã xóa dữ liệu lưu trên điện thoại")
  }

  fun updateSettings(transform: (AppSettings) -> AppSettings) {
    settingsStore.update(transform)
    viewModelScope.launch { pollCloud() }
  }

  /** Số lần chuyển động trong hôm nay. */
  fun countToday(alerts: List<MotionAlert>): Int {
    val start = Calendar.getInstance().apply {
      set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    return alerts.count { it.time >= start }
  }

  override fun onCleared() {
    super.onCleared()
    reconnectJob?.cancel()
    network.release()
    bleManager.disconnect()
  }

  companion object {
    val LED_GPIOS = listOf(13, 12, 11, 3)                       // Chân GPIO của 4 LED trên Node A
    const val SERVICE_A = "4fafc201-1fb5-459e-8fcc-c5c9c331914b"
    const val CHAR_A = "beb5483e-36e1-4688-b7f5-ea07361b26a8"
    const val SERVICE_S = "12345678-1234-5678-1234-56789abcdef0"
    const val CHAR_S = "12345678-1234-5678-1234-56789abcdef1"

    fun isProjectNode(name: String) = name.contains("NODE_A", true) || name.contains("NODE_S", true)

    /** Lấy số sau dấu # trong câu mô tả, ví dụ "... chuyển động #12" -> 12 */
    fun parseRefId(message: String): Long =
      Regex("#(\\d+)").find(message)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
  }
}
