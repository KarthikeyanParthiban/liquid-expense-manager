package com.expensemanager.app.data.backup

import com.expensemanager.app.data.local.entity.AccountEntity
import com.expensemanager.app.data.local.entity.BudgetEntity
import com.expensemanager.app.data.local.entity.MerchantRuleEntity
import com.expensemanager.app.data.local.entity.TransactionEntity
import com.expensemanager.app.data.local.entity.TransactionSplitEntity
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.SecureRandom
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Everything a backup contains. */
data class BackupData(
    val createdAt: Long,
    val transactions: List<TransactionEntity>,
    val accounts: List<AccountEntity>,
    val merchantRules: List<MerchantRuleEntity>,
    val budgets: List<BudgetEntity>,
    val splits: List<TransactionSplitEntity>
)

class BackupException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Encrypted backup file format (version 1):
 *
 * ```
 * "LQDBAK01" (8 bytes) | iterations (int) | salt (16 bytes) | iv (12 bytes) | AES-256-GCM ciphertext
 * ```
 * The key is derived from the user's passphrase with PBKDF2-HMAC-SHA256. The plaintext is
 * gzip-compressed JSON. A wrong passphrase or a tampered file fails the GCM tag check.
 */
object BackupCodec {

    private val MAGIC = "LQDBAK01".toByteArray(Charsets.US_ASCII)
    private const val FORMAT_VERSION = 1
    const val DEFAULT_ITERATIONS = 210_000
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128
    const val MIN_PASSPHRASE_LENGTH = 8

    fun encrypt(data: BackupData, passphrase: CharArray, iterations: Int = DEFAULT_ITERATIONS): ByteArray {
        require(passphrase.size >= MIN_PASSPHRASE_LENGTH) { "Passphrase must be at least $MIN_PASSPHRASE_LENGTH characters" }
        val random = SecureRandom()
        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, deriveKey(passphrase, salt, iterations), GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(MAGIC)
        val ciphertext = cipher.doFinal(gzip(toJson(data).toString().toByteArray(Charsets.UTF_8)))

        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { stream ->
            stream.write(MAGIC)
            stream.writeInt(iterations)
            stream.write(salt)
            stream.write(iv)
            stream.write(ciphertext)
        }
        return out.toByteArray()
    }

