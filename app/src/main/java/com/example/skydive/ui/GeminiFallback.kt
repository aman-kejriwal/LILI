package com.example.skydive.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.example.skydive.live.DEFAULT_GROK_MODEL
import com.example.skydive.live.askGemini
import com.example.skydive.live.askGrok
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private enum class TextProvider(val label: String, val company: String, val defaultModel: String) {
    Gemini("Gemini", "Google", "gemini-4-hydrogen"),
    Grok("Grok", "xAI", DEFAULT_GROK_MODEL),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GeminiFallback() {
    var open by remember { mutableStateOf(true) }
    if (!open) return
    val scope = rememberCoroutineScope()
    var provider by remember { mutableStateOf(TextProvider.Gemini) }
    var key by remember { mutableStateOf("") }
    var model by remember { mutableStateOf(provider.defaultModel) }
    var question by remember { mutableStateOf("") }
    var result by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    AlertDialog(
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        onDismissRequest = { open = false },
        title = { Text("Live session unavailable") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    TextProvider.entries.forEachIndexed { i, p ->
                        SegmentedButton(
                            selected = provider == p,
                            enabled = !busy,
                            onClick = {
                                if (provider != p) {
                                    provider = p
                                    key = ""
                                    model = p.defaultModel
                                    result = ""
                                }
                            },
                            shape = SegmentedButtonDefaults.itemShape(i, TextProvider.entries.size),
                        ) { Text(p.label) }
                    }
                }
                Text("Ask ${provider.label} instead. ${provider.company} receives only the question you send and your API key. Voice and phone control are off. The key is forgotten when you close this dialog.")
                OutlinedTextField(key, { key = it }, enabled = !busy, singleLine = true,
                    label = { Text("${provider.label} API key") }, visualTransformation = PasswordVisualTransformation())
                OutlinedTextField(model, { model = it }, enabled = !busy, singleLine = true,
                    label = { Text("${provider.label} model") })
                OutlinedTextField(question, { question = it }, enabled = !busy, maxLines = 4,
                    label = { Text("Question") })
                if (result.isNotEmpty()) Text(result)
            }
        },
        dismissButton = { TextButton(onClick = { open = false }) { Text("Close") } },
        confirmButton = {
            Button(enabled = !busy && model.isNotBlank() && key.isNotBlank() && question.isNotBlank(), onClick = {
                busy = true
                result = ""
                val asked = provider
                scope.launch {
                    result = try {
                        when (asked) {
                            TextProvider.Gemini -> askGemini(key.trim(), question.trim(), model.trim())
                            TextProvider.Grok -> askGrok(key.trim(), question.trim(), model.trim())
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        "Couldn’t get a response from ${asked.label}. Check your connection and retry."
                    } finally {
                        busy = false
                    }
                }
            }) { Text(if (busy) "Sending…" else "Ask ${provider.label}") }
        },
    )
}
