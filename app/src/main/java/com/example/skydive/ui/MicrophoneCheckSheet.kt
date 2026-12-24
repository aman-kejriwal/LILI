package com.example.skydive.ui

import android.Manifest
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.skydive.live.MicrophoneCheck
import com.example.skydive.ui.theme.SkydiveBlue
import com.example.skydive.ui.theme.SkydiveInk

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MicrophoneCheckSheet(
    onRequestMic: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val granted = hasPermission(context, Manifest.permission.RECORD_AUDIO)
    val checker = remember { MicrophoneCheck() }
    val level by checker.level.collectAsState()
    val detected by checker.detected.collectAsState()
    val animatedLevel by animateFloatAsState(targetValue = level, label = "micLevel")
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    LaunchedEffect(granted) {
        if (granted) checker.run()
    }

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
                text = "Test microphone",
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                color = SkydiveInk,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Checks sound locally on this phone. No audio is sent to OpenAI.",
                style = MaterialTheme.typography.bodyMedium,
                color = SkydiveInk.copy(alpha = 0.72f),
            )
            Spacer(Modifier.height(24.dp))

            if (!granted) {
                Button(
                    onClick = onRequestMic,
                    shape = RoundedCornerShape(24.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = SkydiveBlue),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Allow microphone")
                }
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(18.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(Color(0xFFDCE7F7)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(animatedLevel)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(9.dp))
                            .background(if (detected) Color(0xFF1F8F54) else SkydiveBlue),
                    )
                }
                Spacer(Modifier.height(14.dp))
                Text(
                    text = if (detected) "Microphone signal detected." else "Speak normally to test your microphone…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (detected) Color(0xFF1F8F54) else SkydiveInk.copy(alpha = 0.72f),
                )
            }
            Spacer(Modifier.height(24.dp))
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
}
