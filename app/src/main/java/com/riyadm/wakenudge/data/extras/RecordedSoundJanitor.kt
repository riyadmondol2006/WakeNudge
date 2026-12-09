package com.riyadm.wakenudge.data.extras

import com.riyadm.wakenudge.domain.extras.RecordedSoundRules
import com.riyadm.wakenudge.domain.repository.AlarmRepository
import com.riyadm.wakenudge.domain.repository.DiagnosticsLog
import com.riyadm.wakenudge.domain.repository.SettingsRepository
import com.riyadm.wakenudge.engine.RingSessionStore
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Removes recordings nothing uses any more, whichever way that happened: an alarm deleted, given another sound, deleted
 * by a group or by a restore, or the default sound for new alarms changed. It watches the alarms and the settings, so none
 * of those paths has to know about recordings. Once at process start, then a few minutes after either last changed, so
 * Undo on a deleted alarm still finds its recording. It keeps whatever an alarm, the default sound, the timer sound or the
 * ring on now uses ([RecordedSoundRules.keepSet]), only ever reads the ring, and runs off the main thread.
 */
@Singleton
class RecordedSoundJanitor @Inject constructor(
    private val alarms: AlarmRepository,
    private val settings: SettingsRepository,
    private val ringStore: RingSessionStore,
    private val store: RecordedSoundStore,
    private val diagnostics: DiagnosticsLog,
) {
    fun start(scope: CoroutineScope) {
        scope.launch(Dispatchers.IO) {
            try {
                var seen: Set<String>? = null
                combine(alarms.observeAlarms(), settings.settings) { list, s ->
                    RecordedSoundRules.keepSet(list.map { it.sound }, s.defaults.sound, s.timerSound, ringingSound = null)
                }
                    .distinctUntilChanged()
                    .collectLatest { referenced ->
                        val before = seen
                        // A later change waits out the undo window; a newer change cancels this wait and starts it again.
                        if (before != null) delay(AFTER_CHANGE_MS)
                        val ringing = RecordedSoundRules.referencedNames(listOfNotNull(ringStore.current?.alarm?.sound))
                        store.sweep(referenced + ringing, RecordedSoundRules.dropped(before.orEmpty(), referenced) - ringing)
                        seen = referenced
                    }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                // Stopping deletes nothing: the safe way to fail.
                diagnostics.warn("Recording", "the recorded sound clean-up stopped: ${t.javaClass.simpleName}")
            }
        }
    }

    private companion object {
        /** Longer than any Undo snackbar, even with Android's accessibility timeout raised to its two-minute maximum. */
        const val AFTER_CHANGE_MS = 3 * 60_000L
    }
}
