package com.example.voice

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Trạng thái của một lượt nghe. */
sealed interface VoiceState {
  data object Idle : VoiceState
  data object Preparing : VoiceState
  /** Đang nghe: level 0..1 là độ to giọng nói (để vẽ hiệu ứng), partial là chữ nhận được tạm thời. */
  data class Listening(val level: Float = 0f, val partial: String = "", val speaking: Boolean = false) : VoiceState
  data class Processing(val partial: String = "") : VoiceState
  /** candidates: các phương án câu chữ, phương án tốt nhất đứng đầu. */
  data class Result(val candidates: List<String>) : VoiceState
  /**
   * canUseSystemDialog = true: nên thử hộp thoại giọng nói của Google thay thế.
   * retryable = true: lỗi nhẹ (im lặng, không nghe rõ) – chế độ nghe liên tục sẽ tự nghe lại.
   */
  data class Error(
    val message: String,
    val canUseSystemDialog: Boolean = false,
    val retryable: Boolean = false
  ) : VoiceState
}

/**
 * Bọc SpeechRecognizer của Android, nhận dạng tiếng Việt (vi-VN).
 * Ưu tiên dịch vụ nhận dạng của Google vì trên máy Xiaomi dịch vụ mặc định đôi khi là của hãng
 * và không hỗ trợ tiếng Việt. Mọi hàm phải gọi trên luồng chính (main thread).
 */
class VoiceRecognizer(private val context: Context) {

  private val _state = MutableStateFlow<VoiceState>(VoiceState.Idle)
  val state: StateFlow<VoiceState> = _state.asStateFlow()

  private var recognizer: SpeechRecognizer? = null
  private var minRms = 0f
  private var maxRms = 10f

  /** Máy có dịch vụ nhận dạng giọng nói nào không. */
  fun isAvailable(): Boolean = SpeechRecognizer.isRecognitionAvailable(context)

  /** Tìm dịch vụ nhận dạng của Google (nếu có cài). */
  private fun googleService(): ComponentName? = try {
    context.packageManager
      .queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
      .map { ComponentName(it.serviceInfo.packageName, it.serviceInfo.name) }
      .firstOrNull { it.packageName == "com.google.android.googlequicksearchbox" }
      ?: context.packageManager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
        .map { ComponentName(it.serviceInfo.packageName, it.serviceInfo.name) }
        .firstOrNull { it.packageName.startsWith("com.google") }
  } catch (_: Exception) { null }

  private fun create(): SpeechRecognizer {
    val g = googleService()
    return if (g != null) SpeechRecognizer.createSpeechRecognizer(context, g)
    else SpeechRecognizer.createSpeechRecognizer(context)
  }

  /** Bắt đầu một lượt nghe. Tự dừng khi người dùng ngừng nói. */
  fun start() {
    if (!isAvailable()) {
      _state.value = VoiceState.Error(
        "Máy chưa có dịch vụ nhận dạng giọng nói. Hãy cài/cập nhật ứng dụng Google.", canUseSystemDialog = true)
      return
    }
    cancel()
    _state.value = VoiceState.Preparing
    minRms = 0f; maxRms = 10f
    val r = try { create() } catch (e: Exception) {
      _state.value = VoiceState.Error("Không khởi động được micro: ${e.localizedMessage}", true); return
    }
    recognizer = r
    r.setRecognitionListener(listener)
    r.startListening(buildIntent(context))
  }

  /** Người dùng bấm "Xong": dừng thu âm và chờ kết quả. */
  fun stop() {
    val s = _state.value
    if (s is VoiceState.Listening) {
      _state.value = VoiceState.Processing(s.partial)
      recognizer?.stopListening()
    }
  }

  /** Huỷ lượt nghe hiện tại (đóng hộp thoại). */
  fun cancel() {
    recognizer?.let {
      try { it.cancel() } catch (_: Exception) {}
      try { it.destroy() } catch (_: Exception) {}
    }
    recognizer = null
    if (_state.value !is VoiceState.Result && _state.value !is VoiceState.Error) _state.value = VoiceState.Idle
  }

  fun reset() { _state.value = VoiceState.Idle }

  fun destroy() { cancel(); _state.value = VoiceState.Idle }

