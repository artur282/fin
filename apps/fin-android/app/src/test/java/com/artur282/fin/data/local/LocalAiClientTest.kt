package com.artur282.fin.data.local

import com.artur282.fin.data.db.LocalAiProviderEntity
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.UUID

class LocalAiClientTest {

    @Test
    fun providerSpecsMatchTheSharedProductMetadata() {
        assertEquals(10, LOCAL_AI_SPECS.size)
        assertEquals("https://opencode.ai/zen/go/v1", LOCAL_AI_SPECS.getValue("opencode").baseUrl)
        assertEquals("deepseek-v4.1-flash", LOCAL_AI_SPECS.getValue("opencode").defaultModel)
        assertTrue(LOCAL_AI_SPECS.getValue("opencode").vision)
        assertEquals("https://api.openai.com/v1", LOCAL_AI_SPECS.getValue("openai").baseUrl)
        assertEquals("gpt-4.1-mini", LOCAL_AI_SPECS.getValue("openai").defaultModel)
        assertEquals("https://api.anthropic.com", LOCAL_AI_SPECS.getValue("anthropic").baseUrl)
        assertEquals("claude-sonnet-4-5", LOCAL_AI_SPECS.getValue("anthropic").defaultModel)
        assertEquals("https://generativelanguage.googleapis.com", LOCAL_AI_SPECS.getValue("gemini").baseUrl)
        assertEquals("gemini-2.5-flash", LOCAL_AI_SPECS.getValue("gemini").defaultModel)
        assertEquals("mock-1", LOCAL_AI_SPECS.getValue("mock").defaultModel)
        assertTrue(LOCAL_AI_SPECS.getValue("mock").vision)
        assertFalse(LOCAL_AI_SPECS.getValue("deepseek").vision)
        assertTrue(localAiSupportsVision("opencode"))
        assertTrue(localAiSupportsVision("mock"))
        assertFalse(localAiSupportsVision("groq"))
        assertFalse(localAiSupportsVision("unknown"))
    }

    @Test
    fun openAiCompatibleRequestSendsModelMessagesImagesAndSchema() = runTest {
        var url = ""
        var auth: String? = null
        var sessionHeader: String? = null
        var body = JsonObject(emptyMap())
        val engine = MockEngine { request ->
            url = request.url.toString()
            auth = request.headers[HttpHeaders.Authorization]
            sessionHeader = request.headers["x-opencode-session"]
            body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
            respondJson(
                """
                {"model":"gpt-4.1-mini-2026","choices":[{"message":{"role":"assistant",
                 "content":"{\"answer\":\"ok\"}"},"finish_reason":"stop"}],
                 "usage":{"prompt_tokens":11,"completion_tokens":7,"total_tokens":18}}
                """.trimIndent(),
            )
        }
        val client = LocalAiClient(HttpClient(engine) { expectSuccess = false })
        val response = client.chat(
            provider = provider("openai", "gpt-4.1-mini"),
            apiKey = "sk-key",
            messages = listOf(
                LocalAiMessage("system", "be brief"),
                LocalAiMessage(
                    "user",
                    "read this",
                    images = listOf(LocalAiImage("image/png", "AAAA")),
                ),
            ),
            maxTokens = 3000,
            temperature = 0.2,
            responseSchema = LocalAiPrompts.OCR_SCHEMA,
        )

        assertEquals("https://api.openai.com/v1/chat/completions", url)
        assertEquals("Bearer sk-key", auth)
        assertEquals(null, sessionHeader)
        assertEquals("gpt-4.1-mini", body.str("model"))
        assertEquals(3000, body["max_tokens"]!!.jsonPrimitive.int)
        assertEquals(0.2, body["temperature"]!!.jsonPrimitive.double, 0.0001)
        val responseFormat = body.obj("response_format")
        assertEquals("json_schema", responseFormat.str("type"))
        val schema = responseFormat.obj("json_schema")
        assertEquals("response", schema.str("name"))
        assertTrue(schema.obj("schema").obj("properties").containsKey("merchant"))
        val messages = body.arr("messages")
        assertEquals(2, messages.size)
        assertEquals("system", messages[0].jsonObject.str("role"))
        assertEquals("be brief", messages[0].jsonObject.str("content"))
        val user = messages[1].jsonObject
        val content = user.arr("content")
        assertEquals("text", content[0].jsonObject.str("type"))
        assertEquals("read this", content[0].jsonObject.str("text"))
        assertEquals("image_url", content[1].jsonObject.str("type"))
        assertEquals(
            "data:image/png;base64,AAAA",
            content[1].jsonObject.obj("image_url").str("url"),
        )

        assertEquals("{\"answer\":\"ok\"}", response.text)
        assertEquals("openai", response.provider)
        assertEquals("gpt-4.1-mini-2026", response.model)
        assertEquals(11, response.usage.inputTokens)
        assertEquals(7, response.usage.outputTokens)
        assertEquals(18, response.usage.totalTokens)
        assertEquals(0L, response.usage.estimatedCostMicros)
        assertEquals("stop", response.finishReason)
    }

