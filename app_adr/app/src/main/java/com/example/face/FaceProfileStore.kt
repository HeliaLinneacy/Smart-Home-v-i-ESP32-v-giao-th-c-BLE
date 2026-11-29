package com.example.face

import android.content.Context

/**
 * Lưu khuôn mặt chủ nhà ĐÃ ĐĂNG KÝ ngay trong điện thoại (SharedPreferences).
 * Chỉ lưu các vector đặc trưng (dãy số), KHÔNG lưu ảnh khuôn mặt -> không khôi phục được ảnh.
 */
class FaceProfileStore(context: Context) {
  private val prefs = context.getSharedPreferences("face_profile", Context.MODE_PRIVATE)

  /** Các mẫu đã đăng ký; rỗng nếu chưa đăng ký hoặc đăng ký bằng model khác. */
  fun load(modelName: String? = null): List<FloatArray> {
    val raw = prefs.getString(KEY_EMB, null) ?: return emptyList()
    if (modelName != null && prefs.getString(KEY_MODEL, null) != modelName) return emptyList()
    return raw.split(';').filter { it.isNotBlank() }.mapNotNull { line ->
      val nums = line.split(',').mapNotNull { it.toFloatOrNull() }
      if (nums.isEmpty()) null else nums.toFloatArray()
    }
  }

  fun save(samples: List<FloatArray>, modelName: String) {
    val raw = samples.joinToString(";") { v -> v.joinToString(",") }
    prefs.edit()
      .putString(KEY_EMB, raw)
      .putString(KEY_MODEL, modelName)
      .putLong(KEY_TIME, System.currentTimeMillis())
      .apply()
  }

  fun clear() { prefs.edit().clear().apply() }

  fun sampleCount(): Int = load().size
  fun enrolledAt(): Long = prefs.getLong(KEY_TIME, 0L)
  fun isEnrolled(): Boolean = sampleCount() > 0

  private companion object {
    const val KEY_EMB = "embeddings"
    const val KEY_MODEL = "model"
    const val KEY_TIME = "enrolled_at"
  }
}
