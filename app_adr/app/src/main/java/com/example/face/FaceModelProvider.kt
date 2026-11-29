package com.example.face

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.tensorflow.lite.Interpreter
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Lấy file model nhận diện khuôn mặt (.tflite) khi trong assets chưa có:
 *  1. Tự tải trên điện thoại, thử lần lượt nhiều nguồn mã nguồn mở (FaceNet, MobileFaceNet).
 *  2. Hoặc người dùng chọn file .tflite có sẵn trong máy.
 * File hợp lệ được lưu vào bộ nhớ riêng của app: files/face_model.tflite
 * Kiểm tra hợp lệ: kích thước > 500 KB, có chữ ký "TFL3" ở byte 4..7, và nạp thử được bằng TFLite.
 */
object FaceModelProvider {
  private const val FILE_NAME = "face_model.tflite"
  private const val PREFS = "face_model"

  /** Các nguồn thử tải theo thứ tự (GitHub tự chuyển hướng tới máy chủ chứa file thật). */
  private val SOURCES = listOf(
    "FaceNet 128 (shubham0204)" to
      "https://github.com/shubham0204/OnDevice-Face-Recognition-Android/raw/main/app/src/main/assets/facenet.tflite",
    "MobileFaceNet (atharvakale31)" to
      "https://github.com/atharvakale31/Real-Time_Face_Recognition_Android/raw/master/app/src/main/assets/mobile_face_net.tflite",
    "MobileFaceNet (estebanuri)" to
      "https://github.com/estebanuri/face_recognition/raw/master/android/face-detection/app/src/main/assets/mobile_face_net.tflite",
    "FaceNet 512 (shubham0204)" to
      "https://github.com/shubham0204/OnDevice-Face-Recognition-Android/raw/main/app/src/main/assets/facenet_512.tflite"
  )

  private val http = OkHttpClient.Builder()
    .connectTimeout(15, TimeUnit.SECONDS)
    .readTimeout(60, TimeUnit.SECONDS)
    .followRedirects(true)
    .followSslRedirects(true)
    .build()

  fun modelFile(context: Context) = File(context.filesDir, FILE_NAME)

  /** Tên model đã tải/nhập (null nếu chưa có). */
  fun downloadedName(context: Context): String? {
    val f = modelFile(context)
    if (!f.exists() || f.length() < 500_000) return null
    return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("name", "face_model.tflite")
  }

  /** File có phải model TFLite không (chữ ký "TFL3" ở byte 4..7). */
  private fun looksLikeTflite(f: File): Boolean {
    if (!f.exists() || f.length() < 500_000) return false
    val head = ByteArray(8)
    f.inputStream().use { if (it.read(head) < 8) return false }
    return head[4] == 'T'.code.toByte() && head[5] == 'F'.code.toByte() &&
      head[6] == 'L'.code.toByte() && head[7] == '3'.code.toByte()
  }

  /** Nạp thử bằng TFLite và kiểm tra đầu vào dạng ảnh [1, H, W, 3]. */
  private fun loadsOk(f: File): Boolean = try {
    val interpreter = Interpreter(f)
    val shape = interpreter.getInputTensor(0).shape()
    interpreter.close()
    shape.size == 4 && shape[3] == 3
  } catch (_: Throwable) {
    false
  }

  /** Đưa file tạm thành model chính nếu hợp lệ. */
  private fun accept(context: Context, tmp: File, name: String): Boolean {
    if (!looksLikeTflite(tmp) || !loadsOk(tmp)) { tmp.delete(); return false }
    val dst = modelFile(context)
    dst.delete()
    if (!tmp.renameTo(dst)) { tmp.copyTo(dst, overwrite = true); tmp.delete() }
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("name", name).apply()
    return true
  }

  /**
   * Tải model từ Internet. onProgress báo tiến độ để hiện lên màn hình.
   * Trả về tên model nếu thành công, null nếu mọi nguồn đều lỗi.
   */
  suspend fun download(context: Context, onProgress: (String) -> Unit): String? = withContext(Dispatchers.IO) {
    for ((name, url) in SOURCES) {
      val tmp = File(context.cacheDir, "model_download.tmp")
      try {
        onProgress("Đang tải $name...")
        http.newCall(Request.Builder().url(url).build()).execute().use { res ->
          if (!res.isSuccessful) return@use
          val body = res.body ?: return@use
          val total = body.contentLength()
          body.byteStream().use { input ->
            tmp.outputStream().use { out ->
              val buf = ByteArray(64 * 1024)
              var done = 0L
              var lastReport = 0L
              while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                done += n
                if (done - lastReport > 512 * 1024) {
                  lastReport = done
                  val mb = done / 1_048_576.0
                  onProgress(
                    if (total > 0) "Đang tải $name: ${"%.1f".format(mb)} / ${"%.1f".format(total / 1_048_576.0)} MB"
                    else "Đang tải $name: ${"%.1f".format(mb)} MB"
                  )
                }
              }
            }
          }
        }
        if (accept(context, tmp, name)) return@withContext name
      } catch (_: Exception) {
        tmp.delete()
      }
    }
    null
  }

  /** Nhập file .tflite người dùng chọn trong máy. Trả về tên nếu hợp lệ. */
  suspend fun importFrom(context: Context, uri: Uri): String? = withContext(Dispatchers.IO) {
    val tmp = File(context.cacheDir, "model_import.tmp")
    try {
      context.contentResolver.openInputStream(uri)?.use { input ->
        tmp.outputStream().use { input.copyTo(it) }
      } ?: return@withContext null
      val name = uri.lastPathSegment?.substringAfterLast('/') ?: "model.tflite"
      if (accept(context, tmp, name)) name else null
    } catch (_: Exception) {
      tmp.delete()
      null
    }
  }

  /** Xoá model đã tải (để tải lại / đổi model). */
  fun clear(context: Context) {
    modelFile(context).delete()
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
  }
}
