package app.quickcue

/**
 * Reads the few structured lines a meeting brief may carry. A brief is free text the user pastes,
 * so everything here is optional: a brief without these lines simply yields nothing.
 */
object Brief {
    /** One line from the brief's goals section. [kind] is "Ask", "Decide", "Don't agree to", or empty for a plain line. */
    data class Goal(val kind: String, val text: String)

    private val heading = Regex("^\\s*#{1,6}\\s*(.*)$")
    private val topHeading = Regex("^\\s*#\\s+(.+)$")
    private val briefPrefix = Regex("^(?:\\w+\\s+)?brief\\s*[:\\-]\\s*", RegexOption.IGNORE_CASE)
    private val fileNameLine = Regex("^[\\s>*\\-•]*file\\s*name\\**\\s*:\\s*(.+)$", RegexOption.IGNORE_CASE)
    private val goalsHeading = Regex("\\bgoals?\\b", RegexOption.IGNORE_CASE)
    private val bullet = Regex("^[\\s>]*[-*•]\\s+")
    private val goalLine = Regex("^\\**(ask|decide|don['’]?t agree to|do not agree to)\\**\\s*:\\**\\s*(.+)$", RegexOption.IGNORE_CASE)

    /** The meeting's name from the first top-level heading, e.g. "# Transcription Brief: Launch review" gives "Launch review". */
    fun title(brief: String): String? =
        brief.lineSequence().firstNotNullOfOrNull { topHeading.find(it)?.groupValues?.get(1) }
            ?.replace(briefPrefix, "")?.replace(Regex("[*`]"), "")?.trim()?.take(MAX_TITLE)?.takeIf { it.isNotEmpty() }

    /** The value of a "File name: ..." line, as written. */
    fun fileName(brief: String): String? =
        brief.lineSequence().firstNotNullOfOrNull { fileNameLine.find(it)?.groupValues?.get(1) }
            ?.replace(Regex("[*`]"), "")?.trim()?.takeIf { it.isNotEmpty() }

    /**
     * The lines under a heading that mentions goals, up to the next heading. Lines that start with
     * "Ask:", "Decide:" or "Don't agree to:" keep that label.
     */
    fun goals(brief: String): List<Goal> {
        val out = mutableListOf<Goal>()
        var inGoals = false
        for (line in brief.lineSequence()) {
            val h = heading.find(line)
            if (h != null) {
                if (inGoals) break
                inGoals = goalsHeading.containsMatchIn(h.groupValues[1])
                continue
            }
            if (!inGoals) continue
            val text = line.replace(bullet, "").trim()
            if (text.isEmpty()) continue
            val labeled = goalLine.find(text)
            out += if (labeled != null) Goal(kindOf(labeled.groupValues[1]), labeled.groupValues[2].trim())
            else Goal("", text)
            if (out.size >= MAX_GOALS) break
        }
        return out.filter { it.text.isNotEmpty() }
    }

    /**
     * The brief with its goals section taken out, for copies that go to other people: what the user
     * wants from a meeting, and what they won't agree to, is theirs alone.
     */
    fun withoutGoals(brief: String): String {
        val out = mutableListOf<String>()
        var inGoals = false
        for (line in brief.lines()) {
            val h = heading.find(line)
            if (h != null) inGoals = goalsHeading.containsMatchIn(h.groupValues[1])
            if (!inGoals) out += line
        }
        return out.joinToString("\n").replace(Regex("\n{3,}"), "\n\n").trim()
    }

    private fun kindOf(label: String) = when (label.lowercase().first()) {
        'a' -> ASK
        'd' -> if (label.lowercase().startsWith("decide")) DECIDE else DONT_AGREE
        else -> ""
    }

    const val ASK = "Ask"
    const val DECIDE = "Decide"
    const val DONT_AGREE = "Don't agree to"
    private const val MAX_TITLE = 80
    private const val MAX_GOALS = 12
}
