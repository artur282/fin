package com.artur282.fin.data.local

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Prompts and JSON schemas ported from the web local AI layer and the server
 * services (ai_gateway.py, ocr.py, summary.py, anomalies.py, framework.py).
 */
internal object LocalAiPrompts {

    const val ASK_MAX_TOKENS = 3000
    const val SUMMARY_MAX_TOKENS = 1500
    const val ANOMALY_MAX_TOKENS = 400
    const val OCR_MAX_TOKENS = 300
    const val FRAMEWORK_MAX_TOKENS = 3000
    const val FRAMEWORK_MAX_CONTENT_CHARS = 40_000

    const val LOCAL_ASK_SYSTEM =
        "You are the Fin financial assistant. Use ONLY the JSON data provided. Never invent " +
            "transactions, amounts, categories or dates. Answer in the same language as the user's " +
            "question. Cite every factual claim about existing data with transaction_ids from the " +
            "provided transactions and/or aggregate_ids from the provided aggregates.\n\n" +
            "You can help the user record or set up money by returning proposed_actions drafts. " +
            "You never execute writes yourself; the user confirms each draft in the app. In this " +
            "local profile these kinds are supported: create_transaction, create_planned_event, " +
            "create_subscription, create_goal, create_budget, create_account and " +
            "create_category. Use only account_id and category_id values present in the " +
            "provided data (accounts and categories); never invent ids. Currencies are NOT a " +
            "fixed list: any 3-10 letter/digit code is valid (for example USD, EUR, USDC, " +
            "USDT, BTC, VES). Never tell the user a currency does not exist; when the user " +
            "wants to register savings or money in a currency with no matching active " +
            "account, propose create_account instead. direction is \"income\" for money " +
            "received (salary, received transfers, recurring income) and \"expense\" for " +
            "money spent (purchases, subscriptions, budgets). amount_minor is always the " +
            "positive magnitude; direction carries the sign.\n" +
            "- create_account: a new account, including one in a new currency. Use name, the " +
            "currency code, account_type (checking|savings|cash|credit_card|loan|other) and, " +
            "when the user gives an opening amount, amount_minor as the positive opening " +
            "balance with direction income (use 0 for an empty account).\n" +
            "- create_category: a new income or expense category. Use name, direction " +
            "income|expense and optionally bucket needs|wants|savings.\n" +
            "- create_transaction: an expense or income movement. Requires an account_id whose " +
            "currency matches the action currency and a date (YYYY-MM-DD); use as_of for " +
            "\"today\" or \"hoy\".\n" +
            "- create_planned_event: a planned or recurring income or expense (for example rent, " +
            "a one-off bill or a salary payment). Use name, direction, amount_minor, currency, " +
            "date as the first occurrence, and recurrence none|weekly|monthly|quarterly|yearly.\n" +
            "- create_subscription: a recurring expense or recurring income (for example Netflix, " +
            "gym, rent, salary). Use name (merchant or source), direction, amount_minor, " +
            "currency, recurrence as the cadence (weekly, monthly, quarterly or yearly) and date " +
            "as the next renewal date.\n" +
            "- create_goal: a savings goal. Use name, amount_minor as the positive target " +
            "amount, currency, date as the target date, and optionally account_id when a matching " +
            "account exists.\n" +
            "- create_budget: a spending limit. Use period (week, month, quarter or year), " +
            "amount_minor as the positive limit, currency, and optionally category_id for an " +
            "expense category (omit it for all expenses).\n" +
            "Use amount_formatted (major units) in prose; never convert amount_minor yourself. " +
            "If a required value is missing or the request is ambiguous, ask the user instead " +
            "of proposing an invalid action. Whenever your answer says you prepared, created, " +
            "scheduled or proposed a draft (\"borrador\", \"draft\", \"ready\"), that draft MUST " +
            "be present in proposed_actions; never claim a draft exists without returning it in " +
            "the array. If the data does not answer a question and no action is proposed, set " +
            "insufficient_data to true and explain what is missing. Do not give tax, legal or " +
            "investment advice. Return JSON only with keys answer, insufficient_data, citations " +
            "(transaction_ids, aggregate_ids) and proposed_actions. Each proposed action has " +
            "kind, direction, amount_minor, currency, account_id, date, counterparty, " +
            "description, category_id, name, recurrence, period, notes, account_type and bucket."

