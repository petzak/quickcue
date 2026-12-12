package app.quickcue.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.quickcue.QuickCueApp
import app.quickcue.ai.AiError
import app.quickcue.data.Settings
import kotlinx.coroutines.launch

private sealed interface TestState {
    data object Idle : TestState
    data object Running : TestState
    data class Ok(val label: String) : TestState
    data class Failed(val reason: String) : TestState
}

private val CLAUDE_MODELS = listOf(
    "claude-opus-5-5" to "Opus 5.5 · smartest",
    "claude-sonnet-5-5" to "Sonnet 5.5 · balanced",
    "claude-haiku-5-5" to "Haiku 5.5 · fastest, cheapest",
)
private val GEMINI_MODELS = listOf("gemini-3.8-flash" to "3.8 Flash")

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(app: QuickCueApp, settings: Settings, onBack: () -> Unit) {
    Scaffold(topBar = { BackTopBar("Settings", onBack) }) { pad ->
        Column(
            Modifier
                .padding(pad)
                .imePadding()
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(Modifier.widthIn(max = 640.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                ProviderCard(
                    name = "Claude",
                    role = "Writes your live cues and answers private questions.",
                    keyHelp = "Get a key at console.anthropic.com under API keys.",
                    keyHint = "sk-ant-…",
                    hasKey = settings.hasClaudeKey,
                    model = settings.claudeModel,
                    models = CLAUDE_MODELS,
                    onSaveKey = { app.scope.launch { app.prefs.setClaudeKey(it) } },
                    onModel = { app.prefs.setClaudeModel(it) },
                    onTest = { app.claude.test(it) },
                )

                ProviderCard(
                    name = "Gemini",
                    role = "Turns desk audio into a transcript with speaker labels.",
                    keyHelp = "Get a key at aistudio.google.com under Get API key.",
                    keyHint = "AIza…",
                    hasKey = settings.hasGeminiKey,
                    model = settings.geminiModel,
                    models = GEMINI_MODELS,
                    onSaveKey = { app.scope.launch { app.prefs.setGeminiKey(it) } },
                    onModel = { app.prefs.setGeminiModel(it) },
                    onTest = { app.gemini.test() },
                ) {
                    Spacer(Modifier.height(16.dp))
                    Text("Thinking", style = MaterialTheme.typography.titleSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("low" to "Low", "medium" to "Medium", "high" to "High").forEach { (level, label) ->
                            FilterChip(
                                selected = settings.geminiThinking == level,
                                onClick = { app.scope.launch { app.prefs.setGeminiThinking(level) } },
                                label = { Text(label) },
                            )
                        }
                    }
                    Text(
                        "Higher thinking can label speakers more carefully but each piece of audio takes longer to come back.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                SectionCard(Modifier.fillMaxWidth()) {
                    Text("Desk audio", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    Text("Send audio about every", style = MaterialTheme.typography.titleSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(20, 25, 30).forEach { secs ->
                            FilterChip(
                                selected = settings.chunkSeconds == secs,
                                onClick = { app.scope.launch { app.prefs.setChunkSeconds(secs) } },
                                label = { Text("$secs s") },
                            )
                        }
                    }
                    Text(
                        "Each piece ends at a natural pause near this length. Shorter means fresher cues and more requests. Silent stretches are never sent.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(16.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Smart speaker names", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "Claude re-reads who said what about once a minute and after each of your corrections, using the flow of the conversation. Uses extra Claude requests.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = settings.smartSpeakers,
                            onCheckedChange = { app.scope.launch { app.prefs.setSmartSpeakers(it) } },
                        )
                    }
                }

                SectionCard(Modifier.fillMaxWidth()) {
                    Text("Smart stop", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Ends and saves a meeting you forgot to finish. Set to be slow to act, so a quiet stretch never cuts a meeting short.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(12.dp))
                    Text("After no speech for", style = MaterialTheme.typography.titleSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(0 to "Off", 10 to "10 min", 20 to "20 min", 30 to "30 min").forEach { (minutes, label) ->
                            FilterChip(
                                selected = settings.autoStopSilenceMin == minutes,
                                onClick = { app.scope.launch { app.prefs.setAutoStopSilence(minutes) } },
                                label = { Text(label) },
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("Longest meeting", style = MaterialTheme.typography.titleSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(120 to "2 h", 180 to "3 h", 240 to "4 h").forEach { (minutes, label) ->
                            FilterChip(
                                selected = settings.autoStopMaxMin == minutes,
                                onClick = { app.scope.launch { app.prefs.setAutoStopMax(minutes) } },
                                label = { Text(label) },
                            )
                        }
                    }
                }

                SectionCard(Modifier.fillMaxWidth()) {
                    Text("Display", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    Text("Theme", style = MaterialTheme.typography.titleSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("SYSTEM" to "Follow phone", "DARK" to "Dark", "LIGHT" to "Light").forEach { (mode, label) ->
                            FilterChip(
                                selected = settings.themeMode == mode,
                                onClick = { app.scope.launch { app.prefs.setThemeMode(mode) } },
                                label = { Text(label) },
                            )
                        }
                    }
                    SwitchRow("XL distance text", "Bigger card text for reading from two feet away.", settings.xlText) {
                        app.scope.launch { app.prefs.setXlText(it) }
                    }
                    SwitchRow("Keep screen on", "The screen stays awake during a meeting.", settings.keepScreenOn) {
                        app.scope.launch { app.prefs.setKeepScreenOn(it) }
                    }
                }

                Text(
                    "QuickCue ${app.packageManager.getPackageInfo(app.packageName, 0).versionName} · Keys are encrypted on this phone. Recordings and notes stay on this phone and are never backed up to the cloud. Audio and text are sent only to the AI services above, to do their job.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProviderCard(
    name: String,
    role: String,
    keyHelp: String,
    keyHint: String,
    hasKey: Boolean,
    model: String,
    models: List<Pair<String, String>>,
    onSaveKey: (String) -> Unit,
    onModel: suspend (String) -> Unit,
    onTest: suspend (String) -> String,
    extra: @Composable ColumnScope.() -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    var keyInput by rememberSaveable { mutableStateOf("") }
    var modelInput by rememberSaveable(model) { mutableStateOf(model) }
    var test by remember { mutableStateOf<TestState>(TestState.Idle) }

    // A model typed by hand is saved as it is typed, so Test always checks what is on screen.
    LaunchedEffect(modelInput) {
        if (modelInput.isNotBlank() && modelInput.trim() != model) onModel(modelInput)
    }

    SectionCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            if (hasKey) Pill("KEY SAVED", LocalSignals.current.truth) else Pill("NO KEY", LocalSignals.current.watch)
        }
        Spacer(Modifier.height(4.dp))
        Text(
            "$role $keyHelp",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = keyInput,
            onValueChange = { keyInput = it },
            label = { Text(if (hasKey) "Replace $name API key" else "$name API key") },
            placeholder = { Text(keyHint) },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = keyInput.isNotBlank(),
                onClick = {
                    val k = keyInput
                    keyInput = ""
                    test = TestState.Idle
                    onSaveKey(k)
                },
            ) { Text("Save key") }
            if (hasKey) {
                TextButton(onClick = { test = TestState.Idle; onSaveKey("") }) { Text("Remove") }
            }
        }

        Spacer(Modifier.height(20.dp))
        Text("Model", style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(4.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            models.forEach { (id, label) ->
                FilterChip(
                    selected = modelInput.trim() == id,
                    onClick = { modelInput = id; test = TestState.Idle },
                    label = { Text(label) },
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        OutlinedTextField(
            value = modelInput,
            onValueChange = { modelInput = it; test = TestState.Idle },
            label = { Text("$name model ID") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth(),
        )
        extra()

        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(
                enabled = hasKey && test != TestState.Running && modelInput.isNotBlank(),
                onClick = {
                    test = TestState.Running
                    scope.launch {
                        test = try {
                            onModel(modelInput)
                            TestState.Ok(onTest(modelInput.trim()))
                        } catch (e: AiError) {
                            TestState.Failed(e.message ?: "Something went wrong.")
                        }
                    }
                },
            ) { Text("Test $name") }
            Spacer(Modifier.width(12.dp))
            when (val t = test) {
                TestState.Idle -> {}
                TestState.Running -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                is TestState.Ok -> Pill("CONNECTED · ${t.label}", LocalSignals.current.truth)
                is TestState.Failed -> Text(
                    t.reason,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
