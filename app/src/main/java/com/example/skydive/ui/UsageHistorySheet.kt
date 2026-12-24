package com.example.skydive.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.skydive.auth.AccountUsage
import com.example.skydive.auth.GlideAccount
import com.example.skydive.data.GlideDiagnostics
import com.example.skydive.data.GlideReport
import com.example.skydive.ui.theme.SkydiveBlue
import com.example.skydive.ui.theme.SkydiveInk
import java.text.DateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UsageHistorySheet(
    account: GlideAccount,
    diagnostics: GlideDiagnostics,
    signedIn: Boolean,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var usage by remember { mutableStateOf<AccountUsage?>(null) }
    var loadingUsage by remember { mutableStateOf(signedIn) }
    var history by remember { mutableStateOf<List<GlideReport>>(emptyList()) }
    var selectedIdx by remember { mutableIntStateOf(0) }
    var confirmDelete by remember { mutableStateOf(false) }
    val fmt = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.MEDIUM) }

    LaunchedEffect(Unit) {
        history = diagnostics.history()
        if (signedIn) {
            usage = account.usage()
            loadingUsage = false
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color(0xFFF6FAFF),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
        ) {
            Text(
                text = "Usage & history",
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                color = SkydiveInk,
            )
            Spacer(Modifier.height(12.dp))

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(440.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (signedIn) {
                    item {
                        SectionCard("Account usage") {
                            when {
                                usage != null -> {
                                    usage!!.windows.forEach { window ->
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                        ) {
                                            Text(window.label, fontWeight = FontWeight.Medium, color = SkydiveInk)
                                            Text("${window.remaining} left", color = SkydiveInk.copy(alpha = 0.72f))
                                        }
                                        Spacer(Modifier.height(4.dp))
                                        LinearProgressIndicator(
                                            progress = { ((100.0 - window.usedPercent) / 100.0).toFloat().coerceIn(0f, 1f) },
                                            modifier = Modifier.fillMaxWidth(),
                                            color = SkydiveBlue,
                                        )
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            "Resets ${fmt.format(Date(window.resetAt * 1000L))}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = SkydiveInk.copy(alpha = 0.55f),
                                        )
                                        Spacer(Modifier.height(8.dp))
                                    }
                                }
                                loadingUsage -> CircularProgressIndicator()
                                else -> Text(
                                    "Account limits unavailable right now.",
                                    color = SkydiveInk.copy(alpha = 0.65f),
                                )
                            }
                        }
                    }
                }

                val run = history.getOrNull(selectedIdx)
                if (run != null) {
                    item {
                        SectionCard("Session report") {
                            Text(
                                fmt.format(Date(run.startedAtMs)),
                                style = MaterialTheme.typography.labelMedium,
                                color = SkydiveInk.copy(alpha = 0.6f),
                            )
                            Spacer(Modifier.height(8.dp))
                            MetricRow("Build", run.build.ifEmpty { "—" })
                            MetricRow("End reason", run.endReason ?: "Incomplete")
                            if (run.serviceCode != null) MetricRow("Service error", run.serviceCode)
                            MetricRow("Duration", "${run.durationMs / 1000} s")
                            MetricRow("Time sharing", "${run.sharingMs / 1000} s")
                            if (run.connectionMs != null) MetricRow("Live connection", "${run.connectionMs} ms")
                            if (run.firstSoundMs != null) MetricRow("Start to first sound", "${run.firstSoundMs} ms")
                            MetricRow("Actions delivered", run.accepted.toString())
                            MetricRow("Commands declined", run.declined.toString())
                            MetricRow("Screen FPS", String.format(Locale.US, "%.1f", run.fps))
                            MetricRow("Mean frame age", "${run.meanFrameAgeMs} ms")
                            MetricRow("Duplicate frames skipped", run.skipped.toString())
                            if (run.audioPackets != null) {
                                MetricRow("Audio packets sent", run.audioPackets.toString())
                                MetricRow("Video packets sent", (run.videoPackets ?: 0L).toString())
                            }
                        }
                    }
                    if (run.actions.isNotEmpty()) {
                        item {
                            Text(
                                "Timeline · newest first",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = SkydiveInk,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                        items(run.actions.reversed().take(40)) { action ->
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp),
                                colors = CardDefaults.cardColors(containerColor = Color.White),
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(
                                            text = (action.notice ?: action.kind).replaceFirstChar { it.uppercase() },
                                            style = MaterialTheme.typography.labelLarge,
                                            color = SkydiveInk,
                                        )
                                        Text(
                                            text = String.format(Locale.US, "%.2f s", action.atMs / 1000.0),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = SkydiveInk.copy(alpha = 0.6f),
                                        )
                                    }
                                    if (action.notice == null) {
                                        Text(
                                            "${action.result} · ${action.durationMs} ms" +
                                                (action.screenMs?.let { " · screen ${it}ms" } ?: ""),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = SkydiveInk.copy(alpha = 0.65f),
                                        )
                                    }
                                }
                            }
                        }
                    }
                    item {
                        TextButton(onClick = { confirmDelete = true }) {
                            Text("Delete history", color = Color(0xFFC62828))
                        }
                        Text(
                            "The last 20 runs stay on this phone. Reports contain timing and action categories only—never screenshots, audio, typed text, or replies.",
                            style = MaterialTheme.typography.bodySmall,
                            color = SkydiveInk.copy(alpha = 0.55f),
                        )
                    }
                } else {
                    item {
                        SectionCard("Session history") {
                            Text(
                                "No report yet. Your next live session will save a report here.",
                                color = SkydiveInk.copy(alpha = 0.65f),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            Button(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(24.dp),
                colors = ButtonDefaults.buttonColors(containerColor = SkydiveBlue),
            ) {
                Text("Done")
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete all local session reports?") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        diagnostics.deleteAll()
                        history = emptyList()
                    },
                ) {
                    Text("Delete all", color = Color(0xFFC62828))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun SectionCard(title: String, content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = SkydiveInk,
            )
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}

@Composable
private fun MetricRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = SkydiveInk.copy(alpha = 0.72f))
        Text(value, style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium), color = SkydiveInk)
    }
}
