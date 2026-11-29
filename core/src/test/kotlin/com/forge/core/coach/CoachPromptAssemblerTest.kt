package com.forge.core.coach

import com.forge.core.data.ExerciseLibrary
import com.forge.core.model.ActivityLevel
import com.forge.core.model.AiMode
import com.forge.core.model.AiSettings
import com.forge.core.model.ClearanceState
import com.forge.core.model.CloudProvider
import com.forge.core.model.CloudQualityFeature
import com.forge.core.model.CoachProfile
import com.forge.core.model.CoachTone
import com.forge.core.model.EquipmentAccess
import com.forge.core.model.ExperienceLevel
import com.forge.core.model.GoalProfile
import com.forge.core.model.GoalType
import com.forge.core.model.HealthProfile
import com.forge.core.model.JointArea
import com.forge.core.model.RoutineExercise
import com.forge.core.model.Sex
import com.forge.core.model.UserPreferences
import com.forge.core.onboarding.OnboardingCompletionResult
import com.forge.core.onboarding.OnboardingGate
import com.forge.core.readiness.LoadAdjuster
import com.forge.core.readiness.ReadinessAssessment
import com.forge.core.readiness.ReadinessBand
import com.forge.core.readiness.ReadinessStatus
import com.forge.core.training.NextSessionPrescription
import com.forge.core.training.PrescribedExerciseTarget
import com.forge.core.training.WeightUnit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate

class CoachPromptAssemblerTest {

    private val coach = CoachProfile(name = "Atlas")

    private val goal = GoalProfile(
        goal = GoalType.BUILD_MUSCLE, ageYears = 35, sex = Sex.MALE, heightCm = 180.0, weightKg = 80.0,
        trainingDaysPerWeek = 3, experienceLevel = ExperienceLevel.INTERMEDIATE,
        equipmentAccess = EquipmentAccess.FULL_GYM, activityLevel = ActivityLevel.MODERATE,
        dietScreenCompleted = true,
    )

    /** The full onboarding verdict for [health], with the diet screen and coach setup done. */
    private fun onboarded(
        health: HealthProfile,
        goalProfile: GoalProfile = goal,
        preferences: UserPreferences = UserPreferences(coach = coach),
    ): OnboardingCompletionResult = OnboardingGate.evaluateCompletion(goalProfile, health, preferences)

    private val openGate: OnboardingCompletionResult = onboarded(HealthProfile(onboardingComplete = true))

    private fun ready(plan: CoachRequestPlan): AssembledCoachPrompt =
        (plan as CoachRequestPlan.Ready).prompt

    // -- Persona, tone, grounding ------------------------------------------------

    @Test
    fun `prompt carries the persona, the grounding rules and the reply discipline`() {
        val prompt = ready(CoachPromptAssembler.plan(coach, openGate))

        assertEquals("Atlas", prompt.coachName)
        assertEquals(AiMode.ON_DEVICE, prompt.mode)
        assertTrue(prompt.systemPrompt.contains("You are Atlas"), prompt.systemPrompt)
        // Grounding rule (3.15): context numbers only; anything else is labelled opinion.
        assertTrue(prompt.systemPrompt.contains("Never invent a target, threshold, weight, or adjustment"), prompt.systemPrompt)
        assertTrue(prompt.systemPrompt.contains("labelled as your opinion"), prompt.systemPrompt)
        assertTrue(prompt.systemPrompt.contains("not medical advice"), prompt.systemPrompt)
        // P2 reply discipline: fact line first, then exactly one lever.
        assertTrue(prompt.systemPrompt.contains("first line states the key fact"), prompt.systemPrompt)
        assertTrue(prompt.systemPrompt.contains("exactly one lever"), prompt.systemPrompt)
        // No constraints declared on an empty profile.
        assertTrue(prompt.systemPrompt.contains("- None declared."), prompt.systemPrompt)
    }

    @Test
    fun `each tone produces its own instruction line`() {
        fun systemFor(tone: CoachTone) = CoachPromptAssembler.systemPrompt(
            CoachProfile(name = "Atlas", tone = tone),
            openGate.healthGate.constraints,
        )
        assertTrue(systemFor(CoachTone.SUPPORTIVE).contains("never a guilt trip"))
        assertTrue(systemFor(CoachTone.DRILL_SERGEANT).contains("Drill-sergeant: terse, direct, demanding"))
        assertTrue(systemFor(CoachTone.STRAIGHT_DATA).contains("numbers and facts only"))
    }

    @Test
    fun `gate constraints enter the prompt verbatim`() {
        val gate = onboarded(
            HealthProfile(jointLimitations = setOf(JointArea.KNEE), onboardingComplete = true),
        )
        val prompt = ready(CoachPromptAssembler.plan(coach, gate))

        assertTrue(gate.healthGate.constraints.promptConstraints.isNotEmpty())
        for (constraint in gate.healthGate.constraints.promptConstraints) {
            assertTrue(prompt.systemPrompt.contains(constraint), "missing verbatim constraint: $constraint")
        }
        assertTrue(prompt.systemPrompt.contains("Avoid deep squat"), prompt.systemPrompt)
    }

