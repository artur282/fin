package com.artur282.fin.data.local

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.artur282.fin.data.MoveInput
import com.artur282.fin.data.MovesRepository
import com.artur282.fin.data.api.AIProviderCreateRequest
import com.artur282.fin.data.api.AICategorizeDto
import com.artur282.fin.data.db.AccountEntity
import com.artur282.fin.data.db.CategoryEntity
import com.artur282.fin.data.db.CategoryRuleEntity
import com.artur282.fin.data.db.FinDatabase
import com.artur282.fin.data.db.LocalStore
import com.artur282.fin.data.db.OutboxMutationEntity
import com.artur282.fin.data.db.TransactionEntity
import com.artur282.fin.data.sync.SyncGate
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.time.LocalDate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private class CategorizationKeyStore : LocalAiKeyStore {
    private val values = mutableMapOf<String, String>()
    override fun save(providerId: String, apiKey: String) {
        values[providerId] = apiKey
    }
    override fun get(providerId: String): String? = values[providerId]
    override fun delete(providerId: String) {
        values.remove(providerId)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class LocalCategorizationTest {

    private lateinit var db: FinDatabase
    private lateinit var store: LocalStore
    private lateinit var keys: CategorizationKeyStore
    private var tick = 0

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, FinDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        store = LocalStore(db)
        keys = CategorizationKeyStore()
        tick = 0
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun ai(engine: MockEngine): LocalAiRepository {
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

    private suspend fun seedAccount(id: String, name: String, currency: String = "EUR") {
        store.putAccount(
            AccountEntity(
                id = id,
                name = name,
                type = "checking",
                currency = currency,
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
        date: String = "2026-12-20",
        amountMinor: Long,
        currency: String = "EUR",
        counterparty: String? = null,
        description: String? = null,
        categoryId: String? = null,
        notes: String? = null,
        source: String = "android",
        externalId: String? = null,
        transferId: String? = null,
        version: Int = 1,
        deletedAt: String? = null,
    ): TransactionEntity {
        val row = TransactionEntity(
            id = id,
            accountId = accountId,
            date = date,
            amountMinor = amountMinor,
            currency = currency,
            counterparty = counterparty,
            description = description,
            categoryId = categoryId,
            notes = notes,
            source = source,
            externalId = externalId,
            transferId = transferId,
            version = version,
            createdAt = "${date}T00:00:00Z",
            updatedAt = "${date}T00:00:00Z",
            deletedAt = deletedAt,
        )
        store.upsertTransaction(row)
        return row
    }

    private suspend fun failureMessage(block: suspend () -> Unit): String {
        val error = try {
            block()
            null
        } catch (caught: IllegalArgumentException) {
            caught
        }
        if (error == null) throw AssertionError("Expected IllegalArgumentException")
        return error.message ?: ""
    }

    // --- learned rules -----------------------------------------------------

    @Test
    fun learnedRuleUsesNormalizedCounterpartyKindAndDeletedRuleFallsBack() = runTest {
        seedCategory("c1", "Groceries")
        seedCategory("c2", "Salary", "income")
        val ai = ai(MockEngine { error("unexpected AI call") })
        val source = seedTransaction(
            "t1",
            date = "2026-12-10",
            amountMinor = -1000,
            counterparty = "MERPAGO*TIENDA",
        )
        LocalCategorization.learnManualRule(store, source, "c1", now = { "2026-12-29T10:00:00Z" })

        val rule = store.categoryRuleByPattern("tienda")
        assertNotNull(rule)
        assertEquals("c1", rule?.categoryId)
        assertEquals(1, rule?.version)
        assertEquals("2026-12-29T10:00:00Z", rule?.createdAt)
        assertEquals("2026-12-29T10:00:00Z", rule?.updatedAt)

        val expense = seedTransaction(
            "t2",
            date = "2026-12-11",
            amountMinor = -2400,
            counterparty = "Tienda",
        )
        assertEquals(
            LocalCategorization.Suggestion("c1", "Groceries", 95, "rule"),
            LocalCategorization.suggest(store, ai, expense),
        )

        // The rule category kind must match the sign of the transaction.
        val income = seedTransaction(
            "t3",
            date = "2026-12-12",
            amountMinor = 2400,
            counterparty = "Tienda",
        )
        assertEquals(
            LocalCategorization.Suggestion(null, null, 0, "none"),
            LocalCategorization.suggest(store, ai, income),
        )

        // Soft-deleting a rule removes it from suggestions; learning again
        // creates a fresh active rule with the same pattern.
        val existing = rule!!
        store.putCategoryRule(
            existing.copy(
                deletedAt = "2026-12-29T11:00:00Z",
                updatedAt = "2026-12-29T11:00:00Z",
                version = existing.version + 1,
            ),
        )
        assertEquals(
            LocalCategorization.Suggestion(null, null, 0, "none"),
            LocalCategorization.suggest(store, ai, expense),
        )
        LocalCategorization.learnManualRule(store, expense, "c1", now = { "2026-12-29T12:00:00Z" })
        val fresh = store.categoryRuleByPattern("tienda")
        assertNotNull(fresh)
        assertTrue(fresh?.id != existing.id)
        assertEquals(1, fresh?.version)
        assertEquals(
            LocalCategorization.Suggestion("c1", "Groceries", 95, "rule"),
            LocalCategorization.suggest(store, ai, expense),
        )
    }

    @Test
    fun learnManualRuleUpsertsOnlyWhenCategoryChangesAndValidatesInput() = runTest {
        seedCategory("c1", "Groceries")
        seedCategory("c2", "Dining")
        val tx = seedTransaction(
            "t1",
            amountMinor = -1000,
            counterparty = "MERPAGO*TIENDA",
        )

        LocalCategorization.learnManualRule(store, tx, "missing", now = { "2026-12-29T10:00:00Z" })
        assertNull(store.categoryRuleByPattern("tienda"))

        val blank = seedTransaction("t2", amountMinor = -1000, counterparty = "   ")
        LocalCategorization.learnManualRule(store, blank, "c1", now = { "2026-12-29T10:00:00Z" })
        assertTrue(store.allCategoryRules().isEmpty())

        LocalCategorization.learnManualRule(store, tx, "c1", now = { "2026-12-29T10:00:00Z" })
        val rule = store.categoryRuleByPattern("tienda")!!
        assertEquals(1, rule.version)
        assertEquals("2026-12-29T10:00:00Z", rule.updatedAt)

        // Same category: no version or timestamp bump.
        LocalCategorization.learnManualRule(store, tx, "c1", now = { "2026-12-29T11:00:00Z" })
        val same = store.categoryRuleByPattern("tienda")!!
        assertEquals(rule, same)

        // Different category: same row, version incremented, timestamp updated.
        LocalCategorization.learnManualRule(store, tx, "c2", now = { "2026-12-29T12:00:00Z" })
        val updated = store.categoryRuleByPattern("tienda")!!
        assertEquals(rule.id, updated.id)
        assertEquals("c2", updated.categoryId)
        assertEquals(2, updated.version)
        assertEquals("2026-12-29T12:00:00Z", updated.updatedAt)
        assertEquals("2026-12-29T10:00:00Z", updated.createdAt)
        assertEquals(1, store.allCategoryRules().size)
    }

    // --- deterministic and AI suggestions ----------------------------------

    @Test
    fun historySuggestionExcludesTransfersAndRoundsConfidenceLikeServer() = runTest {
        seedCategory("c1", "Groceries")
        seedCategory("c2", "Dining")
        val ai = ai(MockEngine { error("unexpected AI call") })
        seedTransaction(
            "h1",
            date = "2026-12-01",
            amountMinor = -1000,
            counterparty = "Mercadona",
            categoryId = "c1",
        )
        seedTransaction(
            "h2",
            date = "2026-12-02",
            amountMinor = -2000,
            counterparty = "Mercadona",
            categoryId = "c1",
        )
        seedTransaction(
            "h3",
            date = "2026-12-03",
            amountMinor = -3000,
            counterparty = "Mercadona",
            categoryId = "c2",
        )
        // A transfer row with the same counterparty must not count.
        seedTransaction(
            "h4",
            date = "2026-12-04",
            amountMinor = -4000,
            counterparty = "Mercadona",
            categoryId = "c2",
            transferId = "transfer-1",
        )
        val pending = seedTransaction(
            "pending",
            date = "2026-12-05",
            amountMinor = -5000,
            counterparty = "Mercadona",
        )

        // 2 of 3 -> 66.67 rounded to 67 (Python round half-even / Math.rint).
        assertEquals(
            LocalCategorization.Suggestion("c1", "Groceries", 67, "history"),
            LocalCategorization.suggest(store, ai, pending),
        )

        // Transfer legs themselves are excluded from categorization.
        val transfer = seedTransaction(
            "leg",
            date = "2026-12-06",
            amountMinor = -5000,
            counterparty = "Mercadona",
            transferId = "transfer-2",
        )
        assertEquals(
            LocalCategorization.Suggestion(null, null, 0, "none"),
            LocalCategorization.suggest(store, ai, transfer),
        )
    }

    @Test
    fun nameSuggestionMatchesLongestCategoryNameWithHistorySource() = runTest {
        seedCategory("c1", "Food")
        seedCategory("c2", "Coffee")
        val ai = ai(MockEngine { error("unexpected AI call") })
        val tx = seedTransaction(
            "t1",
            amountMinor = -350,
            counterparty = "Cafe",
            description = "Morning coffee with a friend",
        )

        assertEquals(
            LocalCategorization.Suggestion("c2", "Coffee", 60, "history"),
            LocalCategorization.suggest(store, ai, tx),
        )

        // Names shorter than three characters never match.
        seedCategory("short", "Ca")
        val other = seedTransaction(
            "t2",
            amountMinor = -100,
            counterparty = "Ca shop",
            description = "ca",
        )
        assertEquals(
            LocalCategorization.Suggestion(null, null, 0, "none"),
            LocalCategorization.suggest(store, ai, other),
        )
    }

    @Test
    fun aiFallbackUsesMockProviderWhenNoDeterministicLayerMatches() = runTest {
        seedCategory("c1", "Groceries")
        seedCategory("c2", "Dining")
        seedCategory("c3", "Salary", "income")
        val ai = ai(MockEngine { error("mock provider must not open a socket") })
        val tx = seedTransaction(
            "t1",
            amountMinor = -1000,
            counterparty = "Unknown shop",
            description = "Something",
        )

        assertEquals(
            LocalCategorization.Suggestion(null, null, 0, "none"),
            LocalCategorization.suggest(store, ai, tx),
        )

        val repo = ai
        repo.createProvider(AIProviderCreateRequest(provider = "mock", model = "mock-1"))
        // Mock picks the first category of the transaction kind by name and
        // reports confidence 50 with source "ai", like the server mock.
        assertEquals(
            LocalCategorization.Suggestion("c2", "Dining", 50, "ai"),
            LocalCategorization.suggest(store, ai, tx),
        )
        assertNotNull(store.allLocalAiProviders().single().lastUsedAt)

        // Income transactions only see income categories.
        val income = seedTransaction(
            "t2",
            amountMinor = 1000,
            counterparty = "Unknown income",
            description = "Something",
        )
        assertEquals(
            LocalCategorization.Suggestion("c3", "Salary", 50, "ai"),
            LocalCategorization.suggest(store, ai, income),
        )
    }

    @Test
    fun aiFallbackCallsProviderParsesJsonAndDegradesOnErrors() = runTest {
        seedCategory("c1", "Groceries")
        seedCategory("c2", "Dining")
        var content = """{"category_id":"c2","confidence":88}"""
        var status = HttpStatusCode.OK
        var capturedBody = ""
        val engine = MockEngine { request ->
            capturedBody = (request.body as TextContent).text
            if (status != HttpStatusCode.OK) {
                respond(
                    "failure body with sk-secret",
                    status,
                    headersOf(HttpHeaders.ContentType, "application/json"),
                )
            } else {
                respond(
                    openAiResponse(content),
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "application/json"),
                )
            }
        }
        val repo = ai(engine)
        val provider = repo.createProvider(
            AIProviderCreateRequest(provider = "openai", model = "gpt-4.1-mini", apiKey = "sk-secret"),
        )
        val tx = seedTransaction(
            "t1",
            amountMinor = -1000,
            counterparty = "Unknown shop",
            description = "Something",
        )

        val suggestion = LocalCategorization.suggest(store, repo, tx)
        assertEquals(LocalCategorization.Suggestion("c2", "Dining", 88, "ai"), suggestion)
        assertNotNull(store.localAiProvider(provider.id)?.lastUsedAt)
        assertNull(store.localAiProvider(provider.id)?.lastError)

        val request = Json.parseToJsonElement(capturedBody).jsonObject
        val messages = request["messages"]!!.jsonArray
        val system = messages[0].jsonObject["content"]!!.jsonPrimitive.content
        assertEquals(LocalCategorizationSystemPrompt, system)
        val payload = Json.parseToJsonElement(
            messages[1].jsonObject["content"]!!.jsonPrimitive.content,
        ).jsonObject
        assertEquals("Unknown shop", payload["counterparty"]?.jsonPrimitive?.contentOrNull)
        assertEquals("Something", payload["description"]?.jsonPrimitive?.contentOrNull)
        assertEquals(-1000L, payload["amount_minor"]!!.jsonPrimitive.content.toLong())
        assertEquals("EUR", payload["currency"]!!.jsonPrimitive.content)
        assertEquals(
            listOf("Dining" to "c2", "Groceries" to "c1"),
            payload["categories"]!!.jsonArray.map {
                val item = it.jsonObject
                item["name"]!!.jsonPrimitive.content to item["id"]!!.jsonPrimitive.content
            },
        )

        // Invalid or out-of-range AI payloads degrade to no suggestion.
        for (invalid in listOf(
            "not json",
            """{"category_id":"missing","confidence":50}""",
            """{"category_id":"c2","confidence":101}""",
            """{"category_id":"c2","confidence":-1}""",
            """{"category_id":"c2","confidence":"high"}""",
            """{"category_id":null,"confidence":0}""",
            """["c2"]""",
        )) {
            content = invalid
            assertEquals(
                LocalCategorization.Suggestion(null, null, 0, "none"),
                LocalCategorization.suggest(store, repo, tx),
            )
        }

        // Provider failures are swallowed after marking last_error.
        status = HttpStatusCode.InternalServerError
        assertEquals(
            LocalCategorization.Suggestion(null, null, 0, "none"),
            LocalCategorization.suggest(store, repo, tx),
        )
        assertEquals("openai is unavailable", store.localAiProvider(provider.id)?.lastError)
        assertTrue(!capturedBody.contains("sk-secret"))
    }

    // --- categorize single and bulk ----------------------------------------

    @Test
    fun categorizeAppliesCategoryLearnsRuleAndQueuesCoalescedOutbox() = runTest {
        seedCategory("c1", "Groceries")
        val ai = ai(MockEngine { error("unexpected AI call") })
        seedTransaction(
            "t1",
            date = "2026-12-20",
            amountMinor = -1500,
            counterparty = "Mercadona",
            description = "Groceries weekly",
            version = 2,
        )

        val preview = LocalCategorization.categorize(store, ai, "t1", apply = false)
        assertEquals(
            AICategorizeDto(
                transactionId = "t1",
                categoryId = "c1",
                categoryName = "Groceries",
                confidence = 60,
                source = "history",
                applied = false,
            ),
            preview,
        )
        assertNull(store.transaction("t1")!!.categoryId)
        assertTrue(store.outboxForEntity("t1").isEmpty())
        assertTrue(store.allCategoryRules().isEmpty())

        val stamp = "2026-12-29T12:00:00Z"
        val applied = LocalCategorization.categorize(
            store,
            ai,
            "t1",
            apply = true,
            now = { stamp },
        )
        assertEquals(true, applied.applied)
        assertEquals("c1", applied.categoryId)
        assertEquals("Groceries", applied.categoryName)
        assertEquals(60, applied.confidence)
        assertEquals("history", applied.source)

        val row = store.transaction("t1")!!
        assertEquals("c1", row.categoryId)
        assertEquals(stamp, row.updatedAt)

        val rule = store.categoryRuleByPattern("mercadona")
        assertNotNull(rule)
        assertEquals("c1", rule?.categoryId)
        assertEquals(stamp, rule?.createdAt)

        val outbox = store.outboxForEntity("t1").single()
        assertEquals("update", outbox.op)
        assertEquals(2, outbox.baseVersion)
        val payload = Json.parseToJsonElement(outbox.payloadJson).jsonObject
        assertEquals("c1", payload["category_id"]?.jsonPrimitive?.contentOrNull)
        assertEquals("a1", payload["account_id"]?.jsonPrimitive?.content)
        assertEquals("2026-12-20", payload["date"]?.jsonPrimitive?.content)
        assertEquals(-1500L, payload["amount_minor"]?.jsonPrimitive?.content?.toLong())
        assertEquals("EUR", payload["currency"]?.jsonPrimitive?.content)
        assertEquals("Mercadona", payload["counterparty"]?.jsonPrimitive?.content)
        assertEquals("Groceries weekly", payload["description"]?.jsonPrimitive?.content)
        assertEquals(setOf("account_id", "date", "amount_minor", "currency", "counterparty", "description", "category_id", "notes", "external_id"), payload.keys)

        // The learned rule now wins for another transaction of the counterparty.
        val second = seedTransaction(
            "t2",
            date = "2026-12-21",
            amountMinor = -2000,
            counterparty = "Mercadona",
        )
        assertEquals(
            LocalCategorization.Suggestion("c1", "Groceries", 95, "rule"),
            LocalCategorization.suggest(store, ai, second),
        )

        val missing = runCatching {
            LocalCategorization.categorize(store, ai, "missing", apply = false)
        }.exceptionOrNull()
        assertTrue(missing is IllegalArgumentException)
        assertEquals("transaction not found", missing?.message)

        val none = seedTransaction(
            "t3",
            date = "2026-12-22",
            amountMinor = -500,
            counterparty = "Zzz",
            description = "Nothing",
        )
        assertEquals(
            AICategorizeDto(
                transactionId = "t3",
                categoryId = null,
                categoryName = null,
                confidence = 0,
                source = "none",
                applied = false,
            ),
            LocalCategorization.categorize(store, ai, none.id, apply = true),
        )
        assertNull(store.transaction("t3")!!.categoryId)
        assertTrue(store.outboxForEntity("t3").isEmpty())
    }

    @Test
    fun categorizeBulkOrdersByDateThenIdAppliesLimitAndCountsRemaining() = runTest {
        seedCategory("c1", "Groceries")
        val ai = ai(MockEngine { error("unexpected AI call") })
        val ruleSource = seedTransaction(
            "seed",
            date = "2026-01-01",
            amountMinor = -100,
            counterparty = "Metro",
            categoryId = "c1",
        )
        LocalCategorization.learnManualRule(store, ruleSource, "c1")
        seedTransaction(
            "m-old",
            date = "2026-12-01",
            amountMinor = -100,
            counterparty = "Metro",
        )
        seedTransaction(
            "m-1",
            date = "2026-12-20",
            amountMinor = -100,
            counterparty = "Metro",
        )
        seedTransaction(
            "m-2",
            date = "2026-12-20",
            amountMinor = -100,
            counterparty = "Metro",
        )
        seedTransaction(
            "m-cat",
            date = "2026-12-25",
            amountMinor = -100,
            counterparty = "Other",
            categoryId = "c1",
        )
        seedTransaction(
            "m-transfer",
            date = "2026-12-25",
            amountMinor = -100,
            counterparty = "Bank",
            transferId = "transfer-1",
        )
        seedTransaction(
            "m-deleted",
            date = "2026-12-25",
            amountMinor = -100,
            counterparty = "Bank",
            deletedAt = "2026-12-26T00:00:00Z",
        )

        val preview = LocalCategorization.categorizeBulk(store, ai, apply = false, limit = 2)
        assertEquals(listOf("m-2", "m-1"), preview.items.map { it.transactionId })
        assertEquals(0, preview.applied)
        assertEquals(3, preview.remainingUncategorized)
        assertTrue(preview.items.all { !it.applied })
        assertTrue(
            preview.items.all {
                it.categoryId == "c1" && it.categoryName == "Groceries" &&
                    it.confidence == 95 && it.source == "rule"
            },
        )
        assertNull(store.transaction("m-2")!!.categoryId)
        assertTrue(store.outboxForEntity("m-2").isEmpty())

        val appliedResult = LocalCategorization.categorizeBulk(
            store,
            ai,
            apply = true,
            limit = 1,
            now = { "2026-12-29T12:00:00Z" },
        )
        assertEquals(listOf("m-2"), appliedResult.items.map { it.transactionId })
        assertEquals(1, appliedResult.applied)
        assertEquals(2, appliedResult.remainingUncategorized)
        assertTrue(appliedResult.items.single().applied)
        assertEquals("c1", store.transaction("m-2")!!.categoryId)
        assertNull(store.transaction("m-1")!!.categoryId)

        // Remaining uncategorized live non-transfer rows are m-1 and m-old.
        val rest = LocalCategorization.categorizeBulk(store, ai, apply = false, limit = 20)
        assertEquals(listOf("m-1", "m-old"), rest.items.map { it.transactionId })
        assertEquals(2, rest.remainingUncategorized)

        assertEquals(
            "request validation failed",
            failureMessage { LocalCategorization.categorizeBulk(store, ai, apply = false, limit = 0) },
        )
        assertEquals(
            "request validation failed",
            failureMessage { LocalCategorization.categorizeBulk(store, ai, apply = false, limit = 101) },
        )
    }

    // --- manual bulk categorize --------------------------------------------

    @Test
    fun bulkCategorizeUpdatesSkipsClearsLearnsAndValidates() = runTest {
        seedCategory("c1", "Groceries")
        seedCategory("c2", "Salary", "income")
        seedTransaction(
            "t1",
            amountMinor = -1000,
            counterparty = "Mercadona",
            description = "desc-1",
            notes = "note-1",
            version = 1,
        )
        seedTransaction(
            "t2",
            amountMinor = -2000,
            counterparty = "Lidl",
            categoryId = "c1",
            version = 3,
        )
        seedTransaction(
            "t3",
            amountMinor = -3000,
            counterparty = "Deleted",
            deletedAt = "2026-12-26T00:00:00Z",
        )
        seedTransaction(
            "t-income",
            amountMinor = 5000,
            counterparty = "Employer",
            version = 1,
        )
        val stamp = "2026-12-29T12:00:00Z"
        val later = "2026-12-29T12:05:00Z"

        // Request validation bounds match the server's 400 envelope message.
        assertEquals(
            "request validation failed",
            failureMessage { LocalCategorization.bulkCategorize(store, emptyList(), "c1") },
        )
        assertEquals(
            "request validation failed",
            failureMessage {
                LocalCategorization.bulkCategorize(store, List(501) { "t$it" }, "c1")
            },
        )
        assertEquals(
            "category not found",
            failureMessage { LocalCategorization.bulkCategorize(store, listOf("t1"), "missing") },
        )

        // Category kind/sign is validated before writing anything.
        assertEquals(
            "income categories require a positive amount",
            failureMessage { LocalCategorization.bulkCategorize(store, listOf("t1"), "c2") },
        )
        assertEquals(
            "expense categories require a negative amount",
            failureMessage {
                LocalCategorization.bulkCategorize(store, listOf("t-income"), "c1")
            },
        )
        assertEquals(
            "income categories require a positive amount",
            failureMessage {
                LocalCategorization.bulkCategorize(store, listOf("t1", "t-income"), "c2")
            },
        )
        assertNull(store.transaction("t1")!!.categoryId)
        assertTrue(store.outboxForEntity("t1").isEmpty())

        val result = LocalCategorization.bulkCategorize(
            store,
            listOf("t1", "missing", "t2", "t3"),
            "c1",
            now = { stamp },
        )
        assertEquals(2, result.updated)
        assertEquals(listOf("missing", "t3"), result.skipped)
        assertEquals("c1", store.transaction("t1")!!.categoryId)
        assertEquals(stamp, store.transaction("t1")!!.updatedAt)
        assertEquals("c1", store.transaction("t2")!!.categoryId)

        // Rules learned for each updated counterparty.
        assertEquals("c1", store.categoryRuleByPattern("mercadona")?.categoryId)
        assertEquals("c1", store.categoryRuleByPattern("lidl")?.categoryId)

        val out1 = store.outboxForEntity("t1").single()
        assertEquals("update", out1.op)
        assertEquals(1, out1.baseVersion)
        val payload1 = Json.parseToJsonElement(out1.payloadJson).jsonObject
        assertEquals("c1", payload1["category_id"]?.jsonPrimitive?.contentOrNull)
        assertEquals("desc-1", payload1["description"]?.jsonPrimitive?.contentOrNull)
        assertEquals("note-1", payload1["notes"]?.jsonPrimitive?.contentOrNull)
        val out2 = store.outboxForEntity("t2").single()
        assertEquals("update", out2.op)
        assertEquals(3, out2.baseVersion)

        // Clearing the category coalesces the outbox update and keeps the rule.
        val cleared = LocalCategorization.bulkCategorize(
            store,
            listOf("t1"),
            null,
            now = { later },
        )
        assertEquals(1, cleared.updated)
        assertTrue(cleared.skipped.isEmpty())
        assertNull(store.transaction("t1")!!.categoryId)
        assertEquals(later, store.transaction("t1")!!.updatedAt)
        val out1After = store.outboxForEntity("t1").single()
        assertEquals(out1.mutationId, out1After.mutationId)
        assertEquals("update", out1After.op)
        val payload1After = Json.parseToJsonElement(out1After.payloadJson).jsonObject
        assertEquals(JsonNull, payload1After["category_id"])
        assertEquals("c1", store.categoryRuleByPattern("mercadona")?.categoryId)

        // Like the server route, manual bulk categorize does not skip transfer legs.
        seedTransaction(
            "t-transfer",
            amountMinor = -400,
            counterparty = "Bank",
            transferId = "transfer-1",
        )
        val transferResult = LocalCategorization.bulkCategorize(
            store,
            listOf("t-transfer"),
            "c1",
            now = { stamp },
        )
        assertEquals(1, transferResult.updated)
        assertTrue(transferResult.skipped.isEmpty())
        assertEquals("c1", store.transaction("t-transfer")!!.categoryId)
    }

    // --- setCategory outbox coalescing -------------------------------------

    @Test
    fun setCategoryKeepsCreatePayloadCoalescesUpdatesAndValidates() = runTest {
        seedAccount("a1", "Cash")
        seedCategory("c1", "Groceries")
        seedCategory("c2", "Dining")
        seedCategory("c3", "Salary", "income")
        val gate = SyncGate()
        val moves = MovesRepository(
            store,
            gate,
            now = { "2026-12-29T12:00:00Z" },
            nowMillis = { 1000L },
        )
        val id = moves.create(
            MoveInput(
                accountId = "a1",
                date = "2026-12-20",
                amountMinor = -1200,
                counterparty = "Cafe",
                description = "Latte",
                categoryId = null,
                notes = "n",
                source = "android",
            ),
        )
        val createdOutbox = store.outboxForEntity(id).single()
        assertEquals("create", createdOutbox.op)
        assertEquals(0, createdOutbox.baseVersion)

        LocalCategorization.setCategory(
            store,
            id,
            "c1",
            now = { "2026-12-29T12:01:00Z" },
        )
        val updated = store.transaction(id)!!
        assertEquals("c1", updated.categoryId)
        assertEquals("2026-12-29T12:01:00Z", updated.updatedAt)
        assertEquals("2026-12-29T12:00:00Z", updated.createdAt)
        val afterCreate = store.outboxForEntity(id).single()
        assertEquals("create", afterCreate.op)
        assertEquals(createdOutbox.mutationId, afterCreate.mutationId)
        assertEquals(0, afterCreate.baseVersion)
        val createPayload = Json.parseToJsonElement(afterCreate.payloadJson).jsonObject
        assertEquals("android", createPayload["source"]?.jsonPrimitive?.contentOrNull)
        assertEquals("c1", createPayload["category_id"]?.jsonPrimitive?.contentOrNull)
        assertEquals("Cafe", createPayload["counterparty"]?.jsonPrimitive?.contentOrNull)
        assertEquals("Latte", createPayload["description"]?.jsonPrimitive?.contentOrNull)
        assertEquals("n", createPayload["notes"]?.jsonPrimitive?.contentOrNull)

        LocalCategorization.setCategory(store, id, "c2", now = { "2026-12-29T12:02:00Z" })
        val afterSecond = store.outboxForEntity(id).single()
        assertEquals(createdOutbox.mutationId, afterSecond.mutationId)
        assertEquals("create", afterSecond.op)
        val secondPayload = Json.parseToJsonElement(afterSecond.payloadJson).jsonObject
        assertEquals("c2", secondPayload["category_id"]?.jsonPrimitive?.contentOrNull)

        // Row without open mutations queues one full update against row.version.
        seedTransaction(
            "t2",
            date = "2026-12-21",
            amountMinor = -900,
            counterparty = "Store",
            description = "Desc",
            notes = "Notes",
            externalId = "ext-1",
            version = 4,
        )
        LocalCategorization.setCategory(
            store,
            "t2",
            "c1",
            now = { "2026-12-29T12:03:00Z" },
        )
        val queued = store.outboxForEntity("t2").single()
        assertEquals("update", queued.op)
        assertEquals(4, queued.baseVersion)
        val queuedPayload = Json.parseToJsonElement(queued.payloadJson).jsonObject
        assertEquals(
            setOf(
                "account_id",
                "date",
                "amount_minor",
                "currency",
                "counterparty",
                "description",
                "category_id",
                "notes",
                "external_id",
            ),
            queuedPayload.keys,
        )
        assertEquals("c1", queuedPayload["category_id"]?.jsonPrimitive?.contentOrNull)
        assertEquals(JsonNull, queuedPayload["external_id"])
        assertTrue(!queuedPayload.containsKey("source"))

        LocalCategorization.setCategory(
            store,
            "t2",
            "c2",
            now = { "2026-12-29T12:04:00Z" },
        )
        val coalesced = store.outboxForEntity("t2").single()
        assertEquals(queued.mutationId, coalesced.mutationId)
        assertEquals("update", coalesced.op)
        assertEquals(4, coalesced.baseVersion)
        val coalescedPayload = Json.parseToJsonElement(coalesced.payloadJson).jsonObject
        assertEquals("c2", coalescedPayload["category_id"]?.jsonPrimitive?.contentOrNull)

        // A conflicting open mutation blocks local edits like MovesRepository.
        store.putOutbox(coalesced.copy(state = OutboxMutationEntity.STATE_CONFLICT))
        val conflict = runCatching {
            LocalCategorization.setCategory(store, "t2", "c1")
        }.exceptionOrNull()
        assertTrue(conflict is IllegalStateException)
        assertEquals("Resolve the conflict on this move first", conflict?.message)

        // Server validation messages for missing rows/categories and kind/sign.
        seedTransaction("t3", amountMinor = 500, counterparty = "Salary")
        seedTransaction("t4", amountMinor = -500, counterparty = "Shop")
        assertEquals(
            "transaction not found",
            failureMessage { LocalCategorization.setCategory(store, "missing", "c1") },
        )
        assertEquals(
            "category not found",
            failureMessage { LocalCategorization.setCategory(store, "t4", "missing") },
        )
        assertEquals(
            "expense categories require a negative amount",
            failureMessage { LocalCategorization.setCategory(store, "t3", "c1") },
        )
        assertEquals(
            "income categories require a positive amount",
            failureMessage { LocalCategorization.setCategory(store, "t4", "c3") },
        )
        val deleted = seedTransaction(
            "t5",
            amountMinor = -100,
            counterparty = "Old",
            deletedAt = "2026-12-26T00:00:00Z",
        )
        assertEquals(
            "transaction not found",
            failureMessage { LocalCategorization.setCategory(store, deleted.id, "c1") },
        )
    }

    private fun openAiResponse(content: String): String = buildJsonObject {
        put("model", "gpt-4.1-mini")
        putJsonArray("choices") {
            add(buildJsonObject {
                putJsonObject("message") {
                    put("role", "assistant")
                    put("content", content)
                }
                put("finish_reason", "stop")
            })
        }
        putJsonObject("usage") {
            put("prompt_tokens", 10)
            put("completion_tokens", 5)
            put("total_tokens", 15)
        }
    }.toString()

    private companion object {
        const val LocalCategorizationSystemPrompt =
            "You suggest one expense category for a transaction. Choose only from the\n" +
                "provided categories. Return JSON only. If none fits, return category_id null and confidence 0."
    }
}
