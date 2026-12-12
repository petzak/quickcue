package app.quickcue.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.quickcue.QuickCueApp
import app.quickcue.data.AboutMeProfile
import kotlinx.coroutines.launch

private const val WORK_AI_PROMPT = """Write a short "About Me" briefing I can give to a private meeting assistant. Use what you know about my work. Keep it under 250 words, plain text, with exactly these headings:

Role: my title, team, and what I'm responsible for.
Active projects: the 3 to 5 things I'm working on now, one line each, with their current status.
Manager and stakeholders: who I report to and the people whose opinion matters most for my work, with what each cares about.
Personal goals: what I'm trying to achieve this quarter and this year.
Red lines: commitments I should not make and topics where I should push back, such as taking on unplanned scope or agreeing to dates without checking.

If you don't know something, leave a short placeholder I can fill in."""

@Composable
fun AboutMeScreen(app: QuickCueApp, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var loaded by rememberSaveable { mutableStateOf(false) }
    var role by rememberSaveable { mutableStateOf("") }
    var projects by rememberSaveable { mutableStateOf("") }
    var stakeholders by rememberSaveable { mutableStateOf("") }
    var goals by rememberSaveable { mutableStateOf("") }
    var redLines by rememberSaveable { mutableStateOf("") }
    var raw by rememberSaveable { mutableStateOf("") }

    LaunchedEffect(Unit) {
        if (!loaded) {
            app.db.dao().aboutMeOnce()?.let {
                role = it.role; projects = it.activeProjects; stakeholders = it.managerAndStakeholders
                goals = it.personalGoals; redLines = it.redLines; raw = it.rawMarkdown
            }
            loaded = true
        }
    }

    // Saved on the way out, on the app's own scope so leaving the screen can't cancel it.
    fun saveAndLeave() {
        if (loaded) {
            val profile = AboutMeProfile(
                role = role.trim(), activeProjects = projects.trim(), managerAndStakeholders = stakeholders.trim(),
                personalGoals = goals.trim(), redLines = redLines.trim(), rawMarkdown = raw.trim(),
                updatedAt = System.currentTimeMillis(),
            )
            app.scope.launch { app.db.dao().saveAboutMe(profile) }
        }
        onBack()
    }
    BackHandler { saveAndLeave() }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            when (val r = readTextFile(context, uri)) {
                is ImportResult.Ok -> raw = r.text
                is ImportResult.Failed -> Toast.makeText(context, r.reason, Toast.LENGTH_LONG).show()
            }
        }
    }

    Scaffold(topBar = { BackTopBar("About Me", ::saveAndLeave) }) { pad ->
        Column(
            Modifier
                .padding(pad)
                .imePadding()
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(Modifier.widthIn(max = 640.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "QuickCue uses this in every meeting to tailor its cues. It stays on this phone and is only sent to the AI you chose. Changes save when you go back.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("QuickCue prompt", WORK_AI_PROMPT))
                        Toast.makeText(context, "Prompt copied. Paste it into your work AI.", Toast.LENGTH_LONG).show()
                    }) { Text("Copy prompt for work AI") }
                    OutlinedButton(onClick = { pick.launch(arrayOf("text/*")) }) { Text("Import file") }
                }
                Field("Role", "Title, team, what you own", role) { role = it }
                Field("Active projects", "What you're working on now", projects) { projects = it }
                Field("Manager and stakeholders", "Who matters and what they care about", stakeholders) { stakeholders = it }
                Field("Personal goals", "What you're trying to achieve", goals) { goals = it }
                Field("Red lines", "What you shouldn't agree to", redLines) { redLines = it }
                Field(
                    "Anything else",
                    "Paste what your work AI wrote, or import a .md / .txt file",
                    raw,
                    minHeight = 160,
                ) { raw = it }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun Field(label: String, hint: String, value: String, minHeight: Int = 0, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        placeholder = { Text(hint) },
        modifier = Modifier.fillMaxWidth().heightIn(min = minHeight.dp),
    )
}
