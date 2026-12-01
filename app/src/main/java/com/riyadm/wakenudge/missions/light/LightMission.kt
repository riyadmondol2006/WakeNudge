package com.riyadm.wakenudge.missions.light

import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.SystemClock
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.SensorsOff
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.riyadm.wakenudge.R
import com.riyadm.wakenudge.domain.model.MissionConfig
import com.riyadm.wakenudge.domain.model.MissionType
import com.riyadm.wakenudge.missions.FallbackReason
import com.riyadm.wakenudge.missions.MissionInfo
import com.riyadm.wakenudge.missions.ui.MissionNotice
import com.riyadm.wakenudge.missions.ui.MissionPrompt
import com.riyadm.wakenudge.missions.ui.MissionScaffold
import com.riyadm.wakenudge.missions.ui.ReportFallback
import com.riyadm.wakenudge.missions.ui.SensorEventsEffect
import com.riyadm.wakenudge.missions.ui.hasSensor
import com.riyadm.wakenudge.ui.components.WavyCircularProgress
import com.riyadm.wakenudge.ui.components.WavyLinearProgress
import com.riyadm.wakenudge.ui.theme.LocalWakeHaptics
import com.riyadm.wakenudge.ui.theme.WakeMotion
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** What the screen shows, copied out of the [LightGate] after each reading and tick so Compose sees the change. */
private data class LightView(
    val phase: LightGate.Phase = LightGate.Phase.WAITING,
    val meter: Float = 0f,
    val lux: Int = 0,
    val target: Int = 0,
    val litRoom: Boolean = false,
    val spokenPercent: Int = 0,
    val secondsLeft: Int = 0,
    val hold: Float = 0f,
)

private fun LightGate.view(goal: LightGoal) = LightView(
    phase = phase,
    meter = meter,
    lux = (lux ?: 0f).roundToInt(),
    target = (target ?: goal.minLux).roundToInt(),
    litRoom = (target ?: 0f) > goal.minLux,
    spokenPercent = spokenPercent,
    secondsLeft = secondsLeft,
    hold = holdProgress,
)

/**
 * Turn on the light: the light sensor must read the level's target ([LightGoal]) for its hold time. A phone without a light
 * sensor, or one whose sensor stops reporting, hands over to the backup mission during a ring.
 */
@Composable
internal fun LightMission(config: MissionConfig, onInteraction: () -> Unit, onComplete: () -> Unit) {
    val context = LocalContext.current
    if (!context.hasSensor(Sensor.TYPE_LIGHT)) {
        ReportFallback(FallbackReason.UNSUPPORTED)
        return LightNotice(stringResource(MissionInfo.titleRes(MissionType.LIGHT)), stringResource(MissionInfo.unsupportedReasonRes(MissionType.LIGHT)))
    }
    val haptics = LocalWakeHaptics.current
    // The tick loop outlives recompositions; it must call the caller's latest callbacks.
    val interaction by rememberUpdatedState(onInteraction)
    val complete by rememberUpdatedState(onComplete)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val goal = remember(config.difficulty) { LightGoal.forDifficulty(config.difficulty) }
    val saver = remember(goal) { Saver<LightGate, ArrayList<Float>>(save = { ArrayList(it.toSaved()) }, restore = { LightGate.restore(goal, it) }) }
    val gate = rememberSaveable(goal, saver = saver) { LightGate(goal) }
    var view by remember(gate) { mutableStateOf(gate.view(goal)) }
    var finished by rememberSaveable { mutableStateOf(gate.done) }
    var silent by remember { mutableStateOf(false) }
    // Bumped to register the listener again: a working light sensor then reports its current value at once.
    var probe by remember { mutableIntStateOf(0) }

    fun publish() {
        val before = view.phase
        view = gate.view(goal)
        if (before == view.phase) return
        when (view.phase) {
            LightGate.Phase.BRIGHT -> {
                haptics.tick()
                interaction()
            }
            LightGate.Phase.DONE -> {
                haptics.confirm()
                interaction()
                finished = true
            }
            else -> Unit
        }
    }

    key(probe) {
        SensorEventsEffect(Sensor.TYPE_LIGHT, enabled = !finished && !silent, samplingPeriodUs = SensorManager.SENSOR_DELAY_UI) { event ->
            if (gate.onReading(event.values[0])) interaction()
            publish()
        }
    }
    LaunchedEffect(gate) {
        while (!gate.done && !gate.silent) {
            delay(TICK_MS)
            // Time behind another app or with the screen off counts for nothing: the listener is off then.
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) gate.tick(SystemClock.elapsedRealtime()) else gate.pause()
            if (gate.probeDue) {
                gate.onProbe()
                probe++
            }
            publish()
        }
        if (gate.silent) silent = true
    }
    LaunchedEffect(finished) {
        if (finished) {
            delay(450)
            complete()
        }
    }

    if (silent) {
        ReportFallback(FallbackReason.SENSOR_SILENT)
        // Seen in a preview, where there is no backup mission; during a ring the backup takes over at once.
        return LightNotice(stringResource(R.string.mission_light_silent_title), stringResource(R.string.mission_light_silent_body))
    }

    MissionScaffold(verticalArrangement = Arrangement.spacedBy(20.dp)) {
        MissionPrompt(
            stringResource(R.string.mission_light_prompt),
            body = stringResource(if (view.litRoom) R.string.mission_light_hint_lit else R.string.mission_light_hint_dark),
        )
        LightMeter(view)
        LightStatus(view)
    }
}

