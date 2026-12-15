package com.artur282.fin.domain

import java.math.BigInteger
import java.time.LocalDate

/**
 * Integer-only FX conversion mirroring apps/fin-api/src/fin_api/services/fx.py.
 *
 * A rate is 1 from_currency = rate_micros / 1_000_000 to_currency. Direct and
 * reciprocal conversion use BigInteger arithmetic with half-away-from-zero
 * rounding, so there are no floats and no Long overflow in the product.
 */
object FxConversion {

    const val RATE_SCALE = 1_000_000L

    fun convertMinor(amountMinor: Long, rateMicros: Long, reciprocal: Boolean = false): Long {
        require(rateMicros > 0) { "rate_micros must be positive" }
        val amount = BigInteger.valueOf(amountMinor)
        val rate = BigInteger.valueOf(rateMicros)
        val scale = BigInteger.valueOf(RATE_SCALE)
        val numerator = if (reciprocal) amount.multiply(scale) else amount.multiply(rate)
        val denominator = if (reciprocal) rate else scale
        return divideHalfAway(numerator, denominator).longValueExact()
    }

    fun divideHalfAway(numerator: BigInteger, denominator: BigInteger): BigInteger {
        require(denominator.signum() > 0) { "denominator must be positive" }
        val half = denominator / BigInteger.valueOf(2)
        return if (numerator.signum() >= 0) {
            (numerator + half) / denominator
        } else {
            -((-numerator + half) / denominator)
        }
    }
}

/** One stored FX rate: 1 fromCurrency = rateMicros / 1_000_000 toCurrency. */
data class RateQuote(
    val fromCurrency: String,
    val toCurrency: String,
    val rateDate: LocalDate,
    val rateMicros: Long,
)

/**
 * The stored quote chosen for a conversion. When [reciprocal] is false the
 * quote converts fromCurrency -> toCurrency; when true it converts in reverse
 * (toCurrency -> fromCurrency), exactly like the API payload.
 */
data class ResolvedRate(
    val fromCurrency: String,
    val toCurrency: String,
    val rateDate: LocalDate,
    val rateMicros: Long,
    val reciprocal: Boolean = false,
)

/** Resolve the latest effective rate on a date: direct pair first, then reciprocal. */
class FxResolver(quotes: List<RateQuote>) {

    private val quotesByPair: Map<Pair<String, String>, List<RateQuote>>
    private val datesByPair: Map<Pair<String, String>, List<LocalDate>>

    init {
        val grouped = quotes.groupBy { it.fromCurrency to it.toCurrency }
        quotesByPair = grouped.mapValues { (_, items) -> items.sortedBy { it.rateDate } }
        datesByPair = quotesByPair.mapValues { (_, items) -> items.map { it.rateDate } }
    }

    fun resolve(fromCurrency: String, toCurrency: String, onDate: LocalDate): ResolvedRate? {
        if (fromCurrency == toCurrency) {
            return ResolvedRate(
                fromCurrency = fromCurrency,
                toCurrency = toCurrency,
                rateDate = onDate,
                rateMicros = FxConversion.RATE_SCALE,
                reciprocal = false,
            )
        }
        val direct = latest(fromCurrency to toCurrency, onDate)
        if (direct != null) {
            return ResolvedRate(
                fromCurrency = fromCurrency,
                toCurrency = toCurrency,
                rateDate = direct.rateDate,
                rateMicros = direct.rateMicros,
                reciprocal = false,
            )
        }
        val reverse = latest(toCurrency to fromCurrency, onDate)
        if (reverse != null) {
            return ResolvedRate(
                fromCurrency = toCurrency,
                toCurrency = fromCurrency,
                rateDate = reverse.rateDate,
                rateMicros = reverse.rateMicros,
                reciprocal = true,
            )
        }
        return null
    }

    fun convert(
        amountMinor: Long,
        fromCurrency: String,
        toCurrency: String,
        onDate: LocalDate,
    ): Pair<Long, ResolvedRate>? {
        val resolved = resolve(fromCurrency, toCurrency, onDate) ?: return null
        val converted = FxConversion.convertMinor(
            amountMinor,
            resolved.rateMicros,
            reciprocal = resolved.reciprocal,
        )
        return converted to resolved
    }

    private fun latest(pair: Pair<String, String>, onDate: LocalDate): RateQuote? {
        val dates = datesByPair[pair] ?: return null
        var low = 0
        var high = dates.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (dates[mid] <= onDate) {
                low = mid + 1
            } else {
                high = mid
            }
        }
        if (low == 0) return null
        return quotesByPair[pair]!![low - 1]
    }
}

/** Accumulates conversion counts and deduplicated applied rates for a response. */
class ConversionTracker {

    var converted: Int = 0
        private set

    var excluded: Int = 0
        private set

    private data class RateKey(
        val fromCurrency: String,
        val toCurrency: String,
        val rateDate: LocalDate,
        val reciprocal: Boolean,
    )

    private val rates = LinkedHashMap<RateKey, ResolvedRate>()

    fun recordConversion(rate: ResolvedRate) {
        converted += 1
        recordRate(rate)
    }

    fun recordExcluded() {
        excluded += 1
    }

    fun recordRate(rate: ResolvedRate) {
        rates.putIfAbsent(RateKey(rate.fromCurrency, rate.toCurrency, rate.rateDate, rate.reciprocal), rate)
    }

    fun appliedRates(): List<ResolvedRate> =
        rates.entries
            .sortedWith(
                compareBy(
                    { it.key.fromCurrency },
                    { it.key.toCurrency },
                    { it.key.rateDate },
                    { it.key.reciprocal },
                ),
            )
            .map { it.value }
}
