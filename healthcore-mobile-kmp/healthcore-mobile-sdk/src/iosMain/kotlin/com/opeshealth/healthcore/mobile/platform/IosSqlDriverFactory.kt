/*
 * =============================================================================
 * Opes HealthCore Mobile SDK — iOS / iPadOS Data Protection for Offline SQLite
 * Author / Architect : Jude Nshome — Opes Health Systems (nshome@opesware.com)
 * Website            : https://www.opeshealthsystems.com | Douala, Cameroon
 * =============================================================================
 */
package com.opeshealth.healthcore.mobile.platform

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.native.NativeSqliteDriver
import com.opeshealth.healthcore.mobile.db.HealthCoreOfflineDatabase
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UnsafeNumber
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileProtectionComplete
import platform.Foundation.NSFileProtectionKey
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSUserDomainMask

/** Uses the existing SQLiter database directory so upgrades retain queued offline data. */
actual class PlatformSqlDriverFactory {

    @OptIn(ExperimentalForeignApi::class, UnsafeNumber::class)
    actual fun createDriver(databaseName: String): SqlDriver {
        require(databaseName.isNotBlank() && databaseName !in setOf(".", "..") && '/' !in databaseName) {
            "Database name must be a filename"
        }

        val applicationSupport = NSSearchPathForDirectoriesInDomains(
            NSApplicationSupportDirectory, NSUserDomainMask, true
        ).firstOrNull() as? String ?: error("iOS Application Support directory is unavailable")
        val directory = "$applicationSupport/databases"
        val files = NSFileManager.defaultManager
        val protection = mapOf<Any?, Any?>(NSFileProtectionKey to NSFileProtectionComplete)
        if (!files.fileExistsAtPath(directory)) {
            check(files.createDirectoryAtPath(directory, true, protection, null) || files.fileExistsAtPath(directory)) {
                "Cannot create the protected offline database directory"
            }
        }
        check(files.setAttributes(protection, directory, null)) {
            "Cannot enable iOS Data Protection for the offline database directory"
        }

        // Upgrade existing databases and any SQLite sidecars before allowing a connection.
        for (suffix in listOf("", "-journal", "-wal", "-shm")) {
            val path = "$directory/$databaseName$suffix"
            if (files.fileExistsAtPath(path)) {
                check(files.setAttributes(protection, path, null)) {
                    "Cannot enable iOS Data Protection for the offline database file"
                }
            }
        }
        return NativeSqliteDriver(
            schema = HealthCoreOfflineDatabase.Schema,
            name = databaseName,
            onConfiguration = { configuration ->
                configuration.copy(extendedConfig = configuration.extendedConfig.copy(basePath = directory))
            }
        )
    }
}
