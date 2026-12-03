package com.example.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Toàn bộ cài đặt của app. Giá trị mặc định khớp với cấu hình trong node_s.ino. */
data class AppSettings(
  val supabaseUrl: String = "https://your-project-ref.supabase.co",
  val supabaseKey: String = DEFAULT_SUPABASE_KEY,
  val blynkToken: String = "YOUR_BLYNK_AUTH_TOKEN",
  val blynkHost: String = "blynk.cloud",
  val autoReconnect: Boolean = true,      // Tự kết nối lại BLE khi bị rớt
  val motionNotification: Boolean = true, // Hiện thông báo hệ thống khi có chuyển động
  val lastDeviceName: String = "",        // Thiết bị BLE kết nối gần nhất
  val lastDeviceAddress: String = "",
  // ---- Tiện ích thông minh
  val proximityEnabled: Boolean = false,  // Đến gần thì tự bật đèn
  val proximityThreshold: Int = -65,      // Ngưỡng RSSI (dBm) coi là "ở gần"
  val proximityTarget: Int = 0,           // Đèn được bật khi đến gần: 0 = tất cả, 1..4 = từng đèn
  val bioTarget: Int = 0,                 // Đèn được bật sau khi quét mặt/vân tay: 0 = tất cả, 1..4
  val faceThreshold: Float = 0.6f,        // Ngưỡng độ giống khuôn mặt (cosine) để coi là đúng người
  // ---- Điều khiển bằng giọng nói
  val voiceTarget: Int = 0,               // Đèn khi nói "Bật đèn"/"Tắt đèn" không kèm số: 0 = tất cả, 1..4
  val voiceSpeak: Boolean = true          // Đọc câu xác nhận sau khi thực hiện lệnh
) {
  companion object {
    const val DEFAULT_SUPABASE_KEY =
      "YOUR_SUPABASE_ANON_KEY"
  }
}

/** Đọc/ghi cài đặt vào SharedPreferences và phát ra dạng StateFlow cho giao diện. */
class SettingsStore(context: Context) {
  private val prefs = context.getSharedPreferences("iot_ble_settings", Context.MODE_PRIVATE)
  private val _settings = MutableStateFlow(load())
  val settings: StateFlow<AppSettings> = _settings.asStateFlow()

  private fun load(): AppSettings {
    val d = AppSettings()
    return AppSettings(
      supabaseUrl = prefs.getString("supabase_url", d.supabaseUrl) ?: d.supabaseUrl,
      supabaseKey = prefs.getString("supabase_key", d.supabaseKey) ?: d.supabaseKey,
      blynkToken = prefs.getString("blynk_token", d.blynkToken) ?: d.blynkToken,
      blynkHost = prefs.getString("blynk_host", d.blynkHost) ?: d.blynkHost,
      autoReconnect = prefs.getBoolean("auto_reconnect", d.autoReconnect),
      motionNotification = prefs.getBoolean("motion_notification", d.motionNotification),
      lastDeviceName = prefs.getString("last_device_name", "") ?: "",
      lastDeviceAddress = prefs.getString("last_device_address", "") ?: "",
      proximityEnabled = prefs.getBoolean("proximity_enabled", d.proximityEnabled),
      proximityThreshold = prefs.getInt("proximity_threshold", d.proximityThreshold),
      proximityTarget = prefs.getInt("proximity_target", d.proximityTarget),
      bioTarget = prefs.getInt("bio_target", d.bioTarget),
      faceThreshold = prefs.getFloat("face_threshold", d.faceThreshold),
      voiceTarget = prefs.getInt("voice_target", d.voiceTarget),
      voiceSpeak = prefs.getBoolean("voice_speak", d.voiceSpeak)
    )
  }

  /** Cập nhật một phần cài đặt: update { it.copy(blynkToken = "...") } */
  fun update(transform: (AppSettings) -> AppSettings) {
    val s = transform(_settings.value)
    _settings.value = s
    prefs.edit()
      .putString("supabase_url", s.supabaseUrl.trim().trimEnd('/'))
      .putString("supabase_key", s.supabaseKey.trim())
      .putString("blynk_token", s.blynkToken.trim())
      .putString("blynk_host", s.blynkHost.trim())
      .putBoolean("auto_reconnect", s.autoReconnect)
      .putBoolean("motion_notification", s.motionNotification)
      .putString("last_device_name", s.lastDeviceName)
      .putString("last_device_address", s.lastDeviceAddress)
      .putBoolean("proximity_enabled", s.proximityEnabled)
      .putInt("proximity_threshold", s.proximityThreshold)
      .putInt("proximity_target", s.proximityTarget)
      .putInt("bio_target", s.bioTarget)
      .putFloat("face_threshold", s.faceThreshold)
      .putInt("voice_target", s.voiceTarget)
      .putBoolean("voice_speak", s.voiceSpeak)
      .apply()
  }
}
