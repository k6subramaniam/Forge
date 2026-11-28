package com.forge.mobile.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * The phone's database, the source of truth (blueprint §4).
 *
 * Version 2 (onboarding preferences, liked cuisines, the diet-screen flag).
 * Schemas are exported to mobile/schemas/. Any change bumps the version and
 * ships a migration tested against the previous exported schema.
 * Destructive fallback is never enabled: dropping a user's training history
 * is never an acceptable upgrade path.
 */
@Database(
    entities = [
        WorkoutSessionEntity::class,
        SetEntryEntity::class,
        GoalProfileEntity::class,
        WeighInEntity::class,
        BiaReadingEntity::class,
        TapeMeasurementEntity::class,
        DexaScanEntity::class,
        UserPreferencesEntity::class,
    ],
    version = 2,
    exportSchema = true,
)
abstract class ForgeDatabase : RoomDatabase() {
    abstract fun sessionDao(): SessionDao
    abstract fun goalProfileDao(): GoalProfileDao
    abstract fun weighInDao(): WeighInDao
    abstract fun bodyCompositionDao(): BodyCompositionDao
    abstract fun userPreferencesDao(): UserPreferencesDao

    companion object {
        const val FILE_NAME = "forge.db"

        fun open(context: Context, fileName: String = FILE_NAME): ForgeDatabase =
            Room.databaseBuilder(context.applicationContext, ForgeDatabase::class.java, fileName)
                .addMigrations(*MIGRATIONS)
                .build()

        /**
         * 1 → 2: the goal profile gains liked cuisines and the diet-screen flag,
         * and preferences get their own table. A stored goal profile means
         * onboarding was finished, diet screen included, so existing rows are
         * marked completed rather than sent back through it.
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE goal_profile ADD COLUMN likedCuisinesJson TEXT NOT NULL DEFAULT '[]'")
                db.execSQL("ALTER TABLE goal_profile ADD COLUMN dietScreenCompleted INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE goal_profile SET dietScreenCompleted = 1")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS user_preferences (" +
                        "id INTEGER NOT NULL, weightUnit TEXT NOT NULL, coachName TEXT, coachTone TEXT, " +
                        "aiMode TEXT NOT NULL, cloudProvider TEXT, cloudApiKeyConfigured INTEGER NOT NULL, " +
                        "PRIMARY KEY(id))",
                )
            }
        }

        val MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_1_2)
    }
}
