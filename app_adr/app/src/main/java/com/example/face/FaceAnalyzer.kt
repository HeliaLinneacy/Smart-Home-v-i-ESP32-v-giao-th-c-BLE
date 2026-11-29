package com.example.face

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Rect
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import java.io.Closeable
import kotlin.math.abs

/**
 * Bộ phân tích khung hình của CameraX (chạy trên luồng nền):
 *  1. Lấy ảnh camera, xoay đúng chiều
 *  2. ML Kit tìm khuôn mặt + xác suất mở mắt + góc quay đầu
 *  3. Cắt vùng mặt -> FaceEmbedder tạo vector đặc trưng
 *  4. Gửi kết quả (FaceObservation) qua [onResult]
 */
class FaceAnalyzer(
  private val embedder: FaceEmbedder?,
  private val onResult: (FaceObservation) -> Unit
) : ImageAnalysis.Analyzer, Closeable {

  private val detector = FaceDetection.getClient(
    FaceDetectorOptions.Builder()
      .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
      .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)   // Có xác suất mở mắt
      .setMinFaceSize(0.15f)
      .build()
  )

  override fun analyze(image: ImageProxy) {
    try {
      val raw = image.toBitmap()
      val rotation = image.imageInfo.rotationDegrees
      val bitmap = if (rotation != 0) {
        Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, Matrix().apply { postRotate(rotation.toFloat()) }, true)
      } else raw

      // Tasks.await được phép vì analyze() chạy trên luồng nền của CameraX
      val faces = Tasks.await(detector.process(InputImage.fromBitmap(bitmap, 0)))
      if (faces.size != 1) {
        onResult(FaceObservation(faceCount = faces.size))
        return
      }
      val face = faces[0]
      val box = face.boundingBox
      val bigEnough = box.width() >= bitmap.width * 0.22f     // Mặt chiếm >= 22% chiều ngang khung hình
      val frontal = abs(face.headEulerAngleY) < 18f && abs(face.headEulerAngleZ) < 18f && abs(face.headEulerAngleX) < 20f
      val embedding = if (embedder != null && bigEnough && frontal) {
        cropFace(bitmap, box)?.let { embedder.embed(it) }
      } else null

      onResult(
        FaceObservation(
          faceCount = 1,
          bigEnough = bigEnough,
          frontal = frontal,
          leftEyeOpen = face.leftEyeOpenProbability,
          rightEyeOpen = face.rightEyeOpenProbability,
          embedding = embedding
        )
      )
    } catch (_: Exception) {
      // Bỏ qua khung hình lỗi
    } finally {
      image.close()          // Bắt buộc đóng để CameraX gửi khung hình tiếp theo
    }
  }

  /** Cắt vùng mặt, nới rộng 10% mỗi cạnh, giới hạn trong ảnh. */
  private fun cropFace(src: Bitmap, box: Rect): Bitmap? {
    val padX = (box.width() * 0.1f).toInt()
    val padY = (box.height() * 0.1f).toInt()
    val left = (box.left - padX).coerceIn(0, src.width - 1)
    val top = (box.top - padY).coerceIn(0, src.height - 1)
    val right = (box.right + padX).coerceIn(left + 1, src.width)
    val bottom = (box.bottom + padY).coerceIn(top + 1, src.height)
    if (right - left < 20 || bottom - top < 20) return null
    return Bitmap.createBitmap(src, left, top, right - left, bottom - top)
  }

  override fun close() = detector.close()
}