    @Test
    fun openCodeUsesItsDefaultBaseUrlAndSessionHeader() = runTest {
        var url = ""
        var session: String? = null
        val engine = MockEngine { request ->
            url = request.url.toString()
            session = request.headers["x-opencode-session"]
            respondJson(
                """{"choices":[{"message":{"content":[{"type":"text","text":"Hel"},
                 {"type":"text","text":"lo"}]},"finish_reason":"stop"}],
                 "usage":{"prompt_tokens":2,"completion_tokens":3}}""",
            )
        }
        val client = LocalAiClient(HttpClient(engine) { expectSuccess = false })
        val response = client.chat(
            provider = provider("opencode", "deepseek-v4.1-flash"),
            apiKey = "sk-oc",
            messages = listOf(LocalAiMessage("user", "hi")),
        )

        assertEquals("https://opencode.ai/zen/go/v1/chat/completions", url)
        assertNotNull(session)
        assertEquals(session, UUID.fromString(session).toString())
        assertEquals("Hello", response.text)
        assertEquals("deepseek-v4.1-flash", response.model)
        assertEquals(2, response.usage.inputTokens)
        assertEquals(3, response.usage.outputTokens)
        assertEquals(5, response.usage.totalTokens)
        assertEquals(0L, response.usage.estimatedCostMicros)
    }

    @Test
    fun openAiCustomBaseUrlIsTrimmedAndOverridesTheCatalog() = runTest {
        var url = ""
        val engine = MockEngine { request ->
            url = request.url.toString()
            respondJson("""{"choices":[{"message":{"content":"ok"},"finish_reason":"stop"}]}""")
        }
        val client = LocalAiClient(HttpClient(engine) { expectSuccess = false })
        client.chat(
            provider = provider("openai", "gpt-4.1-mini", baseUrl = "https://proxy.example/v1/"),
            apiKey = "sk-key",
            messages = listOf(LocalAiMessage("user", "hi")),
        )

        assertEquals("https://proxy.example/v1/chat/completions", url)
    }

    @Test
    fun anthropicRequestUsesMessagesPathAndParsesTextBlocks() = runTest {
        var url = ""
        var apiKey: String? = null
        var version: String? = null
        var body = JsonObject(emptyMap())
        val engine = MockEngine { request ->
            url = request.url.toString()
            apiKey = request.headers["x-api-key"]
            version = request.headers["anthropic-version"]
            body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
            respondJson(
                """
                {"model":"claude-sonnet-4-5","content":[{"type":"text","text":"Hel"},
                 {"type":"text","text":"lo"},{"type":"tool_use","name":"x"}],
                 "usage":{"input_tokens":3,"output_tokens":4},"stop_reason":"end_turn"}
                """.trimIndent(),
            )
        }
        val client = LocalAiClient(HttpClient(engine) { expectSuccess = false })
        val response = client.chat(
            provider = provider("anthropic", "claude-sonnet-4-5"),
            apiKey = "sk-ant",
            messages = listOf(
                LocalAiMessage("system", "sys one"),
                LocalAiMessage("system", "sys two"),
                LocalAiMessage("user", "hello"),
                LocalAiMessage("assistant", "previous"),
                LocalAiMessage(
                    "user",
                    "image caption",
                    images = listOf(LocalAiImage("image/jpeg", "BBBB")),
                ),
            ),
            responseSchema = LocalAiPrompts.OCR_SCHEMA,
        )

        assertEquals("https://api.anthropic.com/v1/messages", url)
        assertEquals("sk-ant", apiKey)
        assertEquals("2023-06-01", version)
        assertEquals("claude-sonnet-4-5", body.str("model"))
        assertEquals(1024, body["max_tokens"]!!.jsonPrimitive.int)
        assertEquals("sys one\n\nsys two", body.str("system"))
        assertFalse(body.containsKey("response_format"))
        val messages = body.arr("messages")
        assertEquals(3, messages.size)
        assertEquals("user", messages[0].jsonObject.str("role"))
        assertEquals("hello", messages[0].jsonObject.str("content"))
        assertEquals("assistant", messages[1].jsonObject.str("role"))
        assertEquals("previous", messages[1].jsonObject.str("content"))
        val imageBlocks = messages[2].jsonObject.arr("content")
        assertEquals("text", imageBlocks[0].jsonObject.str("type"))
        assertEquals("image", imageBlocks[1].jsonObject.str("type"))
        val source = imageBlocks[1].jsonObject.obj("source")
        assertEquals("base64", source.str("type"))
        assertEquals("image/jpeg", source.str("media_type"))
        assertEquals("BBBB", source.str("data"))

        assertEquals("Hello", response.text)
        assertEquals("anthropic", response.provider)
        assertEquals("claude-sonnet-4-5", response.model)
        assertEquals(3, response.usage.inputTokens)
        assertEquals(4, response.usage.outputTokens)
        assertEquals(7, response.usage.totalTokens)
        assertEquals("end_turn", response.finishReason)
    }

