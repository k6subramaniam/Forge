package com.forge.mobile

import com.forge.core.model.ActivityLevel
import com.forge.core.model.ClearanceState
import com.forge.core.model.CoachProfile
import com.forge.core.model.EquipmentAccess
import com.forge.core.model.ExperienceLevel
import com.forge.core.model.GoalProfile
import com.forge.core.model.GoalType
import com.forge.core.model.HealthProfile
import com.forge.core.model.Sex
import com.forge.core.model.UserPreferences
import org.junit.Assert.assertEquals
import org.junit.Test

class StartDestinationTest {

    private val goal = GoalProfile(
        goal = GoalType.BUILD_MUSCLE, ageYears = 35, sex = Sex.MALE, heightCm = 180.0, weightKg = 80.0,
        trainingDaysPerWeek = 3, experienceLevel = ExperienceLevel.INTERMEDIATE,
        equipmentAccess = EquipmentAccess.FULL_GYM, activityLevel = ActivityLevel.MODERATE,
        dietScreenCompleted = true,
    )
    private val coached = UserPreferences(coach = CoachProfile("Atlas"))
    private val done = HealthProfile(onboardingComplete = true)

    private fun start(
        health: HealthProfile?,
        goalProfile: GoalProfile? = goal,
        preferences: UserPreferences = coached,
    ) = startDestinationFor(goalProfile, health, preferences)

    @Test
    fun `no stored profile starts onboarding`() {
        assertEquals(MobileDestination.ONBOARDING, start(null, goalProfile = null, preferences = UserPreferences.defaults()))
    }

    @Test
    fun `an unfinished onboarding starts onboarding again`() {
        assertEquals(MobileDestination.ONBOARDING, start(HealthProfile(onboardingComplete = false)))
        // A health screen with no goal profile to go with it can't be resumed.
        assertEquals(MobileDestination.ONBOARDING, start(done, goalProfile = null))
    }

    @Test
    fun `a completed onboarding with no red flag opens Home`() {
        assertEquals(MobileDestination.HOME, start(done))
    }

    @Test
    fun `a passed health screen missing coach setup or the diet screen resumes setup, not Home`() {
        // An install from before coach setup existed: no coach stored.
        assertEquals(MobileDestination.FINISH_SETUP, start(done, preferences = UserPreferences.defaults()))
        assertEquals(MobileDestination.FINISH_SETUP, start(done, goalProfile = goal.copy(dietScreenCompleted = false)))
    }

    @Test
    fun `a red flag still awaiting clearance reopens the clearance screen after a restart`() {
        // The gate must survive persistence: closing the app on the clearance
        // screen must not land the user on Home next launch.
        val pending = HealthProfile(
            hasExertionalChestPain = true,
            clearanceState = ClearanceState.REQUIRED,
            onboardingComplete = true,
        )
        assertEquals(MobileDestination.CLEARANCE, start(pending))
        // Clearance comes first, even with coach setup still missing.
        assertEquals(MobileDestination.CLEARANCE, start(pending, preferences = UserPreferences.defaults()))
    }

    @Test
    fun `recorded clearance opens Home`() {
        val cleared = HealthProfile(
            hasDiagnosedHeartCondition = true,
            clearanceState = ClearanceState.OBTAINED,
            onboardingComplete = true,
        )
        assertEquals(MobileDestination.HOME, start(cleared))
    }
}
