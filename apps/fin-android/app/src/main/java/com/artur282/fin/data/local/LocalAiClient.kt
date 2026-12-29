package com.artur282.fin.data.local

import com.artur282.fin.data.api.AIUsageDto
import com.artur282.fin.data.db.LocalAiProviderEntity
import io.ktor.client.HttpClient
import io.ktor.client.plugins.ResponseException
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.content.TextContent
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.UUID

/**
 * Provider metadata shared with the web and desktop clients
 * (apps/fin-web/src/lib/ai.ts, packages/py-core config and the desktop
 * transport in apps/fin-desktop/src-tauri/src/local/ai.rs).
 */
internal enum class LocalAiProviderKind { OPENAI_COMPATIBLE, ANTHROPIC, GEMINI, MOCK }

internal data class LocalAiProviderSpec(
    val id: String,
    val kind: LocalAiProviderKind,
    val baseUrl: String,
    val defaultModel: String,
    val vision: Boolean,
)

internal val LOCAL_AI_SPECS: Map<String, LocalAiProviderSpec> = linkedMapOf(
    "mock" to LocalAiProviderSpec(
        id = "mock",
        kind = LocalAiProviderKind.MOCK,
        baseUrl = "",
        defaultModel = "mock-1",
        vision = true,
    ),
    "openai" to LocalAiProviderSpec(
        id = "openai",
        kind = LocalAiProviderKind.OPENAI_COMPATIBLE,
        baseUrl = "https://api.openai.com/v1",
        defaultModel = "gpt-4.1-mini",
        vision = true,
    ),
    "anthropic" to LocalAiProviderSpec(
        id = "anthropic",
        kind = LocalAiProviderKind.ANTHROPIC,
        baseUrl = "https://api.anthropic.com",
        defaultModel = "claude-sonnet-4-5",
        vision = true,
    ),
    "gemini" to LocalAiProviderSpec(
        id = "gemini",
        kind = LocalAiProviderKind.GEMINI,
        baseUrl = "https://generativelanguage.googleapis.com",
        defaultModel = "gemini-2.5-flash",
        vision = true,
    ),
    "openrouter" to LocalAiProviderSpec(
        id = "openrouter",
        kind = LocalAiProviderKind.OPENAI_COMPATIBLE,
        baseUrl = "https://openrouter.ai/api/v1",
        defaultModel = "openai/gpt-4.1-mini",
        vision = true,
    ),
    "groq" to LocalAiProviderSpec(
        id = "groq",
        kind = LocalAiProviderKind.OPENAI_COMPATIBLE,
        baseUrl = "https://api.groq.com/openai/v1",
        defaultModel = "llama-3.3-70b-versatile",
        vision = false,
    ),
    "deepseek" to LocalAiProviderSpec(
        id = "deepseek",
        kind = LocalAiProviderKind.OPENAI_COMPATIBLE,
        baseUrl = "https://api.deepseek.com/v1",
        defaultModel = "deepseek-chat",
        vision = false,
    ),
    "mistral" to LocalAiProviderSpec(
        id = "mistral",
        kind = LocalAiProviderKind.OPENAI_COMPATIBLE,
        baseUrl = "https://api.mistral.ai/v1",
        defaultModel = "mistral-small-latest",
        vision = false,
    ),
    "together" to LocalAiProviderSpec(
        id = "together",
        kind = LocalAiProviderKind.OPENAI_COMPATIBLE,
        baseUrl = "https://api.together.xyz/v1",
        defaultModel = "meta-llama/Llama-3.3-70B-Instruct-Turbo",
        vision = false,
    ),
    "opencode" to LocalAiProviderSpec(
        id = "opencode",
        kind = LocalAiProviderKind.OPENAI_COMPATIBLE,
        baseUrl = "https://opencode.ai/zen/go/v1",
        defaultModel = "deepseek-v4.1-flash",
        vision = true,
    ),
)

internal fun localAiSupportsVision(provider: String): Boolean =
    LOCAL_AI_SPECS[provider.trim()]?.vision == true

