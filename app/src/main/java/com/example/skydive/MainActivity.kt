package com.example.skydive

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.skydive.control.ScreenCaptureService
import com.example.skydive.control.SkydiveAccessibilityService
import com.example.skydive.ui.MicrophoneCheckSheet
import com.example.skydive.ui.PhoneSetupSheet
import com.example.skydive.ui.RepliesSheet
import com.example.skydive.ui.SettingsSheet
import com.example.skydive.ui.SkydiveHomeScreen
import com.example.skydive.ui.UsageHistorySheet
import com.example.skydive.ui.hasNotificationsPermission
import com.example.skydive.ui.hasPermission
import com.example.skydive.ui.theme.SkydiveTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as SkydiveApp

        setContent {
            SkydiveTheme {
                val scope = rememberCoroutineScope()
                val lifecycleOwner = LocalLifecycleOwner.current

                val accountState by app.account.state.collectAsState()
                val liveState by app.live.state.collectAsState()
                if (liveState.offerGemini) com.example.skydive.ui.GeminiFallback()
                val prefs by app.preferences.state.collectAsState()
                val replies by app.inbox.items.collectAsState()
                val a11yServiceConnected by SkydiveAccessibilityService.connected.collectAsState()

                var a11yEnabled by remember { mutableStateOf(SkydiveAccessibilityService.isEnabledInSettings(this) || a11yServiceConnected) }
                var micGranted by remember { mutableStateOf(hasPermission(this, Manifest.permission.RECORD_AUDIO)) }
                var notifGranted by remember { mutableStateOf(hasNotificationsPermission(this)) }

                var problem by remember { mutableStateOf("") }
                var loginJob by remember { mutableStateOf<Job?>(null) }

                var showSetup by remember { mutableStateOf(false) }
                var showSettings by remember { mutableStateOf(false) }
                var showReplies by remember { mutableStateOf(intent?.getBooleanExtra(ScreenCaptureService.EXTRA_OPEN_REPLIES, false) == true) }
                var selectedReplyId by remember { mutableStateOf<String?>(null) }
                var showUsage by remember { mutableStateOf(false) }
                var showMicCheck by remember { mutableStateOf(false) }

                val micLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestPermission()
                ) { granted ->
                    micGranted = granted
                }

                val notifLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestPermission()
                ) { granted ->
                    notifGranted = granted
                }

                val projectionLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.StartActivityForResult()
                ) { result ->
                    val data = result.data
                    if (result.resultCode == Activity.RESULT_OK && data != null) {
                        val dm = resources.displayMetrics
                        ScreenCaptureService.start(this, result.resultCode, data)
                        app.live.start(dm.widthPixels, dm.heightPixels)
                    } else {
                        problem = "Screen sharing permission was declined."
                    }
                }

                fun launchSessionCapture() {
                    problem = ""
                    app.preferences.setShareConsent(true)
                    val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                    projectionLauncher.launch(mgr.createScreenCaptureIntent())
                }

                DisposableEffect(lifecycleOwner) {
                    app.account.onBrowserCallbackReceived = {
                        runOnUiThread {
                            val returnIntent = Intent(this@MainActivity, MainActivity::class.java).apply {
                                addFlags(
                                    Intent.FLAG_ACTIVITY_NEW_TASK or
                                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                                )
                            }
                            runCatching { startActivity(returnIntent) }
                        }
                    }
                    val observer = LifecycleEventObserver { _, event ->
                        when (event) {
                            Lifecycle.Event.ON_RESUME -> {
                                app.account.appInForeground = true
                                app.account.restoreIfNeeded()
                                a11yEnabled = SkydiveAccessibilityService.isEnabledInSettings(this@MainActivity) ||
                                    SkydiveAccessibilityService.instance != null
                                micGranted = hasPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO)
                                notifGranted = hasNotificationsPermission(this@MainActivity)
                                app.live.setBackgrounded(false)
                            }
                            Lifecycle.Event.ON_PAUSE -> {
                                app.account.appInForeground = false
                                app.live.setBackgrounded(true)
                            }
                            else -> Unit
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose {
                        app.account.onBrowserCallbackReceived = null
                        lifecycleOwner.lifecycle.removeObserver(observer)
                    }
                }

                val canStart = (a11yEnabled || a11yServiceConnected) && micGranted

                SkydiveHomeScreen(
                    accountState = accountState,
                    liveState = liveState,
                    canStart = canStart,
                    shareConsent = prefs.shareConsent,
                    problem = problem,
                    onConnectBrowser = {
                        problem = ""
                        loginJob?.cancel()
                        loginJob = scope.launch {
                            try {
                                app.account.browserLogin()
                            } catch (_: CancellationException) {
                            } catch (e: Exception) {
                                problem = e.message ?: "Sign-in failed."
                            }
                        }
                    },
                    onConnectCode = {
                        problem = ""
                        loginJob?.cancel()
                        loginJob = scope.launch {
                            try {
                                app.account.deviceCodeLogin()
                            } catch (_: CancellationException) {
                            } catch (e: Exception) {
                                problem = e.message ?: "Sign-in failed."
                            }
                        }
                    },
                    onCancelLogin = { loginJob?.cancel() },
                    onRequestSetup = { showSetup = true },
                    onConfirmShareAndStart = {
                        if (!micGranted) {
                            showSetup = true
                        } else {
                            launchSessionCapture()
                        }
                    },
                    onPause = { app.live.pause() },
                    onResume = { app.live.resume() },
                    onStop = { app.live.stop() },
                    onOpenReplies = { replyId ->
                        selectedReplyId = replyId
                        showReplies = true
                    },
                    onOpenSettings = { showSettings = true },
                    latestReplyIdForNote = replies.firstOrNull { it.note == liveState.note }?.id,
                )

                if (showSetup) {
                    PhoneSetupSheet(
                        accessibilityEnabled = a11yEnabled || a11yServiceConnected,
                        micGranted = micGranted,
                        notificationsGranted = notifGranted,
                        onRequestMic = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                        onRequestNotifications = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        },
                        onDismiss = { showSetup = false },
                    )
                }

                if (showSettings) {
                    SettingsSheet(
                        signedIn = accountState.signedIn,
                        prefs = prefs,
                        onOpenPhoneSetup = {
                            showSettings = false
                            showSetup = true
                        },
                        onOpenMicCheck = {
                            showSettings = false
                            showMicCheck = true
                        },
                        onOpenUsage = {
                            showSettings = false
                            showUsage = true
                        },
                        onToggleQuickLaunch = { app.preferences.setQuickLaunchEnabled(it) },
                        onToggleHidePreviews = { app.preferences.setHideReplyPreviews(it) },
                        onResetConsent = { app.preferences.setShareConsent(false) },
                        onSignOut = {
                            runCatching {
                                app.account.logout()
                                app.preferences.setShareConsent(false)
                                app.inbox.clear()
                                problem = ""
                                showSettings = false
                            }.onFailure {
                                problem = it.message ?: "Couldn't sign out."
                            }
                        },
                        onDismiss = { showSettings = false },
                    )
                }

                if (showReplies) {
                    RepliesSheet(
                        items = replies,
                        initialSelectedId = selectedReplyId,
                        liveActive = liveState.active,
                        liveStreaming = liveState.streaming,
                        onPause = { app.live.pause() },
                        onStop = { app.live.stop() },
                        onRemove = { app.inbox.remove(it) },
                        onClearAll = { app.inbox.clear() },
                        onDismiss = {
                            showReplies = false
                            selectedReplyId = null
                        },
                    )
                }

                if (showUsage) {
                    UsageHistorySheet(
                        account = app.account,
                        diagnostics = app.diagnostics,
                        signedIn = accountState.signedIn,
                        onDismiss = { showUsage = false },
                    )
                }

                if (showMicCheck) {
                    MicrophoneCheckSheet(
                        onRequestMic = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                        onDismiss = { showMicCheck = false },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }
}
