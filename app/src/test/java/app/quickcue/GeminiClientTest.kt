package app.quickcue

import app.quickcue.ai.AiError
import app.quickcue.ai.GeminiClient
import app.quickcue.ai.SpokenSegment
import app.quickcue.ai.Strategist
import app.quickcue.ai.TranscribeRequest
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Base64

class GeminiClientTest {
    private val server = MockWebServer()
    private lateinit var client: GeminiClient

    @Before fun start() {
        server.start()
        client = GeminiClient(
            keyProvider = { "g-key" }, model = { "gemini-3.8-flash" }, thinkingLevel = { "high" },
            baseUrl = server.url("").toString().trimEnd('/'),
            base64 = { Base64.getEncoder().encodeToString(it) },
        )
    }
    @After fun stop() = server.shutdown()

    private fun reply(json: String, finish: String = "STOP") = MockResponse().setBody(
        """{"candidates":[{"content":{"role":"model","parts":[
            {"thought":true,"text":"thinking about voices"},
            {"text":${Strategist.json.encodeToString(kotlinx.serialization.serializer<String>(), json)}}]},
            "finishReason":"$finish"}],"usageMetadata":{}}"""
    )

    private fun request(context: Boolean) = TranscribeRequest(
        newAudioWav = byteArrayOf(1, 2, 3),
        contextAudioWav = if (context) byteArrayOf(9, 9) else null,
        contextTranscript = "Dana: earlier words",
        knownSpeakers = listOf("Dana", "Me"),
        hints = "Attendees: Dana, Sam",
    )

