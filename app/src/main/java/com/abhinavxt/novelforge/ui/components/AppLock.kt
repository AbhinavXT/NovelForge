package com.abhinavxt.novelforge.ui.components

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.SystemClock
import android.view.WindowManager
import androidx.lifecycle.lifecycleScope
import com.abhinavxt.novelforge.data.HiddenLibrary
import kotlinx.coroutines.launch
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.abhinavxt.novelforge.data.ThemePreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * App lock: the device's own screen lock (fingerprint, face, PIN...) guards
 * the app on launch and after [RELOCK_AFTER_MS] away. Create in onCreate,
 * before the activity starts, so the credential launcher can register.
 *
 * The app stays composed under the lock screen, so unlocking returns to the
 * same place; a short trip to a file picker or share sheet doesn't relock.
 */
class AppLock(
    private val activity: ComponentActivity,
    private val prefs: ThemePreferences,
    saved: Bundle?
) : DefaultLifecycleObserver {

    private val _locked = MutableStateFlow(saved?.getBoolean(KEY_LOCKED) ?: prefs.appLock.value)
    val locked: StateFlow<Boolean> = _locked.asStateFlow()

    // elapsedRealtime survives process death, so a restored activity still knows how long it was away.
    private var leftAt = saved?.getLong(KEY_LEFT_AT) ?: 0L
    private var prompting = false
    // The user closed the prompt themselves: wait for the Unlock button rather than reopening it.
    private var dismissed = false
    // Automatic prompts this visit, so a prompt the system keeps cancelling can't reopen forever.
    private var autoPrompts = 0

    private val credentialLauncher =
        activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            prompting = false
            if (it.resultCode == Activity.RESULT_OK) _locked.value = false else dismissed = true
        }

    init {
        activity.lifecycle.addObserver(this)
        // Revealed hidden titles must not end up in screenshots or the Recents thumbnail.
        activity.lifecycleScope.launch {
            HiddenLibrary.revealed.collect { applyRecents() }
        }
    }

    override fun onStart(owner: LifecycleOwner) {
        val away = leftAt != 0L && SystemClock.elapsedRealtime() - leftAt > RELOCK_AFTER_MS
        if (prefs.appLock.value && !prompting && away) _locked.value = true
        leftAt = 0L
        applyRecents()
    }

    override fun onResume(owner: LifecycleOwner) = promptIfLocked()

    override fun onStop(owner: LifecycleOwner) {
        // The credential screen stops us too; that isn't leaving.
        if (!prompting) {
            leftAt = SystemClock.elapsedRealtime()
            dismissed = false
            autoPrompts = 0
        }
    }

    /**
     * Opens the prompt by itself when the app comes into view locked. Called on resume and when the
     * window regains focus: a prompt opened while the keyguard or another window still had focus is
     * cancelled by the system, and the lock screen must not then wait for a second tap on Unlock.
     */
    fun promptIfLocked() {
        if (!_locked.value || prompting || dismissed || autoPrompts >= MAX_AUTO_PROMPTS) return
        if (!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        autoPrompts++
        unlock()
    }

    fun save(out: Bundle) {
        out.putBoolean(KEY_LOCKED, _locked.value)
        out.putLong(KEY_LEFT_AT, leftAt)
    }

    /**
     * Keeps the book off the Recents thumbnail while the lock is on (Android 13+), and blocks screenshots
     * and Recents entirely while hidden categories are revealed.
     */
    fun applyRecents() {
        val revealed = HiddenLibrary.revealed.value
        if (revealed) activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            activity.setRecentsScreenshotEnabled(!prefs.appLock.value && !revealed)
        }
    }

    fun unlock() {
        if (prompting) return
        // The screen lock was removed since: there's nothing to check against, and no way back in otherwise.
        if (!hasScreenLock(activity)) {
            _locked.value = false
            return
        }
        prompting = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // The prompt failing to start (a missing permission once did, at every launch)
            // must not crash an app that can't be opened without it: ask for the screen lock instead.
            try {
                showBiometricPrompt()
            } catch (e: Exception) {
                askForScreenLock()
            }
        } else {
            askForScreenLock()
        }
    }

    private fun showBiometricPrompt() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            BiometricPrompt.Builder(activity)
                .setTitle("Unlock NovelForge")
                .setAllowedAuthenticators(
                    BiometricManager.Authenticators.BIOMETRIC_WEAK or
                            BiometricManager.Authenticators.DEVICE_CREDENTIAL
                )
                .build()
                .authenticate(CancellationSignal(), activity.mainExecutor,
                    object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                            prompting = false
                            _locked.value = false
                        }

                        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                            prompting = false
                            // Only a system cancel (screen off, focus lost) may reopen it on its own.
                            if (errorCode != BiometricPrompt.BIOMETRIC_ERROR_CANCELED) dismissed = true
                        }
                    })
        }
    }

    /** The system's own "confirm your PIN, pattern or password" screen. */
    private fun askForScreenLock() {
        @Suppress("DEPRECATION") // The only screen-lock check without a library below Android 11.
        val intent = activity.getSystemService(KeyguardManager::class.java)
            .createConfirmDeviceCredentialIntent("Unlock NovelForge", null)
        if (intent == null) {
            prompting = false
            _locked.value = false
        } else {
            credentialLauncher.launch(intent)
        }
    }

    companion object {
        const val RELOCK_AFTER_MS = 60_000L
        private const val MAX_AUTO_PROMPTS = 3
        private const val KEY_LOCKED = "app_lock_locked"
        private const val KEY_LEFT_AT = "app_lock_left_at"

        fun hasScreenLock(context: Context): Boolean =
            context.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true
    }
}

/** Covers the app while locked; its Surface takes every touch meant for what's underneath. */
@Composable
fun LockScreen(onUnlock: () -> Unit, onLeave: () -> Unit) {
    BackHandler(onBack = onLeave)
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                Icons.Default.Lock,
                contentDescription = null,
                modifier = Modifier.size(48.dp),
                tint = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(16.dp))
            Text("NovelForge is locked", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(24.dp))
            Button(onClick = onUnlock) { Text("Unlock") }
        }
    }
}

/**
 * Asks for the device credential (biometric or PIN) for a one-off check, e.g. revealing hidden titles.
 * Calls [onSuccess] on success and [onFail] when cancelled or the prompt cannot run. Returns false,
 * calling neither, below Android 11, where the caller must launch [credentialIntent] itself.
 */
fun requestDeviceCredential(
    activity: Activity,
    title: String,
    onSuccess: () -> Unit,
    onFail: () -> Unit
): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
    try {
        BiometricPrompt.Builder(activity)
            .setTitle(title)
            .setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_WEAK or
                        BiometricManager.Authenticators.DEVICE_CREDENTIAL
            )
            .build()
            .authenticate(CancellationSignal(), activity.mainExecutor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onSuccess()
                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) = onFail()
                })
    } catch (e: Exception) {
        onFail()
    }
    return true
}

/** The system's confirm-credential screen for the pre-Android 11 path, or null if there is none. */
fun credentialIntent(context: Context, title: String): android.content.Intent? {
    @Suppress("DEPRECATION")
    return context.getSystemService(KeyguardManager::class.java)
        ?.createConfirmDeviceCredentialIntent(title, null)
}
