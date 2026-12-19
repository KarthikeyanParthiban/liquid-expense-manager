package com.expensemanager.app.parser

import com.expensemanager.app.core.model.MerchantRule
import com.expensemanager.app.core.model.ParsedSmsResult
import com.expensemanager.app.email.EmailTransactionParser

/**
 * Re-parses a stored transaction's original message with the parser that produced it:
 * SMS (DLT sender like "AD-HDFCBK-S"), app notification (sender is the app's display name),
 * or email (sender is a "Name <address>" header).
 *
 * Used by the history re-classification pass and by the offline replay test.
 */
object TransactionReparser {

    enum class Channel { SMS, NOTIFICATION, EMAIL }

    fun channelOf(sender: String): Channel = when {
        sender.contains('@') && sender.contains('<') -> Channel.EMAIL
        NotificationParser.packageForAppName(sender) != null -> Channel.NOTIFICATION
        else -> Channel.SMS
    }

    fun reparse(sender: String, rawBody: String, timestamp: Long, rules: List<MerchantRule>): ParsedSmsResult? =
        when (channelOf(sender)) {
            Channel.SMS -> SmsParser.parse(sender, rawBody, timestamp, rules)
            Channel.NOTIFICATION -> {
                val title = rawBody.substringBefore('\n', missingDelimiterValue = "")
                val text = if (rawBody.contains('\n')) rawBody.substringAfter('\n') else rawBody
                NotificationParser.parse(NotificationParser.packageForAppName(sender)!!, title, text, timestamp, rules)
            }
            Channel.EMAIL -> {
                val subject = rawBody.substringBefore('\n', missingDelimiterValue = "")
                val body = if (rawBody.contains('\n')) rawBody.substringAfter('\n') else rawBody
                EmailTransactionParser.parse("reparse_$timestamp", sender, subject, body, timestamp, rules)
            }
        }
}
