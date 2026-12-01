package com.riyadm.wakenudge.engine

import com.riyadm.wakenudge.engine.policy.AfterDismissPolicy
import com.riyadm.wakenudge.engine.policy.AfterDismissPolicy.Ending
import com.riyadm.wakenudge.engine.policy.AfterDismissPolicy.Launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AfterDismissPolicyTest {

    private val app = "org.example.news"

    @Test fun `a real alarm dismissed on its screen opens the chosen app`() {
        for (kind in listOf(RingKind.PRIMARY, RingKind.SNOOZE_RETURN, RingKind.BACKUP, RingKind.WAKE_CHECK_RERING)) {
            assertEquals(kind.name, app, AfterDismissPolicy.appToOpen(kind, Ending.DISMISSED, app))
        }
    }

    @Test fun `the way out ends the morning too, so it opens the app`() {
        assertEquals(app, AfterDismissPolicy.appToOpen(RingKind.PRIMARY, Ending.WAY_OUT, app))
    }

    @Test fun `a snooze, a timeout or an Emergency pause never opens it`() {
        for (ending in listOf(Ending.SNOOZED, Ending.TIMED_OUT, Ending.EMERGENCY_PAUSE, Ending.ELSEWHERE)) {
            assertNull(ending.name, AfterDismissPolicy.appToOpen(RingKind.PRIMARY, ending, app))
        }
    }

    @Test fun `a timer or a test ring never opens it`() {
        assertNull(AfterDismissPolicy.appToOpen(RingKind.TIMER, Ending.DISMISSED, app))
        assertNull(AfterDismissPolicy.appToOpen(RingKind.TEST, Ending.DISMISSED, app))
        assertNull(AfterDismissPolicy.appToOpen(RingKind.TEST, Ending.WAY_OUT, app))
    }

    @Test fun `no app, or a value that is not a package name, opens nothing`() {
        assertNull(AfterDismissPolicy.appToOpen(RingKind.PRIMARY, Ending.DISMISSED, null))
        assertNull(AfterDismissPolicy.appToOpen(RingKind.PRIMARY, Ending.DISMISSED, ""))
        assertNull(AfterDismissPolicy.appToOpen(RingKind.PRIMARY, Ending.DISMISSED, "not a package"))
        assertNull(AfterDismissPolicy.appToOpen(RingKind.PRIMARY, Ending.DISMISSED, "com.evil/.Activity"))
    }

    @Test fun `it is opened only from a screen in front, with an app that can still be started`() {
        assertEquals(Launch.Open(app), AfterDismissPolicy.launch(app, launchable = true, screenVisible = true, anotherRingOn = false))
        assertEquals(Launch.NotInstalled, AfterDismissPolicy.launch(app, launchable = false, screenVisible = true, anotherRingOn = false))
        assertEquals(Launch.NotInFront, AfterDismissPolicy.launch(app, launchable = true, screenVisible = false, anotherRingOn = false))
        assertEquals(Launch.Nothing, AfterDismissPolicy.launch(null, launchable = true, screenVisible = true, anotherRingOn = false))
    }

    @Test fun `an alarm that starts ringing meanwhile keeps the screen, and the app is not opened over it`() {
        assertEquals(Launch.AnotherRing, AfterDismissPolicy.launch(app, launchable = true, screenVisible = true, anotherRingOn = true))
        assertEquals(true, AfterDismissPolicy.logMessage(Launch.AnotherRing, alarmId = 4)?.contains("another"))
    }

    @Test fun `what a missing app reports names no package`() {
        val message = AfterDismissPolicy.logMessage(Launch.NotInstalled, alarmId = 4)
        assertEquals(false, message?.contains(app))
        assertEquals(true, message?.contains("4"))
        assertNull(AfterDismissPolicy.logMessage(Launch.Nothing, alarmId = 4))
    }
}
