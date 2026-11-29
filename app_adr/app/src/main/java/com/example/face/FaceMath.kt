package com.example.face

import kotlin.math.sqrt

/** Các phép tính trên vector đặc trưng khuôn mặt (embedding). Kotlin thuần để kiểm thử dễ. */
object FaceMath {
  /** Chuẩn hoá về độ dài 1 (L2) để so sánh bằng cosine. */
  fun l2Normalize(v: FloatArray): FloatArray {
    var sum = 0.0
    for (x in v) sum += x * x
    val norm = sqrt(sum).toFloat().coerceAtLeast(1e-10f)
    return FloatArray(v.size) { v[it] / norm }
  }

  /** Độ tương đồng cosine trong [-1, 1]: càng gần 1 càng giống nhau. */
  fun cosine(a: FloatArray, b: FloatArray): Float {
    if (a.size != b.size || a.isEmpty()) return -1f
    var dot = 0.0; var na = 0.0; var nb = 0.0
    for (i in a.indices) { dot += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i] }
    val d = sqrt(na) * sqrt(nb)
    return if (d < 1e-10) -1f else (dot / d).toFloat()
  }

  /** Độ giống cao nhất giữa 1 khuôn mặt và các mẫu đã đăng ký. */
  fun bestMatch(probe: FloatArray, enrolled: List<FloatArray>): Float =
    enrolled.maxOfOrNull { cosine(probe, it) } ?: -1f

  /** Vector trung bình (dùng loại mẫu lệch khi đăng ký). */
  fun mean(list: List<FloatArray>): FloatArray {
    val out = FloatArray(list.first().size)
    for (v in list) for (i in out.indices) out[i] += v[i] / list.size
    return out
  }
}
