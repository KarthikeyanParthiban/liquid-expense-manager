package com.expensemanager.app.parser.category

import com.expensemanager.app.core.model.Category
import com.expensemanager.app.core.model.MerchantRule
import com.expensemanager.app.core.model.TransactionType
import com.expensemanager.app.ml.OnDeviceMerchantClassifier
import com.expensemanager.app.parser.BankPatterns
import com.expensemanager.app.parser.CategoryClassifier
import com.expensemanager.app.parser.CategoryClassifier.CategorizationResult
import com.expensemanager.app.parser.MerchantNormalizer
import com.expensemanager.app.parser.pipeline.AmountPrior

/** Normalised inputs shared by every classification rule. */
data class ClassificationContext(
    val rawMerchant: String,
    /** Lower-cased, trimmed merchant / VPA. */
    val merchant: String,
    /** Original SMS body. */
    val messageBody: String,
    /** Lower-cased SMS body. */
    val body: String,
    val transactionType: TransactionType,
    val userRules: List<MerchantRule>,
    val amount: Double,
    val currency: String,
    val timestampMs: Long
) {
    /**
     * A purchase on a card ("INR 600 spent on YES BANK Card X1006 @UPI_LALITHA"). Credit-card
     * UPI can only pay merchants, so a card spend is never a person-to-person transfer, even
     * when the payee looks like a person's name.
     */
    val isCardSpend: Boolean by lazy { CARD_SPEND.containsMatchIn(messageBody) }

    companion object {
        private val CARD_SPEND = Regex("""(?i)\bspent\b.{0,60}\bcard\b|\bcard\b.{0,60}\bspent\b|\bspent\s+(?:inr|rs\.?|usd|sgd|eur|gbp|aed)\b.{0,20}\n?.{0,30}card\s+no""", RegexOption.DOT_MATCHES_ALL)

        fun create(
            merchantOrVpa: String?,
            messageBody: String,
            transactionType: TransactionType,
            userRules: List<MerchantRule>,
            amount: Double,
            currency: String,
            timestampMs: Long
        ): ClassificationContext {
            val raw = merchantOrVpa?.trim() ?: ""
            return ClassificationContext(
                rawMerchant = raw,
                merchant = raw.lowercase(),
                messageBody = messageBody,
                body = messageBody.lowercase(),
                transactionType = transactionType,
                userRules = userRules,
                amount = amount,
                currency = currency,
                timestampMs = timestampMs
            )
        }
    }
}

/** One step of the classification pipeline. Returns null to let the next rule try. */
interface CategoryRule {
    val name: String
    fun evaluate(ctx: ClassificationContext): CategorizationResult?
}

private fun rule(name: String, block: (ClassificationContext) -> CategorizationResult?): CategoryRule =
    object : CategoryRule {
        override val name = name
        override fun evaluate(ctx: ClassificationContext) = block(ctx)
        override fun toString() = name
    }

private fun wordRegex(word: String) = Regex("""\b$word\b""", RegexOption.IGNORE_CASE)

/** True if [regex] matches either the merchant or the body. */
private fun ClassificationContext.mentions(regex: Regex) =
    regex.containsMatchIn(merchant) || regex.containsMatchIn(body)

object CategoryRules {

    /** 1. User-defined merchant rules take highest priority. */
    val UserRules = rule("User rules") { ctx ->
        if (ctx.merchant.isEmpty()) return@rule null
        ctx.userRules.firstOrNull { ctx.merchant.contains(it.merchantPattern.lowercase()) }
            ?.let { CategorizationResult(it.category, "User Custom Rule: '${it.merchantPattern}'") }
    }

    /** 1b. MCC code from the card network — ground truth when present. */
    val Mcc = rule("MCC code") { ctx ->
        val mcc = BankPatterns.extractMcc(ctx.messageBody) ?: return@rule null
        val category = BankPatterns.mccToCategory(mcc)
        if (category != null && category != Category.OTHERS) {
            CategorizationResult(category, "MCC $mcc → ${category.displayName}")
        } else null
    }

