package com.example.wifi

import com.example.data.remote.IsoTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Điều khiển đèn qua Internet bằng bảng device_states trên Supabase (dòng id = 1):
 *   app PATCH led1..led4  ->  Node S đọc bảng mỗi 0,7 s  ->  gửi lệnh BLE tới Node A.
 * Node S ghi cột last_seen mỗi 30 s nên app biết Node S có đang trực tuyến không.
 * Dùng chung 1 OkHttpClient (giữ kết nối HTTPS) nên mỗi lệnh chỉ ~100–300 ms.
 */
class CloudControl {
  private val client = OkHttpClient.Builder()
    .connectTimeout(5, TimeUnit.SECONDS)
    .readTimeout(7, TimeUnit.SECONDS)
    .build()

  private fun tableUrl(baseUrl: String) = baseUrl.trim().trimEnd('/') + "/rest/v1/device_states?id=eq.1"

  private fun Request.Builder.auth(key: String) = this
    .header("apikey", key.trim())
    .header("Authorization", "Bearer ${key.trim()}")

  /** Đọc trạng thái 4 đèn + last_seen. */
  suspend fun read(baseUrl: String, key: String): CloudSnapshot = withContext(Dispatchers.IO) {
    try {
      val req = Request.Builder().url(tableUrl(baseUrl) + "&select=*").auth(key).get().build()
      client.newCall(req).execute().use { res ->
        val body = res.body?.string().orEmpty()
        if (!res.isSuccessful) return@withContext CloudSnapshot(error = "Supabase HTTP ${res.code}")
        val obj = JSONArray(body).optJSONObject(0)
          ?: return@withContext CloudSnapshot(reachable = true, error = "Bảng device_states chưa có dòng id = 1")
        val leds = (1..4).map { n ->
          val k = "led$n"
          if (!obj.has(k) || obj.isNull(k)) null else obj.optBoolean(k)
        }
        val hasLastSeen = obj.has("last_seen")
        val lastSeen = if (hasLastSeen) IsoTime.parse(obj.optString("last_seen")) else 0L
        val online = when {
          !hasLastSeen -> null
          lastSeen == 0L -> false
          else -> System.currentTimeMillis() - lastSeen < 90_000
        }
        CloudSnapshot(reachable = true, online = online, leds = leds, lastSeen = lastSeen)
      }
    } catch (e: Exception) {
      CloudSnapshot(error = e.localizedMessage ?: "Không kết nối được Supabase")
    }
  }

  /** Ghi trạng thái muốn đặt cho các đèn (1 request cho nhiều đèn). */
  suspend fun writeLeds(baseUrl: String, key: String, numbers: List<Int>, on: Boolean): Boolean =
    withContext(Dispatchers.IO) {
      try {
        val json = JSONObject()
        numbers.forEach { json.put("led$it", on) }
        val req = Request.Builder()
          .url(tableUrl(baseUrl))
          .auth(key)
          .header("Prefer", "return=minimal")
          .patch(json.toString().toRequestBody("application/json".toMediaType()))
          .build()
        client.newCall(req).execute().use { it.isSuccessful }
      } catch (_: Exception) {
        false
      }
    }
}
