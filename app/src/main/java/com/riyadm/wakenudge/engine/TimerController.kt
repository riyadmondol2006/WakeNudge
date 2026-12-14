package com.riyadm.wakenudge.engine

import com.riyadm.wakenudge.core.TimeSource
import com.riyadm.wakenudge.domain.model.CountdownTimer
import com.riyadm.wakenudge.domain.model.TimerState
import com.riyadm.wakenudge.domain.repository.TimerRepository
import com.riyadm.wakenudge.domain.scheduling.SurfaceRefresher
import com.riyadm.wakenudge.engine.notify.Notifier
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Countdown timers: persisted in the database, expiry registered with AlarmManager, live notification with chronometer.
 * Commands run one at a time: a pause and a start arriving together (a notification button and the screen) each read the
 * timer, and without the lock the one that saved last could disagree with the trigger the other left armed or cancelled.
 */
@Singleton
class TimerController @Inject constructor(
    private val timers: TimerRepository,
    private val pending: PendingAlarms,
    private val notifier: Notifier,
    private val time: TimeSource,
    private val surfaces: SurfaceRefresher,
) {
    private val lock = Mutex()
    private var promotedTimerId: Long? = null

    suspend fun create(durationMs: Long, label: String, startNow: Boolean): Long = lock.withLock {
        val id = timers.save(CountdownTimer(label = label.trim(), durationMs = durationMs.coerceIn(1_000, MAX_MS), remainingMs = durationMs.coerceIn(1_000, MAX_MS)))
        if (startNow) startLocked(id)
        surfaces.refreshAll()
        id
    }

    suspend fun start(id: Long) = lock.withLock { startLocked(id) }

    private suspend fun startLocked(id: Long) {
        val timer = timers.getTimer(id) ?: return
        if (timer.state == TimerState.RUNNING) return
        val remaining = if (timer.remainingMs <= 0) timer.durationMs else timer.remainingMs
        val endsAt = time.nowMillis() + remaining
        val running = timer.copy(state = TimerState.RUNNING, endsAtMillis = endsAt, remainingMs = remaining)
        timers.save(running)
        pending.setExact(TriggerKind.TIMER, id, endsAt)
        refreshRunningNotifications(changedId = id)
        surfaces.refreshAll()
    }

    suspend fun pause(id: Long) = lock.withLock { pauseLocked(id) }

    private suspend fun pauseLocked(id: Long) {
        val timer = timers.getTimer(id) ?: return
        if (timer.state != TimerState.RUNNING) return
        val remaining = (timer.endsAtMillis - time.nowMillis()).coerceAtLeast(0)
        val paused = timer.copy(state = TimerState.PAUSED, remainingMs = remaining)
        timers.save(paused)
        pending.cancel(TriggerKind.TIMER, id)
        notifier.showTimerRunning(paused, promote = false)
        if (promotedTimerId == id) promotedTimerId = null
        refreshRunningNotifications(changedId = null)
        surfaces.refreshAll()
    }

    suspend fun reset(id: Long) = lock.withLock { resetLocked(id) }

    private suspend fun resetLocked(id: Long) {
        val timer = timers.getTimer(id) ?: return
        pending.cancel(TriggerKind.TIMER, id)
        notifier.cancelTimer(id)
        timers.save(timer.copy(state = TimerState.IDLE, remainingMs = timer.durationMs, endsAtMillis = 0))
        if (promotedTimerId == id) promotedTimerId = null
        refreshRunningNotifications(changedId = null)
        surfaces.refreshAll()
    }

    suspend fun addMinute(id: Long) = lock.withLock { addMinuteLocked(id) }

    private suspend fun addMinuteLocked(id: Long) {
        val timer = timers.getTimer(id) ?: return
        when (timer.state) {
            TimerState.RUNNING -> {
                val endsAt = timer.endsAtMillis + 60_000
                val updated = timer.copy(endsAtMillis = endsAt, durationMs = timer.durationMs + 60_000)
                timers.save(updated)
                pending.setExact(TriggerKind.TIMER, id, endsAt)
                refreshRunningNotifications(changedId = id)
            }
            TimerState.PAUSED, TimerState.IDLE -> timers.save(
                timer.copy(remainingMs = timer.remainingMs + 60_000, durationMs = timer.durationMs + 60_000),
            )
            TimerState.RINGING -> Unit
        }
        surfaces.refreshAll()
    }

    suspend fun delete(id: Long) = lock.withLock { deleteLocked(id) }

    private suspend fun deleteLocked(id: Long) {
        pending.cancel(TriggerKind.TIMER, id)
        notifier.cancelTimer(id)
        timers.delete(id)
        if (promotedTimerId == id) promotedTimerId = null
        refreshRunningNotifications(changedId = null)
        surfaces.refreshAll()
    }

    /**
     * Promote only the soonest-ending running timer so it owns the status bar chip.
     *
     * Tracks [promotedTimerId] to skip unchanged notifications and always posts the promotion
     * before any demotion: re-posting all running timers demote-first can trip Android's
     * per-package enqueue rate limit (mMaxPackageEnqueueRate=5.0) during rapid "+1 min" taps,
     * dropping the trailing promote=true update and collapsing both timers into
     * Aggregate_AlertingSection with no promoted chip.
     */
    private suspend fun refreshRunningNotifications(changedId: Long?) {
        val now = time.nowMillis()
        val running = timers.getTimers().filter { it.state == TimerState.RUNNING && it.endsAtMillis > now }
        val soonest = running.minByOrNull { it.endsAtMillis }
        val previousId = promotedTimerId
        val nextId = soonest?.id
        promotedTimerId = nextId

        if (soonest != null && (nextId != previousId || nextId == changedId)) {
            notifier.showTimerRunning(soonest, promote = true)
        }
        val toDemote = running.filter { it.id != nextId && (it.id == previousId || it.id == changedId) }
        for (timer in toDemote) {
            notifier.showTimerRunning(timer, promote = false)
        }
    }

    private companion object {
        const val MAX_MS = 99L * 3_600_000 + 59 * 60_000 + 59_000
    }
}