    /** 2. Card bill payments, BNPL repayments, cash withdrawals and inter-account transfers. */
    val SettlementOrTransfer = rule("Settlement / transfer") { ctx ->
        val body = ctx.body
        val merchant = ctx.merchant
        val type = ctx.transactionType
        val matches = type == TransactionType.CARD_SETTLEMENT ||
            type == TransactionType.CASH_WITHDRAWAL ||
            type == TransactionType.TRANSFER ||
            CategoryClassifier.CRED_WORD_REGEX.containsMatchIn(merchant) ||
            CategoryClassifier.CRED_WORD_REGEX.containsMatchIn(body) ||
            CategoryClassifier.BNPL_REGEX.containsMatchIn(merchant) ||
            CategoryClassifier.BNPL_REGEX.containsMatchIn(body) ||
            body.contains("cred club") ||
            body.contains("towards your credit card") ||
            body.contains("payment towards your credit card") ||
            body.contains("towards your card ending") ||
            (body.contains("received towards your") && body.contains("card")) ||
            (body.contains("payment of") && body.contains("received towards"))
        if (matches) CategorizationResult(Category.TRANSFERS, "Credit Card Bill Settlement / Transfer") else null
    }

    /** 3. Income: salary, dividends and interest. Cashback is deliberately not income. */
    private val FUND_RETURN = Regex("""(?i)\bmutual\s+funds?\b|\bredemption\b|\bmf\s+redemption\b""")

    val Income = rule("Income") { ctx ->
        if (ctx.transactionType != TransactionType.CREDIT) return@rule null
        val body = ctx.body
        when {
            // Money returning from a mutual fund is the user's own investment, not income
            FUND_RETURN.containsMatchIn(body) && !body.contains("dividend") ->
                CategorizationResult(Category.INVESTMENT, "Investment redemption credited")
            body.contains("salary") || body.contains("payroll") || body.contains("stipend") ||
                body.contains("bonus") || body.contains("remuneration") ->
                CategorizationResult(Category.SALARY_INCOME, "Income: Salary / Payroll keyword detected")
            body.contains("dividend") || body.contains("interest credited") ->
                CategorizationResult(Category.SALARY_INCOME, "Income: Dividend / Interest credited")
            body.contains("cashback") ->
                CategorizationResult(Category.OTHERS, "Income: Cashback credit (not categorised as salary)")
            else -> null
        }
    }

    /**
     * 4. Bank fees and charges. Runs before the keyword map so "amc" resolves here, not INVESTMENT.
     * Insurance premiums are intentionally excluded (they are INVESTMENT).
     */
    val FeesAndCharges = rule("Fees & charges") { ctx ->
        val body = ctx.body
        val matches = body.contains("annual fee") || body.contains("late fee") || body.contains("penalty") ||
            body.contains("forex markup") || body.contains("gst on charges") ||
            body.contains("interest charge") || body.contains("mandate return") ||
            body.contains("ecs return") || body.contains("annual maintenance charge") ||
            body.contains("amc charge")
        if (matches) CategorizationResult(Category.FEES_CHARGES, "Banking Fees / Surcharge detected") else null
    }

    // ── 4b. Loans & EMIs ──

    private val LOAN_MERCHANT = Regex("""(?i)\b(?:emi|loan|idfc\s*first|bajaj\s*fin\w*|home\s*credit|groww\s*credit|kreditbee|moneyview|money\s*view|navi\s*finserv|fullerton|tvs\s*credit|hdb\s*financial|l&t\s*finance|muthoot)\b""")
    private val LOAN_BODY = Regex("""(?i)(?:info:\s*emi\b|\bemi\s+\d{5,}|\bemi\s+(?:of|for|amount)\s+(?:rs|inr|₹)|\bloan\s+(?:emi|repayment|a/c|account|instal?lment)|towards\s+[\w\s]{0,30}(?:finance|loan|idfc\s*first)|\bach\s*d-?\s*[\w\s]{0,20}(?:finance|loan))""")

