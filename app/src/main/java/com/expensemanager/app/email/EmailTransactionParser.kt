package com.expensemanager.app.email

import com.expensemanager.app.core.model.AccountBalanceUpdate
import com.expensemanager.app.core.model.AccountType
import com.expensemanager.app.core.model.Category
import com.expensemanager.app.core.model.MerchantRule
import com.expensemanager.app.core.model.ParsedSmsResult
import com.expensemanager.app.core.model.ParsingDiagnostics
import com.expensemanager.app.core.model.TransactionStatus
import com.expensemanager.app.core.model.TransactionType
import com.expensemanager.app.parser.BankPatterns
import com.expensemanager.app.parser.CategoryClassifier
import java.util.Locale
import java.util.regex.Pattern

object EmailTransactionParser {

    private val SENDER_DOMAIN_MAP = mapOf(
        "hdfcbank.net" to "HDFC Bank",
        "hdfcbank.com" to "HDFC Bank",
        "icicibank.com" to "ICICI Bank",
        "sbi.co.in" to "SBI",
        "sbicard.com" to "SBI Card",
        "axisbank.com" to "Axis Bank",
        "kotak.com" to "Kotak Mahindra Bank",
        "idfcfirstbank.com" to "IDFC FIRST Bank",
        "idfcbank.com" to "IDFC FIRST Bank",
        "americanexpress.com" to "American Express",
        "aexp.com" to "American Express",
        "indusind.com" to "IndusInd Bank",
        "rblbank.com" to "RBL Bank",
        "yesbank.in" to "Yes Bank",
        "yesbank.com" to "Yes Bank",
        "standardchartered.co.in" to "Standard Chartered",
        "sc.com" to "Standard Chartered",
        "federalbank.co.in" to "Federal Bank",
        "bankofbaroda.co.in" to "Bank of Baroda",
        "pnb.co.in" to "Punjab National Bank",
        "canarabank.com" to "Canara Bank",
        "unionbankofindia.com" to "Union Bank of India",
        "cred.club" to "CRED",
        "paytm.com" to "Paytm",
        "phonepe.com" to "PhonePe",
        "amazon.in" to "Amazon Pay",
        "swiggy.in" to "Swiggy",
        "zomato.com" to "Zomato",
        "uber.com" to "Uber",
        "olacabs.com" to "Ola",
        "apple.com" to "Apple"
    )

    private val SENDER_EMAIL_REGEX = Pattern.compile("""(?:<)?([A-Za-z0-9._%+-]+@([A-Za-z0-9.-]+\.[A-Za-z]{2,}))(?:>)?""")

    fun extractSenderEmailAndDomain(fromHeader: String): Pair<String, String>? {
        val matcher = SENDER_EMAIL_REGEX.matcher(fromHeader)
        if (matcher.find()) {
            val email = matcher.group(1)?.lowercase(Locale.ROOT) ?: ""
            val domain = matcher.group(2)?.lowercase(Locale.ROOT) ?: ""
            return Pair(email, domain)
        }
        return null
    }

    fun identifyInstitution(fromHeader: String, fullText: String): Pair<String, AccountType> {
        val emailDomainPair = extractSenderEmailAndDomain(fromHeader)
        if (emailDomainPair != null) {
            val domain = emailDomainPair.second
            for ((keyDomain, bankName) in SENDER_DOMAIN_MAP) {
                if (domain.endsWith(keyDomain)) {
                    val defaultType = if (domain.contains("sbicard") || bankName.contains("Card")) {
                        AccountType.CREDIT_CARD
                    } else {
                        AccountType.BANK_ACCOUNT
                    }
                    return Pair(bankName, defaultType)
                }
            }
        }

        val identified = BankPatterns.identifyBank(fromHeader, fullText)
        if (identified.name != "Bank Account" && identified.name.isNotEmpty()) {
            return Pair(identified.name, identified.defaultType)
        }

        return Pair("Bank / Card Alert", AccountType.BANK_ACCOUNT)
    }

