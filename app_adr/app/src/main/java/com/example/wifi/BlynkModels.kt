package com.example.wifi

/** Kênh dùng để gửi lệnh điều khiển đèn. */
enum class ControlChannel(val label: String) {
  BLE("Bluetooth (BLE)"),   // Gửi trực tiếp qua BLE tới Node A hoặc Node S
  BLYNK("Internet (Blynk)"),// Gửi qua Blynk Cloud -> Node S -> Node A
  NONE("Chưa kết nối")
}

/** Trạng thái Node S trên Blynk Cloud. */
data class BlynkStatus(
  val deviceOnline: Boolean = false,     // Node S có đang kết nối Blynk không
  val reachable: Boolean = false,        // Điện thoại có gọi được máy chủ Blynk không
  val lastChecked: Long = 0L,
  val error: String? = null
)
