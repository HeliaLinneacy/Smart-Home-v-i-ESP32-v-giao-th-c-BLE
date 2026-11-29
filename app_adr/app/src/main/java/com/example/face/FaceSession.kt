package com.example.face

/** Chế độ quét: đăng ký khuôn mặt mới hoặc xác thực */
enum class FaceMode { ENROLL, VERIFY }

/** Kết quả phân tích 1 khung hình camera */
data class FaceObservation(
  val faceCount: Int,
  val bigEnough: Boolean = false,     // Mặt đủ lớn (đủ gần camera)
  val frontal: Boolean = false,       // Nhìn thẳng (không quay/nghiêng quá nhiều)
  val leftEyeOpen: Float? = null,     // Xác suất mắt trái mở (ML Kit), null = không rõ
  val rightEyeOpen: Float? = null,
  val embedding: FloatArray? = null
)

/** Trạng thái hiển thị trên màn hình quét */
data class FaceUi(
  val message: String,
  val progress: Float = 0f,           // 0..1
  val score: Float? = null,           // Độ giống với khuôn mặt đã đăng ký
  val blinkDone: Boolean = false,
  val done: Boolean = false,
  val success: Boolean = false
)

/**
 * Logic một phiên quét mặt (Kotlin thuần, không phụ thuộc camera -> kiểm thử được).
 *
 * ĐĂNG KÝ: lấy [samplesNeeded] mẫu khi mặt nhìn thẳng, mắt mở, mỗi mẫu cách nhau >= 350 ms.
 * XÁC THỰC: phải thoả CẢ HAI điều kiện
 *   1. Chống giả mạo bằng ảnh: phát hiện 1 lần chớp mắt (mở -> nhắm -> mở).
 *   2. Độ giống >= [threshold] trong [streakNeeded] khung hình liên tiếp.
 */
class FaceSession(
  val mode: FaceMode,
  private val enrolled: List<FloatArray> = emptyList(),
  private val threshold: Float = 0.6f,
  private val samplesNeeded: Int = 5,
  private val streakNeeded: Int = 3
) {
  val samples = mutableListOf<FloatArray>()
  private var lastSampleAt = 0L
  private var eyesOpenSeen = false
  private var eyesClosedSeen = false
  var blinkDone = false
    private set
  private var matchStreak = 0
  var finished = false
    private set

  fun onObservation(o: FaceObservation, now: Long): FaceUi {
    if (finished) return FaceUi("Hoàn tất", 1f, done = true, success = true)
    if (o.faceCount == 0) { matchStreak = 0; return ui("Đưa khuôn mặt vào trong khung tròn") }
    if (o.faceCount > 1) { matchStreak = 0; return ui("Chỉ để một khuôn mặt trong khung") }
    if (!o.bigEnough) { matchStreak = 0; return ui("Đưa điện thoại lại gần mặt hơn") }
    if (!o.frontal) { matchStreak = 0; return ui("Nhìn thẳng vào camera") }

    trackBlink(o.leftEyeOpen, o.rightEyeOpen)
    val emb = o.embedding ?: return ui("Giữ yên...")

    return if (mode == FaceMode.ENROLL) enroll(emb, o, now) else verify(emb)
  }

  // Theo dõi chớp mắt: cả 2 mắt mở (>= 0.6) -> cả 2 nhắm (<= 0.25) -> mở lại
  private fun trackBlink(l: Float?, r: Float?) {
    if (l == null || r == null) return
    val open = l >= 0.6f && r >= 0.6f
    val closed = l <= 0.25f && r <= 0.25f
    when {
      open && eyesClosedSeen -> blinkDone = true
      closed && eyesOpenSeen -> eyesClosedSeen = true
      open -> eyesOpenSeen = true
    }
  }

  private fun enroll(emb: FloatArray, o: FaceObservation, now: Long): FaceUi {
    val eyesOpen = (o.leftEyeOpen ?: 1f) >= 0.5f && (o.rightEyeOpen ?: 1f) >= 0.5f
    if (!eyesOpen) return ui("Mở mắt tự nhiên và nhìn vào camera")
    if (now - lastSampleAt >= 350) {
      // Bỏ mẫu lệch hẳn so với các mẫu trước (có thể người khác lọt vào khung)
      val consistent = samples.isEmpty() || FaceMath.cosine(emb, FaceMath.mean(samples)) >= 0.45f
      if (consistent) { samples += emb; lastSampleAt = now }
    }
    val p = samples.size.toFloat() / samplesNeeded
    if (samples.size >= samplesNeeded) {
      finished = true
      return FaceUi("Đã đăng ký khuôn mặt!", 1f, done = true, success = true)
    }
    val hint = if (samples.size < 2) "Giữ yên" else "Xoay nhẹ đầu sang trái / phải"
    return FaceUi("$hint (${samples.size}/$samplesNeeded)", p)
  }

  private fun verify(emb: FloatArray): FaceUi {
    val score = FaceMath.bestMatch(emb, enrolled)
    matchStreak = if (score >= threshold) matchStreak + 1 else 0
    val matchProgress = (matchStreak.toFloat() / streakNeeded).coerceAtMost(1f)
    val progress = (if (blinkDone) 0.5f else 0f) + 0.5f * matchProgress
    return when {
      blinkDone && matchStreak >= streakNeeded -> {
        finished = true
        FaceUi("Xác thực thành công!", 1f, score, blinkDone = true, done = true, success = true)
      }
      score < threshold -> FaceUi("Khuôn mặt chưa khớp – nhìn thẳng, đủ sáng", progress, score, blinkDone)
      !blinkDone -> FaceUi("Hãy chớp mắt một lần", progress, score, blinkDone)
      else -> FaceUi("Đang xác thực...", progress, score, blinkDone)
    }
  }

  private fun ui(msg: String) = FaceUi(
    msg,
    if (mode == FaceMode.ENROLL) samples.size.toFloat() / samplesNeeded else if (blinkDone) 0.5f else 0f,
    blinkDone = blinkDone
  )
}
