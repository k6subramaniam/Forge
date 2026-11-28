package com.forge.mobile

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.forge.core.model.GoalProfile
import com.forge.core.model.HealthProfile
import com.forge.core.model.UserPreferences
import com.forge.core.onboarding.OnboardingGate
import com.forge.mobile.data.ForgeRepository
import com.forge.mobile.health.HealthConnectWriter
import com.forge.mobile.theme.ForgeTheme
import com.forge.mobile.ui.HistoryScreen
import com.forge.mobile.ui.HomeScreen
import com.forge.mobile.ui.OnboardingResume
import com.forge.mobile.ui.OnboardingScreen
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val app get() = application as ForgeApplication

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            ForgeTheme {
                ForgeApp(app.repository, app.healthConnect, onPlansChanged = app::syncWatch)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Pick up sessions the watch finished while the app was closed, and send
        // the watch plans that reflect them (and today's date).
        app.syncWatch()
    }
}

internal enum class MobileDestination { ONBOARDING, CLEARANCE, FINISH_SETUP, HOME, HISTORY }

/**
 * Where a launch starts, from the stored onboarding answers. Home is reachable
 * only once the full onboarding gate passes ([OnboardingGate.evaluateCompletion]:
 * health screen, diet screen and a named coach). A red flag still awaiting
 * clearance reopens the clearance screen, even after a restart (blueprint 3.0:
 * the gate is mandatory, never skipped). A passed health screen that is missing
 * a later step, as on an install from before coach setup existed, resumes at
 * that step instead of starting over.
 */
internal fun startDestinationFor(
    goal: GoalProfile?,
    health: HealthProfile?,
    preferences: UserPreferences,
): MobileDestination = when {
    health == null || !health.onboardingComplete || goal == null -> MobileDestination.ONBOARDING
    OnboardingGate.evaluate(health).planGenerationBlocked -> MobileDestination.CLEARANCE
    !OnboardingGate.evaluateCompletion(goal, health, preferences).canGeneratePlans -> MobileDestination.FINISH_SETUP
    else -> MobileDestination.HOME
}

/**
 * Phase 1 navigation: a simple state machine instead of a nav library. Five
 * destinations don't justify one yet.
 *
 * The destination comes from the stored onboarding answers (see
 * [startDestinationFor]), at launch and again whenever an onboarding screen
 * finishes, so each step leads to whatever is still missing. Nothing is shown
 * until the first read finishes, so the onboarding screen never flashes for a
 * user who has already completed it.
 */
@Composable
fun ForgeApp(
    repository: ForgeRepository,
    healthConnect: HealthConnectWriter,
    onPlansChanged: () -> Unit,
) {
    var destination by remember { mutableStateOf<MobileDestination?>(null) }
    var storedHealth by remember { mutableStateOf<HealthProfile?>(null) }
    var resume by remember { mutableStateOf<OnboardingResume?>(null) }
    val scope = rememberCoroutineScope()

    suspend fun route() {
        val goal = repository.goalProfile()
        val health = repository.healthProfile()
        val preferences = repository.userPreferences()
        storedHealth = health
        resume = if (goal != null && health != null) OnboardingResume(goal, health, preferences) else null
        destination = startDestinationFor(goal, health, preferences)
    }

    LaunchedEffect(repository) {
        if (destination == null) route()
    }

    // The answers now allow (or block) plans: tell the watch, then go wherever
    // the stored answers lead (Home, or a step still missing).
    val onSetupFinished: () -> Unit = {
        onPlansChanged()
        scope.launch { route() }
    }

    Surface(color = MaterialTheme.colorScheme.background) {
        when (destination) {
            null -> Unit // reading the stored answers
            MobileDestination.ONBOARDING -> OnboardingScreen(
                repository = repository,
                onFinished = onSetupFinished,
            )
            MobileDestination.CLEARANCE -> OnboardingScreen(
                repository = repository,
                onFinished = onSetupFinished,
                pendingClearance = storedHealth?.let(OnboardingGate::evaluate),
            )
            MobileDestination.FINISH_SETUP -> OnboardingScreen(
                repository = repository,
                onFinished = onSetupFinished,
                resume = resume,
            )
            MobileDestination.HOME -> HomeScreen(
                repository = repository,
                healthConnect = healthConnect,
                onOpenHistory = { destination = MobileDestination.HISTORY },
                onHealthConnectChanged = onPlansChanged,
            )
            MobileDestination.HISTORY -> HistoryScreen(
                repository = repository,
                onBack = { destination = MobileDestination.HOME },
            )
        }
    }
}
