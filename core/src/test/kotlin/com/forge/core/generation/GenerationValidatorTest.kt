package com.forge.core.generation

import com.forge.core.model.ActivityLevel
import com.forge.core.model.ClearanceState
import com.forge.core.model.EquipmentAccess
import com.forge.core.model.ExperienceLevel
import com.forge.core.model.GoalProfile
import com.forge.core.model.GoalType
import com.forge.core.model.CoachProfile
import com.forge.core.model.HealthProfile
import com.forge.core.model.UserPreferences
import com.forge.core.model.JointArea
import com.forge.core.model.Sex
import com.forge.core.nutrition.MacroTargets
import com.forge.core.onboarding.ExerciseExclusion
import com.forge.core.onboarding.FunctionalConstraints
import com.forge.core.onboarding.OnboardingCompletionResult
import com.forge.core.onboarding.OnboardingGate
import com.forge.core.onboarding.OnboardingGateResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Generation safety validation (blueprint 3.9): generated workouts are
 * re-vetted against the onboarding exclusions with the session engine's own
 * matching semantics, generated meal plans against the allergy list, the
 * dietary pattern, and the formula-set calorie target.
 */
class GenerationValidatorTest {

    // -- Fixtures -----------------------------------------------------------

    private val coached = UserPreferences(coach = CoachProfile("Atlas"))

    /** The full onboarding verdict for [profile], with the diet screen and coach setup done. */
    private fun gate(
        profile: HealthProfile,
        goal: GoalProfile = goalProfile(),
        preferences: UserPreferences = coached,
    ): OnboardingCompletionResult = OnboardingGate.evaluateCompletion(goal, profile, preferences)

    /** Validates [plan] for [profile] against [targets], with onboarding complete. */
    private fun validateMeal(plan: GeneratedMealPlan, profile: GoalProfile = goalProfile()) =
        GenerationValidator.validateMealPlan(plan, profile, targets, gate(HealthProfile(onboardingComplete = true), goal = profile))

    private val cleanGate = gate(HealthProfile(onboardingComplete = true))

    private val lowerBackGate = gate(
        HealthProfile(jointLimitations = setOf(JointArea.LOWER_BACK), onboardingComplete = true),
    )

    /** HR medication: HR cap 85% + scale-down-only, but NOT red-flag blocked. */
    private val cardioGate = gate(
        HealthProfile(takesHeartRateAffectingMedication = true, onboardingComplete = true),
    )

    private val blockedGate = gate(
        HealthProfile(
            hasDiagnosedHeartCondition = true,
            clearanceState = ClearanceState.REQUIRED,
            onboardingComplete = true,
        ),
    )

    private fun goalProfile(
        allergies: List<String> = emptyList(),
        dietaryPattern: String? = null,
        dislikes: List<String> = emptyList(),
    ) = GoalProfile(
        goal = GoalType.BUILD_MUSCLE,
        ageYears = 30,
        sex = Sex.MALE,
        heightCm = 180.0,
        weightKg = 80.0,
        trainingDaysPerWeek = 4,
        experienceLevel = ExperienceLevel.INTERMEDIATE,
        equipmentAccess = EquipmentAccess.FULL_GYM,
        activityLevel = ActivityLevel.MODERATE,
        dietaryPattern = dietaryPattern,
        dislikes = dislikes,
        allergies = allergies,
        dietScreenCompleted = true,
    )

    private val targets = MacroTargets(
        caloriesKcal = 2000, proteinGrams = 150, fatGrams = 70, carbGrams = 250, fibreGrams = 30,
    )

    private fun exercise(
        name: String,
        exerciseId: String? = null,
        heartRateCeilingPercentOfMax: Int? = null,
        intensityDirective: IntensityDirective = IntensityDirective.MAINTAIN,
    ) = GeneratedExercise(
        name = name,
        exerciseId = exerciseId,
        sets = 4,
        repRange = 6..8,
        targetWeightKg = 60.0,
        heartRateCeilingPercentOfMax = heartRateCeilingPercentOfMax,
        intensityDirective = intensityDirective,
    )

