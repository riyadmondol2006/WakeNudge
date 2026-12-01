package com.riyadm.wakenudge.data.extras

import com.riyadm.wakenudge.domain.extras.RingPictureRules
import com.riyadm.wakenudge.domain.repository.AlarmRepository
import com.riyadm.wakenudge.domain.repository.DiagnosticsLog
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Removes alarm pictures no alarm uses any more, whichever way that happened: an alarm deleted from the list, the editor,
 * a group, by itself after use or by a restore, or given another picture. It watches the alarms, so none of those paths
 * has to know about pictures. Once at process start, then a few minutes after the alarms last changed, so that Undo on a
 * deleted alarm still finds its picture. It never touches a picture an alarm uses, and runs off the main thread.
 */
@Singleton
class RingPictureJanitor @Inject constructor(
    private val alarms: AlarmRepository,
    private val store: RingPictureStore,
    private val diagnostics: DiagnosticsLog,
) {
    fun start(scope: CoroutineScope) {
        scope.launch(Dispatchers.IO) {
            try {
                var seen: Set<String>? = null
                alarms.observeAlarms()
                    .map { list -> list.mapNotNullTo(HashSet()) { it.ringBackground } }
                    .distinctUntilChanged()
                    .collectLatest { referenced ->
                        val before = seen
                        // A later change waits out the undo window; a newer change cancels this wait and starts it again.
                        if (before != null) delay(AFTER_CHANGE_MS)
                        store.sweep(referenced, RingPictureRules.dropped(before.orEmpty(), referenced))
                        seen = referenced
                    }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                diagnostics.warn("Picture", "the picture clean-up stopped: ${t.javaClass.simpleName}")
            }
        }
    }

    private companion object {
        /** Longer than any Undo snackbar, even with Android's accessibility timeout raised to its two-minute maximum. */
        const val AFTER_CHANGE_MS = 3 * 60_000L
    }
}
