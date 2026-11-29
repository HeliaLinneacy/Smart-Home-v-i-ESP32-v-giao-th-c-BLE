package com.example.wifi

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Gọi Blynk HTTP API (https://<host>/external/api/...) để:
 *  - kiểm tra Node S có online trên Blynk không
 *  - bật/tắt đèn bằng cách ghi chân ảo V1..V4
 *  - đọc trạng thái V1..V4 khi điện thoại không kết nối BLE
 */
class BlynkManager {
  private val client = OkHttpClient.Builder()
    .connectTimeout(5, TimeUnit.SECONDS)
    .readTimeout(7, TimeUnit.SECONDS)
    .build()

  private fun baseUrl(host: String) =
    "https://${host.trim().removePrefix("https://").removePrefix("http://").trimEnd('/')}/external/api"

  /** Gửi GET và trả về nội dung phản hồi. */
  private fun get(url: String): String {
    val request = Request.Builder().url(url).get().build()
    client.newCall(request).execute().use { response ->
      val body = response.body?.string()?.trim().orEmpty()
      if (!response.isSuccessful) error("Blynk HTTP ${response.code}: ${body.take(80)}")
      return body
    }
  }

  /** Node S có đang online trên Blynk không. */
  suspend fun checkStatus(host: String, token: String): BlynkStatus = withContext(Dispatchers.IO) {
    if (token.isBlank()) return@withContext BlynkStatus(error = "Chưa nhập Blynk Auth Token")
    try {
      val body = get("${baseUrl(host)}/isHardwareConnected?token=${token.trim()}")
      BlynkStatus(
        deviceOnline = body.equals("true", true),
        reachable = true,
        lastChecked = System.currentTimeMillis()
      )
    } catch (e: Exception) {
      BlynkStatus(lastChecked = System.currentTimeMillis(), error = e.localizedMessage ?: "Lỗi Blynk")
    }
  }

  /** Ghi giá trị cho chân ảo, ví dụ writePin(host, token, 1, 1) = bật đèn 1. */
  suspend fun writeLed(host: String, token: String, ledNumber: Int, on: Boolean): Result<Unit> =
    withContext(Dispatchers.IO) {
      runCatching {
        get("${baseUrl(host)}/update?token=${token.trim()}&v$ledNumber=${if (on) 1 else 0}")
        Unit
      }
    }

  /**
   * Ghi nhiều chân ảo trong MỘT request (Blynk batch API), dùng cho "Bật/Tắt tất cả".
   * Nhanh hơn gửi 4 request; Node S nhận 4 giá trị gần như cùng lúc nên gộp thành 1 lệnh ALL_ON/OFF.
   */
  suspend fun writeLeds(host: String, token: String, ledNumbers: List<Int>, on: Boolean): Result<Unit> =
    withContext(Dispatchers.IO) {
      runCatching {
        val pins = ledNumbers.joinToString("&") { "V$it=${if (on) 1 else 0}" }
        get("${baseUrl(host)}/batch/update?token=${token.trim()}&$pins")
        Unit
      }
    }

  /** Đọc trạng thái 4 đèn V1..V4. Phần tử null = đọc lỗi / chưa có giá trị. */
  suspend fun readLeds(host: String, token: String): List<Boolean?> = withContext(Dispatchers.IO) {
    (1..4).map { n ->
      try {
        val raw = get("${baseUrl(host)}/get?token=${token.trim()}&v$n")
        val clean = raw.trim('[', ']', '"', ' ')     // Blynk có thể trả "1" hoặc ["1"]
        when (clean) {
          "1" -> true
          "0" -> false
          else -> null
        }
      } catch (_: Exception) {
        null
      }
    }
  }
}