    private fun workoutPlan(
        exercises: List<GeneratedExercise>,
        routineDirective: IntensityDirective = IntensityDirective.MAINTAIN,
    ) = GeneratedWorkoutPlan(
        name = "Generated Program",
        routines = listOf(
            GeneratedWorkoutRoutine(
                name = "Day 1",
                exercises = exercises,
                intensityDirective = routineDirective,
            ),
        ),
    )

    private fun mealPlanOf(vararg items: GeneratedMealItem, declaredCaloriesKcal: Int? = null) =
        GeneratedMealPlan(
            name = "Generated Meal Plan",
            days = listOf(
                GeneratedMealDay(
                    label = "Day 1",
                    meals = listOf(GeneratedMeal("Lunch", items.toList())),
                    declaredCaloriesKcal = declaredCaloriesKcal,
                ),
            ),
        )

    private fun invalid(result: GenerationValidationResult): GenerationValidationResult.Invalid {
        assertTrue(result is GenerationValidationResult.Invalid, "expected Invalid, was $result")
        return result as GenerationValidationResult.Invalid
    }

    // -- Workouts -----------------------------------------------------------

    @Test
    fun `a clean generated workout passes`() {
        val plan = workoutPlan(
            listOf(
                exercise("Bench Press", exerciseId = "ex-bench-press"),
                exercise("Chest-Supported Row", exerciseId = "ex-chest-supported-row"),
            ),
        )
        val result = GenerationValidator.validateWorkout(plan, lowerBackGate)
        assertTrue(result is GenerationValidationResult.Valid, "was $result")
        assertTrue((result as GenerationValidationResult.Valid).warnings.isEmpty())
    }

    @Test
    fun `a tag-excluded exercise is caught with the trait-based reason`() {
        val plan = workoutPlan(listOf(exercise("Barbell Row", exerciseId = "ex-barbell-row")))
        val result = invalid(GenerationValidator.validateWorkout(plan, lowerBackGate))
        val violation = result.violations.single()
        assertEquals(ValidationRule.EXCLUDED_EXERCISE, violation.rule)
        assertEquals("Barbell Row", violation.subject)
        // The UNSUPPORTED_ROW trait decided it — the same reason the session engine gives.
        assertTrue(violation.reason.contains("no unsupported rowing"), violation.reason)
        assertTrue(violation.correction!!.contains("Chest-Supported Row"), violation.correction)
    }

    @Test
    fun `the name fallback catches an exercise whose exclusion has no structured form`() {
        // An exclusion expressed only as plain-language movement names (the
        // pre-tag form): tags cannot match it, so the name fallback decides.
        val nameOnlyHealth = OnboardingGateResult(
            redFlagsPresent = emptyList(),
            planGenerationBlocked = false,
            canGeneratePlans = true,
            constraints = FunctionalConstraints(
                exerciseExclusions = listOf(
                    ExerciseExclusion(
                        area = JointArea.SHOULDER,
                        excludedMovements = listOf("Overhead press"),
                        substitutions = listOf("Landmine press"),
                        reason = "Test shoulder limitation.",
                        restrictions = emptyList(),
                    ),
                ),
                heartRateCapPercentOfMax = null,
                intensityMayOnlyScaleDown = false,
                promptConstraints = emptyList(),
            ),
        )
        val nameOnlyGate = OnboardingCompletionResult(
            healthGate = nameOnlyHealth,
            dietScreenComplete = true,
            coachConfigured = true,
            canGeneratePlans = true,
        )
        val plan = workoutPlan(listOf(exercise("Overhead Press", exerciseId = "ex-overhead-press")))
        val result = invalid(GenerationValidator.validateWorkout(plan, nameOnlyGate))
        val violation = result.violations.single()
        assertEquals(ValidationRule.EXCLUDED_EXERCISE, violation.rule)
        assertTrue(violation.reason.contains("'Overhead press'"), violation.reason)
    }

