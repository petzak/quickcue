package app.quickcue.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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

private val MODEL_CHOICES = listOf(
    "claude-opus-5-5" to "Opus 5.5 · smartest",
    "claude-sonnet-5-5" to "Sonnet 5.5 · balanced",
    "claude-haiku-5-5" to "Haiku 5.5 · fastest, cheapest",
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(app: QuickCueApp, settings: Settings, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var keyInput by rememberSaveable { mutableStateOf("") }
    var modelInput by rememberSaveable(settings.claudeModel) { mutableStateOf(settings.claudeModel) }
    var test by remember { mutableStateOf<TestState>(TestState.Idle) }

    // A model typed by hand is saved as it is typed, so Test always checks what is on screen.
    LaunchedEffect(modelInput) {
        if (modelInput.isNotBlank() && modelInput.trim() != settings.claudeModel) app.prefs.setClaudeModel(modelInput)
    }

    Scaffold(topBar = { BackTopBar("Settings", onBack) }) { pad ->
        Column(
            Modifier
                .padding(pad)
                .imePadding()
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            SectionCard(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Claude", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    if (settings.hasClaudeKey) Pill("KEY SAVED", LocalSignals.current.truth)
                    else Pill("NO KEY", LocalSignals.current.watch)
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "Your key is encrypted on this phone and only ever sent to Anthropic. Get one at console.anthropic.com under API keys.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = keyInput,
                    onValueChange = { keyInput = it },
                    label = { Text(if (settings.hasClaudeKey) "Replace API key" else "API key") },
                    placeholder = { Text("sk-ant-…") },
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
                            app.scope.launch { app.prefs.setClaudeKey(k) }
                        },
                    ) { Text("Save key") }
                    if (settings.hasClaudeKey) {
                        TextButton(onClick = {
                            test = TestState.Idle
                            app.scope.launch { app.prefs.setClaudeKey("") }
                        }) { Text("Remove") }
                    }
                }

                Spacer(Modifier.height(20.dp))
                Text("Model", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(4.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MODEL_CHOICES.forEach { (id, label) ->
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
                    label = { Text("Model ID") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth(),
                )

                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(
                        enabled = settings.hasClaudeKey && test != TestState.Running && modelInput.isNotBlank(),
                        onClick = {
                            test = TestState.Running
                            scope.launch {
                                test = try {
                                    TestState.Ok(app.claude.test(modelInput.trim()))
                                } catch (e: AiError) {
                                    TestState.Failed(e.message ?: "Something went wrong.")
                                }
                            }
                        },
                    ) { Text("Test connection") }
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
                Spacer(Modifier.height(8.dp))
                Text(
                    "Gemini and OpenAI arrive in a later build.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            SectionCard(Modifier.fillMaxWidth()) {
                Text("Display", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                Text("Theme", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                "QuickCue ${app.packageManager.getPackageInfo(app.packageName, 0).versionName} · Everything stays on this phone. Nothing is backed up to the cloud.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
            )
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