@Composable
private fun LightNotice(title: String, body: String) {
    MissionScaffold {
        MissionNotice(Icons.Filled.SensorsOff, title, body)
    }
}

/** A big ring that fills with light, a bulb that lights up when it is bright enough, and the reading in numbers. */
@Composable
private fun LightMeter(view: LightView) {
    val scheme = MaterialTheme.colorScheme
    val bright = view.phase == LightGate.Phase.BRIGHT || view.phase == LightGate.Phase.DONE
    val fill by animateFloatAsState(view.meter, WakeMotion.defaultSpatial(), label = "lightMeter")
    val container by animateColorAsState(if (bright) scheme.tertiaryContainer else scheme.surfaceContainerHighest, label = "bulbContainer")
    val bulb by animateColorAsState(if (bright) scheme.onTertiaryContainer else scheme.onSurfaceVariant, label = "bulb")
    val description = pluralStringResource(R.plurals.mission_light_meter_description, view.spokenPercent, view.spokenPercent)
    Column(
        // The number changes with every reading; screen readers get the share of the target in steps of ten instead.
        Modifier.semantics(mergeDescendants = true) { contentDescription = description },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            WavyCircularProgress(
                fill, 220.dp, strokeWidth = 14.dp, amplitude = 5.dp, waves = 16,
                color = if (bright) scheme.tertiary else scheme.primary,
            )
            Box(Modifier.size(120.dp).clip(CircleShape).background(container), contentAlignment = Alignment.Center) {
                Icon(if (bright) Icons.Filled.Lightbulb else Icons.Outlined.Lightbulb, contentDescription = null, tint = bulb, modifier = Modifier.size(64.dp))
            }
        }
        if (view.phase != LightGate.Phase.WAITING && view.phase != LightGate.Phase.MEASURING) {
            Text(
                pluralStringResource(R.plurals.mission_light_reading, view.target, view.lux, view.target),
                style = MaterialTheme.typography.titleLarge,
                textAlign = TextAlign.Center,
                color = scheme.onSurface,
            )
        }
    }
}

/** What to do now, and the hold while bright. Announced when the state changes and once a second while bright, no more. */
@Composable
private fun LightStatus(view: LightView) {
    val status = when (view.phase) {
        LightGate.Phase.WAITING, LightGate.Phase.MEASURING -> stringResource(R.string.mission_light_status_measuring)
        LightGate.Phase.DARK -> stringResource(R.string.mission_light_status_dark)
        LightGate.Phase.BRIGHT -> pluralStringResource(R.plurals.mission_light_status_bright, view.secondsLeft, view.secondsLeft)
        LightGate.Phase.DONE -> stringResource(R.string.mission_light_status_done)
    }
    val hold by animateFloatAsState(view.hold, WakeMotion.defaultSpatial(), label = "lightHold")
    Column(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) {
            contentDescription = status
            liveRegion = LiveRegionMode.Polite
        },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(status, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurface)
        WavyLinearProgress(hold, color = MaterialTheme.colorScheme.tertiary)
    }
}

private const val TICK_MS = 100L
