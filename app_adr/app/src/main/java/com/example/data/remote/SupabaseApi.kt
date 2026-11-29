package com.example.data.remote

import com.example.data.local.CloudLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/** Đọc bảng system_logs trên Supabase qua REST API (PostgREST). */
class SupabaseApi {
  private val client = OkHttpClient.Builder()
    .connectTimeout(8, TimeUnit.SECONDS)
    .readTimeout(10, TimeUnit.SECONDS)
    .build()

  /**
   * Lấy [limit] bản ghi mới nhất. Trả về Result để ViewModel biết thành công hay lỗi
   * (lỗi thì giao diện vẫn hiển thị dữ liệu đã lưu trong máy).
   */
  suspend fun fetchLogs(baseUrl: String, apiKey: String, limit: Int = 200): Result<List<CloudLog>> =
    withContext(Dispatchers.IO) {
      runCatching {
        require(baseUrl.isNotBlank() && apiKey.isNotBlank()) { "Chưa cấu hình Supabase" }
        val url = "${baseUrl.trimEnd('/')}/rest/v1/system_logs?select=*&order=id.desc&limit=$limit"
        val request = Request.Builder()
          .url(url)
          .header("apikey", apiKey)
          .header("Authorization", "Bearer $apiKey")
          .get()
          .build()
        client.newCall(request).execute().use { response ->
          val body = response.body?.string().orEmpty()
          if (!response.isSuccessful) error("HTTP ${response.code}: ${body.take(120)}")
          parseLogs(body)
        }
      }
    }

  /** Chuyển chuỗi JSON mảng thành danh sách CloudLog. */
  private fun parseLogs(json: String): List<CloudLog> {
    val arr = JSONArray(json)
    val result = ArrayList<CloudLog>(arr.length())
    for (i in 0 until arr.length()) {
      val o = arr.getJSONObject(i)
      val created = parseTime(o.optString("created_at", "")) ?: continue
      val eventTimeStr = if (o.isNull("event_time")) "" else o.optString("event_time", "")
      result.add(
        CloudLog(
          id = o.getLong("id"),
          createdAt = created,
          eventTime = parseTime(eventTimeStr),
          nodeName = o.optString("node_name", ""),
          eventType = o.optString("event_type", ""),
          message = o.optString("message", "")
        )
      )
    }
    return result
  }

  /**
   * Đổi chuỗi thời gian của PostgreSQL ("2026-11-29T00:42:10.123+00:00") sang epoch ms.
   * Supabase trả về giờ UTC nên chỉ cần lấy 19 ký tự đầu và đọc theo múi giờ UTC.
   */
  private fun parseTime(value: String): Long? {
    if (value.length < 19) return null
    return try {
      val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
      fmt.timeZone = TimeZone.getTimeZone("UTC")
      fmt.parse(value.substring(0, 19).replace(' ', 'T'))?.time
    } catch (_: Exception) {
      null
    }
  }
}