    @Test
    fun sendsAudioWithContextAndReadsSegmentsSkippingThoughts() = runBlocking {
        server.enqueue(reply("""{"segments":[{"speaker":"Dana","text":"Launch moves to March 17."},{"speaker":"Me","text":" Okay. "},{"speaker":"Sam","text":""}]}"""))
        val out = client.transcribe(request(context = true))
        assertEquals(listOf(SpokenSegment("Dana", "Launch moves to March 17."), SpokenSegment("Me", "Okay.")), out)
        assertEquals("Dana: Launch moves to March 17.", out[0].asLine())

        val req = server.takeRequest()
        assertEquals("/v1beta/models/gemini-3.8-flash:generateContent", req.path)
        assertEquals("g-key", req.getHeader("x-goog-api-key"))
        val body = Strategist.json.parseToJsonElement(req.body.readUtf8()).jsonObject
        val gen = body["generationConfig"]!!.jsonObject
        assertEquals("high", gen["thinkingConfig"]!!.jsonObject["thinkingLevel"]!!.jsonPrimitive.content)
        assertEquals("application/json", gen["responseMimeType"]!!.jsonPrimitive.content)
        val parts = body["contents"]!!.jsonArray[0].jsonObject["parts"]!!.jsonArray.map { it.jsonObject }
        val audio = parts.mapNotNull { it["inlineData"]?.jsonObject }
        assertEquals(2, audio.size)
        assertEquals("audio/wav", audio[0]["mimeType"]!!.jsonPrimitive.content)
        // Context audio comes first, the new audio last.
        assertEquals(Base64.getEncoder().encodeToString(byteArrayOf(9, 9)), audio[0]["data"]!!.jsonPrimitive.content)
        assertEquals(Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3)), audio[1]["data"]!!.jsonPrimitive.content)
        assertTrue(parts.last().containsKey("inlineData"))
        val text = parts.mapNotNull { it["text"]?.jsonPrimitive?.content }.joinToString("\n")
        assertTrue(text.contains("Dana: earlier words"))
        assertTrue(text.contains("EARLIER AUDIO"))
        assertTrue(text.indexOf("<conversation_so_far>") < text.indexOf("NEW AUDIO"))
        assertTrue(text.contains("Dana, Me"))
        assertTrue(text.contains("Attendees: Dana, Sam"))
    }

    @Test
    fun unclearWordsAreMarkedAndHandledEverywhere() = runBlocking {
        server.enqueue(reply("""{"segments":[{"speaker":"[[Dana]]","text":"Launch moves to [[March 17]], budget [[fifteen]] k."}]}"""))
        val line = client.transcribe(request(context = false)).single().asLine()
        assertEquals("Dana: Launch moves to [[March 17]], budget [[fifteen]] k.", line)
        assertTrue(server.takeRequest().body.readUtf8().contains("double square brackets"))

        assertTrue(app.quickcue.ai.Unclear.has(line))
        assertEquals(listOf("March 17", "fifteen"), app.quickcue.ai.Unclear.words(line))
        assertEquals("Dana: Launch moves to March 17, budget fifteen k.", app.quickcue.ai.Unclear.strip(line))
        assertEquals("Dana: Launch moves to March 17 (?), budget fifteen (?) k.", app.quickcue.ai.Unclear.forExport(line))
        assertEquals(
            listOf("Dana: Launch moves to " to false, "March 17" to true, ", budget " to false, "fifteen" to true, " k." to false),
            app.quickcue.ai.Unclear.runs(line),
        )
        // A half marker never leaks brackets into what is shown.
        assertEquals(listOf("so [[ok" to false).map { "so ok" to false }, app.quickcue.ai.Unclear.runs("so [[ok"))
    }

    @Test
    fun firstPieceHasNoContextAudio() = runBlocking {
        server.enqueue(reply("""{"segments":[]}"""))
        assertTrue(client.transcribe(request(context = false)).isEmpty())
        val body = server.takeRequest().body.readUtf8()
        assertEquals(1, Regex("inlineData").findAll(body).count())
        // After a pause and resume there is no earlier audio, but the names so far still go along.
        assertTrue(body.contains("Dana: earlier words"))
        assertFalse(body.contains("EARLIER AUDIO"))
    }

    private fun failure(response: MockResponse): AiError {
        server.enqueue(response)
        return assertThrows(AiError::class.java) { runBlocking { client.transcribe(request(false)) } }
    }

    @Test
    fun errorsMapToTheRightKind() {
        fun err(msg: String, extra: String = "") = """{"error":{"code":0,"message":"$msg","status":"X"$extra}}"""
        assertTrue(failure(MockResponse().setResponseCode(400).setBody(err("API key not valid. Please pass a valid API key."))) is AiError.Auth)
        assertTrue(failure(MockResponse().setResponseCode(403).setBody(err("denied"))) is AiError.Auth)
        val rl = failure(MockResponse().setResponseCode(429).setBody(err("quota", ""","details":[{"@type":"x"},{"@type":"type.googleapis.com/google.rpc.RetryInfo","retryDelay":"17s"}]""")))
        assertEquals(17, (rl as AiError.RateLimited).retryAfterSeconds)
        assertEquals(20, (failure(MockResponse().setResponseCode(429).setBody(err("quota"))) as AiError.RateLimited).retryAfterSeconds)
        assertTrue(failure(MockResponse().setResponseCode(503).setBody(err("busy"))) is AiError.Overloaded)
        assertTrue(failure(MockResponse().setResponseCode(404).setBody(err("nf"))).message!!.contains("gemini-3.8-flash"))
        assertEquals("bad audio", failure(MockResponse().setResponseCode(400).setBody(err("bad audio"))).message)
        assertTrue(failure(reply("{}", finish = "SAFETY")) is AiError.Refused)
        assertTrue(failure(MockResponse().setBody("""{"promptFeedback":{"blockReason":"OTHER"}}""")) is AiError.Refused)
        assertTrue(failure(reply("not json")) is AiError.BadResponse)
    }

    @Test
    fun missingKeyNamesGemini() {
        val noKey = GeminiClient({ null }, { "m" }, { "low" }, server.url("").toString(), base64 = { "" })
        val e = assertThrows(AiError.MissingKey::class.java) { runBlocking { noKey.transcribe(request(false)) } }
        assertTrue(e.message!!.contains("Gemini"))
    }

    @Test
    fun tokenCountsAreReportedWithThinkingBilledAsOutput() = runBlocking {
        val seen = mutableListOf<app.quickcue.ai.TokenCount>()
        val metered = GeminiClient(
            keyProvider = { "g-key" }, model = { "gemini-3.8-flash" }, thinkingLevel = { "medium" },
            baseUrl = server.url("").toString().trimEnd('/'), base64 = { Base64.getEncoder().encodeToString(it) }, onUsage = { seen += it },
        )
        server.enqueue(MockResponse().setBody(
            """{"candidates":[{"content":{"role":"model","parts":[{"text":"{\"segments\":[]}"}]},"finishReason":"STOP"}],
               "usageMetadata":{"promptTokenCount":2100,"candidatesTokenCount":80,"thoughtsTokenCount":300,"totalTokenCount":2480,
               "promptTokensDetails":[{"modality":"AUDIO","tokenCount":1900}]}}"""
        ))
        metered.transcribe(request(false))
        assertEquals(app.quickcue.ai.TokenCount("Gemini", "gemini-3.8-flash", input = 2100, output = 380), seen.single())

        // An empty usage block still counts the call, with no tokens; a reply with none at all counts nothing.
        server.enqueue(reply("""{"segments":[]}"""))
        metered.transcribe(request(false))
        assertEquals(app.quickcue.ai.TokenCount("Gemini", "gemini-3.8-flash", input = 0, output = 0), seen.last())
        server.enqueue(MockResponse().setBody("""{"candidates":[{"content":{"role":"model","parts":[{"text":"{\"segments\":[]}"}]},"finishReason":"STOP"}]}"""))
        metered.transcribe(request(false))
        assertEquals(2, seen.size)
    }
}
