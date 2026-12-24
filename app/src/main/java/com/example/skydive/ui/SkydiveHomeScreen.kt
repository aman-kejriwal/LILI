package com.example.skydive.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.skydive.R
import com.example.skydive.auth.AccountUiState
import com.example.skydive.live.LiveUiState
import com.example.skydive.live.SessionNote
import com.example.skydive.ui.theme.SkydiveBlue
import com.example.skydive.ui.theme.SkydiveBlueDeep
import com.example.skydive.ui.theme.SkydiveBlueLight
import com.example.skydive.ui.theme.SkydiveInk
import com.example.skydive.ui.theme.SkydiveRedEnd
import com.example.skydive.ui.theme.SkydiveRedStart
import com.example.skydive.ui.theme.SkydiveSkyBottom
import com.example.skydive.ui.theme.SkydiveSkyTop

@Composable
fun SkydiveHomeScreen(
    accountState: AccountUiState,
    liveState: LiveUiState,
    canStart: Boolean,
    shareConsent: Boolean,
    problem: String,
    onConnectBrowser: () -> Unit,
    onConnectCode: () -> Unit,
    onCancelLogin: () -> Unit,
    onRequestSetup: () -> Unit,
    onConfirmShareAndStart: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
    onOpenReplies: (String?) -> Unit,
    onOpenSettings: () -> Unit,
    latestReplyIdForNote: String?,
) {
    val context = LocalContext.current
    var showAuthDialog by remember { mutableStateOf(false) }
    var useCodeAuth by remember { mutableStateOf(false) }
    var showShareDialog by remember { mutableStateOf(false) }
    var copiedCode by remember { mutableStateOf(false) }

    LaunchedEffect(accountState.browserUrl) {
        val url = accountState.browserUrl ?: return@LaunchedEffect
        runCatching {
            CustomTabsIntent.Builder().build().launchUrl(context, Uri.parse(url))
        }
    }

    val title = when {
        liveState.connected -> when {
            liveState.issue != null -> liveState.issue.title
            liveState.paused -> "Paused"
            liveState.quietInput -> "No sound detected"
            liveState.note != null -> when (liveState.note.kind) {
                SessionNote.Kind.REPLY -> "Reply"
                SessionNote.Kind.DONE -> "Done"
                SessionNote.Kind.HELP -> "Needs help"
                SessionNote.Kind.PROGRESS -> "Working"
            }
            liveState.audioReady -> "Listening"
            else -> "Connecting…"
        }
        liveState.active -> "Connecting…"
        accountState.busy -> if (accountState.deviceCode.isEmpty()) "Connecting…" else "Approve on OpenAI"
        !accountState.signedIn -> "Talk to your phone"
        canStart -> "Ready to dive?"
        else -> "Connect this phone"
    }

    val subtitle = when {
        liveState.issue != null -> liveState.issue.hint
        liveState.active -> if (liveState.quietInput || liveState.paused) {
            liveState.message
        } else {
            liveState.note?.text ?: liveState.message
        }
        accountState.busy -> when {
            accountState.deviceCode.isEmpty() -> "Finish signing in with OpenAI."
            copiedCode -> "Paste the code on OpenAI's page and approve. Return here when done."
            else -> "Copy the code and open OpenAI in one tap."
        }
        !accountState.signedIn -> "Use your voice to navigate apps."
        canStart -> "Starting a session shares your screen and microphone with OpenAI."
        else -> "Set up screen sharing and touch control."
    }

    val actionTitle = when {
        liveState.active -> "Stop session"
        accountState.busy -> "Cancel sign-in"
        !accountState.signedIn -> "Connect ChatGPT"
        canStart -> "Start session"
        else -> "Set up phone control"
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(SkydiveSkyTop, SkydiveSkyBottom)))
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Top bar
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp),
            ) {
                if (accountState.signedIn) {
                    IconButton(
                        onClick = { onOpenReplies(null) },
                        modifier = Modifier.align(Alignment.CenterStart),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Chat,
                            contentDescription = "Replies",
                            tint = SkydiveBlue,
                        )
                    }
                }
                Row(
                    modifier = Modifier.align(Alignment.Center),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_skydive_mark),
                        contentDescription = null,
                        tint = SkydiveInk,
                        modifier = Modifier.size(23.dp),
                    )
                    Spacer(Modifier.width(7.dp))
                    Text(
                        text = "Skydive",
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        color = SkydiveInk,
                        letterSpacing = (-0.5).sp,
                    )
                }
                IconButton(
                    onClick = onOpenSettings,
                    enabled = !liveState.active && !accountState.busy,
                    modifier = Modifier.align(Alignment.CenterEnd),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Settings,
                        contentDescription = "Settings",
                        tint = if (liveState.active || accountState.busy) SkydiveInk.copy(alpha = 0.28f) else SkydiveBlue,
                    )
                }
            }

            Spacer(Modifier.weight(1f))

            SkydiveBloom(
                size = 168.dp,
                listening = liveState.streaming,
                busy = liveState.active && !liveState.connected,
            )

            Spacer(Modifier.height(18.dp))

            AnimatedContent(targetState = title, label = "title") { text ->
                Text(
                    text = text,
                    fontSize = 30.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.9).sp,
                    color = SkydiveInk,
                    textAlign = TextAlign.Center,
                )
            }

            Spacer(Modifier.height(12.dp))

            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 23.sp),
                color = SkydiveInk.copy(alpha = 0.73f),
                textAlign = TextAlign.Center,
                maxLines = if (liveState.note != null) 3 else 5,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 320.dp),
            )

            if (liveState.note != null && !liveState.quietInput) {
                TextButton(
                    onClick = { onOpenReplies(latestReplyIdForNote) },
                    modifier = Modifier.padding(top = 4.dp),
                ) {
                    Text("Read full message", color = SkydiveBlue, fontWeight = FontWeight.Medium)
                }
            }

            if (accountState.deviceCode.isNotEmpty()) {
                Spacer(Modifier.height(14.dp))
                Text(
                    text = accountState.deviceCode,
                    fontSize = 24.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    color = SkydiveInk,
                )
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("OpenAI code", accountState.deviceCode))
                        copiedCode = true
                        Toast.makeText(context, "Code copied", Toast.LENGTH_SHORT).show()
                        runCatching {
                            CustomTabsIntent.Builder().build()
                                .launchUrl(context, Uri.parse("https://auth.openai.com/codex/device"))
                        }
                    },
                    shape = RoundedCornerShape(20.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = SkydiveBlue),
                ) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Copy code & open OpenAI")
                }
            } else if (accountState.busy) {
                Spacer(Modifier.height(18.dp))
                CircularProgressIndicator(color = SkydiveBlue, modifier = Modifier.size(28.dp))
            }

            if (liveState.connected) {
                Spacer(Modifier.height(22.dp))
                Surface(
                    shape = CircleShape,
                    color = Color.White.copy(alpha = 0.88f),
                    shadowElevation = 2.dp,
                    modifier = Modifier.clickable {
                        if (liveState.paused) onResume() else onPause()
                    },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 22.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = if (liveState.paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                            contentDescription = null,
                            tint = SkydiveInk,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = if (liveState.paused) "Resume" else "Pause",
                            fontWeight = FontWeight.SemiBold,
                            color = SkydiveInk,
                        )
                    }
                }
            }

            if (!liveState.active && !accountState.busy) {
                if (problem.isNotEmpty()) {
                    Spacer(Modifier.height(16.dp))
                    Text(
                        text = problem,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color(0xFFC62828),
                        textAlign = TextAlign.Center,
                        modifier = Modifier.widthIn(max = 320.dp),
                    )
                } else if (liveState.message.isNotEmpty() && accountState.signedIn) {
                    Spacer(Modifier.height(14.dp))
                    Text(
                        text = liveState.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = SkydiveInk.copy(alpha = 0.6f),
                        textAlign = TextAlign.Center,
                    )
                }
            }

            Spacer(Modifier.weight(1f))

            // Primary capsule button
            val buttonBrush = if (liveState.active) {
                Brush.linearGradient(listOf(SkydiveRedStart, SkydiveRedEnd))
            } else {
                Brush.linearGradient(listOf(SkydiveBlueLight, SkydiveBlue, SkydiveBlueDeep))
            }
            val shadowColor = if (liveState.active) SkydiveRedStart else SkydiveBlue

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 380.dp)
                    .height(60.dp)
                    .shadow(14.dp, CircleShape, ambientColor = shadowColor.copy(alpha = 0.35f), spotColor = shadowColor.copy(alpha = 0.35f))
                    .clip(CircleShape)
                    .background(buttonBrush)
                    .border(1.dp, Color.White.copy(alpha = 0.25f), CircleShape)
                    .clickable {
                        when {
                            liveState.active -> onStop()
                            accountState.busy -> onCancelLogin()
                            !accountState.signedIn -> {
                                useCodeAuth = false
                                showAuthDialog = true
                            }
                            !canStart -> onRequestSetup()
                            shareConsent -> onConfirmShareAndStart()
                            else -> showShareDialog = true
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    if (liveState.active) {
                        Icon(Icons.Rounded.Stop, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
                        Spacer(Modifier.width(10.dp))
                    } else if (!accountState.busy && accountState.signedIn && canStart) {
                        Icon(Icons.Rounded.GraphicEq, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
                        Spacer(Modifier.width(10.dp))
                    }
                    Text(
                        text = actionTitle,
                        color = Color.White,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            if (!accountState.busy && !accountState.signedIn) {
                Spacer(Modifier.height(10.dp))
                TextButton(onClick = {
                    useCodeAuth = true
                    showAuthDialog = true
                }) {
                    Text("Sign in with a code instead", color = SkydiveBlue)
                }
            } else if (liveState.streaming) {
                Spacer(Modifier.height(16.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.Sensors,
                        contentDescription = null,
                        tint = SkydiveInk.copy(alpha = 0.7f),
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "Sharing screen and microphone with OpenAI",
                        style = MaterialTheme.typography.bodySmall,
                        color = SkydiveInk.copy(alpha = 0.72f),
                    )
                }
            } else if (!liveState.active && accountState.signedIn && canStart) {
                Spacer(Modifier.height(16.dp))
                Text(
                    text = "Pause or stop anytime",
                    style = MaterialTheme.typography.bodySmall,
                    color = SkydiveInk.copy(alpha = 0.62f),
                )
            }

            Spacer(Modifier.height(26.dp))
        }
    }

    if (showAuthDialog) {
        AlertDialog(
            onDismissRequest = { showAuthDialog = false },
            title = { Text("Connect ChatGPT?") },
            text = {
                Text(
                    "Sign in on OpenAI's page. You may see Codex access. This client is unofficial and stores your encrypted sign-in in Android Keystore until you sign out. Your screen and microphone stay off during sign-in."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showAuthDialog = false
                        copiedCode = false
                        if (useCodeAuth) onConnectCode() else onConnectBrowser()
                    },
                ) { Text("Continue", color = SkydiveBlue, fontWeight = FontWeight.SemiBold) }
            },
            dismissButton = {
                TextButton(onClick = { showAuthDialog = false }) { Text("Cancel") }
            },
        )
    }

    if (showShareDialog) {
        AlertDialog(
            onDismissRequest = { showShareDialog = false },
            title = { Text("Share screen and microphone?") },
            text = {
                Text(
                    "When you start a session, your screen and microphone, including visible notifications, will stream to OpenAI. Sharing continues across apps until you tap Pause or Stop."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showShareDialog = false
                        onConfirmShareAndStart()
                    },
                ) { Text("Start listening", color = SkydiveBlue, fontWeight = FontWeight.SemiBold) }
            },
            dismissButton = {
                TextButton(onClick = { showShareDialog = false }) { Text("Cancel") }
            },
        )
    }
}
