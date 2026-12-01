package com.riyadm.wakenudge.engine.automation

import android.content.Context
import android.content.Intent
import android.util.Log
import com.riyadm.wakenudge.domain.repository.HistoryRepository
import com.riyadm.wakenudge.domain.repository.SettingsRepository
import com.riyadm.wakenudge.engine.RingSessionStore
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Sends [AutomationContract]'s broadcasts while the user has them switched on.
 *
 * Kept off the ring path like sleep tracking: it only *reads* [RingSessionStore.session] and the history, on
 * [Dispatchers.Default], so none of its code runs inside the call that changed the ring. It never calls the ring controller,
 * never takes its lock, and catches everything; a failure here is logged (`android.util.Log`, tag `Automation`) and the
 * alarm carries on as if the feature did not exist. Which change sends what is decided by [RingTransitions], [RingOutcome]
 * and [WakeCheckWatch], plain Kotlin tested on the JVM.
 *
 * The broadcasts are implicit and carry no permission, so any app on the phone may receive them; since Android 8 only a
 * receiver registered at runtime (as Tasker and similar apps do) gets them, not one declared in a manifest.
 */
@Singleton
class AutomationBroadcaster @Inject constructor(
    @ApplicationContext private val context: Context,
    private val ringStore: RingSessionStore,
    private val history: HistoryRepository,
    private val settings: SettingsRepository,
) {
    private var job: Job? = null

    fun start(scope: CoroutineScope) {
        if (job != null) return
        val handler = CoroutineExceptionHandler { _, e -> Log.w(TAG, "automation events", e) }
        job = scope.launch(Dispatchers.Default + handler) {
            settings.settings.map { it.automationEvents }.distinctUntilChanged().collectLatest { on ->
                if (!on) return@collectLatest
                Log.i(TAG, "sending alarm events to automation apps")
                coroutineScope {
                    launch { watchRings() }
                    launch { watchWakeChecks() }
                }
            }
        }
    }

    private suspend fun watchRings(): Unit = coroutineScope {
        val transitions = RingTransitions()
        ringStore.session.collect { session ->
            val steps = guarded(emptyList()) { transitions.onSession(session) }
            for (step in steps) {
                when (step) {
                    is RingTransitions.Step.Send -> send(step.event)
                    is RingTransitions.Step.Ended -> launch { sendOutcome(step.ring) }
                }
            }
        }
    }

    /** The ring controller writes the outcome as the ring ends; give it a moment, and one more if it has not caught up. */
    private suspend fun sendOutcome(ring: RingSnapshot) {
        for (wait in OUTCOME_WAITS_MS) {
            delay(wait)
            val row = if (ring.eventId > 0) runCatchingNonCancel { history.get(ring.eventId) } else Result.success(null)
            when (val r = guarded<RingOutcome.Resolution>(RingOutcome.Resolution.Nothing) { RingOutcome.resolve(ring, row.getOrNull(), row.isSuccess) }) {
                is RingOutcome.Resolution.Send -> return send(r.event)
                RingOutcome.Resolution.Nothing -> break
                RingOutcome.Resolution.Undecided -> continue
            }
        }
        Log.i(TAG, "no outcome to send for ring ${ring.eventId}")
    }

    private suspend fun watchWakeChecks() {
        val watch = WakeCheckWatch()
        history.observeRecent(RECENT_ROWS).collect { rows ->
            guarded(emptyList()) { watch.onHistory(rows) }.forEach { send(it) }
        }
    }

    private fun send(event: AutomationEvent) {
        try {
            val intent = Intent(event.action)
            for ((key, value) in event.extras) {
                when (value) {
                    is Long -> intent.putExtra(key, value)
                    is Boolean -> intent.putExtra(key, value)
                    is String -> intent.putExtra(key, value)
                    else -> intent.putExtra(key, value.toString())
                }
            }
            context.sendBroadcast(intent)
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            Log.w(TAG, "could not send ${event.action}", t)
        }
    }

    private inline fun <T> guarded(fallback: T, block: () -> T): T = try {
        block()
    } catch (c: CancellationException) {
        throw c
    } catch (t: Throwable) {
        Log.w(TAG, "automation events", t)
        fallback
    }

    private inline fun <T> runCatchingNonCancel(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (c: CancellationException) {
        throw c
    } catch (t: Throwable) {
        Result.failure(t)
    }

    private companion object {
        const val TAG = "Automation"
        /** The same first wait sleep tracking uses, then a second look. */
        val OUTCOME_WAITS_MS = longArrayOf(1_500, 5_000)
        /** Enough rows for any still-awake check that can be pending at once. */
        const val RECENT_ROWS = 20
    }
}
