package com.riyadm.wakenudge.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.riyadm.wakenudge.domain.model.Alarm
import com.riyadm.wakenudge.domain.model.AppSettings
import com.riyadm.wakenudge.domain.model.ThemeMode
import com.riyadm.wakenudge.engine.RingKind
import com.riyadm.wakenudge.engine.RingPhase
import com.riyadm.wakenudge.engine.RingSession
import com.riyadm.wakenudge.ui.ring.RingActions
import com.riyadm.wakenudge.ui.ring.RingMissionContent
import com.riyadm.wakenudge.ui.ring.RingScreen
import com.riyadm.wakenudge.ui.theme.WakeNudgeTheme
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** An alarm's own picture behind the ring screen changes nothing about how it is used, at the largest font too. */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class RingPictureUiTest {
    @get:Rule(order = 0) val hilt = HiltAndroidRule(this)
    @get:Rule(order = 1) val compose = createComposeRule()

    /** The worst picture for light text: all white. */
    private fun whitePicture(): ImageBitmap = ImageBitmap(360, 720).also { bitmap ->
        Canvas(bitmap).drawRect(Rect(0f, 0f, 360f, 720f), Paint().apply { color = Color.White })
    }

    @Test fun theControlsStayUsableOverAPictureAtFontScaleTwo() {
        val dismissed = AtomicInteger()
        val picture = whitePicture()
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                WakeNudgeTheme(themeMode = ThemeMode.DARK) {
                    RingScreen(
                        session = RingSession(Alarm(label = "Gym"), RingKind.PRIMARY, RingPhase.RINGING, eventId = 1, scheduledAt = 0, startedAt = 0),
                        settings = AppSettings(),
                        actions = RingActions(
                            onSnooze = {}, onDismiss = { dismissed.incrementAndGet() }, onEmergencyStop = {}, onAddMinute = {},
                            onHide = {}, onInteraction = {}, onMissionProgress = {},
                        ),
                        missionContent = { missions, onInteraction, onProgress, onComplete, first ->
                            RingMissionContent(missions, onInteraction, onProgress, onComplete, first)
                        },
                        picture = picture,
                    )
                }
            }
        }
        compose.onNodeWithText("Gym").assertExists()
        compose.onNodeWithText("Emergency").assertExists()
        compose.onNodeWithContentDescription("Dismiss alarm").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(1, dismissed.get())
    }
}
