package com.riyadm.wakenudge.engine

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.riyadm.wakenudge.core.TimeSource
import com.riyadm.wakenudge.domain.model.Alarm
import com.riyadm.wakenudge.domain.model.AlarmOutcome
import com.riyadm.wakenudge.domain.model.AntiOversleepSettings
import com.riyadm.wakenudge.domain.model.VibrationSettings
import com.riyadm.wakenudge.domain.model.VolumeSettings
import com.riyadm.wakenudge.domain.repository.AlarmRepository
import com.riyadm.wakenudge.domain.repository.HistoryRepository
import com.riyadm.wakenudge.domain.scheduling.AlarmScheduler
import com.riyadm.wakenudge.engine.sleeptrack.SmartWaker
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Smart wake's one way into the alarm: the next alarm's own registered trigger, delivered early through the real
 * AlarmReceiver, trigger handler, ring controller and ring service. The ring must belong to the alarm's real occurrence,
 * and that occurrence must never ring a second time at its own time.
 */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class SmartWakeInstrumentedTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @Inject lateinit var alarms: AlarmRepository
    @Inject lateinit var history: HistoryRepository
    @Inject lateinit var scheduler: AlarmScheduler
    @Inject lateinit var ring: RingController
    @Inject lateinit var store: RingSessionStore
    @Inject lateinit var pending: PendingAlarms
    @Inject lateinit var time: TimeSource
    @Inject lateinit var runtime: RuntimeState
    @Inject lateinit var waker: SmartWaker
    /** Tests record ring requests instead of starting the real service; the request is what the trigger produced. */
    @Inject lateinit var starter: com.riyadm.wakenudge.RecordingStarter
    @Inject lateinit var diagnostics: com.riyadm.wakenudge.domain.repository.DiagnosticsLog

    private val created = mutableListOf<Long>()

    @Before fun setUp() {
        hilt.inject()
        starter.requests.clear()
    }

    /** Waits for the trigger to ask for this alarm's ring, then starts it the way the ring service would. */
    private suspend fun awaitRing(id: Long): RingRequest {
        await("the trigger to ask for alarm $id to ring") { starter.requests.any { it.alarmId == id } }
        val request = starter.requests.first { it.alarmId == id }
        assertNotNull("the ring begins", ring.begin(request))
        return request
    }

    @After fun tearDown() = runBlocking {
        if (store.current != null) ring.dismiss()
        for (id in created) {
            scheduler.cancel(id)
            alarms.getAlarm(id)?.let { alarms.delete(it.id) }
            for (kind in TriggerKind.entries) for (i in 0..3) pending.cancel(kind, id, i)
        }
        store.set(null)
        runtime.clearDurableRing()
        pending.cancel(TriggerKind.RING_SENTINEL, RingIds.SENTINEL_TRIGGER_ID)
    }

    /** Quiet, no backup, no vibration: a real ring, as short and soft as a test can make it. */
    private fun quietAlarmIn(minutes: Long, repeatMask: Int): Alarm {
        val at = time.now().plusMinutes(minutes)
        return Alarm(
            label = "smart wake test", hour = at.hour, minute = at.minute, repeatDaysMask = repeatMask,
            volume = VolumeSettings(level = 1, rampSeconds = 0, rampStartPercent = 100, escalateWhenIgnored = false),
            vibration = VibrationSettings(enabled = false),
            antiOversleep = AntiOversleepSettings(backupEnabled = false),
        )
    }

    private fun await(what: String, timeoutMs: Long = 15_000, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < end) {
            if (condition()) return
            Thread.sleep(50)
        }
        val log = runBlocking { diagnostics.recent(30) }.joinToString("\n") { it.toString() }
        fail("timed out waiting for: $what; service start failure: ${runtime.lastServiceStartFailure}; current: ${store.current}\n$log")
    }

    @Test fun ringingEarlyRingsTheRealOccurrenceOnceAndArmsTheNextDay() = runBlocking {
        val id = alarms.save(quietAlarmIn(20, Alarm.EVERY_DAY_MASK)).also { created += it }
        scheduler.schedule(id)
        val scheduledAt = scheduler.nextTriggerOf(id)!!
        assertEquals("smart wake looks at this alarm", id, waker.nextAlarm()?.alarm?.id)

        assertTrue("the registered trigger was sent", waker.ringNow(id))
        val request = awaitRing(id)
        assertEquals("the ring is for the alarm's own time", scheduledAt, request.scheduledAt)
        assertEquals(RingKind.PRIMARY, request.kind)

        val event = history.findOccurrence(id, scheduledAt)
        assertNotNull("the ring is recorded as the alarm's own occurrence", event)
        assertEquals(scheduledAt, event!!.scheduledAt)
        assertTrue("it fired before its time", event.firedAt < scheduledAt)
        assertEquals(AlarmOutcome.RINGING, event.outcome)
        assertTrue("the next occurrence is armed", pending.isScheduled(TriggerKind.ALARM, id))

        assertTrue(ring.dismiss())
        await("the ring to end") { store.current == null }
        assertEquals(AlarmOutcome.DISMISSED, history.findOccurrence(id, scheduledAt)!!.outcome)
        // The alarm time comes: the same occurrence delivered again must not ring a second time.
        assertNull("no second ring at the alarm time", ring.onAlarmFired(id, scheduledAt))
    }

    @Test fun aOneTimeAlarmRungEarlySwitchesItselfOffAndKeepsNoTrigger() = runBlocking {
        val id = alarms.save(quietAlarmIn(20, 0)).also { created += it }
        scheduler.schedule(id)
        val scheduledAt = scheduler.nextTriggerOf(id)!!

        assertTrue(waker.ringNow(id))
        awaitRing(id)
        assertEquals(scheduledAt, history.findOccurrence(id, scheduledAt)!!.scheduledAt)
        assertFalse("a one-time alarm is off once it has rung", alarms.getAlarm(id)!!.enabled)
        assertFalse("and nothing is left to ring at its time", pending.isScheduled(TriggerKind.ALARM, id))
        assertTrue(ring.dismiss())
    }

    @Test fun anAlarmWithNoRegisteredTriggerIsNotRung() = runBlocking {
        val id = alarms.save(quietAlarmIn(20, Alarm.EVERY_DAY_MASK).copy(enabled = false)).also { created += it }
        scheduler.schedule(id)
        assertFalse(pending.isScheduled(TriggerKind.ALARM, id))
        assertFalse(waker.ringNow(id))
        Thread.sleep(1_500)
        assertTrue("nothing asked to ring", starter.requests.none { it.alarmId == id })
    }
}
