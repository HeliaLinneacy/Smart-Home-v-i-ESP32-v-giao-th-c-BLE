package com.example.wifi

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

class BlynkManager(private val context: Context) {
  private val prefs: SharedPreferences =
    context.getSharedPreferences("esp32_wifi_blynk_prefs", Context.MODE_PRIVATE)

  private val client: OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(5, TimeUnit.SECONDS)
    .readTimeout(7, TimeUnit.SECONDS)
    .writeTimeout(5, TimeUnit.SECONDS)
    .retryOnConnectionFailure(true)
    .build()

  private val scope = CoroutineScope(Dispatchers.IO)

  private val _blynkConfig = MutableStateFlow(loadBlynkConfig())
  val blynkConfig: StateFlow<BlynkConfig> = _blynkConfig.asStateFlow()

  private val _localWifiConfig = MutableStateFlow(loadLocalWifiConfig())
  val localWifiConfig: StateFlow<LocalWifiConfig> = _localWifiConfig.asStateFlow()

  private val _deviceStatus = MutableStateFlow(BlynkDeviceStatus())
  val deviceStatus: StateFlow<BlynkDeviceStatus> = _deviceStatus.asStateFlow()

  private val _cachedPinValues = MutableStateFlow<Map<String, String>>(emptyMap())
  val cachedPinValues: StateFlow<Map<String, String>> = _cachedPinValues.asStateFlow()

  private val _isPolling = MutableStateFlow(false)
  val isPolling: StateFlow<Boolean> = _isPolling.asStateFlow()

  private var pollingJob: Job? = null

  // Callback to inform ViewModel of incoming telemetry/logs
  var onPacketReceived: ((direction: String, text: String, isError: Boolean) -> Unit)? = null

  init {
    if (_blynkConfig.value.authToken.isNotEmpty() && _blynkConfig.value.autoSyncIntervalSeconds > 0) {
      startAutoPolling()
    }
  }

  fun updateBlynkConfig(newConfig: BlynkConfig) {
    _blynkConfig.value = newConfig
    saveBlynkConfig(newConfig)
    if (newConfig.authToken.isNotEmpty() && newConfig.autoSyncIntervalSeconds > 0) {
      startAutoPolling()
    } else {
      stopAutoPolling()
    }
  }

  fun updateLocalWifiConfig(newConfig: LocalWifiConfig) {
    _localWifiConfig.value = newConfig
    saveLocalWifiConfig(newConfig)
  }

  suspend fun checkHardwareConnected(): Result<Boolean> = withContext(Dispatchers.IO) {
    val config = _blynkConfig.value
    if (config.authToken.isBlank()) {
      val err = "Vui lòng nhập Blynk Auth Token"
      _deviceStatus.value = _deviceStatus.value.copy(
        isConnected = false,
        lastCheckedTime = System.currentTimeMillis(),
        errorMessage = err
      )
      return@withContext Result.failure(IllegalArgumentException(err))
    }

    val url = "${config.baseUrl}/isHardwareConnected?token=${config.authToken.trim()}"
    val startTime = System.currentTimeMillis()

    try {
      val request = Request.Builder()
        .url(url)
        .header("User-Agent", "ESP32-Blynk-Android/1.0")
        .get()
        .build()

      client.newCall(request).execute().use { response ->
        val ping = System.currentTimeMillis() - startTime
        val body = response.body?.string()?.trim()?.lowercase() ?: ""
        val isConnected = response.isSuccessful && (body == "true" || body == "1")

        _deviceStatus.value = BlynkDeviceStatus(
          isConnected = isConnected,
          lastCheckedTime = System.currentTimeMillis(),
          pingMs = ping,
          errorMessage = if (!isConnected && !response.isSuccessful) "HTTP ${response.code}: $body" else null
        )

        onPacketReceived?.invoke(
          "SYS",
          "ESP32 Blynk Cloud: ${if (isConnected) "ONLINE (Ping: ${ping}ms)" else "OFFLINE ($body)"}",
          !isConnected
        )

        Result.success(isConnected)
      }
    } catch (e: Exception) {
      val ping = System.currentTimeMillis() - startTime
      val msg = e.localizedMessage ?: "Lỗi kết nối tới Blynk Cloud"
      _deviceStatus.value = BlynkDeviceStatus(
        isConnected = false,
        lastCheckedTime = System.currentTimeMillis(),
        pingMs = ping,
        errorMessage = msg
      )
      onPacketReceived?.invoke("SYS", "Lỗi Blynk Cloud: $msg", true)
      Result.failure(e)
    }
  }

