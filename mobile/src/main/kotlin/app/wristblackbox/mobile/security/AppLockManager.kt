package app.wristblackbox.mobile.security

import android.content.Context
import android.os.Build
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

/**
 * Optional device-credential / biometric lock for the phone companion UI.
 * Never stores custom passwords and never interrupts background recording/handoff.
 */
object AppLockManager {
    private const val PREFS_NAME = "wbb_mobile_prefs"
    private const val KEY_ENABLED = "app_lock_enabled"
    const val BACKGROUND_GRACE_MS = 5_000L

    private const val STRONG_AUTHENTICATORS =
        BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL

    private const val LEGACY_AUTHENTICATORS =
        BiometricManager.Authenticators.BIOMETRIC_WEAK

    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, enabled)
            .apply()
    }

    fun canAuthenticate(context: Context): Boolean = runCatching {
        val manager = BiometricManager.from(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            manager.canAuthenticate(STRONG_AUTHENTICATORS) == BiometricManager.BIOMETRIC_SUCCESS
        } else {
            manager.canAuthenticate(LEGACY_AUTHENTICATORS) == BiometricManager.BIOMETRIC_SUCCESS
        }
    }.getOrDefault(false)

    @Suppress("DEPRECATION")
    fun authenticate(
        activity: FragmentActivity,
        title: String = "리스트 블랙박스 잠금 해제",
        subtitle: String = "생체 인증 또는 기기 PIN을 입력해 주세요",
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) {
        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt(
            activity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    super.onAuthenticationSucceeded(result)
                    onSuccess()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    super.onAuthenticationError(errorCode, errString)
                    val msg = when (errorCode) {
                        BiometricPrompt.ERROR_NO_BIOMETRICS,
                        BiometricPrompt.ERROR_NO_DEVICE_CREDENTIAL ->
                            "기기 보안 잠금(지문/PIN)을 먼저 설정해 주세요"
                        BiometricPrompt.ERROR_HW_NOT_PRESENT,
                        BiometricPrompt.ERROR_HW_UNAVAILABLE ->
                            "이 기기에서는 앱 잠금을 지원하지 않아요"
                        else -> "인증이 취소되었습니다."
                    }
                    onError(msg)
                }

                override fun onAuthenticationFailed() {
                    super.onAuthenticationFailed()
                }
            }
        )

        val promptInfo = runCatching {
            val builder = BiometricPrompt.PromptInfo.Builder()
                .setTitle(title)
                .setSubtitle(subtitle)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                builder.setAllowedAuthenticators(STRONG_AUTHENTICATORS)
            } else {
                builder.setDeviceCredentialAllowed(true)
            }
            builder.build()
        }.getOrElse {
            onError("이 기기에서는 앱 잠금을 지원하지 않아요")
            return
        }

        runCatching { prompt.authenticate(promptInfo) }
            .onFailure { onError("이 기기에서는 앱 잠금을 지원하지 않아요") }
    }
}
