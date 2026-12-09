package com.riyadm.wakenudge.ui.breathe

import android.app.Activity
import android.os.SystemClock
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.riyadm.wakenudge.R
import com.riyadm.wakenudge.domain.sleep.BreathLength
import com.riyadm.wakenudge.domain.sleep.BreathPacer
import com.riyadm.wakenudge.domain.sleep.BreathPhase
import com.riyadm.wakenudge.domain.sleep.BreathRhythm
import com.riyadm.wakenudge.domain.repository.SettingsRepository
import com.riyadm.wakenudge.engine.RingSessionStore
import com.riyadm.wakenudge.ui.components.rememberReduceMotion
import com.riyadm.wakenudge.ui.theme.DarkColors
import com.riyadm.wakenudge.ui.theme.LocalWakeHaptics
import com.riyadm.wakenudge.ui.theme.amoled
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlin.math.PI
import kotlin.math.cos
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** Only reads the ring session, to get out of the way of any ring. Never acts on it. */
@HiltViewModel
class BreatheViewModel @Inject constructor(ring: RingSessionStore, settings: SettingsRepository) : ViewModel() {
    val ringing: StateFlow<Boolean> = ring.session.map { it != null }.stateIn(viewModelScope, SharingStarted.Eagerly, ring.current != null)

    /** The app's haptics switch, which the vibration on each phase follows (through [LocalWakeHaptics]); shown as a note. */
    val hapticsOn: StateFlow<Boolean> = settings.settings.map { it.haptics }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)
}

private const val NOT_STARTED = -1L
private const val DONE_SHOWN_MS = 3_000L

/**
 * A guided breathing page: a circle that grows and shrinks with one word, In, Hold or Out. No sound. The screen is kept
 * on only while a session runs, through the view (no wake lock), and the session ends when the page is left or the
 * screen goes off. The page closes itself as soon as anything rings.
 */
@Composable
fun BreatheScreen(onClose: () -> Unit, modifier: Modifier = Modifier, viewModel: BreatheViewModel = hiltViewModel()) {
    val close by rememberUpdatedState(onClose)
    // Not lifecycle-bound: the ring screen covers this one, and it must still close behind it.
    LaunchedEffect(viewModel) {
        viewModel.ringing.first { it }
        close()
    }

    var rhythm by rememberSaveable { mutableStateOf(BreathRhythm.DEFAULT) }
    var length by rememberSaveable { mutableStateOf(BreathLength.DEFAULT) }
    var startedAt by rememberSaveable { mutableLongStateOf(NOT_STARTED) }
    var done by rememberSaveable { mutableStateOf(false) }
    val running = startedAt != NOT_STARTED && !done
    val hapticsOn by viewModel.hapticsOn.collectAsStateWithLifecycle()

    // Leaving the app or turning the screen off ends the session; nothing runs in the background.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && !done) startedAt = NOT_STARTED
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    if (running) KeepScreenOn()
    DarkStatusBar()

    val base = MaterialTheme.colorScheme
    val scheme = remember(base) { (if (base.background.luminance() < 0.5f) base else DarkColors).amoled() }
    MaterialTheme(colorScheme = scheme) {
        Surface(modifier.fillMaxSize(), color = scheme.background, contentColor = scheme.onBackground) {
            Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                when {
                    done -> DoneMessage(onClose = { close() })
                    running -> Session(rhythm, length, startedAt, onDone = { done = true }, onStop = { startedAt = NOT_STARTED })
                    else -> Setup(
                        rhythm, length, hapticsOn, onRhythm = { rhythm = it }, onLength = { length = it },
                        onStart = { startedAt = SystemClock.elapsedRealtime() }, onBack = { close() },
                    )
                }
            }
        }
    }
}