  suspend fun updatePin(pin: String, value: Any): Result<String> = withContext(Dispatchers.IO) {
    val config = _blynkConfig.value
    if (config.authToken.isBlank()) {
      return@withContext Result.failure(IllegalArgumentException("Chưa cấu hình Blynk Auth Token"))
    }

    val formattedPin = formatPin(pin)
    val url = "${config.baseUrl}/update?token=${config.authToken.trim()}&$formattedPin=$value"

    try {
      val request = Request.Builder()
        .url(url)
        .header("User-Agent", "ESP32-Blynk-Android/1.0")
        .get()
        .build()

      client.newCall(request).execute().use { response ->
        val body = response.body?.string()?.trim() ?: ""
        if (response.isSuccessful) {
          // Update cached pin value
          val map = _cachedPinValues.value.toMutableMap()
          map[formattedPin.uppercase()] = value.toString()
          _cachedPinValues.value = map

          onPacketReceived?.invoke("TX", "Blynk Write [$formattedPin] = $value (OK)", false)
          Result.success(body.ifEmpty { "OK" })
        } else {
          val errorMsg = "Blynk Write thất bại: HTTP ${response.code} $body"
          onPacketReceived?.invoke("SYS", errorMsg, true)
          Result.failure(IOException(errorMsg))
        }
      }
    } catch (e: Exception) {
      val err = "Lỗi ghi pin $formattedPin: ${e.localizedMessage}"
      onPacketReceived?.invoke("SYS", err, true)
      Result.failure(e)
    }
  }

  suspend fun getPin(pin: String): Result<String> = withContext(Dispatchers.IO) {
    val config = _blynkConfig.value
    if (config.authToken.isBlank()) {
      return@withContext Result.failure(IllegalArgumentException("Chưa cấu hình Blynk Auth Token"))
    }

    val formattedPin = formatPin(pin)
    val url = "${config.baseUrl}/get?token=${config.authToken.trim()}&$formattedPin"

    try {
      val request = Request.Builder()
        .url(url)
        .header("User-Agent", "ESP32-Blynk-Android/1.0")
        .get()
        .build()

      client.newCall(request).execute().use { response ->
        val body = response.body?.string()?.trim() ?: ""
        if (response.isSuccessful) {
          // Blynk sometimes returns JSON array like ["25.4"] or raw string "25.4"
          val cleanVal = body.removePrefix("[\"").removeSuffix("\"]").removePrefix("[").removeSuffix("]").trim('"')
          val map = _cachedPinValues.value.toMutableMap()
          map[formattedPin.uppercase()] = cleanVal
          _cachedPinValues.value = map

          onPacketReceived?.invoke("RX", "Blynk Read [$formattedPin] = $cleanVal", false)
          Result.success(cleanVal)
        } else {
          val errorMsg = "Blynk Read thất bại: HTTP ${response.code}"
          Result.failure(IOException(errorMsg))
        }
      }
    } catch (e: Exception) {
      Result.failure(e)
    }
  }

  suspend fun syncTelemetryPins(): Map<String, String> = withContext(Dispatchers.IO) {
    val config = _blynkConfig.value
    if (config.authToken.isBlank()) return@withContext emptyMap()

    val pinsToSync = listOfNotNull(
      config.tempPin.takeIf { it.isNotBlank() },
      config.humidityPin.takeIf { it.isNotBlank() },
      config.voltagePin.takeIf { it.isNotBlank() },
      config.relay1Pin.takeIf { it.isNotBlank() },
      config.relay2Pin.takeIf { it.isNotBlank() },
      config.ledPin.takeIf { it.isNotBlank() }
    )

    val resultMap = mutableMapOf<String, String>()
    pinsToSync.forEach { pin ->
      val res = getPin(pin)
      res.onSuccess { value ->
        resultMap[formatPin(pin).uppercase()] = value
      }
    }
    resultMap
  }

  fun startAutoPolling() {
    stopAutoPolling()
    val intervalSec = _blynkConfig.value.autoSyncIntervalSeconds.coerceAtLeast(2)
    _isPolling.value = true

    pollingJob = scope.launch {
      while (isActive) {
        if (_blynkConfig.value.authToken.isNotBlank()) {
          checkHardwareConnected()
          syncTelemetryPins()
        }
        delay(intervalSec * 1000L)
      }
    }
  }

  fun stopAutoPolling() {
    pollingJob?.cancel()
    pollingJob = null
    _isPolling.value = false
  }

