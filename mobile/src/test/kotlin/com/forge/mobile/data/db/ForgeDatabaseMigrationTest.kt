package com.forge.mobile.data.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * Upgrades a real version-1 database, built from the exported schema the
 * first release shipped, and checks nothing a user stored is lost. Room
 * validates the migrated schema against version 2 as it opens.
 */
@RunWith(RobolectricTestRunner::class)
class ForgeDatabaseMigrationTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val name = "migration-test.db"
    private var opened: ForgeDatabase? = null

    @Before
    fun setUp() {
        context.deleteDatabase(name)
    }

    @After
    fun tearDown() {
        opened?.close()
        context.deleteDatabase(name)
    }

    /** Creates the version-1 schema exactly as exported, with one user's data in it. */
    private fun createVersion1() {
        val schema = JSONObject(File("schemas/com.forge.mobile.data.db.ForgeDatabase/1.json").readText())
            .getJSONObject("database")
        val file = context.getDatabasePath(name).apply { parentFile?.mkdirs() }
        val db = SQLiteDatabase.openOrCreateDatabase(file, null)
        val entities = schema.getJSONArray("entities")
        for (i in 0 until entities.length()) {
            val entity = entities.getJSONObject(i)
            val table = entity.getString("tableName")
            db.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
            entity.optJSONArray("indices")?.let { indices ->
                for (j in 0 until indices.length()) {
                    db.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
                }
            }
        }
        val setup = schema.getJSONArray("setupQueries")
        for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
        db.execSQL(
            "INSERT INTO goal_profile (id, goal, ageYears, sex, heightCm, weightKg, trainingDaysPerWeek, " +
                "experienceLevel, equipmentAccess, activityLevel, dislikesJson, allergiesJson) VALUES " +
                "(0, 'RECOMP', 38, 'MALE', 178.0, 84.5, 4, 'INTERMEDIATE', 'FULL_GYM', 'MODERATE', " +
                "'[\"olives\"]', '[\"peanuts\"]')",
        )
        db.execSQL(
            "INSERT INTO workout_sessions (id, routineId, routineName, startTimeEpochMs, endTimeEpochMs) " +
                "VALUES ('s1', 'routine-push', 'Push', 1762930800000, 1762934400000)",
        )
        db.version = 1
        db.close()
    }

    @Test
    fun `version 1 data survives the upgrade to version 2`() = runTest {
        createVersion1()
        val database = ForgeDatabase.open(context, name).also { opened = it }

        val goal = checkNotNull(database.goalProfileDao().get()).toModel()
        assertEquals(listOf("olives"), goal.dislikes)
        assertEquals(listOf("peanuts"), goal.allergies)
        assertTrue(goal.likedCuisines.isEmpty())
        // A stored goal profile means onboarding, diet screen included, was finished.
        assertTrue(goal.dietScreenCompleted)

        assertEquals(listOf("s1"), database.sessionDao().observeSessionsWithSets().first().map { it.session.id })
        // No preferences yet: the repository falls back to the defaults.
        assertNull(database.userPreferencesDao().get())
    }
}
