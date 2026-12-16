package app.quickcue.ai

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import kotlinx.serialization.json.longOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * Anthropic Messages API over plain HTTPS. The key is fetched per call and is never logged.
 */
class ClaudeClient(
    private val keyProvider: suspend () -> String?,
    private val baseUrl: String = "https://api.anthropic.com",
    http: OkHttpClient = OkHttpClient(),
    /** Told what each answered request used, for the cost estimate on the summary. */
    private val onUsage: suspend (TokenCount) -> Unit = {},
) : StrategistProvider {

    private val http = http.newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(75, TimeUnit.SECONDS)
        .callTimeout(90, TimeUnit.SECONDS)
        .build()

    /**
     * For a request that carries a long stretch of conversation: an on-demand refresh or wrap-up reads up to
     * half an hour of talk at once, and a question late in a long meeting sends all of it. The answer is not
     * streamed, so it simply needs longer to arrive. A live cue update stays on the short limit, where
     * failing fast and trying again with the next piece is the better outcome.
     */
    private val patientHttp = this.http.newBuilder()
        .readTimeout(165, TimeUnit.SECONDS)
        .callTimeout(170, TimeUnit.SECONDS)
        .build()

    private fun clientFor(user: String) = if (user.length > LONG_REQUEST_CHARS) patientHttp else http

    override suspend fun sync(model: String, system: String, user: String): StrategyUpdate =
        Strategist.parseUpdate(structured(model, system, user, Strategist.updateSchema, maxTokens = 8000))

    override suspend fun structured(model: String, system: String, user: String, schema: JsonObject, maxTokens: Int): String {
        val body = messageBody(model, system, user, maxTokens) {
            putJsonObject("format") {
                put("type", "json_schema")
                put("schema", schema)
            }
        }
        return send(model, body, clientFor(user))
    }

    override suspend fun ask(model: String, system: String, user: String): String =
        send(model, messageBody(model, system, user, maxTokens = 4000) {}, clientFor(user)).trim()

    override suspend fun test(model: String): String {
        val key = keyProvider() ?: throw AiError.MissingKey()
        val request = Request.Builder()
            .url("$baseUrl/v1/models/$model")
            .header("x-api-key", key)
            .header("anthropic-version", API_VERSION)
            .get()
            .build()
        val reply = http.execute(request)
        val text = reply.body
        if (reply.code !in 200..299) throw errorFor(reply.code, text, null, model)
        val name = runCatching {
            Strategist.json.parseToJsonElement(text).jsonObject["display_name"]?.jsonPrimitive?.contentOrNull
        }.getOrNull()
        return name ?: model
    }

    private fun messageBody(
        model: String,
        system: String,
        user: String,
        maxTokens: Int,
        outputConfig: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit,
    ): JsonObject = buildJsonObject {
        put("model", model)
        put("max_tokens", maxTokens)
        putJsonArray("system") {
            add(buildJsonObject {
                put("type", "text")
                put("text", system)
                // The system prompt is identical for a whole meeting, so let the API cache it.
                putJsonObject("cache_control") { put("type", "ephemeral") }
            })
        }
        putJsonArray("messages") {
            add(buildJsonObject {
                put("role", "user")
                put("content", user)
            })
        }
        putJsonObject("output_config") {
            // Low effort keeps each live sync fast; the task is short and well specified.
            put("effort", "low")
            outputConfig()
        }
        if (supportsFallbacks(model)) put("fallbacks", "default")
    }

    private suspend fun send(model: String, body: JsonObject, http: OkHttpClient): String {
        val key = keyProvider() ?: throw AiError.MissingKey()
        val builder = Request.Builder()
            .url("$baseUrl/v1/messages")
            .header("x-api-key", key)
            .header("anthropic-version", API_VERSION)
            .post(body.toString().toRequestBody(JSON_TYPE))
        if (supportsFallbacks(model)) builder.header("anthropic-beta", FALLBACK_BETA)
        val reply = http.execute(builder.build())
        val text = reply.body
        if (reply.code !in 200..299) throw errorFor(reply.code, text, reply.retryAfter, model)

        val root = try {
            Strategist.json.parseToJsonElement(text).jsonObject
        } catch (e: Exception) {
            throw AiError.BadResponse("The AI service sent an unreadable reply.")
        }
        root["usage"]?.let { it as? JsonObject }?.let { usage ->
            fun count(name: String) = (usage[name] as? JsonPrimitive)?.longOrNull ?: 0L
            onUsage(
                TokenCount(
                    provider = Pricing.CLAUDE,
                    // A fallback can answer with a different model than the one asked for; bill the one that answered.
                    model = root["model"]?.jsonPrimitive?.contentOrNull ?: model,
                    input = count("input_tokens"),
                    output = count("output_tokens"),
                    cacheRead = count("cache_read_input_tokens"),
                    cacheWrite = count("cache_creation_input_tokens"),
                )
            )
        }
        when (root["stop_reason"]?.jsonPrimitive?.contentOrNull) {
            "refusal" -> throw AiError.Refused()
            "max_tokens" -> throw AiError.BadResponse("The AI's answer was cut off. It will retry on the next sync.")
        }
        val out = root["content"]?.jsonArray.orEmpty()
            .map { it.jsonObject }
            .filter { it["type"]?.jsonPrimitive?.contentOrNull == "text" }
            .joinToString("") { it["text"]?.jsonPrimitive?.contentOrNull.orEmpty() }
        if (out.isBlank()) throw AiError.BadResponse("The AI sent an empty answer.")
        return out
    }

    private fun errorFor(code: Int, body: String, retryAfter: String?, model: String): AiError {
        val detail = runCatching {
            Strategist.json.parseToJsonElement(body).jsonObject["error"]
                ?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull
        }.getOrNull().orEmpty().take(300)
        return when (code) {
            401, 403 -> AiError.Auth(detail)
            404 -> AiError.Api(code, "Model \"$model\" wasn't found for this key. Check the model name in Settings.")
            429 -> AiError.RateLimited((retryAfter?.toDoubleOrNull()?.toInt() ?: 20).coerceIn(1, 120))
            500, 502, 503, 504, 529 -> AiError.Overloaded()
            else -> AiError.Api(code, detail.ifEmpty { "The AI service returned error $code." })
        }
    }

    companion object {
        const val API_VERSION = "2026-10-21"
        const val FALLBACK_BETA = "server-side-fallback-2026-07-01"
        private val JSON_TYPE = "application/json".toMediaType()
        /** A live cue update stays under this (12,000 characters of context plus one piece of audio); a catch-up goes over it. */
        const val LONG_REQUEST_CHARS = 20_000

        /**
         * Models whose safety checks can decline a request and that accept the server-side
         * fallback, which reruns a declined request on another model inside the same call.
         */
        private val FALLBACK_MODELS = setOf(
            "claude-opus-5-5", "claude-opus-5", "claude-sonnet-5-5",
            "claude-fable-5-2", "claude-fable-5-1", "claude-fable-5",
        )

        fun supportsFallbacks(model: String) = model in FALLBACK_MODELS
    }
}