  // Direct Local WiFi HTTP calls
  suspend fun sendLocalHttpCommand(command: String): Result<String> = withContext(Dispatchers.IO) {
    val config = _localWifiConfig.value
    val url = "${config.baseUrl}${config.commandPath}?val=${java.net.URLEncoder.encode(command, "UTF-8")}"

    try {
      val request = Request.Builder()
        .url(url)
        .header("User-Agent", "ESP32-WiFi-Android/1.0")
        .get()
        .build()

      client.newCall(request).execute().use { response ->
        val body = response.body?.string()?.trim() ?: ""
        if (response.isSuccessful) {
          onPacketReceived?.invoke("TX", "WiFi LAN: $command -> OK", false)
          Result.success(body)
        } else {
          val err = "WiFi LAN thất bại: HTTP ${response.code}"
          onPacketReceived?.invoke("SYS", err, true)
          Result.failure(IOException(err))
        }
      }
    } catch (e: Exception) {
      val err = "Lỗi kết nối WiFi LAN (${config.baseUrl}): ${e.localizedMessage}"
      onPacketReceived?.invoke("SYS", err, true)
      Result.failure(e)
    }
  }

  suspend fun checkLocalPing(): Result<Long> = withContext(Dispatchers.IO) {
    val config = _localWifiConfig.value
    val url = "${config.baseUrl}${config.statusPath}"
    val startTime = System.currentTimeMillis()

    try {
      val request = Request.Builder()
        .url(url)
        .header("User-Agent", "ESP32-WiFi-Android/1.0")
        .get()
        .build()

      client.newCall(request).execute().use { response ->
        val ping = System.currentTimeMillis() - startTime
        if (response.isSuccessful) {
          Result.success(ping)
        } else {
          Result.failure(IOException("HTTP ${response.code}"))
        }
      }
    } catch (e: Exception) {
      Result.failure(e)
    }
  }

  private fun formatPin(rawPin: String): String {
    val trimmed = rawPin.trim().lowercase()
    return if (trimmed.startsWith("v")) trimmed else "v$trimmed"
  }

  private fun loadBlynkConfig(): BlynkConfig {
    return BlynkConfig(
      authToken = prefs.getString("blynk_auth_token", "") ?: "",
      serverHost = prefs.getString("blynk_server_host", "blynk.cloud") ?: "blynk.cloud",
      useHttps = prefs.getBoolean("blynk_use_https", true),
      autoSyncIntervalSeconds = prefs.getInt("blynk_auto_sync", 3),
      relay1Pin = prefs.getString("blynk_pin_relay1", "V0") ?: "V0",
      relay2Pin = prefs.getString("blynk_pin_relay2", "V1") ?: "V1",
      ledPin = prefs.getString("blynk_pin_led", "V2") ?: "V2",
      buzzerPin = prefs.getString("blynk_pin_buzzer", "V3") ?: "V3",
      pwmPin = prefs.getString("blynk_pin_pwm", "V4") ?: "V4",
      tempPin = prefs.getString("blynk_pin_temp", "V5") ?: "V5",
      humidityPin = prefs.getString("blynk_pin_humidity", "V6") ?: "V6",
      voltagePin = prefs.getString("blynk_pin_voltage", "V7") ?: "V7",
      servoPin = prefs.getString("blynk_pin_servo", "V8") ?: "V8"
    )
  }

  private fun saveBlynkConfig(config: BlynkConfig) {
    prefs.edit()
      .putString("blynk_auth_token", config.authToken)
      .putString("blynk_server_host", config.serverHost)
      .putBoolean("blynk_use_https", config.useHttps)
      .putInt("blynk_auto_sync", config.autoSyncIntervalSeconds)
      .putString("blynk_pin_relay1", config.relay1Pin)
      .putString("blynk_pin_relay2", config.relay2Pin)
      .putString("blynk_pin_led", config.ledPin)
      .putString("blynk_pin_buzzer", config.buzzerPin)
      .putString("blynk_pin_pwm", config.pwmPin)
      .putString("blynk_pin_temp", config.tempPin)
      .putString("blynk_pin_humidity", config.humidityPin)
      .putString("blynk_pin_voltage", config.voltagePin)
      .putString("blynk_pin_servo", config.servoPin)
      .apply()
  }

  private fun loadLocalWifiConfig(): LocalWifiConfig {
    return LocalWifiConfig(
      ipAddress = prefs.getString("wifi_ip_address", "192.168.4.1") ?: "192.168.4.1",
      port = prefs.getInt("wifi_port", 80),
      commandPath = prefs.getString("wifi_command_path", "/cmd") ?: "/cmd",
      statusPath = prefs.getString("wifi_status_path", "/status") ?: "/status"
    )
  }

  private fun saveLocalWifiConfig(config: LocalWifiConfig) {
    prefs.edit()
      .putString("wifi_ip_address", config.ipAddress)
      .putInt("wifi_port", config.port)
      .putString("wifi_command_path", config.commandPath)
      .putString("wifi_status_path", config.statusPath)
      .apply()
  }
}