    // -- Privacy -------------------------------------------------------------------

    @Test
    fun `diagnoses and medication details never reach the prompt - functional statements do`() {
        val profile = HealthProfile(
            hasHighBloodPressure = true,
            takesHeartRateAffectingMedication = true,
            hasDiabetes = true,
            jointLimitations = setOf(JointArea.KNEE),
            onboardingComplete = true,
        )
        val gate = onboarded(profile)
        assertFalse(gate.healthGate.planGenerationBlocked)

        val readiness = ReadinessAssessment(
            date = LocalDate.of(2026, 11, 11),
            status = ReadinessStatus.SCORED,
            band = ReadinessBand.STRAINED,
            score = 38,
            compositeZ = -0.9,
            signals = emptyList(),
            missingSignals = emptyList(),
            baselineDaysUsed = 28,
            headline = "Strained — readiness is below your baseline.",
        )
        val target = PrescribedExerciseTarget(
            prescription = RoutineExercise(ExerciseLibrary.benchPress, 4, 6..8, 60.0, 120),
            suggestedWeightKg = 60.0,
            reason = "Repeat the weight and build reps.",
            ghost = null,
            overload = null,
            substitutedFor = null,
            adjustmentReason = null,
        )
        val context = CoachContexts.morning(
            readiness,
            NextSessionPrescription("routine-push-a", "Push A", listOf(target), emptyList()),
            LoadAdjuster.recommend(readiness, gate.healthGate.constraints),
        )

        val prompt = ready(CoachPromptAssembler.plan(coach, gate, context))
        val text = prompt.fullText.lowercase()

        // The functional statements the gate sanctions DO cross the boundary.
        assertTrue(text.contains("85% of max"), text)
        assertTrue(text.contains("scale intensity down only"), text)
        assertTrue(text.contains("avoid deep squat"), text)
        // The diagnosis and medication words behind them never do.
        for (banned in listOf("hypertension", "blood pressure", "beta blocker", "beta-blocker", "diabetes", "medication", "diagnosed")) {
            assertFalse(text.contains(banned), "prompt leaked '$banned':\n$text")
        }
    }

    @Test
    fun `free-text health answers never reach the prompt, even in cloud mode`() {
        val profile = HealthProfile(
            freeTextLimitations = "Diagnosed diabetes; taking metformin",
            injuriesOrSurgeries = "Torn ACL repaired 2019, on warfarin",
            onboardingComplete = true,
        )
        val cloud = AiSettings(mode = AiMode.CLOUD, cloudProvider = CloudProvider.CLAUDE, cloudApiKeyConfigured = true)
        val prompt = ready(CoachPromptAssembler.plan(coach, onboarded(profile), aiSettings = cloud))
        assertEquals(AiMode.CLOUD, prompt.mode)
        val text = prompt.fullText.lowercase()
        for (leaked in listOf("diabetes", "metformin", "acl", "warfarin", "2019", "diagnosed")) {
            assertFalse(text.contains(leaked), "prompt leaked '$leaked':\n$text")
        }
        // The coach still learns, functionally, that a limitation exists.
        assertTrue(prompt.systemPrompt.contains(OnboardingGate.OWN_WORDS_LIMITATION_CONSTRAINT), prompt.systemPrompt)
    }

    // -- Unfinished onboarding -----------------------------------------------------------

    @Test
    fun `unfinished onboarding assembles no prompt, even with cloud ready`() {
        val cloud = AiSettings(mode = AiMode.CLOUD, cloudProvider = CloudProvider.CLAUDE, cloudApiKeyConfigured = true)
        val unfinished = listOf(
            // Health screen not finished, no red flags recorded.
            onboarded(HealthProfile()),
            onboarded(HealthProfile(onboardingComplete = true), goalProfile = goal.copy(dietScreenCompleted = false)),
            onboarded(HealthProfile(onboardingComplete = true), preferences = UserPreferences.defaults()),
        )
        for (onboarding in unfinished) {
            for (feature in CloudQualityFeature.entries) {
                val plan = CoachPromptAssembler.plan(coach, onboarding, aiSettings = cloud, feature = feature)
                assertEquals(CoachRequestPlan.SetupIncomplete(CoachPromptAssembler.SETUP_INCOMPLETE_MESSAGE), plan)
            }
        }
    }

    @Test
    fun `a red flag is refused ahead of unfinished setup`() {
        val pending = HealthProfile(
            hasDiagnosedHeartCondition = true,
            onboardingComplete = true,
            clearanceState = ClearanceState.REQUIRED,
        )
        val plan = CoachPromptAssembler.plan(coach, onboarded(pending, preferences = UserPreferences.defaults()))
        assertTrue(plan is CoachRequestPlan.Refused, "expected Refused, got $plan")
    }

    // -- Red-flag refusal ------------------------------------------------------------

