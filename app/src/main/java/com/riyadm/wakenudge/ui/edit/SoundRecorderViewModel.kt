package com.riyadm.wakenudge.ui.edit

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.riyadm.wakenudge.data.extras.MicTake
import com.riyadm.wakenudge.data.extras.RecordedSoundStore
import com.riyadm.wakenudge.domain.extras.RecordedSoundRules
import com.riyadm.wakenudge.domain.extras.RecordedSoundRules.MicRefusal
import com.riyadm.wakenudge.engine.RingSessionStore
import com.riyadm.wakenudge.engine.sleeptrack.SleepTracker
import com.riyadm.wakenudge.engine.sleeptrack.TrackStatus
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The recorder sheet's state: one take at a time from the microphone, judged and levelled by [RecordedSoundStore].
 *
 * The microphone comes after the alarm and after sleep tracking's snore recording. A take does not start while anything
 * rings or tracking runs, and stops (and is thrown away) the moment either starts. The ring is only read
 * ([RingSessionStore.session]), collected on the dispatched main thread like sleep tracking does, so none of this runs
 * inside the call that changed the ring.
 */
@HiltViewModel
class SoundRecorderViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: RecordedSoundStore,
    private val ringStore: RingSessionStore,
    private val tracker: SleepTracker,
) : ViewModel() {

    enum class Phase { IDLE, RECORDING, SAVING, READY }

    enum class Notice { TOO_SHORT, TOO_QUIET, FAILED, MIC_UNAVAILABLE, RINGING, TRACKING, STOPPED_FOR_RING, STOPPED_FOR_TRACKING }

    data class Take(val uri: String, val seconds: Int)

    data class Ui(
        val phase: Phase = Phase.IDLE,
        val elapsedMs: Long = 0,
        val level: Float = 0f,
        val take: Take? = null,
        val notice: Notice? = null,
    )

    private val _ui = MutableStateFlow(Ui())
    val ui: StateFlow<Ui> = _ui.asStateFlow()

    private val _refusal = MutableStateFlow<MicRefusal?>(null)

    /** Why the microphone may not be used now, if it may not; a ring also stops the take's playback. */
    val refusal: StateFlow<MicRefusal?> = _refusal.asStateFlow()

    /** The take being recorded; cleared when it is thrown away, so its result is then ignored. */
    @Volatile private var current: MicTake? = null

    init {
        viewModelScope.launch(Dispatchers.Main) {
            combine(ringStore.session, tracker.status) { ring, track -> RecordedSoundRules.micRefusal(ring != null, track is TrackStatus.Running) }
                .distinctUntilChanged()
                .collect { refusal ->
                    _refusal.value = refusal
                    if (refusal != null && _ui.value.phase == Phase.RECORDING) {
                        abandon(if (refusal == MicRefusal.RINGING) Notice.STOPPED_FOR_RING else Notice.STOPPED_FOR_TRACKING)
                    }
                }
        }
    }

    /** Starts a take, throwing away a previous one that was not used. The caller has the permission. */
    fun record() {
        val phase = _ui.value.phase
        if (phase == Phase.RECORDING || phase == Phase.SAVING) return
        when (RecordedSoundRules.micRefusal(ringOn = ringStore.current != null, trackingOn = tracker.isActive)) {
            MicRefusal.RINGING -> { _ui.update { it.copy(notice = Notice.RINGING) }; return }
            MicRefusal.TRACKING -> { _ui.update { it.copy(notice = Notice.TRACKING) }; return }
            null -> Unit
        }
        discardUnused()
        val take = MicTake(context)
        current = take
        _ui.value = Ui(phase = Phase.RECORDING)
        viewModelScope.launch {
            val pcm = withContext(Dispatchers.IO) {
                if (!take.open()) {
                    null
                } else {
                    take.record { level, samples ->
                        val elapsed = samples * 1000L / take.sampleRate
                        _ui.update { if (current === take) it.copy(level = level, elapsedMs = elapsed) else it }
                    }
                }
            }
            if (current !== take) return@launch // thrown away: a ring, tracking, leaving the screen
            current = null
            if (pcm == null) {
                _ui.value = Ui(notice = Notice.MIC_UNAVAILABLE)
                return@launch
            }
            _ui.value = Ui(phase = Phase.SAVING, elapsedMs = _ui.value.elapsedMs)
            _ui.value = when (val saved = store.save(pcm, take.sampleRate)) {
                is RecordedSoundStore.SaveResult.Saved -> Ui(phase = Phase.READY, take = Take(saved.uri, saved.seconds))
                RecordedSoundStore.SaveResult.TooShort -> Ui(notice = Notice.TOO_SHORT)
                RecordedSoundStore.SaveResult.TooQuiet -> Ui(notice = Notice.TOO_QUIET)
                RecordedSoundStore.SaveResult.Failed -> Ui(notice = Notice.FAILED)
            }
        }
    }

    /** Ends the take; it is then judged and saved. */
    fun stop() {
        current?.stop()
    }

    /** The app left the screen: a take in progress is thrown away (recording is foreground only). */
    fun leftScreen() {
        if (_ui.value.phase == Phase.RECORDING) abandon(notice = null)
    }

    /** The take was chosen for the alarm: it is no longer this sheet's to delete. */
    fun used() {
        _ui.value = Ui()
    }

    /** The sheet closed: stop listening and delete a take that was not used. */
    fun close() {
        current?.let { current = null; it.stop() }
        discardUnused()
        _ui.value = Ui()
    }

    fun permissionDenied() {
        _ui.update { it.copy(notice = Notice.MIC_UNAVAILABLE) }
    }

    private fun abandon(notice: Notice?) {
        val take = current
        current = null
        take?.stop()
        _ui.value = Ui(notice = notice)
    }

    private fun discardUnused() {
        val take = _ui.value.take ?: return
        _ui.update { it.copy(take = null) }
        // A delete that does not happen (the process ends first) is left to the clean-up, a day later.
        viewModelScope.launch { store.discard(take.uri) }
    }

    override fun onCleared() {
        current?.stop()
        current = null
    }
}