  private val listener = object : RecognitionListener {
    override fun onReadyForSpeech(params: Bundle?) { _state.value = VoiceState.Listening() }

    override fun onBeginningOfSpeech() {
      val s = _state.value as? VoiceState.Listening ?: VoiceState.Listening()
      _state.value = s.copy(speaking = true)
    }

    override fun onRmsChanged(rmsdB: Float) {
      val s = _state.value as? VoiceState.Listening ?: return
      if (rmsdB < minRms) minRms = rmsdB
      if (rmsdB > maxRms) maxRms = rmsdB
      val level = ((rmsdB - minRms) / (maxRms - minRms)).coerceIn(0f, 1f)
      _state.value = s.copy(level = level)
    }

    override fun onBufferReceived(buffer: ByteArray?) {}

    override fun onEndOfSpeech() {
      val s = _state.value
      _state.value = VoiceState.Processing(if (s is VoiceState.Listening) s.partial else "")
    }

    override fun onError(error: Int) {
      _state.value = errorState(error)
      recognizer?.let { try { it.destroy() } catch (_: Exception) {} }
      recognizer = null
    }

    override fun onResults(results: Bundle?) {
      val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty().filter { it.isNotBlank() }
      _state.value = if (list.isEmpty()) VoiceState.Error("Không nghe rõ, hãy nói lại gần micro hơn.", retryable = true)
      else VoiceState.Result(list)
      recognizer?.let { try { it.destroy() } catch (_: Exception) {} }
      recognizer = null
    }

    override fun onPartialResults(partialResults: Bundle?) {
      val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
      if (text.isBlank()) return
      when (val s = _state.value) {
        is VoiceState.Listening -> _state.value = s.copy(partial = text)
        is VoiceState.Processing -> _state.value = s.copy(partial = text)
        else -> Unit
      }
    }

    override fun onEvent(eventType: Int, params: Bundle?) {}
  }

  private fun errorState(error: Int): VoiceState.Error = when (error) {
    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
      VoiceState.Error("Không nghe rõ, hãy bấm micro và nói lại.", retryable = true)
    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
      VoiceState.Error("Nhận dạng giọng nói cần Internet. Hãy bật mạng, hoặc tải gói tiếng Việt ngoại tuyến trong cài đặt giọng nói của Google.")
    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
      VoiceState.Error("Ứng dụng chưa được cấp quyền Micro.")
    SpeechRecognizer.ERROR_RECOGNIZER_BUSY ->
      VoiceState.Error("Dịch vụ nhận dạng đang bận, hãy thử lại sau giây lát.", retryable = true)
    SpeechRecognizer.ERROR_CLIENT ->   // Một số máy Xiaomi báo lỗi này khi vừa nghe lại ngay
      VoiceState.Error("Lỗi dịch vụ nhận dạng giọng nói.", canUseSystemDialog = true, retryable = true)
    SpeechRecognizer.ERROR_AUDIO ->
      VoiceState.Error("Không thu được âm thanh từ micro.")
    12, 13 -> // ERROR_LANGUAGE_NOT_SUPPORTED, ERROR_LANGUAGE_UNAVAILABLE (Android 12+)
      VoiceState.Error("Dịch vụ nhận dạng trên máy chưa hỗ trợ tiếng Việt.", canUseSystemDialog = true)
    else -> VoiceState.Error("Lỗi nhận dạng giọng nói (mã $error).", canUseSystemDialog = true)
  }

  companion object {
    /** Các cụm từ gợi ý giúp nhận dạng chính xác hơn (Android 13+). */
    private val BIAS = arrayListOf(
      "bật đèn", "tắt đèn", "bật tất cả", "tắt tất cả", "tắt hết đèn", "bật hết đèn",
      "đèn 1", "đèn 2", "đèn 3", "đèn 4", "đèn một", "đèn hai", "đèn ba", "đèn bốn"
    )

    /** Intent nhận dạng tiếng Việt; dùng cho cả SpeechRecognizer và hộp thoại của Google. */
    fun buildIntent(context: Context, withPrompt: Boolean = false): Intent =
      Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "vi-VN")
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "vi-VN")
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
        putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        if (withPrompt) putExtra(RecognizerIntent.EXTRA_PROMPT, "Nói lệnh, ví dụ: \"Bật đèn 1\"")
        if (Build.VERSION.SDK_INT >= 33) putExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, BIAS)
      }
  }
}
