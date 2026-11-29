package com.example.wifi

/** Kênh dùng để gửi lệnh điều khiển đèn. */
enum class ControlChannel(val label: String) {
  BLE("Bluetooth (BLE)"),          // Gửi trực tiếp qua BLE tới Node A hoặc Node S
  CLOUD("Internet (Supabase)"),    // Ghi bảng device_states -> Node S đọc (0,7 s) -> Node A
  NONE("Chưa kết nối")
}

/** Trạng thái kết nối tới Supabase và Node S (qua cột last_seen). */
data class CloudStatus(
  val reachable: Boolean = false,        // Điện thoại có gọi được Supabase không
  val deviceOnline: Boolean? = null,     // Node S còn báo về trong 90 s qua? null = bảng chưa có cột last_seen
  val lastSeen: Long = 0L,               // Lần cuối Node S báo về (ms)
  val lastChecked: Long = 0L,
  val error: String? = null
)

/** Kết quả đọc bảng device_states. */
data class CloudSnapshot(
  val reachable: Boolean = false,
  val online: Boolean? = null,
  val leds: List<Boolean?> = listOf(null, null, null, null),
  val lastSeen: Long = 0L,
  val error: String? = null
)