    /** 4b. Loan repayments and EMIs (merchant names a lender, or the body describes an EMI debit). */
    val LoansAndEmi = rule("Loans & EMI") { ctx ->
        if (ctx.transactionType == TransactionType.CREDIT) return@rule null
        when {
            ctx.merchant.isNotEmpty() && LOAN_MERCHANT.containsMatchIn(ctx.merchant) ->
                CategorizationResult(Category.LOANS_EMI, "Loan / EMI: lender '${ctx.rawMerchant}'")
            LOAN_BODY.containsMatchIn(ctx.messageBody) ->
                CategorizationResult(Category.LOANS_EMI, "Loan / EMI: EMI debit")
            else -> null
        }
    }

    // ── 5. Brand disambiguation: multi-vertical brands resolved by context ──

    private val AMAZON = wordRegex("amazon")
    val Amazon = rule("Brand: Amazon") { ctx ->
        if (!ctx.mentions(AMAZON)) return@rule null
        val (body, merchant) = ctx.body to ctx.merchant
        when {
            body.contains("fresh") || body.contains("pantry") ||
                merchant.contains("fresh") || merchant.contains("pantry") ->
                CategorizationResult(Category.GROCERIES, "Context: Amazon Fresh / Pantry")
            body.contains("prime") || merchant.contains("prime") ||
                body.contains("kindle") || body.contains("audible") ->
                CategorizationResult(Category.ENTERTAINMENT, "Context: Amazon Prime / Digital")
            body.contains("pay later") || merchant.contains("pay later") ->
                CategorizationResult(Category.TRANSFERS, "Context: Amazon Pay Later Repayment")
            body.contains("bill") || body.contains("recharge") ||
                body.contains("electricity") || body.contains("dth") || body.contains("gas") ->
                CategorizationResult(Category.BILLS_UTILITIES, "Context: Amazon Pay Utility Bill")
            else -> CategorizationResult(Category.SHOPPING, "Merchant: Amazon Shopping")
        }
    }

    private val SWIGGY = wordRegex("swiggy")
    val Swiggy = rule("Brand: Swiggy") { ctx ->
        if (!ctx.mentions(SWIGGY)) return@rule null
        val (body, merchant) = ctx.body to ctx.merchant
        when {
            body.contains("instamart") || merchant.contains("instamart") ->
                CategorizationResult(Category.GROCERIES, "Context: Swiggy Instamart")
            body.contains("dineout") || merchant.contains("dineout") ->
                CategorizationResult(Category.FOOD, "Context: Swiggy Dineout")
            body.contains("genie") || merchant.contains("genie") ->
                CategorizationResult(Category.TRANSPORT, "Context: Swiggy Genie Courier")
            else -> CategorizationResult(Category.FOOD, "Merchant: Swiggy Food Delivery")
        }
    }

    private val ZOMATO = wordRegex("zomato")
    val Zomato = rule("Brand: Zomato") { ctx ->
        if (!ctx.mentions(ZOMATO)) return@rule null
        val (body, merchant) = ctx.body to ctx.merchant
        when {
            body.contains("blinkit") || merchant.contains("blinkit") ||
                body.contains("hyperpure") || merchant.contains("hyperpure") ->
                CategorizationResult(Category.GROCERIES, "Context: Zomato Blinkit / Hyperpure")
            body.contains("dining") || body.contains("gold") ->
                CategorizationResult(Category.FOOD, "Context: Zomato Dining")
            else -> CategorizationResult(Category.FOOD, "Merchant: Zomato Food Delivery")
        }
    }

