package app.quickcue.ui

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import app.quickcue.ai.Unclear
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

val CardShape = RoundedCornerShape(20.dp)

/**
 * For a pop-up that holds a text box: the app sets its width (the screen less a margin, up to the
 * usual maximum) instead of leaving it to Android's default dialog width. With the default width a
 * text box inside never finishes laying out in the screen tests, so these pop-ups could not be
 * tested; sized this way they settle in one pass. Pass both to AlertDialog.
 */
val FormDialogProperties = DialogProperties(usePlatformDefaultWidth = false)
val FormDialogModifier = Modifier.padding(horizontal = 24.dp)

/** Largest text file QuickCue will import. Bigger files are almost certainly the wrong pick. */
const val MAX_IMPORT_BYTES = 512 * 1024

sealed interface ImportResult {
    data class Ok(val text: String) : ImportResult
    data class Failed(val reason: String) : ImportResult
}

/** Reads a user-picked .md or .txt file. Refuses instead of cutting a file short. */
suspend fun readTextFile(context: Context, uri: Uri): ImportResult = withContext(Dispatchers.IO) {
    try {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readNBytesCompat(MAX_IMPORT_BYTES + 1) }
            ?: return@withContext ImportResult.Failed("That file couldn't be opened.")
        when {
            bytes.size > MAX_IMPORT_BYTES -> ImportResult.Failed("That file is over 500 KB. Pick a shorter text file.")
            bytes.any { it == 0.toByte() } -> ImportResult.Failed("That doesn't look like a text file.")
            else -> {
                val text = String(bytes, Charsets.UTF_8).trimStart(0xFEFF.toChar()).trim()
                if (text.isEmpty()) ImportResult.Failed("That file is empty.") else ImportResult.Ok(text)
            }
        }
    } catch (e: Exception) {
        ImportResult.Failed("That file couldn't be read.")
    }
}

private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(8192)
    while (out.size() < limit) {
        val n = read(buf, 0, minOf(buf.size, limit - out.size()))
        if (n < 0) break
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackTopBar(title: String, onBack: () -> Unit, actions: @Composable () -> Unit = {}) {
    TopAppBar(
        title = { Text(title, style = MaterialTheme.typography.titleLarge) },
        navigationIcon = {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
        },
        actions = { actions() },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
    )
}

@Composable
fun SectionCard(
    modifier: Modifier = Modifier,
    padding: PaddingValues = PaddingValues(20.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier,
        shape = CardShape,
        color = MaterialTheme.colorScheme.surface,
        border = androidx.compose.foundation.BorderStroke(1.dp, LocalSignals.current.hairline),
    ) {
        Column(Modifier.padding(padding), content = content)
    }
}

@Composable
fun Pill(text: String, color: Color, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MonoLabel,
        color = color,
        // One line always: squeezed for room, a pill shortens with an ellipsis and never turns into a column of letters.
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .background(color.copy(alpha = 0.14f), RoundedCornerShape(50))
            .padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

/** Transcript words with the ones the transcriber was unsure of highlighted. */
fun unclearHighlighted(text: String, highlight: Color): AnnotatedString = buildAnnotatedString {
    Unclear.runs(text).forEach { (words, unclear) ->
        if (unclear) withStyle(SpanStyle(color = highlight, background = highlight.copy(alpha = 0.18f), fontWeight = FontWeight.SemiBold)) { append(words) }
        else append(words)
    }
}