    @Test
    fun `an exercise that cannot be resolved against the library is flagged`() {
        val plan = workoutPlan(listOf(exercise("Moon Squat")))
        val result = invalid(GenerationValidator.validateWorkout(plan, cleanGate))
        val violation = result.violations.single()
        assertEquals(ValidationRule.UNKNOWN_EXERCISE, violation.rule)
        assertEquals("Moon Squat", violation.subject)
    }

    @Test
    fun `an intensity ceiling above the HR cap is a violation`() {
        val plan = workoutPlan(
            listOf(exercise("Bench Press", exerciseId = "ex-bench-press", heartRateCeilingPercentOfMax = 95)),
        )
        val result = invalid(GenerationValidator.validateWorkout(plan, cardioGate))
        val violation = result.violations.single()
        assertEquals(ValidationRule.HEART_RATE_CAP_EXCEEDED, violation.rule)
        assertTrue(violation.reason.contains("85%"), violation.reason)
    }

    @Test
    fun `an intensity increase for a scale-down-only profile is a violation`() {
        val plan = workoutPlan(
            listOf(exercise("Bench Press", exerciseId = "ex-bench-press")),
            routineDirective = IntensityDirective.INCREASE,
        )
        val result = invalid(GenerationValidator.validateWorkout(plan, cardioGate))
        val violation = result.violations.single()
        assertEquals(ValidationRule.SCALE_DOWN_ONLY_VIOLATION, violation.rule)
    }

    @Test
    fun `a red-flag blocked gate refuses generation outright`() {
        val plan = workoutPlan(listOf(exercise("Barbell Row", exerciseId = "ex-barbell-row")))
        val result = GenerationValidator.validateWorkout(plan, blockedGate)
        assertTrue(result is GenerationValidationResult.Refused, "was $result")
        val refused = result as GenerationValidationResult.Refused
        assertEquals(listOf("Diagnosed heart condition"), refused.redFlagsPresent)
        assertTrue(
            GenerationValidator.regenerationNote(result).startsWith("Do not regenerate"),
        )
    }

    @Test
    fun `unfinished onboarding refuses both kinds of plan, after any red flag`() {
        val health = HealthProfile(onboardingComplete = true)
        val unfinished = listOf(
            gate(health, preferences = UserPreferences.defaults()),
            gate(health, goal = goalProfile().copy(dietScreenCompleted = false)),
            gate(HealthProfile()),
        )
        val workout = workoutPlan(listOf(exercise("Barbell Row", exerciseId = "ex-barbell-row")))
        val meals = mealPlanOf(
            GeneratedMealItem("Rice Bowl", ingredients = listOf("rice", "black beans"), caloriesKcal = 2000),
        )
        for (onboarding in unfinished) {
            for (result in listOf(
                GenerationValidator.validateWorkout(workout, onboarding),
                GenerationValidator.validateMealPlan(meals, goalProfile(), targets, onboarding),
            )) {
                val refused = result as GenerationValidationResult.Refused
                assertTrue(refused.reason.contains("onboarding is not complete"), refused.reason)
            }
        }
        // A red flag is refused as such, even with setup unfinished.
        val pending = HealthProfile(
            hasDiagnosedHeartCondition = true, clearanceState = ClearanceState.REQUIRED, onboardingComplete = true,
        )
        val redFlag = GenerationValidator.validateMealPlan(
            meals, goalProfile(), targets, gate(pending, preferences = UserPreferences.defaults()),
        ) as GenerationValidationResult.Refused
        assertEquals(listOf("Diagnosed heart condition"), redFlag.redFlagsPresent)
        assertTrue(redFlag.reason.contains("medical clearance"), redFlag.reason)
    }

    // -- Meal plans -----------------------------------------------------------

