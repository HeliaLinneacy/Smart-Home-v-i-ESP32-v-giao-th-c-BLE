package com.example.voice

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * Đọc câu xác nhận bằng tiếng Việt ("Đã bật đèn 1").
 * Nếu máy chưa có giọng đọc tiếng Việt thì im lặng, không báo lỗi.
 * onDone được gọi (trên luồng chính) khi đọc xong, để micro chỉ nghe lại sau khi máy đã nói xong.
 */
class VoiceSpeaker(context: Context) {
  private val main = Handler(Looper.getMainLooper())
  private var ready = false
  private var initDone = false
  private var pending: Pair<String, () -> Unit>? = null
  private val callbacks = HashMap<String, () -> Unit>()
  private var counter = 0
  private lateinit var tts: TextToSpeech

  init {
    tts = TextToSpeech(context.applicationContext) { status -> onInit(status) }
  }

  private fun onInit(status: Int) {
    initDone = true
    if (status == TextToSpeech.SUCCESS) {
      val r = tts.setLanguage(Locale.forLanguageTag("vi-VN"))
      ready = r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED
      tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) {}
        override fun onDone(utteranceId: String?) { finish(utteranceId) }
        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) { finish(utteranceId) }
        override fun onError(utteranceId: String?, errorCode: Int) { finish(utteranceId) }
      })
    }
    val p = pending
    pending = null
    if (p != null) speak(p.first, p.second)
  }

  private fun finish(id: String?) {
    main.post { id?.let { callbacks.remove(it) }?.invoke() }
  }

  /** Đọc text; onDone luôn được gọi đúng một lần (kể cả khi không đọc được). */
  fun speak(text: String, onDone: () -> Unit = {}) {
    if (!initDone) { pending?.second?.invoke(); pending = text to onDone; return }
    if (!ready) { main.post(onDone); return }
    val id = "voice-${counter++}"
    callbacks[id] = onDone
    if (tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS) {
      callbacks.remove(id)
      main.post(onDone)
    }
  }

  fun stop() {
    try { tts.stop() } catch (_: Exception) {}
    val cbs = callbacks.values.toList()
    callbacks.clear()
    cbs.forEach { main.post(it) }
  }

  fun shutdown() {
    pending = null
    callbacks.clear()
    try { tts.stop(); tts.shutdown() } catch (_: Exception) {}
  }
}
