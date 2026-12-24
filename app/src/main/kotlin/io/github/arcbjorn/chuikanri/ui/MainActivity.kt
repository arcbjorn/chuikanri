package io.github.arcbjorn.chuikanri.ui

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.github.arcbjorn.chuikanri.graph
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class MainActivity : FragmentActivity() {
    private val model: AppModel by viewModels()
    private var prompt: BiometricPrompt? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        // Fragments and views are rebuilt from memory. Nothing readable is ever put into saved state.
        super.onCreate(null)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setRecentsScreenshotEnabled(false)
        window.decorView.apply {
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
            // TalkBack and other tools for people with disabilities keep working. Automation and password apps see nothing.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_YES)
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                // Only the demo with its invented messages may be captured in a screenshot.
                model.session.collect { s ->
                    if (s?.demo == true) window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) else window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }
        }
        lifecycleScope.launch(Dispatchers.Default) { repeatOnLifecycle(Lifecycle.State.STARTED) { graph.refresher.keepFresh() } }
        // Rotating or coming back through Recents delivers the old intent again, and the user has moved on since.
        if (savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) show(intent)
        setContent { ChuiTheme { PrivateInput { Root(model, ::unlock, ::canUnlock) } } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        show(intent)
    }

    /** The action only names a screen of this app. The lock still comes first. */
    private fun show(intent: Intent) {
        when (intent.action) {
            SHOW_BRIEF -> model.showLatestBrief()
            SHOW_TODAY -> model.showToday()
        }
    }

    override fun onStart() {
        super.onStart()
        graph.refresher.inFront = true
        model.returned()
        graph.opened()
    }

    override fun onStop() {
        super.onStop()
        graph.refresher.inFront = false
        if (!isChangingConfigurations) model.lock()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.clear()
    }

    fun canUnlock(): Boolean = BiometricManager.from(this).canAuthenticate(ALLOWED) == BiometricManager.BIOMETRIC_SUCCESS

    fun unlock() {
        if (!canUnlock()) return
        prompt?.cancelAuthentication()
        prompt = BiometricPrompt(
            this, ContextCompat.getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = model.unlock()
            },
        ).apply {
            authenticate(
                BiometricPrompt.PromptInfo.Builder()
                    .setTitle("Unlock Chūi kanri")
                    .setAllowedAuthenticators(ALLOWED)
                    .setConfirmationRequired(false)
                    .build(),
            )
        }
    }

    companion object {
        const val SHOW_BRIEF = "io.github.arcbjorn.chuikanri.SHOW_BRIEF"
        const val SHOW_TODAY = "io.github.arcbjorn.chuikanri.SHOW_TODAY"
        private const val ALLOWED = BIOMETRIC_STRONG or DEVICE_CREDENTIAL

        fun intent(context: Context, action: String): Intent =
            Intent(context, MainActivity::class.java).setAction(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    }
}
