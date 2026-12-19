package com.expensemanager.app.data.repository

import org.junit.Test

class SplitValidationTest {
    @Test fun `valid split passes`() = TransactionRepository.validateSplit(100.0, listOf(60.0, 40.0))
    @Test fun `empty list removes split`() = TransactionRepository.validateSplit(100.0, emptyList())
    @Test(expected = IllegalArgumentException::class) fun `single portion rejected`() = TransactionRepository.validateSplit(100.0, listOf(100.0))
    @Test(expected = IllegalArgumentException::class) fun `wrong total rejected`() = TransactionRepository.validateSplit(100.0, listOf(60.0, 30.0))
    @Test(expected = IllegalArgumentException::class) fun `zero portion rejected`() = TransactionRepository.validateSplit(100.0, listOf(100.0, 0.0))
}