    private val FLIPKART = wordRegex("flipkart")
    val Flipkart = rule("Brand: Flipkart") { ctx ->
        if (!ctx.mentions(FLIPKART)) return@rule null
        val (body, merchant) = ctx.body to ctx.merchant
        when {
            body.contains("minutes") || body.contains("grocery") ||
                body.contains("supermart") || merchant.contains("minutes") ->
                CategorizationResult(Category.GROCERIES, "Context: Flipkart Grocery / Minutes")
            body.contains("travel") || body.contains("flight") || body.contains("hotel") ->
                CategorizationResult(Category.TRANSPORT, "Context: Flipkart Travel")
            body.contains("pay later") || merchant.contains("pay later") ->
                CategorizationResult(Category.TRANSFERS, "Context: Flipkart Pay Later Repayment")
            else -> CategorizationResult(Category.SHOPPING, "Merchant: Flipkart Shopping")
        }
    }

    private val TATA = wordRegex("tata")
    val Tata = rule("Brand: Tata") { ctx ->
        if (!ctx.mentions(TATA)) return@rule null
        val (body, merchant) = ctx.body to ctx.merchant
        when {
            merchant.contains("1mg") || body.contains("1mg") ->
                CategorizationResult(Category.HEALTHCARE, "Context: Tata 1mg Pharmacy")
            merchant.contains("play") || merchant.contains("power") ||
                body.contains("tata play") || body.contains("tata power") || body.contains("tata sky") ->
                CategorizationResult(Category.BILLS_UTILITIES, "Context: Tata Utility")
            merchant.contains("motors") || body.contains("tata motors") || body.contains("ev charging") ->
                CategorizationResult(Category.TRANSPORT, "Context: Tata Motors / EV")
            merchant.contains("capital") || merchant.contains("mutual") ||
                body.contains("tata mutual") || body.contains("tata aia") ->
                CategorizationResult(Category.INVESTMENT, "Context: Tata Capital / Insurance / Mutual Fund")
            else -> CategorizationResult(Category.SHOPPING, "Merchant: Tata Shopping / Neu")
        }
    }

    private val JIO = wordRegex("jio")
    val Jio = rule("Brand: Jio") { ctx ->
        val (body, merchant) = ctx.body to ctx.merchant
        // Guard: 'ajio' must NOT match
        val hasJio = !merchant.contains("ajio") && !body.contains("ajio") &&
            (ctx.mentions(JIO) || merchant.startsWith("jio") || body.contains("jiofiber") ||
                body.contains("jiomart") || body.contains("jiocinema"))
        if (!hasJio) return@rule null
        when {
            merchant.contains("mart") || body.contains("jiomart") || body.contains("jio mart") ->
                CategorizationResult(Category.GROCERIES, "Context: JioMart")
            merchant.contains("cinema") || merchant.contains("hotstar") ||
                body.contains("jiocinema") || body.contains("jiohotstar") ->
                CategorizationResult(Category.ENTERTAINMENT, "Context: JioCinema / Media")
            merchant.contains("bp") || body.contains("jio-bp") || body.contains("jio bp") ->
                CategorizationResult(Category.TRANSPORT, "Context: Jio-bp Fuel")
            else -> CategorizationResult(Category.BILLS_UTILITIES, "Context: Jio Telecom / Fiber Recharge")
        }
    }

    private val GOOGLE = wordRegex("google")
    val Google = rule("Brand: Google") { ctx ->
        if (!ctx.mentions(GOOGLE)) return@rule null
        val (body, merchant) = ctx.body to ctx.merchant
        when {
            merchant.contains("play") || body.contains("google play") || body.contains("youtube") ->
                CategorizationResult(Category.ENTERTAINMENT, "Context: Google Play / YouTube")
            merchant.contains("cloud") || merchant.contains("workspace") || body.contains("google cloud") ->
                CategorizationResult(Category.BILLS_UTILITIES, "Context: Google Cloud / Workspace")
            body.contains("google india digital") ->
                CategorizationResult(Category.BILLS_UTILITIES, "Context: Google India Digital Services")
            else -> CategorizationResult(Category.BILLS_UTILITIES, "Context: Google Digital Services")
        }
    }

