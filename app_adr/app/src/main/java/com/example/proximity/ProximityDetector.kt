package com.example.proximity

import kotlin.math.pow
import kotlin.math.roundToInt

/** Vùng khoảng cách ước lượng từ RSSI */
enum class Zone(val label: String) { UNKNOWN("Chưa rõ"), FAR("Ở xa"), MIDDLE("Đang lại gần"), NEAR("Ở gần") }

/**
 * Bộ phát hiện "người dùng vừa đến gần" dựa trên RSSI của Node S / Node A.
 * Lớp Kotlin thuần (không phụ thuộc Android) để dễ kiểm thử.
 *
 * Cách làm:
 *  1. Làm mượt RSSI bằng trung bình trượt hàm mũ (EMA) vì RSSI dao động mạnh ±5–10 dBm.
 *  2. Ở gần = RSSI mượt ≥ ngưỡng, liên tiếp đủ [samplesNeeded] mẫu (chống nhiễu tức thời).
 *  3. Trễ (hysteresis): phải xuống dưới (ngưỡng − [hysteresis]) mới tính là "ở xa",
 *     tránh bật/tắt liên tục khi đứng đúng ở mép ngưỡng.
 *  4. Chỉ kích hoạt 1 lần cho mỗi lần "về": phải ở xa / mất sóng ≥ [awayMs] mới được kích hoạt lại,
 *     và 2 lần kích hoạt cách nhau ít nhất [cooldownMs].
 */
class ProximityDetector(
  var nearThreshold: Int = -65,          // dBm, càng gần 0 thì càng phải đứng gần
  private val hysteresis: Int = 10,      // dBm
  private val samplesNeeded: Int = 3,    // số mẫu liên tiếp đạt ngưỡng
  private val awayMs: Long = 30_000,     // thời gian phải ở xa để "lên cò" lại
  private val cooldownMs: Long = 120_000,
  private val alpha: Double = 0.35       // hệ số EMA (lớn = phản ứng nhanh, nhiễu hơn)
) {
  var smoothed: Double? = null; private set
  var zone: Zone = Zone.UNKNOWN; private set
  var armed: Boolean = true; private set          // true = sẵn sàng kích hoạt khi đến gần
  private var nearCount = 0
  private var awaySince = 0L
  private var lastTrigger = 0L

  /** Nạp một mẫu RSSI. Trả về true nếu đúng lúc này cần bật đèn. */
  fun onRssi(rssi: Int, now: Long): Boolean {
    val avg = smoothed?.let { alpha * rssi + (1 - alpha) * it } ?: rssi.toDouble()
    smoothed = avg
    return when {
      avg >= nearThreshold -> {
        nearCount++
        awaySince = 0L
        if (nearCount >= samplesNeeded) {
          zone = Zone.NEAR
          if (armed && (lastTrigger == 0L || now - lastTrigger >= cooldownMs)) {
            armed = false
            lastTrigger = now
            return true
          }
        } else if (zone != Zone.NEAR) {
          zone = Zone.MIDDLE
        }
        false
      }
      avg < nearThreshold - hysteresis -> { markAway(now); zone = Zone.FAR; false }
      else -> { nearCount = 0; if (zone != Zone.NEAR) zone = Zone.MIDDLE; false }
    }
  }

  /** Gọi định kỳ khi không nhận được RSSI (mất kết nối, quét không thấy thiết bị). */
  fun onLost(now: Long) {
    smoothed = null
    zone = Zone.FAR
    markAway(now)
  }

  /** Bật lại chức năng: xoá lịch sử, cho phép kích hoạt ngay lần đến gần tiếp theo. */
  fun reset() {
    smoothed = null; zone = Zone.UNKNOWN; armed = true; nearCount = 0; awaySince = 0L; lastTrigger = 0L
  }

  private fun markAway(now: Long) {
    nearCount = 0
    if (awaySince == 0L) awaySince = now
    if (now - awaySince >= awayMs) armed = true
  }

  companion object {
    /**
     * Ước lượng khoảng cách (m) theo mô hình suy hao đường truyền:
     *   d = 10 ^ ((txPower − rssi) / (10·n))
     * txPower ≈ −59 dBm (RSSI đo ở 1 m với ESP32-S3), n ≈ 2.5 (trong nhà). Chỉ mang tính tương đối.
     */
    fun estimateMeters(rssi: Double, txPower: Int = -59, n: Double = 2.5): Double =
      10.0.pow((txPower - rssi) / (10 * n))

    fun distanceLabel(rssi: Double): String {
      val m = estimateMeters(rssi)
      return if (m < 10) "≈ ${(m * 10).roundToInt() / 10.0} m" else "≈ ${m.roundToInt()} m"
    }
  }
}
