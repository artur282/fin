package com.artur282.fin.data.local

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.artur282.fin.data.api.AIProviderCreateRequest
import com.artur282.fin.data.api.AIQuestionAttachment
import com.artur282.fin.data.api.AIQuestionHistoryMessage
import com.artur282.fin.data.api.AIQuestionRequest
import com.artur282.fin.data.api.AISummaryDto
import com.artur282.fin.data.api.AIUsageDto
import com.artur282.fin.data.api.AnomalyDto
import com.artur282.fin.data.api.AnomalyListDto
import com.artur282.fin.data.db.AccountEntity
import com.artur282.fin.data.db.BudgetEntity
import com.artur282.fin.data.db.CategoryEntity
import com.artur282.fin.data.db.FinDatabase
import com.artur282.fin.data.db.FxRateEntity
import com.artur282.fin.data.db.GoalEntity
import com.artur282.fin.data.db.LocalStore
import com.artur282.fin.data.db.SubscriptionEntity
import com.artur282.fin.data.db.TransactionEntity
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
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.util.Base64

/**
 * Local AI on Android: Room-backed provider metadata, fake key store, fake
 * HTTP engine (no network) and deterministic fallbacks. Never touches the
 * Android Keystore or EncryptedLocalAiKeyStore.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class LocalAiRepositoryTest {

    private lateinit var db: FinDatabase
    private lateinit var store: LocalStore
    private lateinit var keys: FakeLocalAiKeyStore
    private var tick = 0

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, FinDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        store = LocalStore(db)
        keys = FakeLocalAiKeyStore()
        tick = 0
    }

    @After
    fun tearDown() {
        db.close()
    }

    // --- providers ---------------------------------------------------------

    @Test
    fun providerStoreStatusAndListNeverExposeKeys() = runTest {
        val repo = repo(MockEngine { error("unexpected HTTP request") })

        assertEquals(com.artur282.fin.data.api.AIStatusDto(false, 0, true), repo.status())
        assertTrue(repo.providers().isEmpty())

        val created = repo.createProvider(
            AIProviderCreateRequest(
                provider = "openai",
                model = " gpt-4.1-mini ",
                apiKey = " sk-secret-value ",
                baseUrl = "https://api.example.com/v1/",
                enabled = true,
            ),
        )

        assertTrue(created.id.startsWith("local-"))
        assertEquals("openai", created.provider)
        assertEquals("gpt-4.1-mini", created.model)
        assertEquals("https://api.example.com/v1", created.baseUrl)
        assertTrue(created.enabled)
        assertNull(created.lastUsedAt)
        assertNull(created.lastError)
        assertNotNull(created.createdAt)
        assertFalse(created.toString().contains("sk-secret-value"))
        assertEquals(mapOf(created.id to "sk-secret-value"), keys.secrets)
        assertEquals(com.artur282.fin.data.api.AIStatusDto(true, 1, true), repo.status())

        val listed = repo.providers()
        assertEquals(listOf(created), listed)
        assertFalse(listed.toString().contains("sk-secret-value"))
        assertFalse(listed.first().toString().contains("sk-secret-value"))

        assertEquals("this provider is already configured", createFailure(repo, "openai", "other", "k"))
        assertEquals("API key is required for this provider.", createFailure(repo, "anthropic", "claude-sonnet-4-5", " "))
        assertEquals("Model is required.", createFailure(repo, "anthropic", " ", "k"))
        assertEquals(
            "Base URL must start with http:// or https://.",
            createFailure(repo, "anthropic", "m", "k", baseUrl = "ftp://x"),
        )
        assertEquals("Choose a supported AI provider.", createFailure(repo, "bogus", "m", "k"))

        val mock = repo.createProvider(AIProviderCreateRequest(provider = "mock", model = "mock-1"))
        assertTrue(keys.secrets.keys.none { it == mock.id })
        assertEquals(1, keys.secrets.size)
        assertEquals(com.artur282.fin.data.api.AIStatusDto(true, 2, true), repo.status())
        assertEquals(listOf(created.id, mock.id), repo.providers().map { it.id })
    }

    @Test
    fun disabledProvidersDoNotCountAndDeleteRemovesTheKey() = runTest {
        val repo = repo(MockEngine { error("unexpected HTTP request") })
        val openai = repo.createProvider(
            AIProviderCreateRequest("openai", "gpt-4.1-mini", apiKey = "sk-secret"),
        )
        val mock = repo.createProvider(AIProviderCreateRequest("mock", "mock-1"))

        val row = store.localAiProvider(openai.id)!!
        store.putLocalAiProvider(row.copy(enabled = false))
        assertEquals(com.artur282.fin.data.api.AIStatusDto(true, 1, true), repo.status())

        repo.deleteProvider(openai.id)
        assertEquals(listOf(openai.id), keys.deleted)
        assertFalse(keys.secrets.containsKey(openai.id))
        assertNull(store.localAiProvider(openai.id))
        assertEquals(listOf(mock.id), repo.providers().map { it.id })

        val missing = runCatching { repo.deleteProvider("missing") }.exceptionOrNull()
        assertTrue(missing is IllegalArgumentException)
        assertEquals("AI provider not found", missing?.message)

        // A key store failure deleting the secret must not keep the provider row.
        val anthropic = repo.createProvider(
            AIProviderCreateRequest("anthropic", "claude-sonnet-4-5", apiKey = "sk-ant"),
        )
        keys.deleteFailure = IllegalStateException("key store unavailable")
        repo.deleteProvider(anthropic.id)
        assertNull(store.localAiProvider(anthropic.id))
        assertTrue(keys.secrets.containsKey(anthropic.id))

        // Mock provider never had a key; deleting it does not call the key store.
        val deletedBeforeMock = keys.deleted.toList()
        repo.deleteProvider(mock.id)
        assertEquals(deletedBeforeMock, keys.deleted)
    }

    @Test
    fun keyStoreSaveFailureLeavesNoProviderRow() = runTest {
        val repo = repo(MockEngine { error("unexpected HTTP request") })
        keys.saveFailure = IllegalStateException(
            "The AI key store is unavailable; AI provider keys cannot be saved or read.",
        )

        val failure = runCatching {
            repo.createProvider(AIProviderCreateRequest("openai", "gpt-4.1-mini", apiKey = "sk-secret"))
        }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertTrue(failure!!.message!!.contains("key store is unavailable"))
        assertTrue(repo.providers().isEmpty())
        assertTrue(keys.secrets.isEmpty())
    }

    @Test
    fun testProviderMockAndOpenAiProbeRequest() = runTest {
        var calls = 0
        var capturedBody = ""
        var capturedUrl = ""
        var capturedAuth: String? = null
        val engine = MockEngine { request ->
            calls += 1
            capturedUrl = request.url.toString()
            capturedAuth = request.headers[HttpHeaders.Authorization]
            capturedBody = (request.body as TextContent).text
            respondJson(
                openAiResponse(
                    content = "pong",
                    prompt = 1,
                    completion = 1,
                    total = 2,
                ),
            )
        }
        val repo = repo(engine)
        val mock = repo.createProvider(AIProviderCreateRequest("mock", "mock-1"))
        val mockResult = repo.testProvider(mock.id)
        assertEquals(
            com.artur282.fin.data.api.AIProviderTestDto(
                provider = "mock",
                ok = true,
                message = "mock provider always available",
            ),
            mockResult,
        )
        assertEquals(0, calls)

        val openai = repo.createProvider(
            AIProviderCreateRequest("openai", "gpt-4.1-mini", apiKey = "sk-secret"),
        )
        val result = repo.testProvider(openai.id)
        assertEquals("openai", result.provider)
        assertTrue(result.ok)
        assertEquals("gpt-4.1-mini responded", result.message)
        assertEquals("https://api.openai.com/v1/chat/completions", capturedUrl)
        assertEquals("Bearer sk-secret", capturedAuth)
        val body = Json.parseToJsonElement(capturedBody).jsonObject
        assertEquals("gpt-4.1-mini", body.str("model"))
        assertEquals(1, body["max_tokens"]!!.jsonPrimitive.int)
        assertEquals(0.0, body["temperature"]!!.jsonPrimitive.content.toDouble(), 0.0001)
        val messages = body.arr("messages")
        assertEquals(1, messages.size)
        assertEquals("user", messages[0].jsonObject.str("role"))
        assertEquals("ping", messages[0].jsonObject.str("content"))
        val stored = store.localAiProvider(openai.id)!!
        assertNull(stored.lastError)
        assertNull(stored.lastUsedAt)
    }

    @Test
    fun testProviderTreatsTextless2xxAsReasoningModelSuccess() = runTest {
        val repo = repo(
            MockEngine {
                respondJson("""{"choices":[{"message":{"content":""},"finish_reason":"length"}]}""")
            },
        )
        val provider = repo.createProvider(
            AIProviderCreateRequest("openai", "gpt-4.1-mini", apiKey = "sk-secret"),
        )

        val result = repo.testProvider(provider.id)

        assertTrue(result.ok)
        assertEquals("gpt-4.1-mini responded", result.message)
    }

    @Test
    fun testProviderFailuresUseSafeMessagesAndRecordLastError() = runTest {
        var status = HttpStatusCode.Unauthorized
        var body = "Incorrect API key provided: sk-secret-value"
        var calls = 0
        val engine = MockEngine {
            calls += 1
            respond(
                content = body,
                status = status,
                headers = headersOf(HttpHeaders.ContentType, "application/json"),
            )
        }
        val repo = repo(engine)
        val provider = repo.createProvider(
            AIProviderCreateRequest("openai", "gpt-4.1-mini", apiKey = "sk-secret-value"),
        )

        suspend fun check(expected: String) {
            val result = repo.testProvider(provider.id)
            assertEquals("openai", result.provider)
            assertFalse(result.ok)
            assertEquals(expected, result.message)
            assertFalse(result.toString().contains("sk-secret-value"))
            assertFalse(result.toString().contains("Incorrect API key"))
            assertEquals(expected, store.localAiProvider(provider.id)?.lastError)
            assertEquals(expected, repo.providers().first().lastError)
        }

        check("openai rejected the API key")

        status = HttpStatusCode.TooManyRequests
        body = "rate limit body with sk-secret-value"
        check("openai rate limit reached")

        status = HttpStatusCode.ServiceUnavailable
        body = "unavailable body with sk-secret-value"
        check("openai is unavailable")

        status = HttpStatusCode.BadRequest
        body = "bad request body with sk-secret-value"
        check("openai rejected the request (HTTP 400)")

        val callsBeforeMissingKey = calls
        keys.secrets.remove(provider.id)
        check("This AI provider has no API key stored on this device.")
        assertEquals(callsBeforeMissingKey, calls)

        val missing = runCatching { repo.testProvider("nope") }.exceptionOrNull()
        assertTrue(missing is IllegalArgumentException)
        assertEquals("AI provider not found", missing?.message)
    }

    // --- ask ---------------------------------------------------------------

    @Test
    fun mockAskUsesLocalLedgerWithoutHttp() = runTest {
        seedAskLedger()
        val repo = repo(MockEngine { error("mock provider must not open a socket") })
        val provider = repo.createProvider(AIProviderCreateRequest("mock", "mock-1"))

        val answer = repo.ask(AIQuestionRequest(question = "How much did I spend?"))

        assertEquals("(mock) How much did I spend?", answer.answer)
        assertFalse(answer.insufficientData)
        assertEquals(listOf("t1"), answer.citations.transactionIds)
        assertEquals(listOf("month.net"), answer.citations.aggregateIds)
        assertEquals(listOf("t1"), answer.citedTransactions.map { it.id })
        assertEquals(-1200L, answer.citedTransactions.single().amountMinor)
        assertEquals("EUR", answer.citedTransactions.single().currency)
        assertEquals("mock", answer.provider)
        assertEquals("mock-1", answer.model)
        assertEquals(5, answer.usage.inputTokens)
        assertEquals(6, answer.usage.outputTokens)
        assertEquals(11, answer.usage.totalTokens)
        assertEquals(0L, answer.usage.estimatedCostMicros)
        assertEquals(
            "3 accounts, month 2026-12, 1 budget, 1 subscription, 3 recent transactions.",
            answer.contextSummary,
        )
        assertTrue(answer.toolsUsed.isEmpty())
        assertTrue(answer.proposedActions.isEmpty())
        assertNotNull(store.localAiProvider(provider.id)?.lastUsedAt)
        assertNull(store.localAiProvider(provider.id)?.lastError)

        val emptyQuestion = runCatching {
            repo.ask(AIQuestionRequest(question = "  "))
        }.exceptionOrNull()
        assertTrue(emptyQuestion is IllegalArgumentException)
        assertEquals("Enter a question or attach a receipt.", emptyQuestion?.message)

        val attachmentQuestion = repo.ask(
            AIQuestionRequest(
                question = "",
                attachments = listOf(
                    AIQuestionAttachment("receipt.png", "image/png", "AAAA"),
                ),
            ),
        )
        assertEquals("(mock) Register or analyze this attachment.", attachmentQuestion.answer)
    }

    @Test
    fun mockAskWithoutTransactionsStillCitesMonthAggregate() = runTest {
        val repo = repo(MockEngine { error("unexpected HTTP request") })
        repo.createProvider(AIProviderCreateRequest("mock", "mock-1"))

        val answer = repo.ask(AIQuestionRequest(question = "Anything?"))

        assertTrue(answer.citations.transactionIds.isEmpty())
        assertEquals(listOf("month.net"), answer.citations.aggregateIds)
        assertTrue(answer.citedTransactions.isEmpty())
        assertFalse(answer.insufficientData)
        assertEquals(
            "0 accounts, month 2026-12, 0 budgets, 0 subscriptions, 0 recent transactions.",
            answer.contextSummary,
        )
    }

    @Test
    fun askWithFakeHttpValidatesCitationsDraftsImagesAndHistory() = runTest {
        seedAskLedger()
        val repo0 = repo(MockEngine { error("unused") })
        repo0.createProvider(
            AIProviderCreateRequest("openai", "gpt-4.1-mini", apiKey = "sk-secret-key"),
        )

        var capturedUrl = ""
        var capturedAuth: String? = null
        var capturedBody = JsonObject(emptyMap())
        val askPayload = askJson(
            answer = "Preparé tres borradores.",
            transactionIds = listOf("t1", "missing-tx", "t1"),
            aggregateIds = listOf("month.net", "fake.aggregate"),
            actions = listOf(
                action(
                    kind = "create_transaction",
                    direction = "expense",
                    amountMinor = JsonPrimitive(1200L),
                    currency = JsonPrimitive("eur"),
                    accountId = "a1",
                    date = "2026-12-24",
                    counterparty = "Bodega",
                    description = "Compra semanal",
                    categoryId = "c1",
                    notes = "from receipt",
                ),
                action(
                    kind = "create_transaction",
                    direction = "income",
                    amountMinor = JsonPrimitive(500L),
                    accountId = null,
                    date = "2026-12-25",
                    counterparty = "Refund",
                    categoryId = "c2",
                ),
                action(
                    kind = "create_subscription",
                    direction = "income",
                    amountMinor = JsonPrimitive(50000L),
                    date = "2027-01-01",
                    name = "Sueldo",
                    recurrence = "monthly",
                ),
                action(
                    kind = "create_planned_event",
                    direction = "expense",
                    amountMinor = JsonPrimitive(1000L),
                    accountId = "a1",
                    date = "2027-01-01",
                    name = "Rent",
                    recurrence = "monthly",
                ),
            ),
        )
        val engine = MockEngine { request ->
            capturedUrl = request.url.toString()
            capturedAuth = request.headers[HttpHeaders.Authorization]
            capturedBody = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
            respondJson(
                openAiResponse(
                    content = askPayload,
                    model = "gpt-4.1-mini-2026",
                    prompt = 12,
                    completion = 34,
                    total = 46,
                ),
            )
        }
        val repo = repo(engine)

        val answer = repo.ask(
            AIQuestionRequest(
                question = "Registrá el gasto de Bodega",
                history = listOf(
                    AIQuestionHistoryMessage("user", "Hola"),
                    AIQuestionHistoryMessage("assistant", "Hola, ¿qué necesitás?"),
                ),
                attachments = listOf(
                    AIQuestionAttachment("receipt.png", "image/png", "AAAA"),
                ),
            ),
        )

        assertEquals("Preparé tres borradores.", answer.answer)
        assertFalse(answer.insufficientData)
        assertEquals(listOf("t1"), answer.citations.transactionIds)
        assertEquals(listOf("month.net"), answer.citations.aggregateIds)
        assertEquals(listOf("t1"), answer.citedTransactions.map { it.id })
        assertEquals("openai", answer.provider)
        assertEquals("gpt-4.1-mini-2026", answer.model)
        assertEquals(AIUsageDto(12, 34, 46, 0), answer.usage)
        assertEquals(
            "3 accounts, month 2026-12, 1 budget, 1 subscription, 3 recent transactions. " +
                "3 drafts proposed.",
            answer.contextSummary,
        )
        assertTrue(answer.toolsUsed.isEmpty())

        val actions = answer.proposedActions
        assertEquals(3, actions.size)

        val transaction = actions[0]
        assertEquals("create_transaction", transaction.kind)
        assertEquals("expense", transaction.direction)
        assertEquals(-1200L, transaction.amountMinor)
        assertEquals("-12.00 EUR", transaction.amountFormatted)
        assertEquals("EUR", transaction.currency)
        assertEquals("a1", transaction.accountId)
        assertEquals("Cash", transaction.accountName)
        assertEquals("2026-12-24", transaction.date)
        assertEquals("Bodega", transaction.counterparty)
        assertEquals("Compra semanal", transaction.description)
        assertEquals("c1", transaction.categoryId)
        assertEquals("Food", transaction.categoryName)
        assertNull(transaction.name)
        assertEquals("none", transaction.recurrence)
        assertEquals("from receipt", transaction.notes)
        assertEquals(listOf("t1"), transaction.duplicateTransactions.map { it.id })

        val fallback = actions[1]
        assertEquals("create_transaction", fallback.kind)
        assertEquals("income", fallback.direction)
        assertEquals(500L, fallback.amountMinor)
        assertEquals("5.00 EUR", fallback.amountFormatted)
        assertEquals("a1", fallback.accountId)
        assertEquals("Cash", fallback.accountName)
        assertEquals("c2", fallback.categoryId)
        assertEquals("Salary", fallback.categoryName)
        assertTrue(fallback.duplicateTransactions.isEmpty())

        val subscription = actions[2]
        assertEquals("create_subscription", subscription.kind)
        assertEquals("income", subscription.direction)
        assertEquals(50000L, subscription.amountMinor)
        assertEquals("500.00 EUR", subscription.amountFormatted)
        assertNull(subscription.accountId)
        assertNull(subscription.categoryId)
        assertEquals("Sueldo", subscription.name)
        assertEquals("monthly", subscription.recurrence)
        assertEquals("2027-01-01", subscription.date)
        assertTrue(subscription.duplicateTransactions.isEmpty())

        assertEquals("https://api.openai.com/v1/chat/completions", capturedUrl)
        assertEquals("Bearer sk-secret-key", capturedAuth)
        assertEquals("gpt-4.1-mini", capturedBody.str("model"))
        assertEquals(3000, capturedBody["max_tokens"]!!.jsonPrimitive.int)
        assertEquals(0.2, capturedBody["temperature"]!!.jsonPrimitive.content.toDouble(), 0.0001)
        val schema = capturedBody.obj("response_format").obj("json_schema").obj("schema")
        assertEquals("object", schema.str("type"))
        val actionProps = schema.obj("properties").obj("proposed_actions").obj("items").obj("properties")
        val kinds = actionProps.obj("kind").arr("enum").map { it.jsonPrimitive.content }
        assertEquals(
            listOf(
                "create_transaction",
                "create_planned_event",
                "create_subscription",
                "create_goal",
                "create_budget",
                "create_account",
                "create_category",
            ),
            kinds,
        )

        val messages = capturedBody.arr("messages")
        assertEquals(4, messages.size) // system + 2 history + user
    }

    // The request-shape assertions for Ask live in a separate test so the
    // drafts test above stays readable.
    @Test
    fun askIncludesTextAndMarkdownAttachmentFacts() = runTest {
        seedAskLedger()
        val repo0 = repo(MockEngine { error("unused") })
        repo0.createProvider(
            AIProviderCreateRequest("openai", "gpt-4.1-mini", apiKey = "sk-secret-key"),
        )
        var capturedBody = JsonObject(emptyMap())
        val engine = MockEngine { request ->
            capturedBody = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
            respondJson(
                openAiResponse(
                    content = askJson(
                        answer = "Leí los archivos.",
                        aggregateIds = listOf("month.net"),
                    ),
                ),
            )
        }
        val repo = repo(engine)
        val markdown = "# Plan\n\n- Ahorro 20%\n"
        val notes = "Transferencia de María"
        repo.ask(
            AIQuestionRequest(
                question = "Resumí los archivos",
                attachments = listOf(
                    AIQuestionAttachment(
                        "plan.md",
                        "text/markdown",
                        Base64.getEncoder().encodeToString(markdown.toByteArray()),
                    ),
                    AIQuestionAttachment(
                        "notas.txt",
                        "text/plain",
                        Base64.getEncoder().encodeToString(notes.toByteArray()),
                    ),
                ),
            ),
        )
        val user = capturedBody.arr("messages").last().jsonObject
        val envelope = Json.parseToJsonElement(user.str("content")).jsonObject
        val facts = envelope.obj("data").arr("attachments")
        assertEquals(2, facts.size)
        assertEquals("plan.md", facts[0].jsonObject.str("filename"))
        assertEquals("markdown", facts[0].jsonObject.str("kind"))
        assertEquals(markdown.trim(), facts[0].jsonObject.str("text"))
        assertEquals("notas.txt", facts[1].jsonObject.str("filename"))
        assertEquals("text", facts[1].jsonObject.str("kind"))
        assertEquals(notes, facts[1].jsonObject.str("text"))
        assertEquals("Resumí los archivos", envelope.str("question"))
    }

    @Test
    fun askRequestIncludesSystemHistoryContextAndImage() = runTest {
        seedAskLedger()
        val repo0 = repo(MockEngine { error("unused") })
        repo0.createProvider(
            AIProviderCreateRequest("openai", "gpt-4.1-mini", apiKey = "sk-secret-key"),
        )
        var capturedBody = JsonObject(emptyMap())
        val engine = MockEngine { request ->
            capturedBody = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
            respondJson(
                openAiResponse(
                    content = askJson(
                        answer = "Hi",
                        aggregateIds = listOf("month.net"),
                    ),
                ),
            )
        }
        val repo = repo(engine)

        repo.ask(
            AIQuestionRequest(
                question = "Registrá el gasto de Bodega",
                history = listOf(
                    AIQuestionHistoryMessage("user", "Hola"),
                    AIQuestionHistoryMessage("assistant", "Hola, ¿qué necesitás?"),
                ),
                attachments = listOf(
                    AIQuestionAttachment("receipt.png", "image/png", "AAAA"),
                ),
            ),
        )

        val messages = capturedBody.arr("messages")
        assertEquals(4, messages.size)
        assertEquals("system", messages[0].jsonObject.str("role"))
        assertTrue(messages[0].jsonObject.str("content").contains("create_planned_event"))
        assertEquals("user", messages[1].jsonObject.str("role"))
        assertEquals("Hola", messages[1].jsonObject.str("content"))
        assertEquals("assistant", messages[2].jsonObject.str("role"))
        assertEquals("Hola, ¿qué necesitás?", messages[2].jsonObject.str("content"))
        val user = messages[3].jsonObject
        assertEquals("user", user.str("role"))
        val content = user.arr("content")
        assertEquals("text", content[0].jsonObject.str("type"))
        assertEquals("image_url", content[1].jsonObject.str("type"))
        assertEquals(
            "data:image/png;base64,AAAA",
            content[1].jsonObject.obj("image_url").str("url"),
        )

        val envelope = Json.parseToJsonElement(content[0].jsonObject.str("text")).jsonObject
        assertEquals("Registrá el gasto de Bodega", envelope.str("question"))
        val data = envelope.obj("data")
        assertEquals("2026-12-29", data.str("as_of"))
        assertEquals("EUR", data.str("currency"))
        assertEquals(3, data.arr("accounts").size)
        val archived = data.arr("accounts").first { it.jsonObject.str("account_id") == "a2" }
        assertTrue(archived.jsonObject["archived"]!!.jsonPrimitive.content.toBoolean())
        assertEquals(2, data.arr("categories").size)
        val month = data.obj("month")
        assertEquals("2026-12", month.str("month"))
        assertEquals(50000L, month["income_minor"]!!.jsonPrimitive.content.toLong())
        assertEquals(1200L, month["expenses_minor"]!!.jsonPrimitive.content.toLong())
        assertEquals(48800L, month["net_minor"]!!.jsonPrimitive.content.toLong())
        assertEquals("12.00 EUR", month.str("expenses_formatted"))
        assertEquals("488.00 EUR", month.str("net_formatted"))
        assertEquals(1, data.arr("budgets").size)
        val budget = data.arr("budgets")[0].jsonObject
        assertEquals("b1", budget.str("budget_id"))
        assertEquals("Food", budget.str("category_name"))
        assertEquals(1, data.arr("subscriptions").size)
        assertEquals(1, data.arr("goals").size)
        assertEquals(1, data.arr("fx_rates").size)
        val transactions = data.arr("transactions")
        assertEquals(3, transactions.size)
        assertEquals("t1", transactions[0].jsonObject.str("transaction_id"))
        assertEquals("t2", transactions[1].jsonObject.str("transaction_id"))
        val aggregates = data.obj("aggregates")
        assertEquals(48800L, aggregates.obj("month.net")["amount_minor"]!!.jsonPrimitive.content.toLong())
        assertEquals(
            48800L,
            aggregates.obj("account.a1.balance")["amount_minor"]!!.jsonPrimitive.content.toLong(),
        )
        assertEquals(
            "Income this month",
            aggregates.obj("month.income").str("label"),
        )
    }

    @Test
    fun askBuildsGoalsBudgetsAndPlannedEventDrafts() = runTest {
        seedAskLedger()
        val repo0 = repo(MockEngine { error("unused") })
        repo0.createProvider(AIProviderCreateRequest("openai", "gpt-4.1-mini", apiKey = "sk-key"))
        val engine = MockEngine {
            respondJson(
                openAiResponse(
                    content = askJson(
                        answer = " ",
                        actions = listOf(
                            action(
                                kind = "create_goal",
                                direction = "expense",
                                amountMinor = JsonPrimitive(120000L),
                                accountId = "a1",
                                date = "2027-06-01",
                                name = "Viaje",
                                description = "Summer trip",
                            ),
                            action(
                                kind = "create_budget",
                                direction = "income",
                                amountMinor = JsonPrimitive(60000L),
                                date = null,
                                categoryId = "c1",
                                name = "Food budget",
                                period = "month",
                            ),
                            action(
                                kind = "create_planned_event",
                                direction = "expense",
                                amountMinor = JsonPrimitive(80000L),
                                accountId = "a1",
                                date = "2027-01-01",
                                counterparty = "Landlord",
                                name = "Alquiler",
                                recurrence = "monthly",
                                notes = "Rent",
                            ),
                        ),
                    ),
                ),
            )
        }
        val repo = repo(engine)

        val answer = repo.ask(AIQuestionRequest(question = "Prepare these drafts"))

        assertFalse(answer.insufficientData)
        assertEquals("Review the draft and confirm to register it.", answer.answer)
        assertEquals(3, answer.proposedActions.size)

        val goal = answer.proposedActions[0]
        assertEquals("create_goal", goal.kind)
        assertEquals("expense", goal.direction)
        assertEquals(120000L, goal.amountMinor)
        assertEquals("1,200.00 EUR", goal.amountFormatted)
        assertEquals("EUR", goal.currency)
        assertEquals("a1", goal.accountId)
        assertEquals("Cash", goal.accountName)
        assertEquals("2027-06-01", goal.date)
        assertEquals("Viaje", goal.name)
        assertNull(goal.counterparty)
        assertEquals("Summer trip", goal.description)
        assertNull(goal.categoryId)
        assertEquals("none", goal.recurrence)
        assertTrue(goal.duplicateTransactions.isEmpty())

        val budget = answer.proposedActions[1]
        assertEquals("create_budget", budget.kind)
        assertEquals("expense", budget.direction)
        assertEquals(60000L, budget.amountMinor)
        assertEquals("600.00 EUR", budget.amountFormatted)
        assertNull(budget.accountId)
        assertNull(budget.date)
        assertEquals("c1", budget.categoryId)
        assertEquals("Food", budget.categoryName)
        assertEquals("Food budget", budget.name)
        assertEquals("none", budget.recurrence)

        val event = answer.proposedActions[2]
        assertEquals("create_planned_event", event.kind)
        assertEquals("expense", event.direction)
        assertEquals(-80000L, event.amountMinor)
        assertEquals("-800.00 EUR", event.amountFormatted)
        assertEquals("a1", event.accountId)
        assertEquals("Cash", event.accountName)
        assertEquals("2027-01-01", event.date)
        assertEquals("Alquiler", event.name)
        assertEquals("Landlord", event.counterparty)
        assertEquals("monthly", event.recurrence)
        assertEquals("Rent", event.notes)
        assertTrue(event.duplicateTransactions.isEmpty())
    }

    @Test
    fun askDropsInvalidDraftsAndValidatesAccountsAndCategories() = runTest {
        seedAskLedger()
        val repo0 = repo(MockEngine { error("unused") })
        repo0.createProvider(AIProviderCreateRequest("openai", "gpt-4.1-mini", apiKey = "sk-key"))
        val engine = MockEngine {
            respondJson(
                openAiResponse(
                    content = askJson(
                        answer = "Some drafts",
                        actions = listOf(
                            action(kind = "unknown_kind", name = "x"),
                            action(kind = "create_transaction", direction = "transfer", name = "x"),
                            action(
                                kind = "create_transaction",
                                amountMinor = JsonPrimitive(0L),
                                name = "zero",
                            ),
                            action(
                                kind = "create_transaction",
                                amountMinor = JsonPrimitive(-100L),
                                name = "negative",
                            ),
                            action(
                                kind = "create_transaction",
                                amountMinor = JsonPrimitive("1200"),
                                name = "string-amount",
                            ),
                            action(
                                kind = "create_transaction",
                                currency = JsonPrimitive("EU"),
                                name = "bad-currency",
                            ),
                            action(
                                kind = "create_transaction",
                                date = "2026-02-30",
                                name = "bad-date",
                            ),
                            action(
                                kind = "create_transaction",
                                currency = JsonPrimitive("JPY"),
                                accountId = null,
                                name = "no-jpy-account",
                            ),
                            action(
                                kind = "create_budget",
                                amountMinor = JsonPrimitive(40000L),
                                date = null,
                                categoryId = "c2",
                                name = "Budget with income category",
                            ),
                            action(
                                kind = "create_goal",
                                amountMinor = JsonPrimitive(50000L),
                                accountId = "a3",
                                date = "2027-01-01",
                                name = "USD-account goal",
                            ),
                            action(
                                kind = "create_subscription",
                                amountMinor = JsonPrimitive(900L),
                                date = null,
                                name = "No date",
                            ),
                            action(
                                kind = "create_planned_event",
                                amountMinor = JsonPrimitive(5000L),
                                date = "2027-02-01",
                                name = "Daily event",
                                recurrence = "daily",
                            ),
                            action(
                                kind = "create_subscription",
                                direction = "expense",
                                amountMinor = JsonPrimitive(900L),
                                currency = JsonPrimitive("eur"),
                                date = "2027-01-05",
                                counterparty = "Gym",
                                recurrence = "biweekly",
                            ),
                        ),
                    ),
                ),
            )
        }
        val repo = repo(engine)

        val answer = repo.ask(AIQuestionRequest(question = "Create drafts"))

        assertEquals(3, answer.proposedActions.size)

        val budget = answer.proposedActions[0]
        assertEquals("create_budget", budget.kind)
        assertEquals(40000L, budget.amountMinor)
        assertNull(budget.categoryId)
        assertNull(budget.categoryName)
        assertEquals("Budget with income category", budget.name)

        val goal = answer.proposedActions[1]
        assertEquals("create_goal", goal.kind)
        assertEquals(50000L, goal.amountMinor)
        assertNull(goal.accountId)
        assertNull(goal.accountName)

        val subscription = answer.proposedActions[2]
        assertEquals("create_subscription", subscription.kind)
        assertEquals("expense", subscription.direction)
        assertEquals(-900L, subscription.amountMinor)
        assertEquals("-9.00 EUR", subscription.amountFormatted)
        assertEquals("EUR", subscription.currency)
        assertEquals("Gym", subscription.name)
        assertEquals("monthly", subscription.recurrence)
        assertEquals("2027-01-05", subscription.date)
        assertTrue(answer.contextSummary.endsWith("3 drafts proposed."))
    }

    @Test
    fun transactionDraftFallsBackToTheOnlyMatchingAccountAndFiltersCategoryKind() = runTest {
        seedAskLedger()
        val repo0 = repo(MockEngine { error("unused") })
        repo0.createProvider(AIProviderCreateRequest("openai", "gpt-4.1-mini", apiKey = "sk-key"))
        val engine = MockEngine {
            respondJson(
                openAiResponse(
                    content = askJson(
                        answer = "Draft",
                        actions = listOf(
                            action(
                                kind = "create_transaction",
                                direction = "expense",
                                amountMinor = JsonPrimitive(700L),
                                currency = JsonPrimitive("EUR"),
                                accountId = "a2", // USD account: mismatched currency
                                date = "2026-12-26",
                                counterparty = "Cafe",
                                categoryId = "c2", // income category for an expense
                            ),
                        ),
                    ),
                ),
            )
        }
        val repo = repo(engine)

        val answer = repo.ask(AIQuestionRequest(question = "Draft"))

        val draft = answer.proposedActions.single()
        assertEquals("a1", draft.accountId)
        assertEquals("Cash", draft.accountName)
        assertNull(draft.categoryId)
        assertNull(draft.categoryName)
        assertEquals(-700L, draft.amountMinor)
        assertEquals("-7.00 EUR", draft.amountFormatted)
    }

    @Test
    fun askProposesCreateAccountAndCategoryDraftsForNewCurrencies() = runTest {
        seedAskLedger()
        store.putPlannedEvent(
            com.artur282.fin.data.db.PlannedEventEntity(
                id = "pe-1",
                name = "Rent",
                date = "2027-01-01",
                direction = "expense",
                amountMinor = 90000L,
                currency = "EUR",
                recurrence = "monthly",
            ),
        )
        val repo0 = repo(MockEngine { error("unused") })
        repo0.createProvider(AIProviderCreateRequest("openai", "gpt-4.1-mini", apiKey = "sk-key"))
        var capturedBody = JsonObject(emptyMap())
        val engine = MockEngine { request ->
            capturedBody = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
            respondJson(
                openAiResponse(
                    content = askJson(
                        answer = "Preparé la cuenta en USDC y la categoría.",
                        actions = listOf(
                            action(
                                kind = "create_account",
                                direction = "income",
                                amountMinor = JsonPrimitive(150000L),
                                currency = JsonPrimitive("usdc"),
                                name = "Ahorro USDC",
                                accountType = "savings",
                            ),
                            action(
                                kind = "create_account",
                                direction = "income",
                                amountMinor = JsonPrimitive(0L),
                                currency = JsonPrimitive("BTC"),
                                name = "Cartera BTC",
                            ),
                            action(
                                kind = "create_category",
                                direction = "expense",
                                amountMinor = JsonPrimitive(0L),
                                currency = JsonPrimitive("USDC"),
                                name = "Cripto",
                                bucket = "savings",
                            ),
                        ),
                    ),
                ),
            )
        }
        val repo = repo(engine)

        val answer = repo.ask(AIQuestionRequest(question = "Registrá mi ahorro en USDC"))

        val actions = answer.proposedActions
        assertEquals(3, actions.size)
        val usdc = actions[0]
        assertEquals("create_account", usdc.kind)
        assertEquals("income", usdc.direction)
        assertEquals(150000L, usdc.amountMinor)
        assertEquals("1,500.00 USDC", usdc.amountFormatted)
        assertEquals("USDC", usdc.currency)
        assertEquals("Ahorro USDC", usdc.name)
        assertEquals("savings", usdc.accountType)

        val btc = actions[1]
        assertEquals("create_account", btc.kind)
        assertEquals(0L, btc.amountMinor)
        assertEquals("0.00 BTC", btc.amountFormatted)
        assertEquals("other", btc.accountType)

        val category = actions[2]
        assertEquals("create_category", category.kind)
        assertEquals("expense", category.direction)
        assertEquals(0L, category.amountMinor)
        assertEquals("Cripto", category.name)
        assertEquals("savings", category.bucket)

        val data = capturedBody.arr("messages").last().jsonObject.str("content")
        val payload = Json.parseToJsonElement(data).jsonObject.obj("data")
        val planned = payload.arr("planned_events").single().jsonObject
        assertEquals("Rent", planned.str("name"))
        assertEquals("900.00 EUR", planned.str("amount_formatted"))
        assertTrue(payload.containsKey("investments"))
        assertTrue(payload.containsKey("reminders"))
        assertEquals(50, payload.obj("planning")["needs_pct"]!!.jsonPrimitive.int)
    }

    @Test
    fun askErrorsAreSafeAndFencedJsonIsAccepted() = runTest {
        seedAskLedger()
        val repo0 = repo(MockEngine { error("unused") })
        val provider = repo0.createProvider(
            AIProviderCreateRequest("openai", "gpt-4.1-mini", apiKey = "sk-secret-key"),
        )

        var content = "irrelevant"
        var status = HttpStatusCode.OK
        val engine = MockEngine {
            respond(
                content = if (status == HttpStatusCode.OK) {
                    openAiResponse(content = content, prompt = 1, completion = 1)
                } else {
                    "body with sk-secret-key"
                },
                status = status,
                headers = headersOf(HttpHeaders.ContentType, "application/json"),
            )
        }
        val repo = repo(engine)

        status = HttpStatusCode.Unauthorized
        val unauthorized = runCatching {
            repo.ask(AIQuestionRequest(question = "Hi"))
        }.exceptionOrNull()
        assertTrue(unauthorized is IllegalArgumentException)
        assertEquals("openai rejected the API key", unauthorized?.message)
        assertFalse(unauthorized!!.message!!.contains("sk-secret"))
        assertEquals("openai rejected the API key", store.localAiProvider(provider.id)?.lastError)

        status = HttpStatusCode.OK
        content = "not json"
        val invalid = runCatching { repo.ask(AIQuestionRequest(question = "Hi")) }.exceptionOrNull()
        assertEquals("The AI provider returned an invalid answer.", invalid?.message)
        assertEquals("The AI provider returned an invalid answer.", store.localAiProvider(provider.id)?.lastError)

        val fencedEngine = MockEngine {
            respondJson(
                openAiResponse(
                    content = "```json\n" + askJson(
                        answer = "No data",
                        transactionIds = emptyList(),
                        aggregateIds = emptyList(),
                    ) + "\n```",
                    prompt = 2,
                    completion = 3,
                ),
            )
        }
        val fencedRepo = repo(fencedEngine)
        val fenced = fencedRepo.ask(AIQuestionRequest(question = "Why?"))
        assertTrue(fenced.insufficientData)
        assertEquals("I don't have enough data in your records to answer that.", fenced.answer)
        assertNull(store.localAiProvider(provider.id)?.lastError)
        assertNotNull(store.localAiProvider(provider.id)?.lastUsedAt)

        val lengthEngine = MockEngine {
            val base = buildJsonObject {
                put("model", "gpt-4.1-mini")
                putJsonArray("choices") {
                    add(buildJsonObject {
                        putJsonObject("message") {
                            put("role", "assistant")
                            put("content", askJson(answer = ""))
                        }
                        put("finish_reason", "length")
                    })
                }
            }
            respondJson(base.toString())
        }
        val lengthRepo = repo(lengthEngine)
        val lengthFailure = runCatching {
            lengthRepo.ask(AIQuestionRequest(question = "Hi"))
        }.exceptionOrNull()
        assertEquals(
            "The AI provider ran out of output tokens before answering.",
            lengthFailure?.message,
        )
    }

    // --- OCR ---------------------------------------------------------------

    @Test
    fun ocrMockParsesReceiptSuggestsCategoryAndFindsDuplicates() = runTest {
        seedAccount("a1", "Cash", "EUR")
        seedCategory("c1", "Groceries", "expense")
        seedCategory("c3", "Dining", "expense")
        val repo = repo(MockEngine { error("mock provider must not open a socket") })
        val provider = repo.createProvider(AIProviderCreateRequest("mock", "mock-1"))

        val first = repo.ocr(pngBase64())

        assertEquals("Mock Merchant", first.merchant)
        assertEquals("2026-01-15", first.date)
        assertEquals(1250L, first.amountMinor)
        assertEquals("EUR", first.currency)
        assertEquals("expense", first.direction)
        assertEquals("mock", first.provider)
        assertEquals("mock-1", first.model)
        assertNotNull(first.usage)
        assertEquals(0L, first.usage.estimatedCostMicros)
        assertNull(first.suggestedCategoryId)
        assertNull(first.suggestedCategoryName)
        assertEquals(0, first.suggestedCategoryConfidence)
        assertEquals("none", first.suggestedCategorySource)
        assertTrue(first.duplicateTransactions.isEmpty())
        assertNotNull(store.localAiProvider(provider.id)?.lastUsedAt)

        // History suggestion: exact counterparty wins over the category name.
        seedTransaction(
            "t9",
            date = "2026-01-10",
            amountMinor = -1250L,
            counterparty = "Mock Merchant",
            categoryId = "c3",
        )
        // Six matching rows (same date/currency/magnitude) plus one transfer to
        // prove the transfer and the 5-row limit.
        seedTransaction("d1", date = "2026-01-15", amountMinor = -1250L, counterparty = "Other")
        seedTransaction("d2", date = "2026-01-15", amountMinor = -1250L, counterparty = "Other")
        seedTransaction("d3", date = "2026-01-15", amountMinor = -1250L, counterparty = "Other")
        seedTransaction("d4", date = "2026-01-15", amountMinor = -1250L, counterparty = "Other")
        seedTransaction("d5", date = "2026-01-15", amountMinor = -1250L, counterparty = "Other")
        seedTransaction("d6", date = "2026-01-15", amountMinor = 1250L, counterparty = "Other")
        seedTransaction(
            "d7",
            date = "2026-01-15",
            amountMinor = -1250L,
            counterparty = "Other",
            transferId = "transfer-1",
        )
        seedTransaction("d8", date = "2026-01-15", amountMinor = -1200L, counterparty = "Other")
        seedTransaction("d9", date = "2026-01-14", amountMinor = -1250L, counterparty = "Other")

        val second = repo.ocr(pngBase64())

        assertEquals("c3", second.suggestedCategoryId)
        assertEquals("Dining", second.suggestedCategoryName)
        assertEquals(99, second.suggestedCategoryConfidence)
        assertEquals("history", second.suggestedCategorySource)
        assertEquals(5, second.duplicateTransactions.size)
        assertEquals(listOf("d6", "d5", "d4", "d3", "d2"), second.duplicateTransactions.map { it.id })
        assertTrue(second.duplicateTransactions.none { it.id == "d7" })
    }

    @Test
    fun ocrCategoryNameMatchAndHistoryConfidence() = runTest {
        seedAccount("a1", "Cash", "EUR")
        seedCategory("c1", "Groceries", "expense")
        seedCategory("c2", "Merchant", "expense")
        val repo = repo(MockEngine { error("unexpected HTTP request") })
        repo.createProvider(AIProviderCreateRequest("mock", "mock-1"))

        val named = repo.ocr(pngBase64())
        assertEquals("c2", named.suggestedCategoryId)
        assertEquals("Merchant", named.suggestedCategoryName)
        assertEquals(60, named.suggestedCategoryConfidence)
        assertEquals("history", named.suggestedCategorySource)

        // Two history rows for c1 and one for c2: confidence rounds to 67.
        seedTransaction(
            "h1",
            date = "2026-01-01",
            amountMinor = -100L,
            counterparty = "Mock Merchant",
            categoryId = "c1",
        )
        seedTransaction(
            "h2",
            date = "2026-01-02",
            amountMinor = -100L,
            counterparty = "Mock Merchant",
            categoryId = "c1",
        )
        seedTransaction(
            "h3",
            date = "2026-01-03",
            amountMinor = -100L,
            counterparty = "Mock Merchant",
            categoryId = "c2",
        )
        val history = repo.ocr(pngBase64())
        assertEquals("c1", history.suggestedCategoryId)
        assertEquals("Groceries", history.suggestedCategoryName)
        assertEquals(67, history.suggestedCategoryConfidence)
        assertEquals("history", history.suggestedCategorySource)
    }

    @Test
    fun ocrWithFakeHttpVisionProviderParsesStrictReceiptAndSendsImage() = runTest {
        seedAccount("a1", "Cash", "EUR")
        seedCategory("c1", "Cafe", "expense")
        seedTransaction(
            "dup",
            date = "2026-12-20",
            amountMinor = -1250L,
            currency = "EUR",
            counterparty = "Other",
        )
        val repo0 = repo(MockEngine { error("unused") })
        repo0.createProvider(AIProviderCreateRequest("openai", "gpt-4.1-mini", apiKey = "sk-key"))

        var capturedUrl = ""
        var capturedAuth: String? = null
        var capturedBody = JsonObject(emptyMap())
        val engine = MockEngine { request ->
            capturedUrl = request.url.toString()
            capturedAuth = request.headers[HttpHeaders.Authorization]
            capturedBody = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
            respondJson(
                openAiResponse(
                    content = """{"merchant":"Cafe Central","date":"2026-12-20","amount_minor":1250,"currency":"EUR","direction":"income"}""",
                    prompt = 100,
                    completion = 20,
                    total = 120,
                ),
            )
        }
        val repo = repo(engine)
        val png = pngBase64()

        val result = repo.ocr(png)

        assertEquals("Cafe Central", result.merchant)
        assertEquals("2026-12-20", result.date)
        assertEquals(1250L, result.amountMinor)
        assertEquals("EUR", result.currency)
        assertEquals("income", result.direction)
        assertEquals("openai", result.provider)
        assertEquals("gpt-4.1-mini", result.model)
        assertEquals(AIUsageDto(100, 20, 120, 0), result.usage)
        assertEquals("c1", result.suggestedCategoryId)
        assertEquals("Cafe", result.suggestedCategoryName)
        assertEquals(60, result.suggestedCategoryConfidence)
        assertEquals("history", result.suggestedCategorySource)
        assertEquals(listOf("dup"), result.duplicateTransactions.map { it.id })

        assertEquals("https://api.openai.com/v1/chat/completions", capturedUrl)
        assertEquals("Bearer sk-key", capturedAuth)
        assertEquals(300, capturedBody["max_tokens"]!!.jsonPrimitive.int)
        assertEquals(0.1, capturedBody["temperature"]!!.jsonPrimitive.content.toDouble(), 0.0001)
        val schema = capturedBody.obj("response_format").obj("json_schema").obj("schema")
        assertEquals("object", schema.str("type"))
        assertTrue(schema.obj("properties").containsKey("amount_minor"))
        val messages = capturedBody.arr("messages")
        assertEquals("system", messages[0].jsonObject.str("role"))
        assertTrue(
            messages[0].jsonObject.str("content")
                .startsWith("You extract one receipt or bank-transfer proof into JSON."),
        )
        val userContent = messages[1].jsonObject.arr("content")
        assertEquals(
            "Extract merchant, date, amount_minor, currency and direction from this document image.",
            userContent[0].jsonObject.str("text"),
        )
        assertEquals(
            "data:image/png;base64,$png",
            userContent[1].jsonObject.obj("image_url").str("url"),
        )
    }

    @Test
    fun ocrRejectsMalformedImagesAndInvalidReceipts() = runTest {
        val repo0 = repo(MockEngine { error("unused") })
        repo0.createProvider(AIProviderCreateRequest("openai", "gpt-4.1-mini", apiKey = "sk-key"))

        var content = "{}"
        var calls = 0
        val engine = MockEngine {
            calls += 1
            respondJson(openAiResponse(content = content))
        }
        val repo = repo(engine)

        var failure = runCatching { repo.ocr("not base64!!") }.exceptionOrNull()
        assertEquals("image_base64 is not valid base64", failure?.message)
        failure = runCatching { repo.ocr("AA AA") }.exceptionOrNull()
        assertEquals("image_base64 is not valid base64", failure?.message)
        failure = runCatching {
            repo.ocr(Base64.getEncoder().encodeToString("GIF89a".toByteArray()))
        }.exceptionOrNull()
        assertEquals("unsupported image type", failure?.message)
        val tooBig = ByteArray(5 * 1024 * 1024 + 1)
        failure = runCatching { repo.ocr(Base64.getEncoder().encodeToString(tooBig)) }.exceptionOrNull()
        assertEquals("image is too large", failure?.message)
        assertEquals(0, calls)

        val invalidReceipts = listOf(
            "not json",
            """{"merchant":"M","date":"2026-01-01","amount_minor":100,"currency":"EUR","direction":"expense","extra":1}""",
            """{"merchant":"M","date":"2026-01-01","amount_minor":-100,"currency":"EUR"}""",
            """{"merchant":"M","date":"2026-01-01","amount_minor":0,"currency":"EUR"}""",
            """{"merchant":"M","date":"2026-02-30","amount_minor":100,"currency":"EUR"}""",
            """{"merchant":"M","date":"2026-01-01","amount_minor":100,"currency":"eur"}""",
            """{"merchant":"M","date":"2026-01-01","amount_minor":100,"currency":"EUR","direction":"transfer"}""",
            """{"merchant":" ","date":"2026-01-01","amount_minor":100,"currency":"EUR"}""",
            """{"merchant":"M","date":"2026-01-01","amount_minor":"100","currency":"EUR"}""",
            """{"merchant":"M","date":"2026-01-01","amount_minor":100.5,"currency":"EUR"}""",
            """{"merchant":"M","date":"2026-01-01","currency":"EUR"}""",
        )
        for (payload in invalidReceipts) {
            content = payload
            failure = runCatching { repo.ocr(pngBase64()) }.exceptionOrNull()
            assertTrue(failure is IllegalArgumentException)
            assertEquals("the AI provider returned an invalid receipt", failure?.message)
        }

        // Fenced/prose-wrapped JSON is tolerated, like the server parser.
        content = "Here is the receipt: " +
            """{"merchant":"Corner Shop","date":"2026-03-04","amount_minor":999,"currency":"USD"}""" +
            " thanks"
        val parsed = repo.ocr(pngBase64())
        assertEquals("Corner Shop", parsed.merchant)
        assertEquals("expense", parsed.direction)
        assertEquals(999L, parsed.amountMinor)
    }

    @Test
    fun ocrRequiresEnabledVisionProvider() = runTest {
        val repo = repo(MockEngine { error("unexpected HTTP request") })

        var failure = runCatching { repo.ocr(pngBase64()) }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
        assertEquals("Configure an AI provider in AI providers first.", failure?.message)

        val disabled = repo.createProvider(
            AIProviderCreateRequest("mock", "mock-1", enabled = false),
        )
        failure = runCatching { repo.ocr(pngBase64()) }.exceptionOrNull()
        assertEquals("Configure an AI provider in AI providers first.", failure?.message)
        assertNotNull(disabled)

        repo.createProvider(AIProviderCreateRequest("deepseek", "deepseek-chat", apiKey = "sk-ds"))
        failure = runCatching { repo.ocr(pngBase64()) }.exceptionOrNull()
        assertEquals("no vision-capable AI provider is configured", failure?.message)
    }

    // --- summary -----------------------------------------------------------

    @Test
    fun enhanceSummaryWithoutProviderAndWithMockProvider() = runTest {
        val base = AISummaryDto(
            month = "2026-12",
            currency = "EUR",
            narrative = "Income was 100.00 EUR.",
            keyPoints = listOf("Income was 100.00 EUR.", "Expenses are up 10.0%."),
            generatedBy = "deterministic",
        )
        val repo = repo(MockEngine { error("unexpected HTTP request") })

        assertEquals(base, repo.enhanceSummary(base))

        repo.createProvider(AIProviderCreateRequest("mock", "mock-1"))
        val enhanced = repo.enhanceSummary(base)

        assertEquals(
            base.copy(
                narrative = "(mock) Income was 100.00 EUR. Expenses are up 10.0%.",
                generatedBy = "ai",
                provider = "mock",
                model = "mock-1",
                usage = AIUsageDto(),
            ),
            enhanced,
        )

        val noPoints = AISummaryDto(month = "2026-12", currency = "EUR", narrative = "")
        val fallback = repo.enhanceSummary(noPoints)
        assertEquals("(mock) No activity recorded this month.", fallback.narrative)
    }

    @Test
    fun enhanceSummaryUsesProviderAndFallsBackOnErrorsOrInvalidJson() = runTest {
        val base = AISummaryDto(
            month = "2026-12",
            currency = "EUR",
            narrative = "Income was 100.00 EUR.",
            keyPoints = listOf("Income was 100.00 EUR.", "Expenses are up 10.0%."),
            generatedBy = "deterministic",
        )
        val repo0 = repo(MockEngine { error("unused") })
        val provider = repo0.createProvider(
            AIProviderCreateRequest("openai", "gpt-4.1-mini", apiKey = "sk-key"),
        )

        var content = """{"narrative":"You spent less this month."}"""
        var status = HttpStatusCode.OK
        var capturedBody = JsonObject(emptyMap())
        var capturedAuth: String? = null
        val engine = MockEngine { request ->
            capturedAuth = request.headers[HttpHeaders.Authorization]
            capturedBody = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
            if (status != HttpStatusCode.OK) {
                respond("failure body with sk-key", status, headersOf(HttpHeaders.ContentType, "application/json"))
            } else {
                respondJson(
                    openAiResponse(
                        content = content,
                        model = "gpt-4.1-mini",
                        prompt = 11,
                        completion = 7,
                        total = 18,
                    ),
                )
            }
        }
        val repo = repo(engine)

        val enhanced = repo.enhanceSummary(base)
        assertEquals("You spent less this month.", enhanced.narrative)
        assertEquals("ai", enhanced.generatedBy)
        assertEquals("openai", enhanced.provider)
        assertEquals("gpt-4.1-mini", enhanced.model)
        assertEquals(AIUsageDto(11, 7, 18, 0), enhanced.usage)
        assertEquals(base.keyPoints, enhanced.keyPoints)
        assertEquals("2026-12", enhanced.month)
        assertEquals("EUR", enhanced.currency)

        assertEquals("Bearer sk-key", capturedAuth)
        assertEquals("gpt-4.1-mini", capturedBody.str("model"))
        assertEquals(1500, capturedBody["max_tokens"]!!.jsonPrimitive.int)
        assertEquals(0.2, capturedBody["temperature"]!!.jsonPrimitive.content.toDouble(), 0.0001)
        val schema = capturedBody.obj("response_format").obj("json_schema").obj("schema")
        assertEquals(listOf("narrative"), schema.arr("required").map { it.jsonPrimitive.content })
        val messages = capturedBody.arr("messages")
        assertEquals(
            LocalAiPrompts.SUMMARY_SYSTEM,
            messages[0].jsonObject.str("content"),
        )
        val facts = Json.parseToJsonElement(messages[1].jsonObject.str("content")).jsonObject
        assertEquals("2026-12", facts.str("month"))
        assertEquals("EUR", facts.str("currency"))
        assertEquals(base.keyPoints, facts.arr("key_points").map { it.jsonPrimitive.content })
        assertNotNull(store.localAiProvider(provider.id)?.lastUsedAt)
        assertNull(store.localAiProvider(provider.id)?.lastError)

        // Extra JSON keys are ignored like Pydantic's default model config.
        content = """{"narrative":"Short and clear.","extra":true}"""
        assertEquals("Short and clear.", repo.enhanceSummary(base).narrative)

        val invalidResponses = listOf(
            "not json",
            """{"narrative":""}""",
            """{"narrative":${JsonPrimitive("x".repeat(1201))}}""",
            """{"narrative":123}""",
            """[]""",
            """{}""",
        )
        for (invalid in invalidResponses) {
            content = invalid
            assertEquals(base, repo.enhanceSummary(base))
        }

        status = HttpStatusCode.InternalServerError
        assertEquals(base, repo.enhanceSummary(base))
        assertEquals("openai is unavailable", store.localAiProvider(provider.id)?.lastError)

        // Missing key falls back to the deterministic base too.
        status = HttpStatusCode.OK
        content = """{"narrative":"Should not be used."}"""
        keys.secrets.remove(provider.id)
        assertEquals(base, repo.enhanceSummary(base))
    }

    // --- anomalies ---------------------------------------------------------

    @Test
    fun explainAnomaliesWithoutProviderWithMockAndWithHttpProvider() = runTest {
        val base = AnomalyListDto(
            anomalies = listOf(
                AnomalyDto(
                    id = "duplicate:2026-12-20:-1250:EUR:cafe",
                    type = "duplicate",
                    severity = "warning",
                    title = "Possible duplicate transactions",
                    detail = "2 transactions on 2026-12-20 for 12.50 EUR at Cafe.",
                    transactionIds = listOf("t1", "t2"),
                    amountMinor = -1250L,
                    currency = "EUR",
                    date = "2026-12-20",
                ),
            ),
            summary = "1 anomaly detected: possible duplicate group.",
            aiSummary = null,
            generatedAt = "2026-12-29T00:00:00Z",
        )
        val repo = repo(MockEngine { error("unexpected HTTP request") })
        assertEquals(base, repo.explainAnomalies(base))

        repo.createProvider(AIProviderCreateRequest("mock", "mock-1"))
        assertEquals(
            base.copy(aiSummary = "(mock) 1 anomaly detected: possible duplicate group."),
            repo.explainAnomalies(base),
        )
        val mockId = store.allLocalAiProviders().single().id
        store.putLocalAiProvider(store.localAiProvider(mockId)!!.copy(enabled = false))

        val repo2key = FakeLocalAiKeyStore()
        val repo0 = repo(MockEngine { error("unused") }, keys = repo2key)
        val provider = repo0.createProvider(
            AIProviderCreateRequest("openai", "gpt-4.1-mini", apiKey = "sk-key"),
        )
        var content = """{"summary":"Two identical charges at Cafe."}"""
        var status = HttpStatusCode.OK
        var capturedBody = JsonObject(emptyMap())
        val engine = MockEngine { request ->
            capturedBody = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
            if (status != HttpStatusCode.OK) {
                respond("error body", status, headersOf(HttpHeaders.ContentType, "application/json"))
            } else {
                respondJson(openAiResponse(content = content, prompt = 20, completion = 8, total = 28))
            }
        }
        val httpRepo = repo(engine, keys = repo2key)

        val explained = httpRepo.explainAnomalies(base)
        assertEquals("Two identical charges at Cafe.", explained.aiSummary)
        assertEquals(base.anomalies, explained.anomalies)
        assertEquals(base.summary, explained.summary)
        assertEquals(base.generatedAt, explained.generatedAt)

        assertEquals("gpt-4.1-mini", capturedBody.str("model"))
        assertEquals(400, capturedBody["max_tokens"]!!.jsonPrimitive.int)
        assertEquals(0.2, capturedBody["temperature"]!!.jsonPrimitive.content.toDouble(), 0.0001)
        val messages = capturedBody.arr("messages")
        assertEquals(LocalAiPrompts.ANOMALY_SYSTEM, messages[0].jsonObject.str("content"))
        assertEquals(
            "- duplicate: Possible duplicate transactions. " +
                "2 transactions on 2026-12-20 for 12.50 EUR at Cafe.",
            messages[1].jsonObject.str("content"),
        )
        assertNotNull(store.localAiProvider(provider.id)?.lastUsedAt)

        content = "not json"
        assertEquals(base, httpRepo.explainAnomalies(base))
        assertEquals(
            "The AI provider returned an invalid answer.",
            store.localAiProvider(provider.id)?.lastError,
        )

        status = HttpStatusCode.ServiceUnavailable
        assertEquals(base, httpRepo.explainAnomalies(base))
        assertEquals("openai is unavailable", store.localAiProvider(provider.id)?.lastError)

        val empty = AnomalyListDto(
            anomalies = emptyList(),
            summary = "No anomalies detected.",
            aiSummary = null,
            generatedAt = "2026-12-29T00:00:00Z",
        )
        val noCallRepo = repo(MockEngine { error("no anomalies must not call the provider") }, keys = repo2key)
        assertEquals(empty, noCallRepo.explainAnomalies(empty))
    }

    // --- framework AI ------------------------------------------------------

    @Test
    fun parseFrameworkWithAiValidatesDraftAndTruncatesContent() = runTest {
        val repo0 = repo(MockEngine { error("unused") })
        assertNull(repo0.parseFrameworkWithAi("plan.md", "content", "EUR"))

        repo0.createProvider(AIProviderCreateRequest("mock", "mock-1"))
        assertNull(repo0.parseFrameworkWithAi("plan.md", "content", "EUR"))
        val mockId = store.allLocalAiProviders().single().id
        repo0.deleteProvider(mockId)

        val keyStore = FakeLocalAiKeyStore()
        val repo1 = repo(MockEngine { error("unused") }, keys = keyStore)
        repo1.createProvider(
            AIProviderCreateRequest("openai", "gpt-4.1-mini", apiKey = "sk-key"),
        )

        val draftJson = """
            {
              "accounts": [{"name":"Checking","currency":"EUR","balance_minor":150000,"type":"checking"}],
              "income": [{"name":"Salary","amount_minor":300000,"currency":"EUR","note":"monthly"}],
              "expenses": [{"name":"Rent","amount_minor":90000,"currency":"EUR"}],
              "categories": [{"name":"Food","bucket":"needs"},{"name":"Fun","bucket":"wants"}],
              "goal": {"name":"Trip","target_minor":500000,"currency":"EUR","target_date":"2027-06-01"},
              "milestones": [{"name":"Half","target_minor":250000,"target_date":"2027-01-01"}],
              "planned_events": [{"name":"Rent","date":"2027-01-01","direction":"expense","amount_minor":90000,"currency":"EUR","recurrence":"monthly"}],
              "investments": [{"name":"ETF","asset_class":"etf","invested_minor":100000,"current_value_minor":110000,"currency":"EUR"}],
              "reminders": [{"title":"Insurance","due_date":"2027-02-01","cadence":"yearly"}],
              "conversion": {"from_currency":"USD","to_currency":"EUR","rate_micros":900000,"date":"2026-12-01"},
              "pocket_scenarios": [{"goal_minor":100000,"currency":"EUR","pocket_minor":20000}],
              "rules": ["Pay yourself first"],
              "checklist": ["Review monthly"]
            }
        """.trimIndent()
        var content = draftJson
        var capturedBody = JsonObject(emptyMap())
        val engine = MockEngine { request ->
            capturedBody = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
            respondJson(openAiResponse(content = content, prompt = 100, completion = 50, total = 150))
        }
        val repo = repo(engine, keys = keyStore)

        val parsed = repo.parseFrameworkWithAi("plan.md", "Framework document", "EUR")

        assertNotNull(parsed)
        assertTrue(parsed!!.warnings.isEmpty())
        val draft = parsed.draft
        assertEquals(1, draft.accounts.size)
        assertEquals("Checking", draft.accounts[0].name)
        assertEquals(150000L, draft.accounts[0].balanceMinor)
        assertEquals("Salary", draft.income.single().name)
        assertEquals(300000L, draft.income.single().amountMinor)
        assertEquals("Rent", draft.expenses.single().name)
        assertEquals(listOf("Food", "Fun"), draft.categories.map { it.name })
        assertEquals("needs", draft.categories[0].bucket)
        assertEquals("Trip", draft.goal?.name)
        assertEquals(500000L, draft.goal?.targetMinor)
        assertEquals("2027-06-01", draft.goal?.targetDate)
        assertEquals("Half", draft.milestones.single().name)
        val event = draft.plannedEvents.single()
        assertEquals("Rent", event.name)
        assertEquals("expense", event.direction)
        assertEquals(90000L, event.amountMinor)
        assertEquals("monthly", event.recurrence)
        assertEquals("ETF", draft.investments.single().name)
        assertEquals("etf", draft.investments.single().assetClass)
        assertEquals("Insurance", draft.reminders.single().title)
        assertEquals(900000L, draft.conversion?.rateMicros)
        assertEquals("USD", draft.conversion?.fromCurrency)
        assertEquals(20000L, draft.pocketScenarios.single().pocketMinor)
        assertEquals(listOf("Pay yourself first"), draft.rules)
        assertEquals(listOf("Review monthly"), draft.checklist)

        assertEquals("gpt-4.1-mini", capturedBody.str("model"))
        assertEquals(3000, capturedBody["max_tokens"]!!.jsonPrimitive.int)
        assertEquals(0.2, capturedBody["temperature"]!!.jsonPrimitive.content.toDouble(), 0.0001)
        val schema = capturedBody.obj("response_format").obj("json_schema").obj("schema")
        assertTrue(schema.obj("properties").containsKey("planned_events"))
        val eventRequired = schema.obj("properties").obj("planned_events")
            .obj("items").arr("required").map { it.jsonPrimitive.content }
        assertTrue(eventRequired.contains("direction"))
        val messages = capturedBody.arr("messages")
        assertEquals(LocalAiPrompts.FRAMEWORK_SYSTEM, messages[0].jsonObject.str("content"))
        assertEquals("Framework document", messages[1].jsonObject.str("content"))

        // The server accepts a {"draft": ...} wrapper.
        content = buildJsonObject {
            put("draft", Json.parseToJsonElement(draftJson))
        }.toString()
        val wrapped = repo.parseFrameworkWithAi("plan.md", "Framework document", "EUR")
        assertEquals("Trip", wrapped?.draft?.goal?.name)

        // Content is capped at 40,000 characters.
        val longContent = "a".repeat(40_010)
        content = draftJson
        repo.parseFrameworkWithAi("plan.md", longContent, "EUR")
        val sent = capturedBody.arr("messages")[1].jsonObject.str("content")
        assertEquals(40_000, sent.length)
    }

    @Test
    fun parseFrameworkWithAiReturnsNullOnInvalidReplyOrHttpError() = runTest {
        val keyStore = FakeLocalAiKeyStore()
        val repo0 = repo(MockEngine { error("unused") }, keys = keyStore)
        repo0.createProvider(AIProviderCreateRequest("openai", "gpt-4.1-mini", apiKey = "sk-key"))

        var content = "{}"
        var status = HttpStatusCode.OK
        val engine = MockEngine {
            if (status != HttpStatusCode.OK) {
                respond("failure body", status, headersOf(HttpHeaders.ContentType, "application/json"))
            } else {
                respondJson(openAiResponse(content = content))
            }
        }
        val repo = repo(engine, keys = keyStore)

        val invalidReplies = listOf(
            "not json",
            "[]",
            """{"unknown":[]}""",
            """{"accounts":null}""",
            """{"accounts":[{"name":"Cash"}]}""",
            """{"accounts":[{"name":"Cash","currency":"EUR","extra":1}]}""",
            """{"planned_events":[{"name":"Rent","date":"2027-01-01","amount_minor":100,"currency":"EUR"}]}""",
            """{"planned_events":[{"name":"Rent","date":"2027-01-01","direction":"sideways","amount_minor":100,"currency":"EUR"}]}""",
            """{"planned_events":[{"name":"Rent","date":"2027-01-01","direction":"expense","amount_minor":100,"currency":"EUR","recurrence":"daily"}]}""",
            """{"planned_events":[{"name":"Rent","date":"2027-02-30","direction":"expense","amount_minor":100,"currency":"EUR"}]}""",
            """{"planned_events":[{"name":"Rent","date":"2027-01-01","direction":"expense","amount_minor":0,"currency":"EUR"}]}""",
            """{"goal":{"name":"Trip","target_minor":0,"currency":"EUR"}}""",
            """{"goal":{"name":"Trip","target_minor":100,"currency":"EUR","target_date":"bad"}}""",
            """{"categories":[{"name":"Food","bucket":"other"}]}""",
            """{"investments":[{"name":"ETF","currency":"EUR","asset_class":"bond"}]}""",
            """{"reminders":[{"title":"Tax","due_date":"2027-01-01","cadence":"daily"}]}""",
            """{"conversion":{"from_currency":"USD","to_currency":"EUR","rate_micros":0}}""",
        )
        for (invalid in invalidReplies) {
            content = invalid
            assertNull(repo.parseFrameworkWithAi("plan.md", "content", "EUR"))
        }

        status = HttpStatusCode.InternalServerError
        assertNull(repo.parseFrameworkWithAi("plan.md", "content", "EUR"))
    }

    // --- completeness and attachments --------------------------------------

    @Test
    fun completeSelectsFirstEnabledProviderInStoreOrder() = runTest {
        val repo = repo(MockEngine { error("unexpected HTTP request") })
        assertNull(repo.complete("sys", "hello"))

        val disabled = repo.createProvider(
            AIProviderCreateRequest("deepseek", "deepseek-chat", apiKey = "sk-ds", enabled = false),
        )
        val mock = repo.createProvider(AIProviderCreateRequest("mock", "mock-1"))
        repo.createProvider(AIProviderCreateRequest("anthropic", "claude-sonnet-4-5", apiKey = "sk-ant"))

        val completion = repo.complete("sys", "hello world")
        assertNotNull(completion)
        assertEquals("(mock) hello world", completion!!.text)
        assertEquals("mock", completion.provider)
        assertEquals("mock-1", completion.model)
        assertEquals(3, completion.usage.inputTokens) // sys + hello + world
        assertEquals(3, completion.usage.outputTokens)
        assertEquals(6, completion.usage.totalTokens)
        assertEquals(0L, completion.usage.estimatedCostMicros)
        assertNotNull(store.localAiProvider(mock.id)?.lastUsedAt)
        assertNotNull(disabled)
    }

    @Test
    fun completeCallsProviderWithAttachmentsAndSafeErrors() = runTest {
        val repo0 = repo(MockEngine { error("unused") })
        val provider = repo0.createProvider(
            AIProviderCreateRequest("openai", "gpt-4.1-mini", apiKey = "sk-key"),
        )

        var content = "Mapped CSV"
        var status = HttpStatusCode.OK
        var capturedBody = JsonObject(emptyMap())
        var capturedUrl = ""
        val engine = MockEngine { request ->
            capturedUrl = request.url.toString()
            capturedBody = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
            if (status != HttpStatusCode.OK) {
                respond("error body with sk-key", status, headersOf(HttpHeaders.ContentType, "application/json"))
            } else {
                respondJson(openAiResponse(content = content, prompt = 3, completion = 1, total = 4))
            }
        }
        val repo = repo(engine)

        val completion = repo.complete(
            systemPrompt = "sys",
            userPrompt = "hello",
            attachments = listOf(AIQuestionAttachment("receipt.png", "image/png", "AAAA")),
        )

        assertNotNull(completion)
        assertEquals("Mapped CSV", completion!!.text)
        assertEquals("openai", completion.provider)
        assertEquals("gpt-4.1-mini", completion.model)
        assertEquals(AIUsageDto(3, 1, 4, 0), completion.usage)
        assertEquals("https://api.openai.com/v1/chat/completions", capturedUrl)
        assertEquals("gpt-4.1-mini", capturedBody.str("model"))
        assertEquals(1024, capturedBody["max_tokens"]!!.jsonPrimitive.int)
        val messages = capturedBody.arr("messages")
        assertEquals("sys", messages[0].jsonObject.str("content"))
        val userContent = messages[1].jsonObject.arr("content")
        assertEquals("hello", userContent[0].jsonObject.str("text"))
        assertEquals(
            "data:image/png;base64,AAAA",
            userContent[1].jsonObject.obj("image_url").str("url"),
        )
        assertNotNull(store.localAiProvider(provider.id)?.lastUsedAt)
        assertNull(store.localAiProvider(provider.id)?.lastError)

        val pdf = runCatching {
            repo.complete(
                "sys",
                "hello",
                listOf(AIQuestionAttachment("statement.pdf", "application/pdf", "AAAA")),
            )
        }.exceptionOrNull()
        assertEquals(
            "PDF attachments are not supported in local mode yet. Attach an image or a text file instead.",
            pdf?.message,
        )

        status = HttpStatusCode.InternalServerError
        val failure = runCatching { repo.complete("sys", "hello") }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
        assertEquals("openai is unavailable", failure?.message)
        assertEquals("openai is unavailable", store.localAiProvider(provider.id)?.lastError)
    }

    @Test
    fun askRejectsInvalidAttachmentsWithLocalMessages() = runTest {
        val repo = repo(MockEngine { error("unexpected HTTP request") })
        repo.createProvider(AIProviderCreateRequest("mock", "mock-1"))

        suspend fun askFailure(attachments: List<AIQuestionAttachment>): String? =
            runCatching {
                repo.ask(AIQuestionRequest(question = "Read", attachments = attachments))
            }.exceptionOrNull()?.message

        val image = AIQuestionAttachment("receipt.png", "image/png", "AAAA")
        assertEquals(
            "Up to 4 attachments per message.",
            askFailure(listOf(image, image, image, image, image)),
        )
        assertEquals(
            "PDF attachments are not supported in local mode yet. Attach an image or a text file instead.",
            askFailure(listOf(AIQuestionAttachment("statement.pdf", "application/pdf", "AAAA"))),
        )
        assertEquals(
            "PDF attachments are not supported in local mode yet. Attach an image or a text file instead.",
            askFailure(listOf(AIQuestionAttachment("statement.pdf", "application/pdf", ""))),
        )
        assertEquals(
            "Only JPEG, PNG, WebP, text or Markdown files are supported locally.",
            askFailure(listOf(AIQuestionAttachment("anim.gif", "image/gif", "AAAA"))),
        )
        assertEquals(
            "Attachment is not valid base64.",
            askFailure(listOf(AIQuestionAttachment("notes.txt", "text/plain", "not-base64!!"))),
        )
        assertEquals(
            "An attachment is empty.",
            askFailure(
                listOf(
                    AIQuestionAttachment(
                        "notes.txt",
                        "text/plain",
                        Base64.getEncoder().encodeToString("   \n".toByteArray()),
                    ),
                ),
            ),
        )
        assertEquals(
            "An attachment is empty.",
            askFailure(listOf(AIQuestionAttachment("empty.png", "image/png", "  "))),
        )
        val huge = "A".repeat(7_000_001)
        assertEquals(
            "An attachment exceeds the 5 MiB limit.",
            askFailure(listOf(AIQuestionAttachment("huge.png", "image/png", huge))),
        )
        val four = repo.ask(
            AIQuestionRequest(question = "Read", attachments = listOf(image, image, image, image)),
        )
        assertEquals("(mock) Read", four.answer)
    }

    @Test
    fun askOcrSummaryAnomaliesFrameworkAndCompleteWithoutEnabledProvider() = runTest {
        val repo = repo(MockEngine { error("unexpected HTTP request") })
        val baseSummary = AISummaryDto(month = "2026-12", currency = "EUR", narrative = "Base.")
        val baseAnomalies = AnomalyListDto(
            anomalies = listOf(AnomalyDto(type = "duplicate", title = "Dup", detail = "Two")),
            summary = "1 anomaly detected: possible duplicate group.",
        )

        val askFailure = runCatching { repo.ask(AIQuestionRequest(question = "Hi")) }.exceptionOrNull()
        assertTrue(askFailure is IllegalArgumentException)
        assertEquals("no AI provider is configured", askFailure?.message)

        val ocrFailure = runCatching { repo.ocr(pngBase64()) }.exceptionOrNull()
        assertTrue(ocrFailure is IllegalArgumentException)
        assertEquals("Configure an AI provider in AI providers first.", ocrFailure?.message)

        assertEquals(baseSummary, repo.enhanceSummary(baseSummary))
        assertEquals(baseAnomalies, repo.explainAnomalies(baseAnomalies))
        assertNull(repo.parseFrameworkWithAi("plan.md", "content", "EUR"))
        assertNull(repo.complete("sys", "user"))

        // A configured but disabled provider behaves like no provider.
        repo.createProvider(
            AIProviderCreateRequest("openai", "gpt-4.1-mini", apiKey = "sk-key", enabled = false),
        )
        assertEquals(com.artur282.fin.data.api.AIStatusDto(false, 0, true), repo.status())
        assertEquals(1, repo.providers().size)
        assertEquals(
            "no AI provider is configured",
            runCatching { repo.ask(AIQuestionRequest(question = "Hi")) }.exceptionOrNull()?.message,
        )
        assertEquals(
            "Configure an AI provider in AI providers first.",
            runCatching { repo.ocr(pngBase64()) }.exceptionOrNull()?.message,
        )
        assertNull(repo.complete("sys", "user"))
    }

    // --- helpers -----------------------------------------------------------

    private fun repo(engine: MockEngine, keys: FakeLocalAiKeyStore = this.keys): LocalAiRepository {
        val http = HttpClient(engine) { expectSuccess = false }
        return LocalAiRepository(
            store = store,
            keys = keys,
            http = http,
            baseCurrency = { "EUR" },
            now = { stamp() },
            today = { LocalDate.parse("2026-12-29") },
        )
    }

    private fun stamp(): String {
        tick += 1
        val seconds = tick.coerceAtMost(59).toString().padStart(2, '0')
        return "2026-12-29T00:00:${seconds}Z"
    }

    private suspend fun createFailure(
        repo: LocalAiRepository,
        provider: String,
        model: String,
        apiKey: String?,
        baseUrl: String? = null,
    ): String? = runCatching {
        repo.createProvider(
            AIProviderCreateRequest(
                provider = provider,
                model = model,
                apiKey = apiKey,
                baseUrl = baseUrl,
            ),
        )
    }.exceptionOrNull()?.message

    private suspend fun seedAccount(
        id: String,
        name: String,
        currency: String = "EUR",
        archivedAt: String? = null,
        openingBalanceMinor: Long = 0L,
    ) {
        store.putAccount(
            AccountEntity(
                id = id,
                name = name,
                type = "checking",
                currency = currency,
                openingBalanceMinor = openingBalanceMinor,
                archivedAt = archivedAt,
                version = 1,
                createdAt = "2026-01-01T00:00:00Z",
                updatedAt = "2026-01-01T00:00:00Z",
            ),
        )
    }

    private suspend fun seedCategory(id: String, name: String, kind: String = "expense") {
        store.putCategory(
            CategoryEntity(
                id = id,
                name = name,
                kind = kind,
                version = 1,
                createdAt = "2026-01-01T00:00:00Z",
                updatedAt = "2026-01-01T00:00:00Z",
            ),
        )
    }

    private suspend fun seedTransaction(
        id: String,
        accountId: String = "a1",
        date: String,
        amountMinor: Long,
        currency: String = "EUR",
        counterparty: String? = null,
        description: String? = null,
        categoryId: String? = null,
        transferId: String? = null,
    ) {
        store.upsertTransaction(
            TransactionEntity(
                id = id,
                accountId = accountId,
                date = date,
                amountMinor = amountMinor,
                currency = currency,
                counterparty = counterparty,
                description = description,
                categoryId = categoryId,
                transferId = transferId,
                source = "manual",
                version = 1,
                createdAt = "${date}T00:00:00Z",
                updatedAt = "${date}T00:00:00Z",
            ),
        )
    }

    /**
     * Accounts: a1 Cash (EUR), a2 Old (EUR, archived), a3 Wallet (USD).
     * Categories: c1 Food (expense), c2 Salary (income).
     * Transactions: t1 -1200 Bodega (2026-12-24), t2 +50000 Salary
     * (2026-12-01), t3 -900 USD (2026-11-15).
     */
    private suspend fun seedAskLedger() {
        seedAccount("a1", "Cash", "EUR")
        seedAccount("a2", "Old", "EUR", archivedAt = "2026-06-01T00:00:00Z")
        seedAccount("a3", "Wallet", "USD")
        seedCategory("c1", "Food", "expense")
        seedCategory("c2", "Salary", "income")
        seedTransaction(
            "t1",
            date = "2026-12-24",
            amountMinor = -1200L,
            counterparty = "Bodega",
            description = "Compra semanal",
            categoryId = "c1",
        )
        seedTransaction(
            "t2",
            date = "2026-12-01",
            amountMinor = 50000L,
            counterparty = "Salary",
            categoryId = "c2",
        )
        seedTransaction(
            "t3",
            accountId = "a3",
            date = "2026-11-15",
            amountMinor = -900L,
            currency = "USD",
            counterparty = "USD Shop",
        )
        store.putBudget(
            BudgetEntity(
                id = "b1",
                categoryId = "c1",
                period = "month",
                amountMinor = 30000L,
                currency = "EUR",
                version = 1,
            ),
        )
        store.putSubscription(
            SubscriptionEntity(
                id = "s1",
                merchant = "Gym",
                amountMinor = 2500L,
                currency = "EUR",
                cadence = "monthly",
                nextRenewal = "2027-01-01",
                status = "detected",
                direction = "expense",
                version = 1,
            ),
        )
        store.putSubscription(
            SubscriptionEntity(
                id = "s2",
                merchant = "Old gym",
                amountMinor = 1000L,
                currency = "EUR",
                cadence = "monthly",
                nextRenewal = "2026-12-15",
                status = "cancelled",
                direction = "expense",
                version = 1,
            ),
        )
        store.putGoal(
            GoalEntity(
                id = "g1",
                name = "Trip",
                targetMinor = 100000L,
                currency = "EUR",
                targetDate = "2027-06-01",
                accountId = "a1",
                version = 1,
            ),
        )
        store.upsertFxRate(
            FxRateEntity(
                id = "fx1",
                fromCurrency = "USD",
                toCurrency = "EUR",
                rateDate = "2026-12-01",
                rateMicros = 900_000L,
                source = "manual",
                version = 1,
            ),
        )
    }

    private fun pngBase64(): String = Base64.getEncoder().encodeToString(
        byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x0D,
        ),
    )

    private fun openAiResponse(
        content: String,
        model: String = "gpt-4.1-mini",
        prompt: Int = 10,
        completion: Int = 20,
        total: Int = prompt + completion,
        finishReason: String = "stop",
    ): String = buildJsonObject {
        put("model", model)
        putJsonArray("choices") {
            add(buildJsonObject {
                putJsonObject("message") {
                    put("role", "assistant")
                    put("content", content)
                }
                put("finish_reason", finishReason)
            })
        }
        putJsonObject("usage") {
            put("prompt_tokens", prompt)
            put("completion_tokens", completion)
            put("total_tokens", total)
        }
    }.toString()

    private fun askJson(
        answer: String = "ok",
        insufficient: Boolean = false,
        transactionIds: List<String> = emptyList(),
        aggregateIds: List<String> = emptyList(),
        actions: List<JsonObject> = emptyList(),
    ): String = buildJsonObject {
        put("answer", answer)
        put("insufficient_data", insufficient)
        putJsonObject("citations") {
            put("transaction_ids", buildJsonArray { transactionIds.forEach { add(it) } })
            put("aggregate_ids", buildJsonArray { aggregateIds.forEach { add(it) } })
        }
        put("proposed_actions", buildJsonArray { actions.forEach { add(it) } })
    }.toString()

    private fun action(
        kind: String,
        direction: String = "expense",
        amountMinor: JsonElement = JsonPrimitive(1000L),
        currency: JsonElement = JsonPrimitive("EUR"),
        accountId: String? = null,
        date: String? = "2026-12-24",
        counterparty: String? = null,
        description: String? = null,
        categoryId: String? = null,
        name: String? = null,
        recurrence: String? = null,
        period: String? = null,
        notes: String? = null,
        accountType: String? = null,
        bucket: String? = null,
    ): JsonObject = buildJsonObject {
        put("kind", kind)
        put("direction", direction)
        put("amount_minor", amountMinor)
        put("currency", currency)
        putNullable("account_id", accountId)
        putNullable("date", date)
        putNullable("counterparty", counterparty)
        putNullable("description", description)
        putNullable("category_id", categoryId)
        putNullable("name", name)
        putNullable("recurrence", recurrence)
        putNullable("period", period)
        putNullable("notes", notes)
        putNullable("account_type", accountType)
        putNullable("bucket", bucket)
    }

    private fun JsonObjectBuilder.putNullable(key: String, value: String?) {
        if (value == null) put(key, JsonNull) else put(key, value)
    }

    private fun JsonObject.obj(key: String): JsonObject = this[key]!!.jsonObject

    private fun JsonObject.arr(key: String): JsonArray = this[key]!!.jsonArray

    private fun JsonObject.str(key: String): String = this[key]!!.jsonPrimitive.content

    private class FakeLocalAiKeyStore : LocalAiKeyStore {
        val secrets = linkedMapOf<String, String>()
        val saved = mutableListOf<Pair<String, String>>()
        val deleted = mutableListOf<String>()
        var getFailure: Exception? = null
        var saveFailure: Exception? = null
        var deleteFailure: Exception? = null

        override fun save(providerId: String, apiKey: String) {
            saveFailure?.let { throw it }
            secrets[providerId] = apiKey
            saved += providerId to apiKey
        }

        override fun get(providerId: String): String? {
            getFailure?.let { throw it }
            return secrets[providerId]
        }

        override fun delete(providerId: String) {
            deleteFailure?.let { throw it }
            secrets.remove(providerId)
            deleted += providerId
        }
    }

    private fun MockRequestHandleScope.respondJson(
        content: String,
        status: HttpStatusCode = HttpStatusCode.OK,
    ) = respond(
        content = content,
        status = status,
        headers = headersOf(HttpHeaders.ContentType, "application/json"),
    )
}
