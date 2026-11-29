package com.example.security

import android.content.Context
import android.content.ContextWrapper
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

/** Hành động cần xác thực sinh trắc học trước khi thực hiện */
enum class BioAction(val title: String, val subtitle: String) {
  LIGHT("Xác thực để bật đèn", "Quét khuôn mặt hoặc vân tay"),
  DOOR("Xác thực để mở cửa", "Quét khuôn mặt hoặc vân tay")
}

/**
 * Bọc BiometricPrompt của AndroidX: dùng khuôn mặt hoặc vân tay đã đăng ký trong máy.
 * Lưu ý: app KHÔNG nhận được ảnh khuôn mặt / vân tay – hệ điều hành chỉ trả về "đúng" hoặc "sai".
 */
object BiometricHelper {

  /**
   * Mức bảo mật dùng cho từng hành động:
   *  - Bật đèn: BIOMETRIC_WEAK (nhận cả mở khoá khuôn mặt bằng camera trước trên nhiều máy)
   *  - Mở cửa: BIOMETRIC_STRONG (chỉ cảm biến đạt chuẩn mạnh – vân tay, Face ID 3D...)
   */
  private fun authenticatorsFor(action: BioAction) =
    if (action == BioAction.DOOR) BIOMETRIC_STRONG else BIOMETRIC_WEAK

  /** null = dùng được; khác null = lý do không dùng được (để hiện cho người dùng). */
  fun unavailableReason(context: Context, action: BioAction = BioAction.LIGHT): String? =
    when (BiometricManager.from(context).canAuthenticate(authenticatorsFor(action))) {
      BiometricManager.BIOMETRIC_SUCCESS -> null
      BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> "Máy chưa đăng ký khuôn mặt/vân tay (vào Cài đặt > Bảo mật)"
      BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE -> "Máy không có cảm biến sinh trắc học phù hợp"
      BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE -> "Cảm biến sinh trắc học đang bận, thử lại sau"
      BiometricManager.BIOMETRIC_ERROR_SECURITY_UPDATE_REQUIRED -> "Cần cập nhật bảo mật hệ thống"
      else -> "Thiết bị không hỗ trợ xác thực sinh trắc học"
    }

  /** Hiện hộp thoại quét; thành công gọi onSuccess, thất bại/huỷ gọi onError(thông báo). */
  fun authenticate(
    activity: FragmentActivity,
    action: BioAction,
    onSuccess: () -> Unit,
    onError: (String) -> Unit
  ) {
    unavailableReason(activity, action)?.let { onError(it); return }

    val prompt = BiometricPrompt(activity, ContextCompat.getMainExecutor(activity),
      object : BiometricPrompt.AuthenticationCallback() {
        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onSuccess()

        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
          // Người dùng tự bấm Huỷ thì không cần báo lỗi
          if (errorCode != BiometricPrompt.ERROR_USER_CANCELED &&
            errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON &&
            errorCode != BiometricPrompt.ERROR_CANCELED
          ) onError(errString.toString())
        }
        // onAuthenticationFailed (sai mặt/vân tay 1 lần): hộp thoại tự cho thử lại, không cần xử lý
      })

    val info = BiometricPrompt.PromptInfo.Builder()
      .setTitle(action.title)
      .setSubtitle(action.subtitle)
      .setNegativeButtonText("Huỷ")
      .setAllowedAuthenticators(authenticatorsFor(action))
      .setConfirmationRequired(false)      // Nhận diện khuôn mặt xong là chạy luôn, không cần bấm xác nhận
      .build()
    prompt.authenticate(info)
  }
}

/** Lấy FragmentActivity từ Context của Compose (Context có thể bị bọc nhiều lớp). */
tailrec fun Context.findFragmentActivity(): FragmentActivity? = when (this) {
  is FragmentActivity -> this
  is ContextWrapper -> baseContext.findFragmentActivity()
  else -> null
}