    @Test
    fun `negated dietary patterns are not enforced`() {
        val chicken = mealPlanOf(
            GeneratedMealItem("Grilled Chicken Salad", ingredients = listOf("chicken breast", "lettuce"), caloriesKcal = 2000),
        )
        for (pattern in listOf("non-vegetarian", "Non vegetarian", "not vegan", "semi-vegetarian", "nonvegetarian")) {
            val result = validateMeal(chicken, goalProfile(dietaryPattern = pattern))
            assertTrue(result is GenerationValidationResult.Valid, "'$pattern' was $result")
        }
        // Affirmed names still apply, including next to a negated one.
        assertTrue(validateMeal(chicken, goalProfile(dietaryPattern = "Lacto-ovo vegetarian")) is GenerationValidationResult.Invalid)
        val cheese = mealPlanOf(
            GeneratedMealItem("Cheese Omelette", ingredients = listOf("egg", "cheese"), caloriesKcal = 2000),
        )
        // Vegetarian, not vegan: dairy and egg are fine, meat is not.
        assertTrue(validateMeal(cheese, goalProfile(dietaryPattern = "vegetarian but not vegan")) is GenerationValidationResult.Valid)
        assertTrue(validateMeal(chicken, goalProfile(dietaryPattern = "vegetarian but not vegan")) is GenerationValidationResult.Invalid)
    }

    @Test
    fun `a clean generated meal plan passes`() {
        val plan = mealPlanOf(
            GeneratedMealItem(
                "Grilled Chicken Bowl",
                ingredients = listOf("chicken breast", "rice", "broccoli"),
                caloriesKcal = 1200,
            ),
            GeneratedMealItem(
                "Greek Yogurt and Berries",
                ingredients = listOf("greek yogurt", "strawberries", "honey"),
                caloriesKcal = 800,
            ),
        )
        val result = validateMeal(plan, goalProfile())
        assertTrue(result is GenerationValidationResult.Valid, "was $result")
        assertTrue((result as GenerationValidationResult.Valid).warnings.isEmpty())
    }

    @Test
    fun `allergens are caught across case, plurals, and ingredient lists`() {
        val plan = mealPlanOf(
            GeneratedMealItem(
                "Peanut Noodles",
                ingredients = listOf("rice noodles", "Peanut butter", "soy sauce"),
            ),
            GeneratedMealItem(
                "Breakfast Wrap",
                ingredients = listOf("flour tortilla", "SCRAMBLED EGGS", "cheese"),
            ),
            declaredCaloriesKcal = 2000,
        )
        val profile = goalProfile(allergies = listOf("peanuts", "Egg"))
        val result = invalid(validateMeal(plan, profile))
        assertEquals(2, result.violations.size)
        assertTrue(result.violations.all { it.rule == ValidationRule.ALLERGEN_PRESENT })
        assertTrue(result.violations.any { it.subject == "Peanut Noodles" })
        assertTrue(result.violations.any { it.subject == "Breakfast Wrap" })
    }

    @Test
    fun `whole-word matching does not trip an allergen on a longer word`() {
        val plan = mealPlanOf(
            GeneratedMealItem(
                "Eggplant Parmesan",
                ingredients = listOf("eggplant", "tomato", "olive oil"),
            ),
            declaredCaloriesKcal = 2000,
        )
        val result = validateMeal(plan, goalProfile(allergies = listOf("egg")))
        assertTrue(result is GenerationValidationResult.Valid, "was $result")
    }

    @Test
    fun `a dietary pattern violation is caught`() {
        val plan = mealPlanOf(
            GeneratedMealItem(
                "Grilled Chicken Salad",
                ingredients = listOf("chicken breast", "lettuce", "olive oil"),
            ),
            declaredCaloriesKcal = 2000,
        )
        val profile = goalProfile(dietaryPattern = "vegetarian")
        val result = invalid(validateMeal(plan, profile))
        val violation = result.violations.single()
        assertEquals(ValidationRule.DIETARY_PATTERN_VIOLATION, violation.rule)
        assertTrue(violation.reason.contains("vegetarian"), violation.reason)
    }

