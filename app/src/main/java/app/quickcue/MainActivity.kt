package app.quickcue

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.quickcue.data.Settings
import app.quickcue.ui.AboutMeScreen
import app.quickcue.ui.LaunchpadScreen
import app.quickcue.ui.LiveScreen
import app.quickcue.ui.QuickCueTheme
import app.quickcue.ui.SettingsScreen
import app.quickcue.ui.SummaryScreen
import app.quickcue.ui.isDark

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as QuickCueApp
        setContent {
            val settings by app.prefs.settings.collectAsStateWithLifecycle(initialValue = Settings())
            val dark = isDark(settings.themeMode)
            LaunchedEffect(dark) {
                val style = if (dark) SystemBarStyle.dark(Color.Transparent.toArgb())
                else SystemBarStyle.light(Color.Transparent.toArgb(), Color.Transparent.toArgb())
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            QuickCueTheme(settings.themeMode) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    // A tiny back stack of route strings: "launchpad", "settings", "about",
                    // "live/<id>", "summary/<id>". Saved across rotation and process death.
                    val stack = rememberSaveable(
                        saver = listSaver(save = { it.toList() }, restore = { it.toMutableStateList() })
                    ) { mutableStateListOf("launchpad") }
                    val route = stack.last()
                    fun go(r: String) { stack.add(r) }
                    fun back() { if (stack.size > 1) stack.removeAt(stack.lastIndex) }

                    // The live screen handles Back itself (it asks before ending a meeting).
                    BackHandler(enabled = stack.size > 1 && !route.startsWith("live/")) { back() }

                    when {
                        route == "settings" -> SettingsScreen(app, settings, onBack = ::back)
                        route == "about" -> AboutMeScreen(app, onBack = ::back)
                        route.startsWith("live/") -> LiveScreen(
                            app = app,
                            settings = settings,
                            sessionId = route.substringAfter('/').toLong(),
                            onSettings = { go("settings") },
                            onLeave = ::back,
                            onFinished = { id ->
                                stack.clear()
                                stack.addAll(listOf("launchpad", "summary/$id"))
                            },
                        )
                        route.startsWith("summary/") -> SummaryScreen(
                            app = app,
                            sessionId = route.substringAfter('/').toLong(),
                            onBack = ::back,
                        )
                        else -> LaunchpadScreen(
                            app = app,
                            settings = settings,
                            onSettings = { go("settings") },
                            onAboutMe = { go("about") },
                            onLive = { id -> go("live/$id") },
                            onSummary = { id -> go("summary/$id") },
                        )
                    }
                }
            }
        }
    }
}
