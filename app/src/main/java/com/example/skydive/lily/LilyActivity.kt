package com.example.skydive.lily

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.example.skydive.SkydiveApp
import com.example.skydive.control.SkydiveAccessibilityService
import com.example.skydive.ui.hasPermission
import com.example.skydive.ui.theme.SkydiveInk
import com.example.skydive.ui.theme.SkydiveTheme
import kotlinx.coroutines.launch

/** The panel for talking to Lily. It sits over the app it was opened from and closes when she starts working. */
class LilyActivity : ComponentActivity() {
    private val lily get() = (application as SkydiveApp).lily
    private var micGranted by mutableStateOf(false)
    /** Listen as soon as everything is ready, once per opening. */
    private var wantsToListen = true

    private val askMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        micGranted = it
        listenIfReady()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        wantsToListen = savedInstanceState == null
        setContent {
            SkydiveTheme {
                val state by lily.state.collectAsState()
                val control by SkydiveAccessibilityService.connected.collectAsState()
                Panel(state, control)
            }
        }
        lifecycleScope.launch {
            // The panel covers the app Lily is about to use, so it gets out of the way.
            lily.state.collect { if (it.phase == LilyState.Phase.WORKING) finish() }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        wantsToListen = true
    }

    override fun onResume() {
        super.onResume()
        lily.panelOpen = true
        micGranted = hasPermission(this, Manifest.permission.RECORD_AUDIO)
        listenIfReady()
    }

    override fun onPause() {
        lily.panelOpen = false
        lily.stopListening()
        super.onPause()
    }

    private fun listenIfReady() {
        val s = lily.state.value
        if (wantsToListen && micGranted && s.hasKey && SkydiveAccessibilityService.instance != null) {
            wantsToListen = false
            lily.listen()
        }
    }

    @Composable
    private fun Panel(state: LilyState, control: Boolean) {
        var settings by remember { mutableStateOf(false) }
        Box(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.25f))
                .clickable(remember { MutableInteractionSource() }, null) { finish() },
            contentAlignment = Alignment.BottomCenter,
        ) {
            Surface(
                shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                color = Color(0xFFF6FAFF),
                modifier = Modifier.fillMaxWidth().clickable(remember { MutableInteractionSource() }, null) {},
            ) {
                Column(
                    Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().imePadding().padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(title(state, control), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                            color = SkydiveInk, modifier = Modifier.weight(1f))
                        if (state.hasKey) IconButton(onClick = { settings = !settings }) {
                            Icon(Icons.Rounded.Settings, contentDescription = "Lily settings")
                        }
                    }
                    when {
                        !state.hasKey -> KeyForm()
                        !control -> ControlSetup()
                        settings -> LilySettings(state)
                        else -> Talk(state)
                    }
                }
            }
        }
    }

    private fun title(s: LilyState, control: Boolean) = when {
        !s.hasKey -> "Set up Lily"
        !control -> "Let Lily use your apps"
        s.phase == LilyState.Phase.LISTENING -> "Listening…"
        else -> "Lily"
    }

    @Composable
    private fun Talk(state: LilyState) {
        var typed by remember { mutableStateOf("") }
        val listening = state.phase == LilyState.Phase.LISTENING
        if (state.heard.isNotEmpty()) Text(state.heard, color = SkydiveInk.copy(alpha = 0.7f))
        if (state.reply.isNotEmpty()) Text(state.reply, style = MaterialTheme.typography.bodyLarge, color = SkydiveInk)
        if (state.problem.isNotEmpty()) Text(state.problem, color = MaterialTheme.colorScheme.error)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            fun send() { if (typed.isNotBlank()) { lily.stopListening(); lily.run(typed.trim()) } }
            OutlinedTextField(
                value = typed,
                onValueChange = { typed = it; lily.stopListening() },
                placeholder = { Text("Or type a request") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send() }),
                modifier = Modifier.weight(1f),
            )
            FilledIconButton(onClick = {
                when {
                    listening -> lily.finishListening()
                    !micGranted -> { wantsToListen = true; askMic.launch(Manifest.permission.RECORD_AUDIO) }
                    else -> lily.listen()
                }
            }) {
                if (listening) Icon(Icons.Rounded.Stop, contentDescription = "Finish speaking")
                else Icon(Icons.Rounded.Mic, contentDescription = "Talk to Lily")
            }
        }
    }

    @Composable
    private fun KeyForm() {
        var key by remember { mutableStateOf("") }
        var error by remember { mutableStateOf("") }
        val scope = rememberCoroutineScope()
        Text("Lily needs an API key to think with: a Gemini key, which has a free tier, or a Claude Console key. She works without your Mac.", color = SkydiveInk)
        Text("Your requests, and the screen text and screenshots Lily looks at, are sent to Google or Anthropic, whichever key you use. " +
            "On Gemini's free tier, Google may use them to improve its products, so avoid private screens. The key is stored encrypted on this phone.",
            style = MaterialTheme.typography.bodySmall, color = SkydiveInk.copy(alpha = 0.7f))
        OutlinedTextField(
            value = key,
            onValueChange = { key = it; error = "" },
            label = { Text("Gemini or Claude API key") },
            singleLine = true,
            isError = error.isNotEmpty(),
            supportingText = if (error.isEmpty()) null else ({ Text(error) }),
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                if (!LilyBrain.looksLikeKey(key.trim())) error = "That doesn't look like a Gemini or Claude API key."
                else scope.launch {
                    runCatching { lily.saveKey(key) }.onFailure { error = "Couldn't store the key on this phone." }
                    key = ""
                }
            }) { Text("Save key") }
            TextButton(onClick = {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/apikey"))) }
            }) { Text("Get a Gemini key") }
        }
    }

    @Composable
    private fun ControlSetup() {
        Text("Turn on “Skydive phone control” in Accessibility. It lets Lily read the screen, press buttons and type for you. She asks before sending, buying or deleting.", color = SkydiveInk)
        Button(onClick = { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }) { Text("Open Accessibility settings") }
    }

    @Composable
    private fun LilySettings(state: LilyState) {
        Toggle("Speak replies", "", state.speaks) { lily.setSpeaks(it) }
        Toggle("Finish tasks without asking", "Until the app restarts, Lily sends, posts and buys what you ask for without an Allow card. Anything that might delete still asks.",
            state.finishesWithoutAsking) { lily.setFinishesWithoutAsking(it) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { runCatching { startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)) } }) { Text("Make Lily the assistant") }
            TextButton(onClick = { lily.removeKey() }) { Text("Remove API key", color = MaterialTheme.colorScheme.error) }
        }
    }

    @Composable
    private fun Toggle(title: String, about: String, on: Boolean, onChange: (Boolean) -> Unit) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text(title, color = SkydiveInk, fontWeight = FontWeight.Medium)
                if (about.isNotEmpty()) Text(about, style = MaterialTheme.typography.bodySmall, color = SkydiveInk.copy(alpha = 0.7f))
            }
            Switch(checked = on, onCheckedChange = onChange)
        }
    }
}
