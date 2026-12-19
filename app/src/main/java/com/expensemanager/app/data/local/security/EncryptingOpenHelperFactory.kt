package com.expensemanager.app.data.local.security

import android.util.Log
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.io.File

/**
 * Open-helper factory that decides between SQLCipher and plain SQLite the first time Room opens
 * the database (Room does this on a background thread, never during app start-up).
 *
 * On first open, a plaintext database file is encrypted in place. If that fails, the plaintext
 * database is opened unchanged so the user never loses access to their data; the migration is
 * retried on the next launch.
 */
class EncryptingOpenHelperFactory(
    private val dbFile: File,
    private val passphrase: String?
) : SupportSQLiteOpenHelper.Factory {

    override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper =
        DeferredHelper(configuration)

    private inner class DeferredHelper(
        private val configuration: SupportSQLiteOpenHelper.Configuration
    ) : SupportSQLiteOpenHelper {

        private var walEnabled: Boolean? = null
        @Volatile private var delegateInstance: SupportSQLiteOpenHelper? = null

        private val delegate: SupportSQLiteOpenHelper
            get() = delegateInstance ?: synchronized(this) {
                delegateInstance ?: chooseDelegate().also { helper ->
                    walEnabled?.let(helper::setWriteAheadLoggingEnabled)
                    delegateInstance = helper
                }
            }

        private fun chooseDelegate(): SupportSQLiteOpenHelper {
            if (passphrase == null) return FrameworkSQLiteOpenHelperFactory().create(configuration)

            if (DatabaseEncryptionMigrator.isPlaintextDatabase(dbFile) &&
                !DatabaseEncryptionMigrator.encrypt(dbFile, passphrase)
            ) {
                Log.w(TAG, "Encryption migration failed; opening plaintext database for now")
                return FrameworkSQLiteOpenHelperFactory().create(configuration)
            }
            return SupportOpenHelperFactory(passphrase.toByteArray(Charsets.UTF_8)).create(configuration)
        }

        override val databaseName: String? get() = configuration.name

        override fun setWriteAheadLoggingEnabled(enabled: Boolean) {
            walEnabled = enabled
            delegateInstance?.setWriteAheadLoggingEnabled(enabled)
        }

        override val writableDatabase: SupportSQLiteDatabase get() = delegate.writableDatabase

        override val readableDatabase: SupportSQLiteDatabase get() = delegate.readableDatabase

        override fun close() {
            delegateInstance?.close()
        }
    }

    private companion object {
        const val TAG = "EncryptingOpenHelper"
    }
}