    fun parse(
        messageId: String,
        fromHeader: String,
        subject: String,
        bodyText: String,
        timestamp: Long,
        userRules: List<MerchantRule> = emptyList()
    ): ParsedSmsResult? {
        val rawSubject = subject.trim()
        val rawBody = bodyText.trim()
        val composite = if (rawSubject.isNotEmpty()) "$rawSubject\n$rawBody" else rawBody

        if (composite.isBlank()) return null
        val lower = composite.lowercase(Locale.ROOT)

        // 1. Non-financial email filters (OTPs, account activations, marketing promos, newsletters)
        if (lower.contains("one time password") || lower.contains("verification code") ||
            lower.contains("login to your netbanking") || lower.contains("password has been reset") ||
            lower.contains("pre-approved loan") || lower.contains("apply for instant loan") ||
            lower.contains("congratulations! you are eligible") || lower.contains("newsletter") ||
            lower.contains("monthly statement is generated and password is") ||
            lower.contains("your e-statement for the month")
        ) {
            // Note: If an e-statement notification also contains "Minimum Amount Due" or executed payment, it will be handled
            if (!lower.contains("debited") && !lower.contains("credited") && !lower.contains("paid") && !lower.contains("spent")) {
                return null
            }
        }

        // 2. Extract Amount & Currency
        val currencyAmountPair = BankPatterns.extractCurrencyAndAmount(composite) ?: return null
        val amount = currencyAmountPair.first
        val currency = currencyAmountPair.second
        if (amount <= 0.0) return null

        // 3. Institution Resolution
        val (institutionName, defaultAccountType) = identifyInstitution(fromHeader, composite)

        // 4. Transaction Type
        val type = extractTransactionType(composite, lower)

        // 5. Account Mask
        val accountMask = extractAccountMask(composite)

        // 6. Merchant / Payee
        val merchant = extractMerchant(composite, fromHeader, institutionName)

        // 7. Reference ID
        val referenceId = extractReferenceId(composite) ?: messageId

        // 8. Balance After
        val balanceAfter = extractBalanceAfter(composite)

        // 9. Categorization
        val categorization = CategoryClassifier.classifyWithReason(
            merchantOrVpa = merchant,
            messageBody = composite,
            transactionType = type,
            userRules = userRules
        )

        // 10. Account Type Resolution
        val accountType = if (lower.contains("credit card") || lower.contains("card ending") || institutionName.contains("Card")) {
            AccountType.CREDIT_CARD
        } else {
            defaultAccountType
        }
        val accountId = "${institutionName.replace(" ", "_")}_${accountMask ?: "PRIMARY"}"

        return ParsedSmsResult(
            amount = amount,
            currency = currency,
            type = type,
            status = TransactionStatus.COMPLETED,
            category = categorization.category,
            merchant = merchant,
            bankName = institutionName,
            accountMask = accountMask,
            accountType = accountType,
            accountId = accountId,
            referenceId = referenceId,
            balanceAfter = balanceAfter,
            timestamp = timestamp,
            confidence = 0.95f,
            isExcludedFromBudget = (type == TransactionType.CARD_SETTLEMENT || categorization.category == Category.TRANSFERS),
            classificationReason = categorization.reason,
            diagnostics = ParsingDiagnostics(
                parserId = "GMAIL_EMAIL_PARSER",
                classificationReason = categorization.reason
            ),
            rawSender = fromHeader,
            rawBody = composite
        )
    }

    fun extractBalanceUpdate(
        fromHeader: String,
        subject: String,
        bodyText: String,
        timestamp: Long
    ): AccountBalanceUpdate? {
        val composite = "$subject\n$bodyText"
        val balance = extractBalanceAfter(composite) ?: return null
        val (institutionName, defaultAccountType) = identifyInstitution(fromHeader, composite)

        if (!BankPatterns.isVerifiedFinancialInstitution(institutionName)) {
            return null
        }

        // Do not record credit card limits as bank balance
        if (defaultAccountType == AccountType.CREDIT_CARD || composite.lowercase(Locale.ROOT).contains("credit card")) {
            return null
        }

        val accountMask = extractAccountMask(composite)
        val accountId = "${institutionName.replace(" ", "_")}_${accountMask ?: "PRIMARY"}"

        return AccountBalanceUpdate(
            accountId = accountId,
            bankName = institutionName,
            accountType = defaultAccountType,
            accountMask = accountMask,
            balance = balance,
            availableLimit = null,
            outstandingAmount = null,
            timestamp = timestamp,
            rawSender = fromHeader,
            rawBody = composite
        )
    }

    private fun extractTransactionType(content: String, lower: String): TransactionType {
        if (lower.contains("towards your credit card") || lower.contains("towards credit card") ||
            (lower.contains("paid towards") && lower.contains("credit card")) ||
            (lower.contains("bill paid") && lower.contains("credit card")) ||
            lower.contains("credit card payment")
        ) {
            return TransactionType.CARD_SETTLEMENT
        }

        if (lower.contains("refund") || lower.contains("refunded") || lower.contains("reversal") || lower.contains("reversed")) {
            return TransactionType.REFUND
        }

        if (lower.contains("atm cash") || lower.contains("cash withdrawal") || lower.contains("withdrawn from atm")) {
            return TransactionType.CASH_WITHDRAWAL
        }

        if (lower.contains("received") || lower.contains("credited") || lower.contains("salary") || lower.contains("cashback received")) {
            return TransactionType.CREDIT
        }

        return TransactionType.DEBIT
    }

