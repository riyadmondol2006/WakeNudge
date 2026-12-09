package com.riyadm.wakenudge.domain

import com.riyadm.wakenudge.data.backup.CountingSurfaces
import com.riyadm.wakenudge.data.backup.SilentLog
import com.riyadm.wakenudge.domain.model.Alarm
import com.riyadm.wakenudge.domain.model.AlarmDefaults
import com.riyadm.wakenudge.domain.model.AlarmGroup
import com.riyadm.wakenudge.domain.model.Hardness
import com.riyadm.wakenudge.domain.repository.AlarmRepository
import com.riyadm.wakenudge.domain.repository.GroupRepository
import com.riyadm.wakenudge.domain.scheduling.AlarmScheduler
import com.riyadm.wakenudge.domain.scheduling.NapAlarm
import com.riyadm.wakenudge.domain.scheduling.NextAlarm
import com.riyadm.wakenudge.domain.scheduling.NextTriggerCalculator
import com.riyadm.wakenudge.domain.usecase.ActionResult
import com.riyadm.wakenudge.domain.usecase.ActiveRingQuery
import com.riyadm.wakenudge.domain.usecase.AlarmActions
import com.riyadm.wakenudge.engine.MemoryAlarms
import com.riyadm.wakenudge.engine.TestClock
import java.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A nap goes through the same save as a new alarm from the editor, and the snackbar's Undo takes it back. */
class NapAlarmFlowTest {

    private val clock = TestClock(Instant.parse("2026-12-09T14:15:20Z").toEpochMilli())

    /** Stamps `updatedAt` on every write, as Room does, so the grace after a save applies. */
    private val alarms = object : AlarmRepository {
        val inner = MemoryAlarms()
        override fun observeAlarms(): Flow<List<Alarm>> = inner.observeAlarms()
        override fun observeAlarm(id: Long): Flow<Alarm?> = inner.observeAlarm(id)
        override suspend fun getAlarms(): List<Alarm> = inner.getAlarms()
        override suspend fun getAlarm(id: Long): Alarm? = inner.getAlarm(id)
        override suspend fun save(alarm: Alarm): Long = inner.save(alarm.copy(updatedAt = clock.now))
        override suspend fun delete(id: Long) = inner.delete(id)
        override suspend fun setEnabled(id: Long, enabled: Boolean) = inner.setEnabled(id, enabled)
        override suspend fun setSkipDay(id: Long, epochDay: Long?) = inner.setSkipDay(id, epochDay)
        override suspend fun replaceAll(alarms: List<Alarm>) = inner.replaceAll(alarms)
    }

    private val groups = object : GroupRepository {
        override fun observeGroups(): Flow<List<AlarmGroup>> = flowOf(emptyList())
        override suspend fun getGroups(): List<AlarmGroup> = emptyList()
        override suspend fun save(group: AlarmGroup): Long = group.id
        override suspend fun delete(id: Long) = Unit
        override suspend fun setEnabled(id: Long, enabled: Boolean) = Unit
        override suspend fun replaceAll(groups: List<AlarmGroup>) = Unit
    }

    /** Arms each alarm where the calculator says, as the real scheduler does. */
    private val scheduler = object : AlarmScheduler {
        val armed = HashMap<Long, Long>()
        val cancelled = mutableListOf<Long>()
        override suspend fun rescheduleAll(reason: String) = Unit
        override suspend fun schedule(alarmId: Long, afterMillis: Long) {
            val alarm = alarms.getAlarm(alarmId)
            val at = alarm?.let { NextTriggerCalculator().next(it, clock.now()) }
            if (at == null) armed.remove(alarmId) else armed[alarmId] = at.toInstant().toEpochMilli()
        }
        override suspend fun rearm(alarmId: Long, atMillis: Long) = true
        override suspend fun cancel(alarmId: Long, byUser: Boolean) {
            cancelled += alarmId
            armed.remove(alarmId)
        }
        override suspend fun cancelFollowUps(alarmId: Long, byUser: Boolean) = Unit
        override suspend fun nextAlarm(): NextAlarm? = null
        override suspend fun nextTriggerOf(alarmId: Long): Long? = armed[alarmId]
        override suspend fun refreshBedtime() = Unit
        override suspend fun scheduleTestAlarm(delaySeconds: Int): Long = 0
    }

    private val ringQuery = object : ActiveRingQuery {
        override suspend fun isActiveOrSnoozed(alarmId: Long) = false
    }
    private val actions = AlarmActions(alarms, groups, scheduler, CountingSurfaces(), clock, ringQuery, SilentLog())

    private fun startNap(minutes: Int, level: Hardness): Long = runBlocking {
        val alarm = NapAlarm.create(clock.now(), minutes, AlarmDefaults(level = level))
        (actions.save(alarm) as ActionResult.Done).value
    }

    @Test
    fun `a nap is saved and armed for the minute the sheet showed`() = runBlocking {
        val shown = NapAlarm.ringAt(clock.now(), 20)
        val id = startNap(20, Hardness.NORMAL)
        assertEquals(shown.toInstant().toEpochMilli(), scheduler.armed[id])
        val stored = alarms.getAlarm(id)!!
        assertEquals("Nap", stored.label)
        assertTrue(stored.deleteAfterUse)
    }

    @Test
    fun `Undo on the snackbar deletes the nap and cancels its trigger, whatever the length and default level`() = runBlocking {
        for (level in Hardness.entries) {
            for (m in NapAlarm.CHOICES) {
                val id = startNap(m, level)
                // A long snackbar is on screen for about ten seconds.
                clock.now += 10_000
                assertEquals("$level $m", ActionResult.Done(Unit), actions.delete(id))
                assertNull(alarms.getAlarm(id))
                assertNull(scheduler.armed[id])
                assertTrue(id in scheduler.cancelled)
            }
        }
    }

    @Test
    fun `a Hard default does not lock a long nap an hour before it rings`() = runBlocking {
        val id = startNap(90, Hardness.HARD)
        clock.now += 60 * 60_000L
        assertNull(actions.lockOf(alarms.getAlarm(id)!!))
        // Normal's own window still applies in the last quarter of an hour.
        clock.now += 20 * 60_000L
        assertNotNull(actions.lockOf(alarms.getAlarm(id)!!))
    }
}
