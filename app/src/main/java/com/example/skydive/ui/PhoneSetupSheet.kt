package com.example.skydive.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.skydive.ui.theme.SkydiveBlue
import com.example.skydive.ui.theme.SkydiveInk

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhoneSetupSheet(
    accessibilityEnabled: Boolean,
    micGranted: Boolean,
    notificationsGranted: Boolean,
    onRequestMic: () -> Unit,
    onRequestNotifications: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val allReady = accessibilityEnabled && micGranted && (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || notificationsGranted)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color(0xFFF6FAFF),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .padding(bottom = 32.dp),
        ) {
            Text(
                text = "Set up phone control",
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                color = SkydiveInk,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Android uses Accessibility and screen capture directly—no VPN or pairing code needed.",
                style = MaterialTheme.typography.bodyMedium,
                color = SkydiveInk.copy(alpha = 0.72f),
            )
            Spacer(Modifier.height(20.dp))

            SetupStepCard(
                icon = Icons.Rounded.TouchApp,
                title = "Touch & navigation control",
                subtitle = if (accessibilityEnabled) {
                    "Skydive Accessibility service is enabled."
                } else {
                    "Enable \"Skydive phone control\" in Accessibility settings."
                },
                done = accessibilityEnabled,
                buttonLabel = "Open Accessibility",
                onClick = {
                    context.startActivity(
                        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    )
                },
            )
            Spacer(Modifier.height(12.dp))

            SetupStepCard(
                icon = Icons.Rounded.Mic,
                title = "Microphone",
                subtitle = if (micGranted) {
                    "Ready to listen during sessions."
                } else {
                    "Required so Skydive can hear your voice commands."
                },
                done = micGranted,
                buttonLabel = "Allow microphone",
                onClick = onRequestMic,
            )

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Spacer(Modifier.height(12.dp))
                SetupStepCard(
                    icon = Icons.Rounded.Notifications,
                    title = "Notifications",
                    subtitle = if (notificationsGranted) {
                        "Pause/Stop controls and reply alerts enabled."
                    } else {
                        "Shows session controls and answers while using other apps."
                    },
                    done = notificationsGranted,
                    buttonLabel = "Allow notifications",
                    onClick = onRequestNotifications,
                )
            }

            Spacer(Modifier.height(24.dp))
            Button(
                onClick = onDismiss,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                shape = RoundedCornerShape(26.dp),
                colors = ButtonDefaults.buttonColors(containerColor = SkydiveBlue),
            ) {
                Text(if (allReady) "Done" else "Close", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun SetupStepCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    done: Boolean,
    buttonLabel: String,
    onClick: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (done) Icons.Rounded.CheckCircle else icon,
                    contentDescription = null,
                    tint = if (done) Color(0xFF1F8F54) else SkydiveBlue,
                    modifier = Modifier.size(26.dp),
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = SkydiveInk,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = SkydiveInk.copy(alpha = 0.7f),
                    )
                }
            }
            if (!done) {
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    OutlinedButton(onClick = onClick, shape = RoundedCornerShape(14.dp)) {
                        Text(buttonLabel)
                    }
                }
            }
        }
    }
}

fun hasPermission(context: android.content.Context, permission: String): Boolean {
    return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}

fun hasNotificationsPermission(context: android.content.Context): Boolean {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        hasPermission(context, Manifest.permission.POST_NOTIFICATIONS)
    } else true
}