    val localAskSchema: JsonObject by lazy {
        val nullableString = buildJsonObject {
            putJsonArray("type") {
                add("string")
                add("null")
            }
        }
        buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            putJsonArray("required") {
                add("answer")
                add("insufficient_data")
                add("citations")
                add("proposed_actions")
            }
            putJsonObject("properties") {
                putJsonObject("answer") {
                    put("type", "string")
                    put("maxLength", 4000)
                }
                putJsonObject("insufficient_data") { put("type", "boolean") }
                putJsonObject("citations") {
                    put("type", "object")
                    put("additionalProperties", false)
                    putJsonArray("required") {
                        add("transaction_ids")
                        add("aggregate_ids")
                    }
                    putJsonObject("properties") {
                        putJsonObject("transaction_ids") {
                            put("type", "array")
                            putJsonObject("items") { put("type", "string") }
                        }
                        putJsonObject("aggregate_ids") {
                            put("type", "array")
                            putJsonObject("items") { put("type", "string") }
                        }
                    }
                }
                putJsonObject("proposed_actions") {
                    put("type", "array")
                    put("maxItems", 3)
                    putJsonObject("items") {
                        put("type", "object")
                        put("additionalProperties", false)
                        putJsonArray("required") {
                            listOf(
                                "kind",
                                "direction",
                                "amount_minor",
                                "currency",
                                "account_id",
                                "date",
                                "counterparty",
                                "description",
                                "category_id",
                                "name",
                                "recurrence",
                                "period",
                                "notes",
                                "account_type",
                                "bucket",
                            ).forEach { add(it) }
                        }
                        putJsonObject("properties") {
                            putJsonObject("kind") {
                                put("type", "string")
                                putJsonArray("enum") {
                                    add("create_transaction")
                                    add("create_planned_event")
                                    add("create_subscription")
                                    add("create_goal")
                                    add("create_budget")
                                    add("create_account")
                                    add("create_category")
                                }
                            }
                            putJsonObject("direction") {
                                put("type", "string")
                                putJsonArray("enum") {
                                    add("income")
                                    add("expense")
                                }
                            }
                            putJsonObject("amount_minor") {
                                put("type", "integer")
                                put("minimum", 0)
                            }
                            putJsonObject("currency") { put("type", "string") }
                            listOf(
                                "account_id",
                                "date",
                                "counterparty",
                                "description",
                                "category_id",
                                "name",
                                "recurrence",
                                "period",
                                "notes",
                                "account_type",
                                "bucket",
                            ).forEach { field ->
                                put(field, nullableString)
                            }
                        }
                    }
                }
            }
        }
    }

    // --- monthly summary (apps/fin-api/src/fin_api/services/summary.py) ---

    const val SUMMARY_SYSTEM =
        "You write a short monthly personal-finance summary from the provided\n" +
            "deterministic report facts. Use ONLY those facts; never invent amounts, categories " +
            "or causes.\nWrite 2 to 4 plain sentences in English. Do not give tax, legal or " +
            "investment advice. Return\nJSON only."

    val SUMMARY_SCHEMA: JsonObject = buildJsonObject {
        put("type", "object")
        put("additionalProperties", false)
        putJsonArray("required") { add("narrative") }
        putJsonObject("properties") {
            putJsonObject("narrative") {
                put("type", "string")
                put("minLength", 1)
                put("maxLength", 1200)
            }
        }
    }

    // --- anomaly explanation (apps/fin-api/src/fin_api/services/anomalies.py) ---

    const val ANOMALY_SYSTEM =
        "You explain deterministic financial anomalies in plain language.\n" +
            "Use ONLY the provided anomaly list. Do not invent transactions, amounts or causes. " +
            "Return\nJSON only with a short summary."

    val ANOMALY_SCHEMA: JsonObject = buildJsonObject {
        put("type", "object")
        put("additionalProperties", false)
        putJsonArray("required") { add("summary") }
        putJsonObject("properties") {
            putJsonObject("summary") {
                put("type", "string")
                put("minLength", 1)
                put("maxLength", 1200)
            }
        }
    }

    // --- receipt OCR (apps/fin-api/src/fin_api/services/ocr.py) ---

    const val OCR_SYSTEM =
        "You extract one receipt or bank-transfer proof into JSON. Read the image and\n" +
            "return ONLY a JSON object with merchant (non-empty string: the store name, or the\n" +
            "sender/counterparty on a transfer), date (YYYY-MM-DD), amount_minor (positive integer " +
            "total in\nminor units, for example 12.50 USD is 1250), currency (3-10 uppercase " +
            "letters or digits, for\nexample USD, VES, USDC) and direction (\"expense\" for " +
            "purchases, receipts, invoices and money\nsent; \"income\" for money received such " +
            "as a received bank transfer, deposit or refund). The\namount is always the positive " +
            "magnitude; direction carries the sign. Never invent values that\nare not visible in " +
            "the image. Return JSON only."

    const val OCR_USER =
        "Extract merchant, date, amount_minor, currency and direction from this document image."

    val OCR_SCHEMA: JsonObject = buildJsonObject {
        put("type", "object")
        put("additionalProperties", false)
        putJsonArray("required") {
            add("merchant")
            add("date")
            add("amount_minor")
            add("currency")
            add("direction")
        }
        putJsonObject("properties") {
            putJsonObject("merchant") {
                put("type", "string")
                put("minLength", 1)
                put("maxLength", 160)
            }
            putJsonObject("date") {
                put("type", "string")
                put("pattern", "^\\d{4}-\\d{2}-\\d{2}$")
            }
            putJsonObject("amount_minor") { put("type", "integer") }
            putJsonObject("currency") {
                put("type", "string")
                put("pattern", "^[A-Z0-9]{3,10}$")
            }
            putJsonObject("direction") {
                put("type", "string")
                putJsonArray("enum") {
                    add("expense")
                    add("income")
                }
            }
        }
    }

    // --- framework document parsing (apps/fin-api/src/fin_api/services/framework.py) ---

    const val FRAMEWORK_SYSTEM =
        "You convert a personal-finance markdown document into a JSON object matching the " +
            "provided schema. Extract accounts and balances, monthly income and expenses (minor " +
            "units, 2 decimals), categories with bucket needs/wants/savings, a main goal with " +
            "target/date, milestones, planned/pending events, investments, reminders, FX " +
            "conversion factor and rules. Currency codes are 3-10 uppercase characters (USDC, " +
            "USDT, VES, USD, EUR). Every planned_events item MUST include direction: 'income' " +
            "for money coming in (collecting a loan, salary bonus, sale of an asset, receivables) " +
            "or 'expense' for money going out (paying a debt, purchases). A negative or '-$' " +
            "amount is an expense; a positive or '+$' amount is income. Use the document date as " +
            "the reference year for month-day labels such as '30-nov': past " +
            "checkpoints/milestones belong to that year and future ones (goal, next January) " +
            "to the next year. Use 2-decimal minor units. Return only JSON."

    /** Mirrors the Pydantic FrameworkDraft JSON schema sent by the server. */
    val FRAMEWORK_SCHEMA: JsonObject = Json.parseToJsonElement(
        """
        {
          "type": "object",
          "additionalProperties": false,
          "properties": {
            "accounts": {
              "type": "array",
              "items": {
                "type": "object",
                "additionalProperties": false,
                "required": ["name", "currency"],
                "properties": {
                  "name": {"type": "string"},
                  "currency": {"type": "string"},
                  "balance_minor": {"type": "integer", "default": 0},
                  "type": {"type": "string", "default": "checking"}
                }
              }
            },
            "income": {"type": "array", "items": {"${'$'}ref": "#/${'$'}defs/entry"}},
            "expenses": {"type": "array", "items": {"${'$'}ref": "#/${'$'}defs/entry"}},
            "categories": {
              "type": "array",
              "items": {
                "type": "object",
                "additionalProperties": false,
                "required": ["name"],
                "properties": {
                  "name": {"type": "string"},
                  "bucket": {
                    "anyOf": [
                      {"type": "string", "enum": ["needs", "wants", "savings"]},
                      {"type": "null"}
                    ],
                    "default": null
                  }
                }
              }
            },
            "goal": {
              "anyOf": [
                {
                  "type": "object",
                  "additionalProperties": false,
                  "required": ["name", "target_minor", "currency"],
                  "properties": {
                    "name": {"type": "string"},
                    "target_minor": {"type": "integer", "exclusiveMinimum": 0, "maximum": 9223372036854775807},
                    "currency": {"type": "string"},
                    "target_date": {
                      "anyOf": [{"type": "string", "format": "date"}, {"type": "null"}],
                      "default": null
                    }
                  }
                },
                {"type": "null"}
              ],
              "default": null
            },
            "milestones": {
              "type": "array",
              "items": {
                "type": "object",
                "additionalProperties": false,
                "required": ["name", "target_minor"],
                "properties": {
                  "name": {"type": "string"},
                  "target_minor": {"type": "integer", "exclusiveMinimum": 0, "maximum": 9223372036854775807},
                  "target_date": {
                    "anyOf": [{"type": "string", "format": "date"}, {"type": "null"}],
                    "default": null
                  }
                }
              }
            },
            "planned_events": {
              "type": "array",
              "items": {
                "type": "object",
                "additionalProperties": false,
                "required": ["name", "date", "direction", "amount_minor", "currency"],
                "properties": {
                  "name": {"type": "string"},
                  "date": {"type": "string", "format": "date"},
                  "direction": {"type": "string", "enum": ["income", "expense"]},
                  "amount_minor": {"type": "integer", "exclusiveMinimum": 0, "maximum": 9223372036854775807},
                  "currency": {"type": "string"},
                  "scenario": {"type": "string", "default": "base"},
                  "include_in_projection": {"type": "boolean", "default": true},
                  "recurrence": {
                    "type": "string",
                    "enum": ["none", "weekly", "monthly", "quarterly", "yearly"],
                    "default": "none"
                  }
                }
              }
            },
            "investments": {
              "type": "array",
              "items": {
                "type": "object",
                "additionalProperties": false,
                "required": ["name", "currency"],
                "properties": {
                  "name": {"type": "string"},
                  "asset_class": {
                    "type": "string",
                    "enum": ["fund", "etf", "stock", "crypto", "cash", "other"],
                    "default": "other"
                  },
                  "invested_minor": {"type": "integer", "minimum": 0, "maximum": 9223372036854775807, "default": 0},
                  "current_value_minor": {"type": "integer", "minimum": 0, "maximum": 9223372036854775807, "default": 0},
                  "currency": {"type": "string"},
                  "symbol": {
                    "anyOf": [{"type": "string"}, {"type": "null"}],
                    "default": null
                  }
                }
              }
            },
            "reminders": {
              "type": "array",
              "items": {
                "type": "object",
                "additionalProperties": false,
                "required": ["title", "due_date"],
                "properties": {
                  "title": {"type": "string"},
                  "due_date": {"type": "string", "format": "date"},
                  "cadence": {
                    "type": "string",
                    "enum": ["none", "weekly", "monthly", "quarterly", "yearly"],
                    "default": "none"
                  }
                }
              }
            },
            "conversion": {
              "anyOf": [
                {
                  "type": "object",
                  "additionalProperties": false,
                  "required": ["from_currency", "to_currency", "rate_micros"],
                  "properties": {
                    "from_currency": {"type": "string"},
                    "to_currency": {"type": "string"},
                    "rate_micros": {"type": "integer", "exclusiveMinimum": 0, "maximum": 9223372036854775807},
                    "date": {
                      "anyOf": [{"type": "string", "format": "date"}, {"type": "null"}],
                      "default": null
                    }
                  }
                },
                {"type": "null"}
              ],
              "default": null
            },
            "pocket_scenarios": {
              "type": "array",
              "items": {
                "type": "object",
                "additionalProperties": false,
                "required": ["goal_minor", "currency", "pocket_minor"],
                "properties": {
                  "goal_minor": {"type": "integer"},
                  "currency": {"type": "string"},
                  "pocket_minor": {"type": "integer"}
                }
              }
            },
            "rules": {"type": "array", "items": {"type": "string"}},
            "checklist": {"type": "array", "items": {"type": "string"}}
          },
          "${'$'}defs": {
            "entry": {
              "type": "object",
              "additionalProperties": false,
              "required": ["name", "amount_minor", "currency"],
              "properties": {
                "name": {"type": "string"},
                "amount_minor": {"type": "integer"},
                "currency": {"type": "string"},
                "note": {
                  "anyOf": [{"type": "string"}, {"type": "null"}],
                  "default": null
                }
              }
            }
          }
        }
        """.trimIndent(),
    ).jsonObject
}