    @Test
    fun `a disliked food is a warning only and the plan stays valid`() {
        val plan = mealPlanOf(
            GeneratedMealItem(
                "Rice Bowl",
                ingredients = listOf("rice", "black beans", "cilantro"),
            ),
            declaredCaloriesKcal = 2000,
        )
        val profile = goalProfile(dislikes = listOf("cilantro"))
        val result = validateMeal(plan, profile)
        assertTrue(result is GenerationValidationResult.Valid, "was $result")
        val warnings = (result as GenerationValidationResult.Valid).warnings
        assertEquals(1, warnings.size)
        assertEquals(ValidationRule.DISLIKED_FOOD, warnings.single().rule)
    }

    @Test
    fun `an item without ingredients lands in the unverifiable warning state`() {
        val plan = mealPlanOf(
            GeneratedMealItem("Garden Salad", ingredients = null, caloriesKcal = 2000),
        )
        val result = validateMeal(plan, goalProfile(allergies = listOf("peanut")))
        assertTrue(result is GenerationValidationResult.Valid, "was $result")
        val warnings = (result as GenerationValidationResult.Valid).warnings
        assertEquals(1, warnings.size)
        assertEquals(ValidationRule.UNVERIFIABLE_INGREDIENTS, warnings.single().rule)
    }

    @Test
    fun `a day wildly off the calorie target is a violation, and the band edge passes`() {
        val offTarget = mealPlanOf(
            GeneratedMealItem("Light Soup", ingredients = listOf("vegetable broth", "carrots")),
            declaredCaloriesKcal = 1200,
        )
        val result = invalid(validateMeal(offTarget, goalProfile()))
        val violation = result.violations.single()
        assertEquals(ValidationRule.CALORIES_OUT_OF_RANGE, violation.rule)
        assertTrue(violation.reason.contains("2000 kcal"), violation.reason)

        val atBandEdge = mealPlanOf(
            GeneratedMealItem("Light Soup", ingredients = listOf("vegetable broth", "carrots")),
            declaredCaloriesKcal = 1800, // exactly −10% of the 2000 kcal target
        )
        val edgeResult = validateMeal(atBandEdge, goalProfile())
        assertTrue(edgeResult is GenerationValidationResult.Valid, "was $edgeResult")
    }

    @Test
    fun `a declared total that contradicts its items is caught, and the items are judged`() {
        // Items add up to 3500 kcal; the day claims 2000 to match the target.
        val inconsistent = mealPlanOf(
            GeneratedMealItem("Pasta Bake", ingredients = listOf("pasta", "tomato", "cheese"), caloriesKcal = 2000),
            GeneratedMealItem("Dessert", ingredients = listOf("flour", "sugar", "butter"), caloriesKcal = 1500),
            declaredCaloriesKcal = 2000,
        )
        val result = invalid(validateMeal(inconsistent, goalProfile()))
        val rules = result.violations.map { it.rule }.toSet()
        assertEquals(setOf(ValidationRule.CALORIE_TOTAL_MISMATCH, ValidationRule.CALORIES_OUT_OF_RANGE), rules)
        assertTrue(result.violations.first { it.rule == ValidationRule.CALORIES_OUT_OF_RANGE }.reason.contains("3500 kcal"))

        // Rounding-level differences are fine: items 1990, declared 2000.
        val rounded = mealPlanOf(
            GeneratedMealItem("Pasta Bake", ingredients = listOf("pasta", "tomato", "cheese"), caloriesKcal = 1990),
            declaredCaloriesKcal = 2000,
        )
        assertTrue(validateMeal(rounded, goalProfile()) is GenerationValidationResult.Valid)
    }