@Composable
private fun Setup(
    rhythm: BreathRhythm,
    length: BreathLength,
    hapticsOn: Boolean,
    onRhythm: (BreathRhythm) -> Unit,
    onLength: (BreathLength) -> Unit,
    onStart: () -> Unit,
    onBack: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.cd_back)) }
        Column(
            Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(horizontal = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.breathe_title), style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { heading() })
            Text(stringResource(R.string.breathe_summary), style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant)

            Text(stringResource(R.string.breathe_rhythm), style = MaterialTheme.typography.titleSmall, color = scheme.primary, modifier = Modifier.padding(top = 12.dp).semantics { heading() })
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                BreathRhythm.entries.forEachIndexed { i, r ->
                    SegmentedButton(
                        selected = r == rhythm, onClick = { onRhythm(r) },
                        shape = SegmentedButtonDefaults.itemShape(i, BreathRhythm.entries.size),
                    ) { Text(stringResource(r.label)) }
                }
            }
            Text(stringResource(rhythm.hint), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)

            Text(stringResource(R.string.breathe_length), style = MaterialTheme.typography.titleSmall, color = scheme.primary, modifier = Modifier.padding(top = 12.dp).semantics { heading() })
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                BreathLength.entries.forEachIndexed { i, l ->
                    SegmentedButton(
                        selected = l == length, onClick = { onLength(l) },
                        shape = SegmentedButtonDefaults.itemShape(i, BreathLength.entries.size),
                    ) { Text(stringResource(R.string.unit_minutes, l.minutes)) }
                }
            }

            Button(onClick = onStart, modifier = Modifier.fillMaxWidth().padding(top = 16.dp).heightIn(min = 56.dp)) {
                Text(stringResource(R.string.breathe_start), style = MaterialTheme.typography.titleMedium)
            }
            Text(
                stringResource(if (hapticsOn) R.string.breathe_vibration_on else R.string.breathe_vibration_off),
                style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun Session(rhythm: BreathRhythm, length: BreathLength, startedAt: Long, onDone: () -> Unit, onStop: () -> Unit) {
    val context = LocalContext.current
    val reduceMotion = rememberReduceMotion()
    val screenReader = remember(context) {
        runCatching { context.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true }.getOrDefault(false)
    }
    val textCountdown = reduceMotion || screenReader
    val haptics = LocalWakeHaptics.current
    val finish by rememberUpdatedState(onDone)

    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(startedAt, rhythm, length, textCountdown) {
        while (true) {
            // Every frame for the circle; a few times a second is enough for a countdown in whole seconds.
            if (textCountdown) delay(200) else withFrameMillis { }
            now = SystemClock.elapsedRealtime()
            if (BreathPacer.isDone(now - startedAt, rhythm, length)) {
                finish()
                break
            }
        }
    }
    val beat = BreathPacer.phaseAt(now - startedAt, rhythm)
    // One soft tick per change of phase; the first phase starts with the tap on Start.
    LaunchedEffect(beat.key) { if (beat.key != 0L) haptics.click() }

    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val fill = scheme.primary.copy(alpha = 0.22f)
            val ring = scheme.primary
            // Eased so the circle slows at both ends of a breath, as lungs do. A text countdown keeps it still.
            val grown = if (textCountdown) 0.5f else ((1 - cos(PI * beat.size)) / 2).toFloat()
            Canvas(Modifier.widthIn(max = 420.dp).fillMaxWidth(0.85f).aspectRatio(1f)) {
                val max = size.minDimension / 2
                val radius = max * (0.4f + 0.6f * grown)
                val center = Offset(size.width / 2, size.height / 2)
                drawCircle(fill, radius, center)
                drawCircle(ring, radius, center, style = Stroke(width = 3.dp.toPx()))
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    stringResource(beat.phase.label), style = MaterialTheme.typography.displayMedium,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                if (textCountdown) {
                    Text(beat.secondsLeft.toString(), style = MaterialTheme.typography.displayLarge, color = scheme.onSurfaceVariant)
                }
            }
        }
        if (textCountdown) {
            val left = BreathPacer.secondsLeftInSession(now - startedAt, rhythm, length)
            Text(
                pluralStringResource(R.plurals.breathe_session_left, (left + 59) / 60, (left + 59) / 60),
                style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, textAlign = TextAlign.Center,
                modifier = Modifier.padding(bottom = 12.dp),
            )
        }
        OutlinedButton(onClick = onStop, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.breathe_stop)) }
    }
}

@Composable
private fun DoneMessage(onClose: () -> Unit) {
    val haptics = LocalWakeHaptics.current
    val close by rememberUpdatedState(onClose)
    LaunchedEffect(Unit) {
        haptics.click()
        delay(DONE_SHOWN_MS)
        close()
    }
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(
            stringResource(R.string.breathe_done), style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

/** Keeps the screen on through this page's view while composed; let go as soon as the session ends or the page goes. */
@Composable
private fun KeepScreenOn() {
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
}

/** Light status bar icons over the dark page, put back as they were when it goes. */
@Composable
private fun DarkStatusBar() {
    val view = LocalView.current
    DisposableEffect(view) {
        val window = (view.context as? Activity)?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        val wasLight = controller?.isAppearanceLightStatusBars
        val wasLightNav = controller?.isAppearanceLightNavigationBars
        controller?.isAppearanceLightStatusBars = false
        controller?.isAppearanceLightNavigationBars = false
        onDispose {
            if (wasLight != null) controller.isAppearanceLightStatusBars = wasLight
            if (wasLightNav != null) controller.isAppearanceLightNavigationBars = wasLightNav
        }
    }
}

private val BreathRhythm.label: Int
    get() = when (this) {
        BreathRhythm.SLOW -> R.string.breathe_rhythm_slow
        BreathRhythm.BOX -> R.string.breathe_rhythm_box
        BreathRhythm.FOUR_SEVEN_EIGHT -> R.string.breathe_rhythm_478
    }

private val BreathRhythm.hint: Int
    get() = when (this) {
        BreathRhythm.SLOW -> R.string.breathe_rhythm_slow_hint
        BreathRhythm.BOX -> R.string.breathe_rhythm_box_hint
        BreathRhythm.FOUR_SEVEN_EIGHT -> R.string.breathe_rhythm_478_hint
    }

private val BreathPhase.label: Int
    get() = when (word) {
        BreathPhase.Word.IN -> R.string.breathe_in
        BreathPhase.Word.HOLD -> R.string.breathe_hold
        BreathPhase.Word.OUT -> R.string.breathe_out
    }