    private val APPLE = wordRegex("apple")
    val Apple = rule("Brand: Apple") { ctx ->
        if (!ctx.mentions(APPLE)) return@rule null
        val (body, merchant) = ctx.body to ctx.merchant
        when {
            body.contains("services") || body.contains("music") || body.contains("icloud") ||
                body.contains("app store") || body.contains("itunes") || body.contains("tv+") ||
                body.contains("apple tv") || body.contains("apple.com") ||
                merchant.contains("tv") || merchant.contains("music") ->
                CategorizationResult(Category.ENTERTAINMENT, "Context: Apple Digital Subscription")
            else -> CategorizationResult(Category.SHOPPING, "Merchant: Apple Store / Hardware")
        }
    }

    // ── 6–8. Keyword dictionary matching ──

    private val VPA_GATEWAY_SUFFIX =
        Regex("""(?i)\.(?:rzp|payu|billdesk|ccavenue|pos|online|store|ecom|merchant|upi|app|retail|corp|ind|pvtltd)""")
    private val VPA_TOKEN_SPLIT = Regex("""[.\-_]""")

    /** 6. UPI VPA decomposition, e.g. "swiggy.rzp@icici" → "swiggy". */
    val VpaTokens = rule("UPI VPA tokens") { ctx ->
        if (!ctx.merchant.contains("@")) return@rule null
        val handle = ctx.merchant.substringBefore("@").replace(VPA_GATEWAY_SUFFIX, "")
        handle.split(VPA_TOKEN_SPLIT).filter { it.length >= 3 }.firstNotNullOfOrNull { token ->
            CategoryClassifier.matchKeywords(token)?.let {
                CategorizationResult(it.first, "UPI VPA handle matched: '${it.second}' in '${ctx.rawMerchant}'")
            }
        }
    }

    /** 7. Merchant name against the keyword dictionary, then normalised candidates. */
    val MerchantKeywords = rule("Merchant keywords") { ctx ->
        if (ctx.merchant.isEmpty()) return@rule null
        CategoryClassifier.matchKeywords(ctx.merchant)?.let {
            return@rule CategorizationResult(it.first, "Merchant keyword matched: '${it.second}'")
        }
        // 7b. Strip order IDs, gateway prefixes and numeric suffixes
        MerchantNormalizer.candidates(ctx.rawMerchant)
            .filter { it.lowercase() != ctx.merchant }
            .firstNotNullOfOrNull { candidate ->
                CategoryClassifier.matchKeywords(candidate.lowercase())?.let {
                    CategorizationResult(it.first, "Normalized merchant '$candidate' keyword matched: '${it.second}'")
                }
            }
    }

    /** 8. SMS body against the keyword dictionary. */
    val BodyKeywords = rule("Body keywords") { ctx ->
        CategoryClassifier.matchKeywords(ctx.body)?.let {
            CategorizationResult(it.first, "Body keyword matched: '${it.second}'")
        }
    }

    // ── 9. Peer-to-peer transfers ──

    private val P2P_SENT_REGEX =
        Regex("""sent\s+(?:rs\.?|inr)\s*[0-9,.]+\s+(?:from\s+.*?a/c.*?)?to\s+""", RegexOption.IGNORE_CASE)

    val PeerToPeer = rule("Peer-to-peer") { ctx ->
        if (ctx.isCardSpend) return@rule null
        val body = ctx.body
        val isP2p = body.contains("sent via upi to") ||
            body.contains("transferred to") ||
            body.contains("upi/p2a/") ||
            body.contains("sent to vpa") ||
            (body.contains("sent via upi") && body.contains("to ")) ||
            (body.contains("debited") && body.contains("by transfer of") && !body.contains("at ")) ||
            P2P_SENT_REGEX.containsMatchIn(body)
        if (isP2p) {
            CategorizationResult(Category.TRANSFERS, "Peer-to-Peer Transfer: '${ctx.rawMerchant.ifBlank { "Personal Transfer" }}'")
        } else null
    }

