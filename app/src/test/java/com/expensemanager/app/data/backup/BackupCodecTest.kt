package com.expensemanager.app.data.backup

import com.expensemanager.app.data.local.entity.AccountEntity
import com.expensemanager.app.data.local.entity.BudgetEntity
import com.expensemanager.app.data.local.entity.MerchantRuleEntity
import com.expensemanager.app.data.local.entity.TransactionEntity
import com.expensemanager.app.data.local.entity.TransactionSplitEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class BackupCodecTest {

    private val passphrase = "correct horse battery".toCharArray()

    private val sample = BackupData(
        createdAt = 1_700_000_000_000L,
        transactions = listOf(
            TransactionEntity(
                id = "t1", rawSmsId = null, sender = "AD-HDFCBK", amount = 499.5, type = "DEBIT",
                category = "FOOD", merchantName = "Swiggy", accountId = "hdfc_1234", bankName = "HDFC Bank",
                accountMask = "XX1234", referenceId = "UTR123", balanceAfter = 10_000.25, timestamp = 1_700_000_000_000L,
                note = "dinner", isUserEdited = true, confidence = 0.85f, classificationReason = "Merchant keyword",
                rawBody = "Rs 499.50 spent at Swiggy"
            ),
            TransactionEntity(
                id = "t2", rawSmsId = 7L, sender = "JX-ICICIB", amount = 1000.0, type = "CREDIT",
                category = "SALARY_INCOME", merchantName = null, accountId = "icici_9", bankName = "ICICI",
                accountMask = null, referenceId = null, balanceAfter = null, timestamp = 1_700_000_100_000L
            )
        ),
        accounts = listOf(AccountEntity("hdfc_1234", "HDFC Bank", "BANK_ACCOUNT", "XX1234", 10_000.25, 1L, null, null, 1L)),
        merchantRules = listOf(MerchantRuleEntity("swiggy", "FOOD", 5L)),
        budgets = listOf(BudgetEntity("FOOD", 5000.0, 6L)),
        splits = listOf(TransactionSplitEntity("s1", "t1", "FOOD", 300.0), TransactionSplitEntity("s2", "t1", "PERSONAL", 199.5, "gift"))
    )

    @Test
    fun `round trip preserves every field`() {
        val bytes = BackupCodec.encrypt(sample, passphrase, iterations = 10_000)
        assertEquals(sample, BackupCodec.decrypt(bytes, passphrase))
    }

    @Test
    fun `file does not contain plaintext`() {
        val bytes = BackupCodec.encrypt(sample, passphrase, iterations = 10_000)
        assertFalse(String(bytes, Charsets.ISO_8859_1).contains("Swiggy"))
    }

    @Test
    fun `wrong passphrase is rejected`() {
        val bytes = BackupCodec.encrypt(sample, passphrase, iterations = 10_000)
        try {
            BackupCodec.decrypt(bytes, "wrong passphrase".toCharArray())
            fail("expected BackupException")
        } catch (e: BackupException) {
            assertTrue(e.message!!.contains("Wrong passphrase"))
        }
    }

    @Test
    fun `tampered file is rejected`() {
        val bytes = BackupCodec.encrypt(sample, passphrase, iterations = 10_000)
        bytes[bytes.size - 5] = (bytes[bytes.size - 5].toInt() xor 1).toByte()
        try {
            BackupCodec.decrypt(bytes, passphrase)
            fail("expected BackupException")
        } catch (_: BackupException) {
        }
    }

    @Test(expected = BackupException::class)
    fun `non backup file is rejected`() {
        BackupCodec.decrypt("hello world, this is not a backup file at all".toByteArray(), passphrase)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `short passphrase is refused`() {
        BackupCodec.encrypt(sample, "short".toCharArray())
    }
}