    @Test
    fun `stated item calories count even when another item states none`() {
        // A 3500 kcal item plus one with no calories, the day declaring 2000.
        // The unstated item can't bring the known 3500 back into the band.
        val partial = mealPlanOf(
            GeneratedMealItem("Pasta Bake", ingredients = listOf("pasta", "tomato", "cheese"), caloriesKcal = 3500),
            GeneratedMealItem("Side Salad", ingredients = listOf("lettuce", "cucumber")),
            declaredCaloriesKcal = 2000,
        )
        val result = invalid(validateMeal(partial, goalProfile()))
        assertEquals(
            setOf(ValidationRule.CALORIE_TOTAL_MISMATCH, ValidationRule.CALORIES_OUT_OF_RANGE),
            result.violations.map { it.rule }.toSet(),
        )
        assertTrue(result.violations.all { it.reason.contains("3500 kcal") }, result.violations.toString())

        // With no declared total, the stated subtotal alone is over the band.
        val undeclared = mealPlanOf(
            GeneratedMealItem("Pasta Bake", ingredients = listOf("pasta", "tomato", "cheese"), caloriesKcal = 3500),
            GeneratedMealItem("Side Salad", ingredients = listOf("lettuce", "cucumber")),
        )
        assertEquals(
            listOf(ValidationRule.CALORIES_OUT_OF_RANGE),
            invalid(validateMeal(undeclared, goalProfile())).violations.map { it.rule },
        )

        // A stated subtotal that fits under the declared total still lets it stand in.
        val consistent = mealPlanOf(
            GeneratedMealItem("Pasta Bake", ingredients = listOf("pasta", "tomato", "cheese"), caloriesKcal = 1500),
            GeneratedMealItem("Side Salad", ingredients = listOf("lettuce", "cucumber")),
            declaredCaloriesKcal = 2000,
        )
        assertTrue(validateMeal(consistent, goalProfile()) is GenerationValidationResult.Valid)
    }

    @Test
    fun `negative calories are rejected, not netted against real food`() {
        // 3500 and -1500 net to 2000, matching both the declared total and the target.
        val offset = mealPlanOf(
            GeneratedMealItem("Pasta Bake", ingredients = listOf("pasta", "tomato", "cheese"), caloriesKcal = 3500),
            GeneratedMealItem("Calorie Credit", ingredients = listOf("water"), caloriesKcal = -1500),
            declaredCaloriesKcal = 2000,
        )
        val violations = invalid(validateMeal(offset, goalProfile())).violations
        assertEquals("Calorie Credit", violations.single { it.rule == ValidationRule.NEGATIVE_CALORIES }.subject)
        // The real food is still judged: 3500 kcal is over the band.
        assertTrue(violations.any { it.rule == ValidationRule.CALORIES_OUT_OF_RANGE && it.reason.contains("3500 kcal") })

        val negativeDay = mealPlanOf(
            GeneratedMealItem("Light Soup", ingredients = listOf("vegetable broth", "carrots")),
            declaredCaloriesKcal = -2000,
        )
        assertEquals(
            ValidationRule.NEGATIVE_CALORIES,
            invalid(validateMeal(negativeDay, goalProfile())).violations.single().rule,
        )
    }

    // -- Regeneration guidance --------------------------------------------------

    @Test
    fun `the correction note names the offending exercises and their reasons`() {
        val plan = workoutPlan(listOf(exercise("Barbell Row", exerciseId = "ex-barbell-row")))
        val result = GenerationValidator.validateWorkout(plan, lowerBackGate)
        val note = GenerationValidator.regenerationNote(result)
        assertTrue(note.contains("Regenerate"), note)
        assertTrue(note.contains("Barbell Row"), note)
        assertTrue(note.contains("no unsupported rowing"), note)
    }

    @Test
    fun `the correction note names the offending foods and their allergens`() {
        val plan = mealPlanOf(
            GeneratedMealItem(
                "Peanut Noodles",
                ingredients = listOf("rice noodles", "peanut butter"),
            ),
            declaredCaloriesKcal = 2000,
        )
        val result = validateMeal(plan, goalProfile(allergies = listOf("peanut")))
        val note = GenerationValidator.regenerationNote(result)
        assertTrue(note.contains("Peanut Noodles"), note)
        assertTrue(note.contains("peanut"), note)
    }
}
