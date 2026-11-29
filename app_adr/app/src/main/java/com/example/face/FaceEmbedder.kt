package com.example.face

import android.content.Context
import android.graphics.Bitmap
import org.tensorflow.lite.Interpreter
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/**
 * Chạy model FaceNet / MobileFaceNet (TFLite) để biến ảnh khuôn mặt thành vector đặc trưng
 * (embedding, 128 hoặc 192 hoặc 512 số). Hai ảnh cùng một người -> 2 vector gần nhau (cosine cao).
 * Kích thước đầu vào / đầu ra đọc trực tiếp từ model nên dùng được nhiều loại model khác nhau.
 */
class FaceEmbedder private constructor(
  private val interpreter: Interpreter,
  val modelName: String
) : Closeable {

  private val inputShape = interpreter.getInputTensor(0).shape()     // [1, H, W, 3]
  private val inputH = inputShape[1]
  private val inputW = inputShape[2]
  val dim: Int = interpreter.getOutputTensor(0).shape().last()       // Số chiều embedding

  // FaceNet (160x160) dùng chuẩn hoá theo từng ảnh (trừ trung bình, chia độ lệch chuẩn);
  // MobileFaceNet (112x112) dùng (x - 127.5) / 128
  private val perImageStandardize = inputH >= 160

  private val input = ByteBuffer.allocateDirect(4 * inputH * inputW * 3).order(ByteOrder.nativeOrder())
  private val pixels = IntArray(inputW * inputH)
  private val values = FloatArray(inputW * inputH * 3)

  /** Ảnh khuôn mặt đã cắt -> embedding đã chuẩn hoá L2. */
  @Synchronized
  fun embed(face: Bitmap): FloatArray {
    val scaled = Bitmap.createScaledBitmap(face, inputW, inputH, true)
    scaled.getPixels(pixels, 0, inputW, 0, 0, inputW, inputH)
    if (scaled !== face) scaled.recycle()

    // Tách kênh R, G, B
    for (i in pixels.indices) {
      val p = pixels[i]
      values[i * 3] = ((p shr 16) and 0xFF).toFloat()
      values[i * 3 + 1] = ((p shr 8) and 0xFF).toFloat()
      values[i * 3 + 2] = (p and 0xFF).toFloat()
    }
    // Chuẩn hoá giá trị điểm ảnh theo đúng cách model được huấn luyện
    var mean = 127.5f
    var std = 128f
    if (perImageStandardize) {
      var sum = 0.0
      for (v in values) sum += v
      mean = (sum / values.size).toFloat()
      var sq = 0.0
      for (v in values) sq += (v - mean) * (v - mean)
      std = sqrt(sq / values.size).toFloat().coerceAtLeast(1f / sqrt(values.size.toFloat()))
    }
    input.rewind()
    for (v in values) input.putFloat((v - mean) / std)
    input.rewind()

    val output = Array(1) { FloatArray(dim) }
    interpreter.run(input, output)
    return FaceMath.l2Normalize(output[0])
  }

  @Synchronized
  override fun close() = interpreter.close()

  companion object {
    /** Tên file model được tìm trong thư mục assets (theo thứ tự ưu tiên). */
    val MODEL_FILES = listOf("facenet.tflite", "facenet_512.tflite", "mobile_face_net.tflite", "MobileFaceNet.tflite")

    /** Tên model đang dùng: ưu tiên file trong assets, sau đó model đã tải/nhập (null = chưa có). */
    fun findModel(context: Context): String? {
      val files = try { context.assets.list("")?.toSet() ?: emptySet() } catch (_: Exception) { emptySet() }
      return MODEL_FILES.firstOrNull { it in files } ?: FaceModelProvider.downloadedName(context)
    }

    /** Nạp model (mất ~0,5 s, gọi trên luồng nền). Trả về null nếu thiếu model hoặc model lỗi. */
    fun load(context: Context): FaceEmbedder? {
      val files = try { context.assets.list("")?.toSet() ?: emptySet() } catch (_: Exception) { emptySet() }
      // 1. Model đóng gói sẵn trong app (assets)
      MODEL_FILES.firstOrNull { it in files }?.let { name ->
        try {
          val bytes = context.assets.open(name).use { it.readBytes() }
          return create(bytes, name)
        } catch (_: Throwable) { /* thử nguồn tiếp theo */ }
      }
      // 2. Model đã tải về / người dùng chọn (files/face_model.tflite)
      val name = FaceModelProvider.downloadedName(context) ?: return null
      return try {
        create(FaceModelProvider.modelFile(context).readBytes(), name)
      } catch (_: Throwable) {
        null
      }
    }

    private fun create(bytes: ByteArray, name: String): FaceEmbedder {
      val buffer = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
      buffer.put(bytes)
      buffer.rewind()
      val options = Interpreter.Options().setNumThreads(4)
      return FaceEmbedder(Interpreter(buffer, options), name)
    }
  }
}
