package dev.paddock.security

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_WEAK
import android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.paddock.data.Settings
import dev.paddock.data.USB_ADDRESS
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.time.Duration.Companion.minutes

/**
 * Asks for the fingerprint, face or screen lock before showing a terminal: an unlocked phone in
 * someone else's hand would otherwise be a shell on the computer.
 */
class AppLock(context: Context, private val settings: Settings) {
    private val keyguard = context.getSystemService(KeyguardManager::class.java)
    private var leftAt: Long? = null

    /** False on a device with no screen lock, which has nothing to ask for. It can change while the app is away. */
    var isAvailable by mutableStateOf(keyguard.isDeviceSecure)
        private set

    /** A computer reached over the network can't be opened without the lock. */
    val isRequired: Boolean get() = settings.addresses.any { it != USB_ADDRESS }
    val isOn: Boolean get() = isAvailable && (settings.appLock || isRequired)

    var isLocked by mutableStateOf(isOn)
        private set

    /** A remote computer on a device whose screen lock was removed: nothing may be shown. */
    val isBlocked: Boolean get() = isRequired && !isAvailable

    /** Nothing may be shown: not before the person proves who they are, or not at all. */
    val isClosed: Boolean get() = isLocked || isBlocked

    /** Whether a notification may act on a computer, past this lock. Asks the device, which may have changed. */
    val allowsReplies: Boolean get() = !isRequired && !(keyguard.isDeviceSecure && settings.appLock)

    fun onLeave() {
        leftAt = SystemClock.elapsedRealtime()
    }

    /** Call it before anything is shown again. */
    fun onReturn() {
        isAvailable = keyguard.isDeviceSecure
        val away = SystemClock.elapsedRealtime() - (leftAt ?: return)
        leftAt = null
        if (isOn && away > GRACE.inWholeMilliseconds) isLocked = true
    }

    suspend fun unlock(activity: Activity) {
        if (!isOn || authenticate(activity, "Unlock Paddock")) isLocked = false
    }

    /** Asks the person to prove who they are. Returns false if they can't or won't. */
    suspend fun authenticate(activity: Activity, title: String): Boolean = suspendCancellableCoroutine { result ->
        val builder = BiometricPrompt.Builder(activity).setTitle(title)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.setAllowedAuthenticators(BIOMETRIC_WEAK or DEVICE_CREDENTIAL)
        } else {
            @Suppress("DEPRECATION")
            builder.setDeviceCredentialAllowed(true)
        }
        val cancel = CancellationSignal()
        result.invokeOnCancellation { cancel.cancel() }
        builder.build().authenticate(cancel, activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(authentication: BiometricPrompt.AuthenticationResult?) {
                if (result.isActive) result.resume(true)
            }

            override fun onAuthenticationError(code: Int, message: CharSequence?) {
                if (result.isActive) result.resume(false)
            }
        })
    }

    private companion object {
        /** Long enough to look something up in another app. */
        val GRACE = 1.minutes
    }
}
