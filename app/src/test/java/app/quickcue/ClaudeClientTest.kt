package app.quickcue

import app.quickcue.ai.AiError
import app.quickcue.ai.ClaudeClient
import app.quickcue.ai.Strategist
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ClaudeClientTest {
    private val server = MockWebServer()
    private lateinit var client: ClaudeClient

    @Before fun start() {
        server.start()
        client = ClaudeClient(keyProvider = { "sk-test" }, baseUrl = server.url("").toString().trimEnd('/'))
    }
    @After fun stop() = server.shutdown()

    private fun reply(text: String, stop: String = "end_turn") = MockResponse().setBody(
        """{"id":"msg_1","type":"message","role":"assistant","model":"claude-opus-5-5","stop_reason":"$stop",
           "content":[{"type":"thinking","thinking":"","signature":"s"},{"type":"text","text":${'"' + text.replace("\"", "\\\"") + '"'}}],
           "usage":{"input_tokens":1,"output_tokens":1}}"""
    )

    @Test
    fun syncSendsTheDocumentedRequestAndReadsTextBlocks() = runBlocking {
        server.enqueue(reply("""{"askNext":[{"question":"Q?","why":""}],"watchOut":[],"ledgerOperations":[]}"""))
        val update = client.sync("claude-opus-5-5", "SYS", "USER")
        assertEquals("Q?", update.askNext.single().question)

        val req = server.takeRequest()
        assertEquals("/v1/messages", req.path)
        assertEquals("sk-test", req.getHeader("x-api-key"))
        assertEquals("2026-10-21", req.getHeader("anthropic-version"))
        assertEquals("server-side-fallback-2026-07-01", req.getHeader("anthropic-beta"))
        val body = Strategist.json.parseToJsonElement(req.body.readUtf8()).jsonObject
        assertEquals("claude-opus-5-5", body["model"]!!.jsonPrimitive.content)
        assertEquals("default", body["fallbacks"]!!.jsonPrimitive.content)
        assertEquals("SYS", body["system"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)
        assertEquals("USER", body["messages"]!!.jsonArray[0].jsonObject["content"]!!.jsonPrimitive.content)
        val oc = body["output_config"]!!.jsonObject
        assertEquals("low", oc["effort"]!!.jsonPrimitive.content)
        assertEquals("json_schema", oc["format"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        // Parameters current models reject must never be sent.
        listOf("temperature", "top_p", "top_k", "thinking", "tool_choice").forEach { assertNull(body[it]) }
    }

    @Test
    fun tokenCountsAreReportedForTheModelThatAnswered() = runBlocking {
        val seen = mutableListOf<app.quickcue.ai.TokenCount>()
        val metered = ClaudeClient(keyProvider = { "sk-test" }, baseUrl = server.url("").toString().trimEnd('/'), onUsage = { seen += it })
        server.enqueue(MockResponse().setBody(
            """{"id":"msg_1","type":"message","role":"assistant","model":"claude-opus-5","stop_reason":"end_turn",
               "content":[{"type":"text","text":"hello"}],
               "usage":{"input_tokens":120,"cache_creation_input_tokens":900,"cache_read_input_tokens":3000,"output_tokens":45,"cache_creation":{"ephemeral_5m_input_tokens":900}}}"""
        ))
        assertEquals("hello", metered.ask("claude-opus-5-5", "SYS", "USER"))
        // A fallback answered, so that is the model the cost belongs to.
        assertEquals(app.quickcue.ai.TokenCount("Claude", "claude-opus-5", input = 120, output = 45, cacheRead = 3000, cacheWrite = 900), seen.single())
    }

    @Test
    fun modelsWithoutFallbackSupportDoNotGetTheBetaHeader() = runBlocking {
        server.enqueue(reply("hi"))
        assertEquals("hi", client.ask("claude-haiku-5-5", "S", "U"))
        val req = server.takeRequest()
        assertNull(req.getHeader("anthropic-beta"))
        assertTrue(!req.body.readUtf8().contains("fallbacks"))
    }

    private fun failure(response: MockResponse): AiError {
        server.enqueue(response)
        return assertThrows(AiError::class.java) { runBlocking { client.ask("claude-opus-5-5", "S", "U") } }
    }

    @Test
    fun errorsMapToTheRightKind() {
        val err = """{"type":"error","error":{"type":"x","message":"nope"}}"""
        assertTrue(failure(MockResponse().setResponseCode(401).setBody(err)) is AiError.Auth)
        val rl = failure(MockResponse().setResponseCode(429).setHeader("retry-after", "7").setBody(err))
        assertEquals(7, (rl as AiError.RateLimited).retryAfterSeconds)
        assertTrue(failure(MockResponse().setResponseCode(529).setBody(err)) is AiError.Overloaded)
        assertTrue(failure(MockResponse().setResponseCode(404).setBody(err)).message!!.contains("claude-opus-5-5"))
        assertEquals("nope", failure(MockResponse().setResponseCode(400).setBody(err)).message)
        assertTrue(failure(reply("", stop = "refusal")) is AiError.Refused)
        assertTrue(failure(reply("{\\\"a", stop = "max_tokens")) is AiError.BadResponse)
    }

    @Test
    fun unreachableServerReadsAsOffline() {
        val dead = MockWebServer().apply { start() }
        val url = dead.url("").toString().trimEnd('/')
        dead.shutdown()
        val c = ClaudeClient(keyProvider = { "k" }, baseUrl = url)
        assertThrows(AiError.Offline::class.java) { runBlocking { c.ask("m", "S", "U") } }
    }

    @Test
    fun missingKeyFailsBeforeAnyNetworkCall() {
        val noKey = ClaudeClient(keyProvider = { null }, baseUrl = server.url("").toString().trimEnd('/'))
        assertThrows(AiError.MissingKey::class.java) { runBlocking { noKey.ask("m", "S", "U") } }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun testConnectionReadsTheModelName() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"id":"claude-opus-5-5","display_name":"Claude Opus 5.5","type":"model"}"""))
        assertEquals("Claude Opus 5.5", client.test("claude-opus-5-5"))
        assertEquals("/v1/models/claude-opus-5-5", server.takeRequest().path)
    }
}
