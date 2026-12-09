package com.riyadm.wakenudge.ui

import android.view.View
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.riyadm.wakenudge.domain.model.Alarm
import com.riyadm.wakenudge.domain.model.AppSettings
import com.riyadm.wakenudge.domain.repository.SettingsRepository
import com.riyadm.wakenudge.engine.RingKind
import com.riyadm.wakenudge.engine.RingPhase
import com.riyadm.wakenudge.engine.RingSession
import com.riyadm.wakenudge.engine.RingSessionStore
import com.riyadm.wakenudge.ui.breathe.BreatheScreen
import com.riyadm.wakenudge.ui.breathe.BreatheViewModel
import com.riyadm.wakenudge.ui.theme.WakeNudgeTheme
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The breathing page gets out of the way of a ring, and holds the screen on only while a session runs. */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class BreatheUiTest {
    @get:Rule(order = 0) val hilt = HiltAndroidRule(this)
    @get:Rule(order = 1) val compose = createComposeRule()

    private class Settings : SettingsRepository {
        private val state = MutableStateFlow(AppSettings())
        override val settings: Flow<AppSettings> = state
        override suspend fun current() = state.value
        override suspend fun update(transform: (AppSettings) -> AppSettings) { state.value = transform(state.value) }
        override suspend fun replace(settings: AppSettings) { state.value = settings }
    }

    private val ring = RingSessionStore()
    private val closed = AtomicInteger()
    private lateinit var view: View

    private fun show(fontScale: Float = 1f) {
        val viewModel = BreatheViewModel(ring, Settings())
        compose.setContent {
            view = LocalView.current
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                WakeNudgeTheme { BreatheScreen(onClose = { closed.incrementAndGet() }, viewModel = viewModel) }
            }
        }
    }

    /**
     * Starts a session. While one runs the circle is redrawn every frame, so the screen is never idle the way the test
     * framework waits for: from here the test drives the clock itself, a frame at a time.
     */
    private fun startSession() {
        compose.onNodeWithText("Start").performScrollTo()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText("Start").performClick()
        frames(3)
    }

    private fun frames(count: Int) = repeat(count) { compose.mainClock.advanceTimeByFrame() }

    @Test fun closesItselfWhenAnAlarmStartsRingingDuringASession() {
        show()
        startSession()
        compose.onNodeWithText("Stop").assertExists()
        ring.set(RingSession(Alarm(label = "Gym"), RingKind.PRIMARY, RingPhase.RINGING, eventId = 1, scheduledAt = 0, startedAt = 0))
        val end = android.os.SystemClock.elapsedRealtime() + 5_000
        while (closed.get() == 0 && android.os.SystemClock.elapsedRealtime() < end) {
            frames(1)
            Thread.sleep(20)
        }
        assertEquals(1, closed.get())
    }

    @Test fun closesAtOnceWhenOpenedDuringARing() {
        ring.set(RingSession(Alarm(label = "Gym"), RingKind.PRIMARY, RingPhase.RINGING, eventId = 1, scheduledAt = 0, startedAt = 0))
        show()
        compose.waitUntil(5_000) { closed.get() > 0 }
    }

    @Test fun keepsTheScreenOnOnlyWhileASessionRuns() {
        show()
        compose.runOnIdle { assertFalse(view.keepScreenOn) }
        startSession()
        compose.runOnIdle { assertTrue(view.keepScreenOn) }
        compose.onNodeWithText("Stop").performClick()
        frames(3)
        compose.runOnIdle { assertFalse(view.keepScreenOn) }
        assertEquals(0, closed.get())
    }

    @Test fun startIsReachableAtFontScaleTwo() {
        show(fontScale = 2f)
        startSession()
        compose.onNodeWithText("Stop").assertExists()
    }
}
