package com.example.skydive.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.skydive.BuildConfig
import com.example.skydive.data.SkydivePrefsState
import com.example.skydive.ui.theme.SkydiveBlue
import com.example.skydive.ui.theme.SkydiveInk

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(
    signedIn: Boolean,
    prefs: SkydivePrefsState,
    onOpenPhoneSetup: () -> Unit,
    onOpenMicCheck: () -> Unit,
    onOpenUsage: () -> Unit,
    onToggleQuickLaunch: (Boolean) -> Unit,
    onToggleHidePreviews: (Boolean) -> Unit,
    onResetConsent: () -> Unit,
    onSignOut: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var confirmSignOut by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color(0xFFF6FAFF),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
        ) {
            Text(
                text = "Settings",
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                color = SkydiveInk,
            )
            Spacer(Modifier.height(14.dp))

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White),
            ) {
                SettingsNavRow(Icons.Rounded.PhoneAndroid, "Phone control", onOpenPhoneSetup)
                HorizontalDivider(color = Color(0xFFEBF1F8))
                SettingsNavRow(Icons.Rounded.Mic, "Test microphone", onOpenMicCheck)
                HorizontalDivider(color = Color(0xFFEBF1F8))
                SettingsNavRow(Icons.Rounded.BarChart, "Usage & history", onOpenUsage)
            }

            Spacer(Modifier.height(14.dp))
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White),
            ) {
                SettingsToggleRow(
                    title = "Open apps directly",
                    checked = prefs.quickLaunchEnabled,
                    onCheckedChange = onToggleQuickLaunch,
                )
                HorizontalDivider(color = Color(0xFFEBF1F8))
                SettingsToggleRow(
                    title = "Hide reply previews",
                    checked = prefs.hideReplyPreviews,
                    onCheckedChange = onToggleHidePreviews,
                )
            }
            Text(
                text = "Clock, Spotify, and Google Maps can launch directly without opening the app drawer. Hide previews keeps reply text inside the app.",
                style = MaterialTheme.typography.bodySmall,
                color = SkydiveInk.copy(alpha = 0.6f),
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
            )

            if (signedIn) {
                Spacer(Modifier.height(8.dp))
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = Color.White),
                ) {
                    if (prefs.shareConsent) {
                        Text(
                            text = "Ask before sharing next time",
                            color = SkydiveBlue,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onResetConsent() }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                        )
                        HorizontalDivider(color = Color(0xFFEBF1F8))
                    }
                    Text(
                        text = "Sign out",
                        color = Color(0xFFC62828),
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { confirmSignOut = true }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                    )
                }
            }

            Spacer(Modifier.height(14.dp))
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Skydive", color = SkydiveInk, modifier = Modifier.weight(1f))
                    Text(
                        "${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})",
                        color = SkydiveInk.copy(alpha = 0.6f),
                    )
                }
            }
            Text(
                text = "An unofficial Android client for personal use. Not affiliated with OpenAI.",
                style = MaterialTheme.typography.bodySmall,
                color = SkydiveInk.copy(alpha = 0.55f),
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
            )

            Spacer(Modifier.height(12.dp))
            Button(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth().height(50.dp),
                shape = RoundedCornerShape(25.dp),
                colors = ButtonDefaults.buttonColors(containerColor = SkydiveBlue),
            ) {
                Text("Done", fontWeight = FontWeight.SemiBold)
            }
        }
    }

    if (confirmSignOut) {
        AlertDialog(
            onDismissRequest = { confirmSignOut = false },
            title = { Text("Sign out of Skydive?") },
            text = { Text("This removes your saved ChatGPT session and reply history from this phone.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmSignOut = false
                        onSignOut()
                    },
                ) {
                    Text("Sign out", color = Color(0xFFC62828))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmSignOut = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun SettingsNavRow(
    icon: ImageVector,
    title: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = SkydiveBlue)
        Spacer(Modifier.width(14.dp))
        Text(title, color = SkydiveInk, modifier = Modifier.weight(1f), fontWeight = FontWeight.Medium)
        Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = SkydiveInk.copy(alpha = 0.4f))
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, color = SkydiveInk, modifier = Modifier.weight(1f), fontWeight = FontWeight.Medium)
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