internal enum class LocalAiErrorKind {
    INVALID_REQUEST,
    MISSING_KEY,
    NETWORK,
    REJECTED_KEY,
    RATE_LIMITED,
    UNAVAILABLE,
    REJECTED,
    INVALID_RESPONSE,
}

/** Safe provider failure: messages never contain the key or a provider response body. */
internal class LocalAiCallException(
    val kind: LocalAiErrorKind,
    message: String,
) : IllegalArgumentException(message)

internal data class LocalAiImage(
    val mediaType: String,
    val dataBase64: String,
)

internal data class LocalAiMessage(
    val role: String,
    val content: String,
    val images: List<LocalAiImage> = emptyList(),
)

internal data class LocalAiChatResponse(
    val text: String,
    val provider: String,
    val model: String,
    val usage: AIUsageDto,
    val finishReason: String? = null,
)

/**
 * Direct chat transport for local profiles. Supports OpenAI-compatible
 * endpoints (OpenAI, OpenRouter, Groq, DeepSeek, Mistral, Together and
 * OpenCode), Anthropic Messages, Google Gemini and the offline mock provider,
 * using the same request shapes and paths as the desktop transport.
 */
internal class LocalAiClient(
    private val http: HttpClient,
    private val timeoutMillis: Long = CHAT_TIMEOUT_MILLIS,
    private val maxRetries: Int = DEFAULT_MAX_RETRIES,
    private val retryDelayMillis: Long = DEFAULT_RETRY_DELAY_MILLIS,
) {

    suspend fun chat(
        provider: LocalAiProviderEntity,
        apiKey: String?,
        messages: List<LocalAiMessage>,
        maxTokens: Int? = null,
        temperature: Double? = null,
        responseSchema: JsonObject? = null,
    ): LocalAiChatResponse {
        val providerId = provider.provider.trim()
        val model = provider.model.trim()
        if (messages.isEmpty()) {
            throw LocalAiCallException(
                LocalAiErrorKind.INVALID_REQUEST,
                "A chat request needs at least one message.",
            )
        }
        if (model.isEmpty()) {
            throw LocalAiCallException(LocalAiErrorKind.INVALID_REQUEST, "Model is required.")
        }
        val spec = LOCAL_AI_SPECS[providerId]
            ?: throw LocalAiCallException(
                LocalAiErrorKind.INVALID_REQUEST,
                "Unknown AI provider: $providerId",
            )
        validateMessages(messages)
        if (spec.kind == LocalAiProviderKind.MOCK) {
            return mockResponse(model, messages, responseSchema)
        }
        val baseUrl = resolveBaseUrl(provider, spec)
        val secret = apiKey?.trim().orEmpty()
        if (secret.isEmpty()) {
            throw LocalAiCallException(
                LocalAiErrorKind.MISSING_KEY,
                "This AI provider has no API key stored on this device.",
            )
        }
        val request = when (spec.kind) {
            LocalAiProviderKind.OPENAI_COMPATIBLE ->
                buildOpenAiRequest(providerId, baseUrl, secret, model, messages, maxTokens, temperature, responseSchema)
            LocalAiProviderKind.ANTHROPIC ->
                buildAnthropicRequest(baseUrl, secret, model, messages, maxTokens, temperature)
            LocalAiProviderKind.GEMINI ->
                buildGeminiRequest(baseUrl, secret, model, messages, maxTokens, temperature)
            LocalAiProviderKind.MOCK -> error("mock handled above")
        }
        val bodyText = execute(providerId, request)
        val data = try {
            Json.parseToJsonElement(bodyText)
        } catch (_: Exception) {
            throw LocalAiCallException(
                LocalAiErrorKind.INVALID_RESPONSE,
                "$providerId returned non-JSON output.",
            )
        }
        return when (spec.kind) {
            LocalAiProviderKind.OPENAI_COMPATIBLE ->
                parseOpenAiResponse(providerId, model, data)
            LocalAiProviderKind.ANTHROPIC ->
                parseAnthropicResponse(providerId, model, data)
            LocalAiProviderKind.GEMINI ->
                parseGeminiResponse(providerId, model, data)
            LocalAiProviderKind.MOCK -> error("mock handled above")
        }
    }

    private fun validateMessages(messages: List<LocalAiMessage>) {
        for (message in messages) {
            if (message.role !in VALID_ROLES) {
                throw LocalAiCallException(
                    LocalAiErrorKind.INVALID_REQUEST,
                    "Unsupported message role: ${message.role}",
                )
            }
            for (image in message.images) {
                if (image.mediaType !in IMAGE_MEDIA_TYPES) {
                    throw LocalAiCallException(
                        LocalAiErrorKind.INVALID_REQUEST,
                        "Only JPEG, PNG or WebP images are supported locally.",
                    )
                }
                if (image.dataBase64.trim().isEmpty()) {
                    throw LocalAiCallException(
                        LocalAiErrorKind.INVALID_REQUEST,
                        "An image attachment is empty.",
                    )
                }
            }
        }
    }

    private fun resolveBaseUrl(provider: LocalAiProviderEntity, spec: LocalAiProviderSpec): String {
        val override = provider.baseUrl?.trim().orEmpty()
        val baseUrl = if (override.isNotEmpty()) override.trimEnd('/') else spec.baseUrl
        if (spec.kind != LocalAiProviderKind.MOCK &&
            !baseUrl.startsWith("http://") &&
            !baseUrl.startsWith("https://")
        ) {
            throw LocalAiCallException(
                LocalAiErrorKind.INVALID_REQUEST,
                "Base URL must start with http:// or https://.",
            )
        }
        return baseUrl
    }

    private fun buildOpenAiRequest(
        providerId: String,
        baseUrl: String,
        secret: String,
        model: String,
        messages: List<LocalAiMessage>,
        maxTokens: Int?,
        temperature: Double?,
        responseSchema: JsonObject?,
    ): BuiltRequest {
        val body = buildJsonObject {
            put("model", model)
            put("messages", buildJsonArray {
                messages.forEach { message ->
                    add(openAiMessage(message))
                }
            })
            maxTokens?.let { put("max_tokens", it) }
            temperature?.let { put("temperature", it) }
            responseSchema?.let { schema ->
                putJsonObject("response_format") {
                    put("type", "json_schema")
                    putJsonObject("json_schema") {
                        put("name", "response")
                        put("schema", schema)
                    }
                }
            }
        }
        val headers = mutableListOf("authorization" to "Bearer $secret")
        if (providerId == "opencode") {
            headers += "x-opencode-session" to UUID.randomUUID().toString()
        }
        return BuiltRequest("$baseUrl/chat/completions", headers, body)
    }

    private fun openAiMessage(message: LocalAiMessage): JsonObject = buildJsonObject {
        put("role", message.role)
        if (message.images.isEmpty()) {
            put("content", message.content)
        } else {
            putJsonArray("content") {
                if (message.content.isNotEmpty()) {
                    add(buildJsonObject {
                        put("type", "text")
                        put("text", message.content)
                    })
                }
                message.images.forEach { image ->
                    add(buildJsonObject {
                        put("type", "image_url")
                        putJsonObject("image_url") {
                            put("url", "data:${image.mediaType};base64,${image.dataBase64}")
                        }
                    })
                }
            }
        }
    }

    private fun buildAnthropicRequest(
        baseUrl: String,
        secret: String,
        model: String,
        messages: List<LocalAiMessage>,
        maxTokens: Int?,
        temperature: Double?,
    ): BuiltRequest {
        val systemParts = messages.filter { it.role == "system" }.map { it.content }
        val conversation = buildJsonArray {
            messages.filter { it.role != "system" }.forEach { message ->
                add(buildJsonObject {
                    put("role", if (message.role == "assistant") "assistant" else "user")
                    if (message.images.isEmpty()) {
                        put("content", message.content)
                    } else {
                        putJsonArray("content") {
                            if (message.content.isNotEmpty()) {
                                add(buildJsonObject {
                                    put("type", "text")
                                    put("text", message.content)
                                })
                            }
                            message.images.forEach { image ->
                                add(buildJsonObject {
                                    put("type", "image")
                                    putJsonObject("source") {
                                        put("type", "base64")
                                        put("media_type", image.mediaType)
                                        put("data", image.dataBase64)
                                    }
                                })
                            }
                        }
                    }
                })
            }
        }
        val body = buildJsonObject {
            put("model", model)
            put("max_tokens", maxTokens ?: 1024)
            put("messages", conversation)
            if (systemParts.isNotEmpty()) put("system", systemParts.joinToString("\n\n"))
            temperature?.let { put("temperature", it) }
        }
        val headers = listOf(
            "anthropic-version" to "2023-06-01",
            "x-api-key" to secret,
        )
        return BuiltRequest("$baseUrl/v1/messages", headers, body)
    }

    private fun buildGeminiRequest(
        baseUrl: String,
        secret: String,
        model: String,
        messages: List<LocalAiMessage>,
        maxTokens: Int?,
        temperature: Double?,
    ): BuiltRequest {
        val systemParts = messages.filter { it.role == "system" }.map { it.content }
        val contents = buildJsonArray {
            messages.filter { it.role != "system" }.forEach { message ->
                add(buildJsonObject {
                    put("role", if (message.role == "assistant") "model" else "user")
                    putJsonArray("parts") {
                        if (message.content.isNotEmpty()) {
                            add(buildJsonObject { put("text", message.content) })
                        }
                        message.images.forEach { image ->
                            add(buildJsonObject {
                                putJsonObject("inlineData") {
                                    put("mimeType", image.mediaType)
                                    put("data", image.dataBase64)
                                }
                            })
                        }
                        if (message.content.isEmpty() && message.images.isEmpty()) {
                            add(buildJsonObject { put("text", message.content) })
                        }
                    }
                })
            }
        }
        val body = buildJsonObject {
            put("contents", contents)
            if (systemParts.isNotEmpty()) {
                putJsonObject("systemInstruction") {
                    putJsonArray("parts") {
                        add(buildJsonObject { put("text", systemParts.joinToString("\n\n")) })
                    }
                }
            }
            val hasTemperature = temperature != null
            val hasMaxTokens = maxTokens != null
            if (hasTemperature || hasMaxTokens) {
                putJsonObject("generationConfig") {
                    temperature?.let { put("temperature", it) }
                    maxTokens?.let { put("maxOutputTokens", it) }
                }
            }
        }
        val headers = listOf("x-goog-api-key" to secret)
        val encodedModel = urlEscape(model)
        return BuiltRequest("$baseUrl/v1beta/models/$encodedModel:generateContent", headers, body)
    }

    private suspend fun execute(provider: String, built: BuiltRequest): String {
        var attempt = 0
        while (true) {
            val status: Int
            val text: String
            try {
                val result = withContext(Dispatchers.IO) {
                    withTimeout(timeoutMillis) {
                        val response = http.post(built.url) {
                            built.headers.forEach { (name, value) -> header(name, value) }
                            contentType(ContentType.Application.Json)
                            setBody(TextContent(built.body.toString(), ContentType.Application.Json))
                        }
                        response.status.value to response.bodyAsText()
                    }
                }
                status = result.first
                text = result.second
            } catch (e: TimeoutCancellationException) {
                if (attempt < maxRetries) {
                    waitBeforeRetry(attempt)
                    attempt += 1
                    continue
                }
                throw LocalAiCallException(
                    LocalAiErrorKind.NETWORK,
                    "Could not reach $provider.",
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: ResponseException) {
                val code = e.response.status.value
                if (isRetryableStatus(code) && attempt < maxRetries) {
                    waitBeforeRetry(attempt)
                    attempt += 1
                    continue
                }
                throw statusError(provider, code)
            } catch (e: Exception) {
                if (attempt < maxRetries) {
                    waitBeforeRetry(attempt)
                    attempt += 1
                    continue
                }
                throw LocalAiCallException(
                    LocalAiErrorKind.NETWORK,
                    "Could not reach $provider.",
                )
            }
            if (isRetryableStatus(status) && attempt < maxRetries) {
                waitBeforeRetry(attempt)
                attempt += 1
                continue
            }
            if (status !in 200..299) throw statusError(provider, status)
            return text
        }
    }

    private fun isRetryableStatus(status: Int): Boolean = status == 429 || status in 500..599

    private suspend fun waitBeforeRetry(attempt: Int) {
        if (retryDelayMillis <= 0L) return
        delay(retryDelayMillis * (1L shl attempt))
    }

    private fun statusError(provider: String, status: Int): LocalAiCallException = when (status) {
        401, 403 -> LocalAiCallException(
            LocalAiErrorKind.REJECTED_KEY,
            "$provider rejected the API key",
        )
        429 -> LocalAiCallException(
            LocalAiErrorKind.RATE_LIMITED,
            "$provider rate limit reached",
        )
        in 500..599 -> LocalAiCallException(
            LocalAiErrorKind.UNAVAILABLE,
            "$provider is unavailable",
        )
        else -> LocalAiCallException(
            LocalAiErrorKind.REJECTED,
            "$provider rejected the request (HTTP $status)",
        )
    }

    private fun parseOpenAiResponse(
        provider: String,
        requestModel: String,
        data: JsonElement,
    ): LocalAiChatResponse {
        val root = data as? JsonObject
            ?: throw invalidResponse("$provider returned no choices.")
        val choice = (root["choices"] as? JsonArray)?.firstOrNull() as? JsonObject
            ?: throw invalidResponse("$provider returned no choices.")
        val message = choice["message"] as? JsonObject
            ?: throw invalidResponse("$provider returned no message.")
        val text = when (val content = message["content"]) {
            is JsonPrimitive -> if (content.isString) content.content else ""
            is JsonArray -> content
                .filterIsInstance<JsonObject>()
                .mapNotNull { part -> part.stringOrNull("text") }
                .joinToString("")
            else -> ""
        }
        if (text.isEmpty()) {
            throw invalidResponse("$provider returned an empty or malformed message.")
        }
        val usage = root["usage"] as? JsonObject
        val input = intField(usage?.get("prompt_tokens"))
        val output = intField(usage?.get("completion_tokens"))
        val reportedTotal = intField(usage?.get("total_tokens"))
        val total = if (reportedTotal > 0) reportedTotal else input + output
        return LocalAiChatResponse(
            text = text,
            provider = provider,
            model = root.stringOrNull("model") ?: requestModel,
            usage = AIUsageDto(input, output, total, 0),
            finishReason = choice.stringOrNull("finish_reason"),
        )
    }

    private fun parseAnthropicResponse(
        provider: String,
        requestModel: String,
        data: JsonElement,
    ): LocalAiChatResponse {
        val root = data as? JsonObject
            ?: throw invalidResponse("$provider returned no text.")
        val blocks = root["content"] as? JsonArray
        val text = blocks
            ?.filterIsInstance<JsonObject>()
            ?.filter { it.stringOrNull("type") == "text" }
            ?.mapNotNull { it.stringOrNull("text") }
            ?.joinToString("")
            .orEmpty()
        if (text.isEmpty()) throw invalidResponse("$provider returned no text.")
        val usage = root["usage"] as? JsonObject
        val input = intField(usage?.get("input_tokens"))
        val output = intField(usage?.get("output_tokens"))
        return LocalAiChatResponse(
            text = text,
            provider = provider,
            model = root.stringOrNull("model") ?: requestModel,
            usage = AIUsageDto(input, output, input + output, 0),
            finishReason = root.stringOrNull("stop_reason"),
        )
    }

    private fun parseGeminiResponse(
        provider: String,
        requestModel: String,
        data: JsonElement,
    ): LocalAiChatResponse {
        val root = data as? JsonObject
            ?: throw invalidResponse("$provider returned no candidates.")
        val candidate = (root["candidates"] as? JsonArray)?.firstOrNull() as? JsonObject
            ?: throw invalidResponse("$provider returned no candidates.")
        val parts = ((candidate["content"] as? JsonObject)?.get("parts") as? JsonArray)
        val text = parts
            ?.filterIsInstance<JsonObject>()
            ?.mapNotNull { it.stringOrNull("text") }
            ?.joinToString("")
            .orEmpty()
        if (text.isEmpty()) throw invalidResponse("$provider returned no text.")
        val usage = root["usageMetadata"] as? JsonObject
        val input = intField(usage?.get("promptTokenCount"))
        val output = intField(usage?.get("candidatesTokenCount"))
        val reportedTotal = intField(usage?.get("totalTokenCount"))
        val total = if (reportedTotal > 0) reportedTotal else input + output
        return LocalAiChatResponse(
            text = text,
            provider = provider,
            model = requestModel,
            usage = AIUsageDto(input, output, total, 0),
            finishReason = candidate.stringOrNull("finishReason"),
        )
    }

    private fun mockResponse(
        model: String,
        messages: List<LocalAiMessage>,
        responseSchema: JsonObject?,
    ): LocalAiChatResponse {
        val receipt = messages.any { it.images.isNotEmpty() } || looksLikeReceiptSchema(responseSchema)
        val text = if (receipt) {
            MOCK_RECEIPT_JSON
        } else {
            val lastUser = messages.lastOrNull { it.role == "user" }?.content ?: "ping"
            "(mock) ${lastUser.take(200)}"
        }
        val inputTokens = messages.sumOf { wordCount(it.content) + it.images.size }
        val outputTokens = wordCount(text)
        return LocalAiChatResponse(
            text = text,
            provider = "mock",
            model = model,
            usage = AIUsageDto(inputTokens, outputTokens, inputTokens + outputTokens, 0),
            finishReason = "stop",
        )
    }

    private fun looksLikeReceiptSchema(schema: JsonObject?): Boolean {
        val properties = schema?.get("properties") as? JsonObject ?: return false
        return properties.keys.containsAll(RECEIPT_SCHEMA_FIELDS)
    }

    private fun intField(element: JsonElement?): Int {
        val primitive = element as? JsonPrimitive ?: return 0
        if (primitive.isString) return 0
        val value = primitive.longOrNull
            ?: primitive.content.toDoubleOrNull()?.toLong()
            ?: return 0
        return value.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    }

    private fun JsonObject.stringOrNull(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun invalidResponse(message: String): LocalAiCallException =
        LocalAiCallException(LocalAiErrorKind.INVALID_RESPONSE, message)

    private fun urlEscape(value: String): String {
        val out = StringBuilder()
        for (byte in value.toByteArray(Charsets.UTF_8)) {
            val code = byte.toInt() and 0xFF
            val unreserved = code in 'A'.code..'Z'.code ||
                code in 'a'.code..'z'.code ||
                code in '0'.code..'9'.code ||
                code == '-'.code || code == '_'.code || code == '.'.code || code == '~'.code
            if (unreserved) {
                out.append(code.toChar())
            } else {
                out.append('%')
                out.append(HEX[code ushr 4])
                out.append(HEX[code and 0x0F])
            }
        }
        return out.toString()
    }

    private data class BuiltRequest(
        val url: String,
        val headers: List<Pair<String, String>>,
        val body: JsonObject,
    )

    companion object {
        const val CHAT_TIMEOUT_MILLIS = 120_000L
        const val DEFAULT_MAX_RETRIES = 2
        const val DEFAULT_RETRY_DELAY_MILLIS = 250L
        const val MOCK_RECEIPT_JSON =
            """{"merchant":"Mock Merchant","date":"2026-01-15","amount_minor":1250,"currency":"EUR"}"""
        private const val HEX = "0123456789ABCDEF"
        private val VALID_ROLES = setOf("system", "user", "assistant")
        private val IMAGE_MEDIA_TYPES = setOf("image/jpeg", "image/png", "image/webp")
        private val RECEIPT_SCHEMA_FIELDS = setOf("merchant", "date", "amount_minor", "currency")
    }
}

internal fun wordCount(text: String): Int =
    text.split(Regex("\\s+")).count { it.isNotEmpty() }