    @Test
    fun geminiRequestUsesGenerateContentPathAndParsesCandidates() = runTest {
        var url = ""
        var apiKey: String? = null
        var body = JsonObject(emptyMap())
        val engine = MockEngine { request ->
            url = request.url.toString()
            apiKey = request.headers["x-goog-api-key"]
            body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
            respondJson(
                """
                {"candidates":[{"content":{"parts":[{"text":"Gem"},{"text":"ini"}]},
                 "finishReason":"STOP"}],
                 "usageMetadata":{"promptTokenCount":2,"candidatesTokenCount":3,"totalTokenCount":5}}
                """.trimIndent(),
            )
        }
        val client = LocalAiClient(HttpClient(engine) { expectSuccess = false })
        val response = client.chat(
            provider = provider("gemini", "gemini-2.5-flash"),
            apiKey = "sk-gem",
            messages = listOf(
                LocalAiMessage("system", "sys"),
                LocalAiMessage("user", "hello"),
                LocalAiMessage("assistant", "previous"),
                LocalAiMessage(
                    "user",
                    "photo",
                    images = listOf(LocalAiImage("image/webp", "CCCC")),
                ),
            ),
            maxTokens = 300,
            temperature = 0.1,
            responseSchema = LocalAiPrompts.OCR_SCHEMA,
        )

        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent",
            url,
        )
        assertEquals("sk-gem", apiKey)
        assertEquals("sys", body.obj("systemInstruction").arr("parts")[0].jsonObject.str("text"))
        assertFalse(body.containsKey("response_format"))
        val contents = body.arr("contents")
        assertEquals(3, contents.size)
        assertEquals("user", contents[0].jsonObject.str("role"))
        assertEquals("model", contents[1].jsonObject.str("role"))
        assertEquals("user", contents[2].jsonObject.str("role"))
        val parts = contents[2].jsonObject.arr("parts")
        assertEquals("photo", parts[0].jsonObject.str("text"))
        val inline = parts[1].jsonObject.obj("inlineData")
        assertEquals("image/webp", inline.str("mimeType"))
        assertEquals("CCCC", inline.str("data"))
        val generation = body.obj("generationConfig")
        assertEquals(0.1, generation["temperature"]!!.jsonPrimitive.double, 0.0001)
        assertEquals(300, generation["maxOutputTokens"]!!.jsonPrimitive.int)