    private val UPI_PREFIX = Regex("""(?i)^upi_""")
    private val HUMAN_NAME = Regex("""^[A-Za-z\s.]+$""")
    private val WHITESPACE = Regex("""\s+""")

    /** 9b. YES Bank credit card "@UPI_First Last" format. */
    val UpiHumanName = rule("UPI human name") { ctx ->
        if (ctx.isCardSpend) return@rule null
        if (!ctx.body.contains("@upi_", ignoreCase = true) && !ctx.merchant.startsWith("upi_", ignoreCase = true)) {
            return@rule null
        }
        val clean = ctx.rawMerchant.replace(UPI_PREFIX, "").trim()
        if (clean.matches(HUMAN_NAME) && clean.split(WHITESPACE).size in 2..3) {
            CategorizationResult(Category.TRANSFERS, "Peer-to-Peer Transfer: '$clean'")
        } else null
    }

    // ── 10–12. Statistical fallbacks ──

    /** 10. On-device ML with category-aware confidence thresholds. */
    val MachineLearning = rule("On-device ML") { ctx ->
        val text = if (ctx.merchant.isNotBlank()) ctx.rawMerchant else ctx.messageBody
        val prediction = OnDeviceMerchantClassifier.predict(text) ?: return@rule null
        if (prediction.category == Category.OTHERS) return@rule null
        val threshold = when (prediction.category) {
            Category.FOOD, Category.GROCERIES, Category.TRANSPORT,
            Category.HEALTHCARE, Category.ENTERTAINMENT -> 0.42f
            Category.SHOPPING, Category.BILLS_UTILITIES -> 0.48f
            Category.INVESTMENT, Category.EDUCATION, Category.PERSONAL -> 0.50f
            else -> 0.55f
        }
        if (prediction.confidence >= threshold) {
            CategorizationResult(
                prediction.category,
                "On-Device ML Model (${(prediction.confidence * 100).toInt()}% confidence, threshold ${(threshold * 100).toInt()}%)"
            )
        } else null
    }

    /** 11. ML on the normalised merchant name, with stricter thresholds. */
    val NormalizedMachineLearning = rule("On-device ML (normalized)") { ctx ->
        if (ctx.merchant.isBlank()) return@rule null
        val normalized = MerchantNormalizer.normalize(ctx.rawMerchant) ?: return@rule null
        if (normalized.lowercase() == ctx.merchant) return@rule null
        val prediction = OnDeviceMerchantClassifier.predict(normalized) ?: return@rule null
        if (prediction.category == Category.OTHERS) return@rule null
        val threshold = when (prediction.category) {
            Category.FOOD, Category.GROCERIES, Category.TRANSPORT,
            Category.HEALTHCARE, Category.ENTERTAINMENT -> 0.52f
            else -> 0.62f
        }
        if (prediction.confidence >= threshold) {
            CategorizationResult(
                prediction.category,
                "On-Device ML (normalized '$normalized', ${(prediction.confidence * 100).toInt()}% confidence)"
            )
        } else null
    }

    /** 12. Amount + time-of-day prior: last-resort tiebreaker before OTHERS. */
    val AmountTimePrior = rule("Amount / time prior") { ctx ->
        if (ctx.amount <= 0.0) return@rule null
        val prior = AmountPrior.suggest(ctx.amount, ctx.currency, ctx.transactionType, ctx.timestampMs)
        if (prior != null && prior.category != Category.OTHERS) CategorizationResult(prior.category, prior.reason) else null
    }

    /** The production order. Earlier rules win. */
    val DEFAULT_ORDER: List<CategoryRule> = listOf(
        UserRules,
        Mcc,
        SettlementOrTransfer,
        Income,
        FeesAndCharges,
        LoansAndEmi,
        Amazon, Swiggy, Zomato, Flipkart, Tata, Jio, Google, Apple,
        VpaTokens,
        MerchantKeywords,
        BodyKeywords,
        PeerToPeer,
        UpiHumanName,
        MachineLearning,
        NormalizedMachineLearning,
        AmountTimePrior
    )
}
