package com.example.meddocsapp

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Upgrading from the version on users' phones (schema 8) must keep every record.
 * The v8 database is built with the exact SQL Room generated for that version.
 */
@RunWith(AndroidJUnit4::class)
class MigrationTest {

    private val dbName = "migration-test.db"
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(dbName)
    }

    @After
    fun tearDown() {
        context.deleteDatabase(dbName)
    }

    private fun createV8(seed: (SupportSQLiteDatabase) -> Unit) {
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(object : SupportSQLiteOpenHelper.Callback(8) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL("CREATE TABLE IF NOT EXISTS `patients` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `patientIdNumber` TEXT NOT NULL, `name` TEXT NOT NULL, `bedNumber` TEXT NOT NULL, `status` TEXT NOT NULL, `gender` TEXT, `dob` TEXT, `problem` TEXT, `admissionDate` INTEGER, `dischargeDate` INTEGER, `tags` TEXT, `createdAt` INTEGER NOT NULL)")
                    db.execSQL("CREATE TABLE IF NOT EXISTS `patient_files` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `patientId` INTEGER NOT NULL, `uri` TEXT NOT NULL, `mimeType` TEXT NOT NULL, `fileName` TEXT NOT NULL, `size` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, FOREIGN KEY(`patientId`) REFERENCES `patients`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )")
                    db.execSQL("CREATE TABLE IF NOT EXISTS `recycle_bin` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `itemType` TEXT NOT NULL, `originalId` INTEGER NOT NULL, `itemData` TEXT NOT NULL, `patientName` TEXT NOT NULL DEFAULT '', `fileName` TEXT NOT NULL DEFAULT '', `deletedAt` INTEGER NOT NULL, `expiresAt` INTEGER NOT NULL)")
                    seed(db)
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        FrameworkSQLiteOpenHelperFactory().create(config).apply { writableDatabase; close() }
    }

    private fun openMigrated(): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .addMigrations(*AppDatabase.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()

    @Test
    fun migrate8to9_keepsPatientsFilesAndBin() = runTest {
        createV8 { db ->
            db.execSQL("INSERT INTO patients (id, patientIdNumber, name, bedNumber, status, problem, tags, createdAt) VALUES (1, 'MRN1', 'Ann', '4', 'Active', 'CAP', 'icu', 111)")
            db.execSQL("INSERT INTO patients (id, patientIdNumber, name, bedNumber, status, dischargeDate, createdAt) VALUES (2, '', 'Bob', '7', 'Discharged', 99, 222)")
            db.execSQL("INSERT INTO patient_files (id, patientId, uri, mimeType, fileName, size, createdAt) VALUES (1, 1, 'file:///a.jpg', 'image/jpeg', 'a.jpg', 10, 5)")
            db.execSQL("INSERT INTO patient_files (id, patientId, uri, mimeType, fileName, size, createdAt) VALUES (2, 2, 'file:///b.pdf', 'application/pdf', 'b.pdf', 20, 6)")
            db.execSQL("INSERT INTO recycle_bin (itemType, originalId, itemData, patientName, deletedAt, expiresAt) VALUES ('patient', 3, '{}', 'Carl', 1, 2)")
        }

        val db = openMigrated()
        try {
            val patients = db.patientDao().getAllOnce().sortedBy { it.id }
            assertEquals(listOf("Ann", "Bob"), patients.map { it.name })
            assertEquals("icu", patients[0].tags)
            assertEquals(99L, patients[1].dischargeDate)

            val files = db.patientFileDao().getAllOnce().sortedBy { it.id }
            assertEquals(listOf("a.jpg", "b.pdf"), files.map { it.fileName })
            files.forEach { assertNull(it.remoteId) }
            assertEquals(2, db.patientFileDao().getUnsyncedCount().first())

            db.patientFileDao().setRemoteId(1, "drive-1")
            assertEquals("drive-1", db.patientFileDao().getAllOnce().first { it.id == 1L }.remoteId)

            assertEquals("Carl", db.recycleBinDao().getAllOnce().single().patientName)
        } finally {
            db.close()
        }
    }

    @Test
    fun migrate8to9_emptyDatabase() = runTest {
        createV8 { }
        val db = openMigrated()
        try {
            assertEquals(0, db.patientDao().getAllOnce().size)
            val id = db.patientDao().insert(Patient(name = "New", bedNumber = "1", status = "Active"))
            db.patientFileDao().insert(PatientFile(patientId = id, uri = "u", mimeType = "m", fileName = "f", size = 1, createdAt = 1, remoteId = "r"))
            assertEquals("r", db.patientFileDao().getAllOnce().single().remoteId)
        } finally {
            db.close()
        }
    }

    @Test
    fun migrationsFormAnUnbrokenChainToCurrentVersion() {
        val migrations = AppDatabase.ALL_MIGRATIONS.sortedBy { it.startVersion }
        assertEquals(1, migrations.first().startVersion)
        migrations.zipWithNext().forEach { (a, b) -> assertEquals(a.endVersion, b.startVersion) }
        assertEquals(9, migrations.last().endVersion)
    }
}