        assertEquals("Gemini", response.text)
        assertEquals("gemini", response.provider)
        assertEquals("gemini-2.5-flash", response.model)
        assertEquals(2, response.usage.inputTokens)
        assertEquals(3, response.usage.outputTokens)
        assertEquals(5, response.usage.totalTokens)
        assertEquals("STOP", response.finishReason)
    }

    @Test
    fun geminiEscapesTheModelNameInThePath() = runTest {
        var url = ""
        val engine = MockEngine { request ->
            url = request.url.toString()
            respondJson(
                """{"candidates":[{"content":{"parts":[{"text":"ok"}]}}]}""",
            )
        }
        val client = LocalAiClient(HttpClient(engine) { expectSuccess = false })
        client.chat(
            provider = provider("gemini", "publishers/google/models/gemini-2.5-flash"),
            apiKey = "sk-gem",
            messages = listOf(LocalAiMessage("user", "hi")),
        )

        assertTrue(url.endsWith("/v1beta/models/publishers%2Fgoogle%2Fmodels%2Fgemini-2.5-flash:generateContent"))
    }

    @Test
    fun mockProviderWorksOfflineForReceiptsAndGenericText() = runTest {
        val engine = MockEngine { error("mock provider must not open a socket") }
        val client = LocalAiClient(HttpClient(engine) { expectSuccess = false })

        val receipt = client.chat(
            provider = provider("mock", "mock-1"),
            apiKey = null,
            messages = listOf(
                LocalAiMessage("system", "ocr system"),
                LocalAiMessage(
                    "user",
                    "Extract receipt",
                    images = listOf(LocalAiImage("image/png", "AAAA")),
                ),
            ),
            maxTokens = 300,
            temperature = 0.1,
            responseSchema = LocalAiPrompts.OCR_SCHEMA,
        )
        assertEquals(LocalAiClient.MOCK_RECEIPT_JSON, receipt.text)
        assertEquals("mock", receipt.provider)
        assertEquals("mock-1", receipt.model)
        assertEquals(5, receipt.usage.inputTokens) // 2 + 2 + 1 image
        assertEquals(wordCount(LocalAiClient.MOCK_RECEIPT_JSON), receipt.usage.outputTokens)
        assertEquals(
            receipt.usage.inputTokens + receipt.usage.outputTokens,
            receipt.usage.totalTokens,
        )
        assertEquals("stop", receipt.finishReason)

        val chat = client.chat(
            provider = provider("mock", "mock-1"),
            apiKey = null,
            messages = listOf(
                LocalAiMessage("system", "sys"),
                LocalAiMessage("user", "hello world"),
            ),
        )
        assertEquals("(mock) hello world", chat.text)
        assertEquals(3, chat.usage.inputTokens)
        assertEquals(3, chat.usage.outputTokens)
        assertEquals(6, chat.usage.totalTokens)
    }

    @Test
    fun statusErrorsAreMappedToSafeMessagesWithoutProviderBodies() = runTest {
        var status = HttpStatusCode.Unauthorized
        var body = "Incorrect API key provided: sk-secret-value"
        val engine = MockEngine {
            respond(
                content = body,
                status = status,
                headers = headersOf(HttpHeaders.ContentType, "application/json"),
            )
        }
        val client = LocalAiClient(HttpClient(engine) { expectSuccess = false })
        val provider = provider("openai", "gpt-4.1-mini")
        val messages = listOf(LocalAiMessage("user", "ping"))

        suspend fun failureMessage(): Pair<LocalAiErrorKind, String> {
            val error = runCatching { client.chat(provider, "sk-secret-value", messages) }.exceptionOrNull()
            assertTrue(error is LocalAiCallException)
            error as LocalAiCallException
            assertFalse(error.message!!.contains("sk-secret-value"))
            assertFalse(error.message!!.contains("Incorrect API key"))
            return error.kind to error.message!!
        }

        status = HttpStatusCode.Unauthorized
        assertEquals(LocalAiErrorKind.REJECTED_KEY to "openai rejected the API key", failureMessage())

        status = HttpStatusCode.Forbidden
        assertEquals(LocalAiErrorKind.REJECTED_KEY to "openai rejected the API key", failureMessage())

        status = HttpStatusCode.TooManyRequests
        body = "rate limit body with sk-secret-value"
        assertEquals(LocalAiErrorKind.RATE_LIMITED to "openai rate limit reached", failureMessage())

        status = HttpStatusCode.InternalServerError
        body = "stack trace with sk-secret-value"
        assertEquals(LocalAiErrorKind.UNAVAILABLE to "openai is unavailable", failureMessage())

        status = HttpStatusCode.ServiceUnavailable
        assertEquals(LocalAiErrorKind.UNAVAILABLE to "openai is unavailable", failureMessage())

        status = HttpStatusCode.BadRequest
        body = "bad request body with sk-secret-value"
        assertEquals(
            LocalAiErrorKind.REJECTED to "openai rejected the request (HTTP 400)",
            failureMessage(),
        )
    }

    @Test
    fun invalidResponsesAndNetworkFailuresAreMappedSafely() = runTest {
        var body = "not json at all"
        var status = HttpStatusCode.OK
        var throwIo = false
        val engine = MockEngine {
            if (throwIo) throw IOException("socket error with sk-secret-value")
            respond(
                content = body,
                status = status,
                headers = headersOf(HttpHeaders.ContentType, "application/json"),
            )
        }
        val client = LocalAiClient(HttpClient(engine) { expectSuccess = false })
        val messages = listOf(LocalAiMessage("user", "ping"))

        suspend fun expectFailure(
            providerName: String,
            kind: LocalAiErrorKind,
            message: String,
        ) {
            val error = runCatching {
                client.chat(provider(providerName, "model"), "sk-secret-value", messages)
            }.exceptionOrNull()
            assertTrue(error is LocalAiCallException)
            error as LocalAiCallException
            assertEquals(kind, error.kind)
            assertEquals(message, error.message)
            assertFalse(error.message!!.contains("sk-secret-value"))
        }

        body = "not json at all"
        expectFailure("openai", LocalAiErrorKind.INVALID_RESPONSE, "openai returned non-JSON output.")

        body = "{}"
        expectFailure("openai", LocalAiErrorKind.INVALID_RESPONSE, "openai returned no choices.")

        body = """{"choices":[{}]}"""
        expectFailure("openai", LocalAiErrorKind.INVALID_RESPONSE, "openai returned no message.")

        body = """{"choices":[{"message":{"content":""}}]}"""
        expectFailure(
            "openai",
            LocalAiErrorKind.INVALID_RESPONSE,
            "openai returned an empty or malformed message.",
        )

        body = "{}"
        expectFailure("anthropic", LocalAiErrorKind.INVALID_RESPONSE, "anthropic returned no text.")

        body = "{}"
        expectFailure("gemini", LocalAiErrorKind.INVALID_RESPONSE, "gemini returned no candidates.")

        body = "{}"
        status = HttpStatusCode.OK
        throwIo = true
        expectFailure("openai", LocalAiErrorKind.NETWORK, "Could not reach openai.")
    }

    @Test
    fun transientNetworkAndServerFailuresRetryThenSucceed() = runTest {
        var calls = 0
        val engine = MockEngine {
            calls += 1
            when (calls) {
                1 -> throw IOException("connection reset")
                2 -> respond(
                    content = "busy",
                    status = HttpStatusCode.ServiceUnavailable,
                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                )
                else -> respond(
                    content = """{"choices":[{"message":{"role":"assistant","content":"recovered"}}]}""",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                )
            }
        }
        val client = LocalAiClient(
            HttpClient(engine) { expectSuccess = false },
            maxRetries = 2,
            retryDelayMillis = 0L,
        )
        val response = client.chat(
            provider = provider("opencode", "deepseek-v4.1-flash"),
            apiKey = "sk-secret",
            messages = listOf(LocalAiMessage("user", "ping")),
        )
        assertEquals(3, calls)
        assertEquals("recovered", response.text)
        assertEquals("opencode", response.provider)
    }

    @Test
    fun retriesStopAtTheConfiguredLimit() = runTest {
        var calls = 0
        val engine = MockEngine {
            calls += 1
            throw IOException("still down")
        }
        val client = LocalAiClient(
            HttpClient(engine) { expectSuccess = false },
            maxRetries = 2,
            retryDelayMillis = 0L,
        )
        val error = runCatching {
            client.chat(
                provider = provider("opencode", "deepseek-v4.1-flash"),
                apiKey = "sk-secret",
                messages = listOf(LocalAiMessage("user", "ping")),
            )
        }.exceptionOrNull()
        assertTrue(error is LocalAiCallException)
        assertEquals(LocalAiErrorKind.NETWORK, (error as LocalAiCallException).kind)
        assertEquals("Could not reach opencode.", error.message)
        assertEquals(3, calls)
    }

    @Test
    fun missingKeyAndInvalidRequestsFailBeforeAnySocketCall() = runTest {
        var calls = 0
        val engine = MockEngine {
            calls += 1
            respondJson("{}")
        }
        val client = LocalAiClient(HttpClient(engine) { expectSuccess = false })

        suspend fun expectError(
            expectedKind: LocalAiErrorKind,
            expectedMessage: String,
            block: suspend () -> Unit,
        ) {
            val error = runCatching { block() }.exceptionOrNull()
            assertTrue(error is LocalAiCallException)
            error as LocalAiCallException
            assertEquals(expectedKind, error.kind)
            assertEquals(expectedMessage, error.message)
        }

        expectError(
            LocalAiErrorKind.MISSING_KEY,
            "This AI provider has no API key stored on this device.",
        ) {
            client.chat(provider("openai", "gpt-4.1-mini"), null, listOf(LocalAiMessage("user", "hi")))
        }
        expectError(LocalAiErrorKind.INVALID_REQUEST, "A chat request needs at least one message.") {
            client.chat(provider("openai", "gpt-4.1-mini"), "k", emptyList())
        }
        expectError(LocalAiErrorKind.INVALID_REQUEST, "Model is required.") {
            client.chat(provider("openai", " "), "k", listOf(LocalAiMessage("user", "hi")))
        }
        expectError(LocalAiErrorKind.INVALID_REQUEST, "Unknown AI provider: bogus") {
            client.chat(provider("bogus", "m"), "k", listOf(LocalAiMessage("user", "hi")))
        }
        expectError(LocalAiErrorKind.INVALID_REQUEST, "Unsupported message role: tool") {
            client.chat(provider("openai", "m"), "k", listOf(LocalAiMessage("tool", "hi")))
        }
        expectError(
            LocalAiErrorKind.INVALID_REQUEST,
            "Only JPEG, PNG or WebP images are supported locally.",
        ) {
            client.chat(
                provider("openai", "m"),
                "k",
                listOf(
                    LocalAiMessage(
                        "user",
                        "hi",
                        listOf(LocalAiImage("image/gif", "AAAA")),
                    ),
                ),
            )
        }
        expectError(LocalAiErrorKind.INVALID_REQUEST, "An image attachment is empty.") {
            client.chat(
                provider("openai", "m"),
                "k",
                listOf(
                    LocalAiMessage(
                        "user",
                        "hi",
                        listOf(LocalAiImage("image/png", " ")),
                    ),
                ),
            )
        }
        expectError(
            LocalAiErrorKind.INVALID_REQUEST,
            "Base URL must start with http:// or https://.",
        ) {
            client.chat(
                provider("openai", "m", baseUrl = "ftp://example.test"),
                "k",
                listOf(LocalAiMessage("user", "hi")),
            )
        }
        assertEquals(0, calls)
    }

    @Test
    fun expectSuccessClientsStillMapStatusErrorsSafely() = runTest {
        val engine = MockEngine {
            respond(
                content = "body with sk-secret-value",
                status = HttpStatusCode.Unauthorized,
                headers = headersOf(HttpHeaders.ContentType, "application/json"),
            )
        }
        val client = LocalAiClient(HttpClient(engine) { expectSuccess = true })

        val error = runCatching {
            client.chat(
                provider("openai", "gpt-4.1-mini"),
                "sk-secret-value",
                listOf(LocalAiMessage("user", "hi")),
            )
        }.exceptionOrNull()

        assertTrue(error is LocalAiCallException)
        assertEquals(LocalAiErrorKind.REJECTED_KEY, (error as LocalAiCallException).kind)
        assertEquals("openai rejected the API key", error.message)
        assertFalse(error.message!!.contains("sk-secret-value"))
    }

    private fun provider(
        name: String,
        model: String,
        baseUrl: String? = null,
    ) = LocalAiProviderEntity(
        id = "local-1",
        provider = name,
        model = model,
        baseUrl = baseUrl,
    )

    private fun MockRequestHandleScope.respondJson(
        content: String,
        status: HttpStatusCode = HttpStatusCode.OK,
    ) = respond(
        content = content,
        status = status,
        headers = headersOf(HttpHeaders.ContentType, "application/json"),
    )

    private fun JsonObject.obj(key: String): JsonObject = this[key]!!.jsonObject

    private fun JsonObject.arr(key: String): JsonArray = this[key]!!.jsonArray

    private fun JsonObject.str(key: String): String = this[key]!!.jsonPrimitive.content
}
