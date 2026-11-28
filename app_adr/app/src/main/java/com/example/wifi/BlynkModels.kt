package com.example.wifi

enum class ConnectionMode(val title: String, val shortName: String) {
  BLUETOOTH("Bluetooth / BLE", "BLE"),
  BLYNK_CLOUD("Blynk Cloud (WiFi)", "Blynk"),
  LOCAL_WIFI("WiFi ESP32 LAN", "LAN")
}

data class BlynkConfig(
  val authToken: String = "",
  val serverHost: String = "blynk.cloud", // blynk.cloud, sgp1.blynk.cloud, fra1.blynk.cloud, ny3.blynk.cloud
  val useHttps: Boolean = true,
  val autoSyncIntervalSeconds: Int = 3, // 0 = off, 2..10s
  // Default Virtual Pin Mappings
  val relay1Pin: String = "V0",
  val relay2Pin: String = "V1",
  val ledPin: String = "V2",
  val buzzerPin: String = "V3",
  val pwmPin: String = "V4",
  val tempPin: String = "V5",
  val humidityPin: String = "V6",
  val voltagePin: String = "V7",
  val servoPin: String = "V8"
) {
  val baseUrl: String
    get() {
      val scheme = if (useHttps) "https" else "http"
      val cleanHost = serverHost.trim().removePrefix("http://").removePrefix("https://").trimEnd('/')
      return "$scheme://$cleanHost/external/api"
    }
}

data class LocalWifiConfig(
  val ipAddress: String = "192.168.4.1",
  val port: Int = 80,
  val commandPath: String = "/cmd",
  val statusPath: String = "/status"
) {
  val baseUrl: String
    get() = "http://${ipAddress.trim()}:$port"
}

data class BlynkDeviceStatus(
  val isConnected: Boolean = false,
  val lastCheckedTime: Long = 0L,
  val pingMs: Long = 0L,
  val errorMessage: String? = null
)