    fun decrypt(bytes: ByteArray, passphrase: CharArray): BackupData {
        val input = DataInputStream(ByteArrayInputStream(bytes))
        val magic = ByteArray(MAGIC.size)
        if (bytes.size < MAGIC.size + 4 + SALT_BYTES + IV_BYTES || input.read(magic) != MAGIC.size || !magic.contentEquals(MAGIC)) {
            throw BackupException("This is not an LQD backup file")
        }
        val iterations = input.readInt()
        if (iterations !in 10_000..10_000_000) throw BackupException("Backup file header is corrupt")
        val salt = ByteArray(SALT_BYTES).also { input.readFully(it) }
        val iv = ByteArray(IV_BYTES).also { input.readFully(it) }
        val ciphertext = input.readBytes()

        val plaintext = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, deriveKey(passphrase, salt, iterations), GCMParameterSpec(TAG_BITS, iv))
            cipher.updateAAD(MAGIC)
            cipher.doFinal(ciphertext)
        } catch (e: AEADBadTagException) {
            throw BackupException("Wrong passphrase, or the file is damaged", e)
        }
        return try {
            fromJson(JSONObject(String(gunzip(plaintext), Charsets.UTF_8)))
        } catch (e: BackupException) {
            throw e
        } catch (e: Exception) {
            throw BackupException("Backup contents could not be read", e)
        }
    }

    private fun deriveKey(passphrase: CharArray, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(passphrase, salt, iterations, 256)
        try {
            val keyBytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            return SecretKeySpec(keyBytes, "AES")
        } finally {
            spec.clearPassword()
        }
    }

    private fun gzip(bytes: ByteArray): ByteArray =
        ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(bytes) } }.toByteArray()

    private fun gunzip(bytes: ByteArray): ByteArray = GZIPInputStream(ByteArrayInputStream(bytes)).use { it.readBytes() }

    // ── JSON mapping ──

    internal fun toJson(data: BackupData): JSONObject = JSONObject().apply {
        put("format", "lqd-backup")
        put("version", FORMAT_VERSION)
        put("createdAt", data.createdAt)
        put("transactions", JSONArray(data.transactions.map(::transactionToJson)))
        put("accounts", JSONArray(data.accounts.map(::accountToJson)))
        put("merchantRules", JSONArray(data.merchantRules.map {
            JSONObject().put("merchantPattern", it.merchantPattern).put("category", it.category).put("updatedAt", it.updatedAt)
        }))
        put("budgets", JSONArray(data.budgets.map {
            JSONObject().put("category", it.category).put("monthlyLimit", it.monthlyLimit).put("updatedAt", it.updatedAt)
        }))
        put("splits", JSONArray(data.splits.map {
            JSONObject().put("id", it.id).put("transactionId", it.transactionId).put("category", it.category)
                .put("amount", it.amount).putOpt("note", it.note)
        }))
    }

    internal fun fromJson(json: JSONObject): BackupData {
        if (json.optString("format") != "lqd-backup") throw BackupException("This is not an LQD backup file")
        val version = json.optInt("version", -1)
        if (version > FORMAT_VERSION) throw BackupException("This backup was made by a newer version of LQD. Update the app first.")

        return BackupData(
            createdAt = json.getLong("createdAt"),
            transactions = json.getJSONArray("transactions").objects().map(::transactionFromJson),
            accounts = json.getJSONArray("accounts").objects().map(::accountFromJson),
            merchantRules = json.getJSONArray("merchantRules").objects().map {
                MerchantRuleEntity(it.getString("merchantPattern"), it.getString("category"), it.getLong("updatedAt"))
            },
            budgets = json.optJSONArray("budgets")?.objects()?.map {
                BudgetEntity(it.getString("category"), it.getDouble("monthlyLimit"), it.getLong("updatedAt"))
            } ?: emptyList(),
            splits = json.optJSONArray("splits")?.objects()?.map {
                TransactionSplitEntity(it.getString("id"), it.getString("transactionId"), it.getString("category"),
                    it.getDouble("amount"), it.optStringOrNull("note"))
            } ?: emptyList()
        )
    }

    private fun transactionToJson(t: TransactionEntity) = JSONObject().apply {
        put("id", t.id); putOpt("rawSmsId", t.rawSmsId); put("sender", t.sender); put("amount", t.amount)
        put("currency", t.currency); put("type", t.type); put("status", t.status); put("category", t.category)
        putOpt("merchantName", t.merchantName); put("accountId", t.accountId); put("bankName", t.bankName)
        put("accountType", t.accountType); putOpt("accountMask", t.accountMask); putOpt("referenceId", t.referenceId)
        putOpt("balanceAfter", t.balanceAfter); put("timestamp", t.timestamp); putOpt("note", t.note)
        put("isUserEdited", t.isUserEdited); put("isExcludedFromBudget", t.isExcludedFromBudget)
        putOpt("originalTransactionId", t.originalTransactionId); putOpt("relatedTransactionId", t.relatedTransactionId)
        put("confidence", t.confidence.toDouble()); putOpt("classificationReason", t.classificationReason)
        putOpt("rawBody", t.rawBody)
    }

    private fun transactionFromJson(o: JSONObject) = TransactionEntity(
        id = o.getString("id"),
        rawSmsId = if (o.has("rawSmsId")) o.getLong("rawSmsId") else null,
        sender = o.getString("sender"),
        amount = o.getDouble("amount"),
        currency = o.optString("currency", "INR"),
        type = o.getString("type"),
        status = o.optString("status", "COMPLETED"),
        category = o.getString("category"),
        merchantName = o.optStringOrNull("merchantName"),
        accountId = o.getString("accountId"),
        bankName = o.getString("bankName"),
        accountType = o.optString("accountType", "BANK_ACCOUNT"),
        accountMask = o.optStringOrNull("accountMask"),
        referenceId = o.optStringOrNull("referenceId"),
        balanceAfter = if (o.has("balanceAfter")) o.getDouble("balanceAfter") else null,
        timestamp = o.getLong("timestamp"),
        note = o.optStringOrNull("note"),
        isUserEdited = o.optBoolean("isUserEdited", false),
        isExcludedFromBudget = o.optBoolean("isExcludedFromBudget", false),
        originalTransactionId = o.optStringOrNull("originalTransactionId"),
        relatedTransactionId = o.optStringOrNull("relatedTransactionId"),
        confidence = o.optDouble("confidence", 1.0).toFloat(),
        classificationReason = o.optStringOrNull("classificationReason"),
        rawBody = o.optStringOrNull("rawBody")
    )

    private fun accountToJson(a: AccountEntity) = JSONObject().apply {
        put("id", a.id); put("bankName", a.bankName); put("accountType", a.accountType); put("maskNumber", a.maskNumber)
        putOpt("lastKnownBalance", a.lastKnownBalance); put("lastUpdated", a.lastUpdated)
        putOpt("availableLimit", a.availableLimit); putOpt("outstandingAmount", a.outstandingAmount)
        put("balanceTimestamp", a.balanceTimestamp)
    }

    private fun accountFromJson(o: JSONObject) = AccountEntity(
        id = o.getString("id"),
        bankName = o.getString("bankName"),
        accountType = o.getString("accountType"),
        maskNumber = o.getString("maskNumber"),
        lastKnownBalance = if (o.has("lastKnownBalance")) o.getDouble("lastKnownBalance") else null,
        lastUpdated = o.getLong("lastUpdated"),
        availableLimit = if (o.has("availableLimit")) o.getDouble("availableLimit") else null,
        outstandingAmount = if (o.has("outstandingAmount")) o.getDouble("outstandingAmount") else null,
        balanceTimestamp = o.optLong("balanceTimestamp", 0L)
    )

    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }

    private fun JSONObject.optStringOrNull(key: String): String? = if (has(key) && !isNull(key)) getString(key) else null
}
