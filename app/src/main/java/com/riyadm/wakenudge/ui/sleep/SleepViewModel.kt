package com.riyadm.wakenudge.ui.sleep

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.riyadm.wakenudge.core.TimeSource
import com.riyadm.wakenudge.data.sleep.SleepRepository
import com.riyadm.wakenudge.domain.model.AppSettings
import com.riyadm.wakenudge.domain.model.BedtimeSettings
import com.riyadm.wakenudge.domain.repository.SettingsRepository
import com.riyadm.wakenudge.domain.scheduling.AlarmScheduler
import com.riyadm.wakenudge.domain.sleep.Night
import com.riyadm.wakenudge.domain.sleep.score
import com.riyadm.wakenudge.ui.util.persist
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalTime
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class SleepViewModel @Inject constructor(
    private val settingsRepo: SettingsRepository,
    private val scheduler: AlarmScheduler,
    sleepRepo: SleepRepository,
    time: TimeSource,
) : ViewModel() {
    val settings: StateFlow<AppSettings> = settingsRepo.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppSettings())

    /** The wake time of the user's next alarm, offered as the planner's starting point. */
    private val _nextWake = MutableStateFlow<LocalTime?>(null)
    val nextWake: StateFlow<LocalTime?> = _nextWake.asStateFlow()

    /**
     * The sleep score card: the latest night of the last 7 days that has a score. A nap or a night with too little data
     * after it does not hide it.
     */
    val lastScored: StateFlow<LastScored> = run {
        val now = time.nowMillis()
        combine(sleepRepo.observeNights(now - RECENT_MS, Long.MAX_VALUE), sleepRepo.observeHasAny()) { nights, any ->
            LastScored(loaded = true, night = nights.filter { it.score != null }.maxByOrNull { it.endedAt }, anyNight = any)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LastScored())

    init {
        viewModelScope.launch { _nextWake.value = scheduler.nextAlarm()?.at?.toLocalTime() }
    }

    fun setLowBatteryWarning(on: Boolean) = viewModelScope.launch {
        settingsRepo.update { it.copy(lowBatteryWarning = on) }
    }

    fun updateBedtime(block: (BedtimeSettings) -> BedtimeSettings) = persist {
        settingsRepo.update { it.copy(bedtime = block(it.bedtime)) }
        scheduler.refreshBedtime()
    }
}

data class LastScored(val loaded: Boolean = false, val night: Night? = null, val anyNight: Boolean = false)

private const val RECENT_MS = 7L * 24 * 60 * 60_000L