    @Test
    fun `blocked profile gets a refusal with no plan content`() {
        val gate = onboarded(
            HealthProfile(
                hasDiagnosedHeartCondition = true,
                onboardingComplete = true,
                clearanceState = ClearanceState.REQUIRED,
            ),
        )
        assertTrue(gate.healthGate.planGenerationBlocked)

        val plan = CoachPromptAssembler.plan(coach, gate, context = null)
        val refusal = plan as CoachRequestPlan.Refused
        assertTrue(refusal.message.contains("medical clearance"), refusal.message)
        assertEquals(listOf("Diagnosed heart condition"), refusal.redFlagsPresent)
        // The refusal is the whole output — no prescription content rides along.
        assertFalse(refusal.message.contains("Bench Press"), refusal.message)
    }

    @Test
    fun `blocked beats cloud gating - safety state first`() {
        val gate = onboarded(
            HealthProfile(
                hasExertionalChestPain = true,
                onboardingComplete = true,
                clearanceState = ClearanceState.REQUIRED,
            ),
        )
        val plan = CoachPromptAssembler.plan(
            coach, gate,
            aiSettings = AiSettings(),
            feature = CloudQualityFeature.FULL_PROGRAM_GENERATION,
        )
        assertTrue(plan is CoachRequestPlan.Refused, "expected Refused, got $plan")
    }

    // -- Mode awareness and cloud gating ------------------------------------------------

    @Test
    fun `cloud-quality feature without configured cloud surfaces the opt-in state`() {
        val plan = CoachPromptAssembler.plan(
            coach, openGate,
            aiSettings = AiSettings(),
            feature = CloudQualityFeature.FULL_PROGRAM_GENERATION,
        )
        val optIn = plan as CoachRequestPlan.NeedsCloudOptIn
        assertEquals(CloudQualityFeature.FULL_PROGRAM_GENERATION, optIn.feature)
        assertTrue(optIn.message.contains("API key"), optIn.message)
    }

    @Test
    fun `cloud selected but key missing still surfaces the opt-in state`() {
        val settings = AiSettings(mode = AiMode.CLOUD, cloudProvider = CloudProvider.GEMINI, cloudApiKeyConfigured = false)
        val plan = CoachPromptAssembler.plan(
            coach, openGate,
            aiSettings = settings,
            feature = CloudQualityFeature.PHOTO_MEAL_ANALYSIS,
        )
        assertTrue(plan is CoachRequestPlan.NeedsCloudOptIn, "expected NeedsCloudOptIn, got $plan")
    }

    @Test
    fun `cloud-quality feature runs in cloud mode once cloud is configured`() {
        val settings = AiSettings(mode = AiMode.CLOUD, cloudProvider = CloudProvider.CLAUDE, cloudApiKeyConfigured = true)
        val prompt = ready(
            CoachPromptAssembler.plan(
                coach, openGate,
                aiSettings = settings,
                feature = CloudQualityFeature.FULL_PROGRAM_GENERATION,
            ),
        )
        assertEquals(AiMode.CLOUD, prompt.mode)
    }

    @Test
    fun `ordinary features run on-device by default`() {
        val prompt = ready(
            CoachPromptAssembler.plan(
                coach, openGate,
                aiSettings = AiSettings(),
                feature = CloudQualityFeature.MORNING_BRIEF,
            ),
        )
        assertEquals(AiMode.ON_DEVICE, prompt.mode)
    }

    // -- Context rendering through the assembler ------------------------------------------

    @Test
    fun `context renders in the requested unit through the assembler`() {
        val readiness = ReadinessAssessment(
            date = LocalDate.of(2026, 11, 11),
            status = ReadinessStatus.SCORED,
            band = ReadinessBand.NORMAL,
            score = 52,
            compositeZ = 0.1,
            signals = emptyList(),
            missingSignals = emptyList(),
            baselineDaysUsed = 28,
            headline = "Normal readiness — in line with your baseline.",
        )
        val target = PrescribedExerciseTarget(
            prescription = RoutineExercise(ExerciseLibrary.benchPress, 4, 6..8, 60.0, 120),
            suggestedWeightKg = 60.0,
            reason = "Repeat the weight and build reps.",
            ghost = null,
            overload = null,
            substitutedFor = null,
            adjustmentReason = null,
        )
        val context = CoachContexts.morning(
            readiness,
            NextSessionPrescription("routine-push-a", "Push A", listOf(target), emptyList()),
            LoadAdjuster.recommend(readiness, openGate.healthGate.constraints),
        )

        val lb = ready(CoachPromptAssembler.plan(coach, openGate, context))
        assertTrue(lb.fullText.contains("132.3 lb"), lb.fullText)
        val kg = ready(CoachPromptAssembler.plan(coach, openGate, context, unit = WeightUnit.KG))
        assertTrue(kg.fullText.contains("60 kg"), kg.fullText)
        assertFalse(kg.fullText.contains("132.3"), kg.fullText)
    }
}
