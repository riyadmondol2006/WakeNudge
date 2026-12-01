package com.riyadm.wakenudge.engine.sleeptrack

import com.riyadm.wakenudge.domain.scheduling.AlarmScheduler
import com.riyadm.wakenudge.domain.scheduling.NextAlarm
import com.riyadm.wakenudge.engine.PendingAlarms
import com.riyadm.wakenudge.engine.TriggerKind
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The one place sleep tracking reaches the alarm, and only for smart wake. It never calls the ring controller and takes
 * none of its locks: it delivers the next alarm's own registered trigger early ([PendingAlarms.sendNow]), so the engine
 * receives exactly what Android would have delivered at the alarm time and decides as it always does (duplicates,
 * disabled alarms, an alarm already handled). The registration is not moved, so the alarm time stays the latest ring.
 */
@Singleton
class SmartWaker @Inject constructor(
    private val scheduler: AlarmScheduler,
    private val pending: PendingAlarms,
) {
    /** The next alarm, or null when there is none or it cannot be read. */
    suspend fun nextAlarm(): NextAlarm? = runCatching { scheduler.nextAlarm() }.getOrNull()

    /** Rings [alarmId] now through its registered trigger. False when it has no trigger registered. */
    fun ringNow(alarmId: Long): Boolean = pending.isScheduled(TriggerKind.ALARM, alarmId) && pending.sendNow(TriggerKind.ALARM, alarmId)
}
