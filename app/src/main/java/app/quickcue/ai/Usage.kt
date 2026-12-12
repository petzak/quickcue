package app.quickcue.ai

import app.quickcue.data.ApiUsage
import app.quickcue.data.QuickCueDao
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/** Marks the coroutine that is making AI calls for a meeting, so their token counts land on that meeting. */
class UsageTag(val sessionId: Long) : AbstractCoroutineContextElement(UsageTag) {
    companion object Key : CoroutineContext.Key<UsageTag>
}

/** Runs [block] with its AI calls counted against [sessionId]. */
suspend fun <T> metered(sessionId: Long, block: suspend () -> T): T = withContext(UsageTag(sessionId)) { block() }

/** What one API response says it used. */
data class TokenCount(
    val provider: String,
    val model: String,
    val input: Long,
    val output: Long,
    val cacheRead: Long = 0,
    val cacheWrite: Long = 0,
)

/** Adds each response's token counts to its meeting's running total. Never fails the call it is counting. */
class UsageMeter(private val dao: QuickCueDao) {
    private val lock = Mutex()

    suspend fun record(count: TokenCount) {
        val sessionId = coroutineContext[UsageTag]?.sessionId ?: return   // a key test or other call outside a meeting
        try {
            lock.withLock {
                val row = dao.usageOnce(sessionId).find { it.provider == count.provider && it.model == count.model }
                    ?: ApiUsage(sessionId, count.provider, count.model)
                dao.saveUsage(
                    row.copy(
                        calls = row.calls + 1,
                        inputTokens = row.inputTokens + count.input,
                        cacheReadTokens = row.cacheReadTokens + count.cacheRead,
                        cacheWriteTokens = row.cacheWriteTokens + count.cacheWrite,
                        outputTokens = row.outputTokens + count.output,
                    )
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Losing a count is better than losing the answer it came with.
        }
    }
}

/**
 * List prices in US dollars per million tokens, for the estimate on the summary. They are typed in
 * here, so they go stale when a provider changes its prices; [AS_OF] is shown next to every estimate.
 */
object Pricing {
    const val AS_OF = "December 2026"
    const val CLAUDE = "Claude"
    const val GEMINI = "Gemini"

    data class Rate(val input: Double, val output: Double, val cacheRead: Double = input, val cacheWrite: Double = input)

    /** Jan 1, 2027 00:00 UTC, when the Gemini 3.8 Flash launch price ends. */
    private const val GEMINI_FLASH_PRICE_CHANGE = 1_798_761_600_000L

    fun rate(provider: String, model: String, atMillis: Long): Rate? = when (provider) {
        CLAUDE -> when {
            // Cache writes are taken as 1.25x input (the 5-minute cache), which is an assumption.
            model.startsWith("claude-opus-5-5") -> Rate(4.0, 20.0, cacheRead = 0.20, cacheWrite = 5.0)
            model.startsWith("claude-sonnet-5-5") -> Rate(2.0, 10.0, cacheRead = 0.10, cacheWrite = 2.5)
            model.startsWith("claude-haiku-5-5") -> Rate(0.10, 0.50, cacheRead = 0.01, cacheWrite = 0.125)
            model.startsWith("claude-fable-5-2") -> Rate(8.0, 40.0, cacheRead = 0.20, cacheWrite = 10.0)
            // Models a request can fall back to.
            model.startsWith("claude-opus-5") || model.startsWith("claude-opus-4-8") -> Rate(5.0, 25.0, cacheRead = 0.50, cacheWrite = 6.25)
            model.startsWith("claude-sonnet-5") -> Rate(2.0, 10.0, cacheRead = 0.20, cacheWrite = 2.5)
            else -> null
        }
        GEMINI -> when {
            model.startsWith("gemini-3.8-flash") ->
                if (atMillis < GEMINI_FLASH_PRICE_CHANGE) Rate(0.75, 3.75) else Rate(1.50, 7.50)
            else -> null
        }
        else -> null
    }

    /** Estimated dollars for one row, or null when there is no price on file for its model. */
    fun cost(u: ApiUsage, atMillis: Long): Double? {
        val r = rate(u.provider, u.model, atMillis) ?: return null
        return (u.inputTokens * r.input + u.cacheReadTokens * r.cacheRead + u.cacheWriteTokens * r.cacheWrite + u.outputTokens * r.output) / 1_000_000.0
    }

    fun dollars(amount: Double): String = when {
        amount <= 0.0 -> "$0.00"
        amount < 0.01 -> "under $0.01"
        else -> "$" + String.format(java.util.Locale.US, "%.2f", amount)
    }
}
