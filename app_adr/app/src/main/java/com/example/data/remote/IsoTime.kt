package com.example.data.remote

import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Đọc thời gian dạng ISO 8601 do Supabase trả về, có xét múi giờ:
 *   "2026-11-29T09:20:05.123+00:00"  hoặc  "2026-11-29T16:20:05+07:00"  hoặc  "...Z"
 * (Nếu CSDL đặt timezone Asia/Ho_Chi_Minh thì Supabase trả về +07:00.)
 * Trả về mili-giây Unix, 0 nếu không đọc được.
 */
object IsoTime {
  private val offsetRegex = Regex("([+-])(\\d{2}):?(\\d{2})$")

  fun parse(text: String?): Long {
    if (text.isNullOrBlank() || text == "null" || text.length < 19) return 0L
    return try {
      val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
      val base = fmt.parse(text.substring(0, 19).replace(' ', 'T'))?.time ?: return 0L
      val tail = text.substring(19)
      val m = offsetRegex.find(tail)
      val offsetMs = if (m != null) {
        val sign = if (m.groupValues[1] == "-") -1 else 1
        sign * (m.groupValues[2].toInt() * 3600 + m.groupValues[3].toInt() * 60) * 1000L
      } else 0L                                  // "Z" hoặc không ghi múi giờ: coi là UTC
      base - offsetMs
    } catch (_: Exception) {
      0L
    }
  }
}
