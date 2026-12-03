package com.example.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

/**
 * Đọc câu xác nhận bằng tiếng Việt ("Đã bật đèn 1").
 * Nếu máy chưa có giọng đọc tiếng Việt thì im lặng, không báo lỗi.
 */
class VoiceSpeaker(context: Context) {
  private var ready = false
  private var pending: String? = null
  private lateinit var tts: TextToSpeech

  init {
    tts = TextToSpeech(context.applicationContext) { status -> onInit(status) }
  }

  private fun onInit(status: Int) {
    if (status == TextToSpeech.SUCCESS) {
      val r = tts.setLanguage(Locale.forLanguageTag("vi-VN"))
      ready = r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED
      val p = pending
      pending = null
      if (ready && p != null) speak(p)
    } else {
      pending = null
    }
  }

  fun speak(text: String) {
    if (!ready) { pending = text; return }
    tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "voice-confirm")
  }

  fun shutdown() {
    try { tts.stop(); tts.shutdown() } catch (_: Exception) {}
  }
}