    private fun extractAccountMask(content: String): String? {
        val patterns = listOf(
            Regex("""(?:a/c|ac|account|card)\s*(?:no\.?|num\.?)?\s*(?:ending\s*(?:with|in)?\s*|ending\s*|xx+|\*+)?\s*([0-9]{3,4})""", RegexOption.IGNORE_CASE),
            Regex("""(?:ending\s*in|ending\s*with)\s*([0-9]{3,4})""", RegexOption.IGNORE_CASE),
            Regex("""[xX*]{3,}\s*([0-9]{3,4})"""),
            Regex("""(?:card|a/c)\s*:\s*[xX*]+([0-9]{3,4})""", RegexOption.IGNORE_CASE)
        )

        for (pattern in patterns) {
            val match = pattern.find(content)
            if (match != null) {
                return match.groupValues[1]
            }
        }
        return null
    }

    private fun extractMerchant(content: String, fromHeader: String, institutionName: String): String? {
        val patterns = listOf(
            Regex("""(?:at|to|info:?\s*|paid to|transferred to|spent at)\s+([A-Za-z0-9\s&'.\-_]{2,30}?)(?:\s+(?:on|using|via|ref|dated|avl|bal|avail|\.|\n))""", RegexOption.IGNORE_CASE),
            Regex("""(?:paid to|transferred to|spent on)\s+([A-Za-z0-9\s&'.\-_]{2,30})""", RegexOption.IGNORE_CASE),
            Regex("""(?:order placed with|order confirmation:?)\s+([A-Za-z0-9\s&'.\-_]{2,30})""", RegexOption.IGNORE_CASE)
        )

        for (pattern in patterns) {
            val match = pattern.find(content)
            if (match != null) {
                val candidate = match.groupValues[1].trim()
                if (isValidMerchant(candidate, institutionName)) {
                    return candidate
                }
            }
        }

        // Fallback: If sent by Swiggy, Zomato, Uber, Amazon, etc.
        val lowerFrom = fromHeader.lowercase(Locale.ROOT)
        if (lowerFrom.contains("swiggy")) return "Swiggy"
        if (lowerFrom.contains("zomato")) return "Zomato"
        if (lowerFrom.contains("uber")) return "Uber"
        if (lowerFrom.contains("amazon")) return "Amazon"
        if (lowerFrom.contains("flipkart")) return "Flipkart"
        if (lowerFrom.contains("blinkit")) return "Blinkit"
        if (lowerFrom.contains("zepto")) return "Zepto"

        return null
    }

    private fun isValidMerchant(candidate: String, institutionName: String): Boolean {
        val lower = candidate.lowercase(Locale.ROOT)
        if (candidate.length < 2 || candidate.length > 35) return false
        if (lower.contains("account") || lower.contains("balance") || lower.contains("inr") ||
            lower.contains("credit card") || lower.contains("your card") || lower.contains("bank") ||
            lower.contains(institutionName.lowercase(Locale.ROOT))
        ) {
            return false
        }
        return true
    }

    private fun extractReferenceId(content: String): String? {
        val patterns = listOf(
            Regex("""(?:ref(?:\s*no)?|rrn|utr|txn\s*id|reference\s*no|transaction\s*id)\s*[:\s#]*([A-Za-z0-9]{6,25})""", RegexOption.IGNORE_CASE),
            Regex("""(?:order\s*#|order\s*id:?)\s*([A-Za-z0-9\-]{6,25})""", RegexOption.IGNORE_CASE)
        )
        for (pattern in patterns) {
            val match = pattern.find(content)
            if (match != null) {
                return match.groupValues[1]
            }
        }
        return null
    }

    private fun extractBalanceAfter(content: String): Double? {
        val patterns = listOf(
            Regex("""(?:avl|avail|available)\s*(?:bal|balance)?\s*[:\s]*(?:(?:rs|inr|₹)\.?\s*)([0-9]{1,3}(?:,[0-9]{2,3})*(?:\.[0-9]{1,2})?|[0-9]+(?:\.[0-9]{1,2})?)""", RegexOption.IGNORE_CASE),
            Regex("""(?:bal|balance)\s*[:\s]*(?:(?:rs|inr|₹)\.?\s*)([0-9]{1,3}(?:,[0-9]{2,3})*(?:\.[0-9]{1,2})?|[0-9]+(?:\.[0-9]{1,2})?)""", RegexOption.IGNORE_CASE),
            Regex("""(?:(?:rs|inr|₹)\.?\s*)([0-9]{1,3}(?:,[0-9]{2,3})*(?:\.[0-9]{1,2})?|[0-9]+(?:\.[0-9]{1,2})?)\s*(?:is available|available)""", RegexOption.IGNORE_CASE)
        )
        for (pattern in patterns) {
            val match = pattern.find(content)
            if (match != null) {
                val rawVal = match.groupValues[1].replace(",", "").trim()
                val parsed = rawVal.toDoubleOrNull()
                if (parsed != null && parsed > 0.0) {
                    return parsed
                }
            }
        }
        return null
    }
}
