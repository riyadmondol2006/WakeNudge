package com.riyadm.wakenudge.ui.edit

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.riyadm.wakenudge.R
import com.riyadm.wakenudge.domain.model.Alarm
import com.riyadm.wakenudge.domain.scheduling.RepeatRule
import com.riyadm.wakenudge.ui.components.SettingsGroup
import com.riyadm.wakenudge.ui.components.StepperRow
import com.riyadm.wakenudge.ui.components.ValueRow
import com.riyadm.wakenudge.ui.theme.LocalWakeHaptics
import com.riyadm.wakenudge.ui.util.Formatters
import com.riyadm.wakenudge.ui.util.currentLocale
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** What the Pattern row offers: every week, every 2, 3 or 4 weeks, or days on, days off. */
private sealed interface PatternChoice {
    data class Weeks(val n: Int) : PatternChoice
    data object Cycle : PatternChoice
}

private val choices: List<PatternChoice> = (1..RepeatRule.MAX_EVERY_WEEKS).map { PatternChoice.Weeks(it) } + PatternChoice.Cycle

/**
 * The repeat pattern of a repeating alarm, under the day chips: one "Pattern" row, then the rows that pattern needs (a
 * start date; or days on, days off and the first day on), then "Next rings", the proof that the pattern is the one meant.
 */
@Composable
internal fun RepeatPatternRows(
    alarm: Alarm,
    upcoming: List<ZonedDateTime>,
    enabled: Boolean,
    onEveryWeeks: (Int) -> Unit,
    onCycle: (on: Int, off: Int) -> Unit,
    onStart: (LocalDate) -> Unit,
) {
    val haptics = LocalWakeHaptics.current
    var choosing by rememberSaveable { mutableStateOf(false) }
    var pickingStart by rememberSaveable { mutableStateOf(false) }
    val pattern = RepeatRule.of(alarm)
    val current: PatternChoice = when (pattern) {
        RepeatRule.Pattern.Weekly -> PatternChoice.Weeks(1)
        is RepeatRule.Pattern.EveryWeeks -> PatternChoice.Weeks(pattern.weeks)
        is RepeatRule.Pattern.Cycle -> PatternChoice.Cycle
    }

    SettingsGroup {
        item { shape ->
            ValueRow(
                title = stringResource(R.string.repeat_pattern), value = choiceLabel(current), icon = Icons.Outlined.Repeat,
                shape = shape, enabled = enabled, onClick = { haptics.tick(); choosing = true },
            )
        }
        when (pattern) {
            RepeatRule.Pattern.Weekly -> Unit
            is RepeatRule.Pattern.EveryWeeks -> item { shape ->
                ValueRow(
                    title = stringResource(R.string.repeat_starting), value = Formatters.dateShort(pattern.anchor),
                    subtitle = stringResource(R.string.repeat_starting_hint), icon = Icons.Outlined.CalendarMonth,
                    shape = shape, enabled = enabled, onClick = { haptics.tick(); pickingStart = true },
                )
            }
            is RepeatRule.Pattern.Cycle -> {
                item { shape ->
                    StepperRow(
                        title = stringResource(R.string.repeat_days_on), valueText = pattern.on.toString(),
                        onMinus = { onCycle(pattern.on - 1, pattern.off) }, onPlus = { onCycle(pattern.on + 1, pattern.off) },
                        canMinus = pattern.on > 1, canPlus = pattern.on < RepeatRule.MAX_CYCLE_DAYS, shape = shape, enabled = enabled,
                    )
                }
                item { shape ->
                    StepperRow(
                        title = stringResource(R.string.repeat_days_off), valueText = pattern.off.toString(),
                        onMinus = { onCycle(pattern.on, pattern.off - 1) }, onPlus = { onCycle(pattern.on, pattern.off + 1) },
                        canMinus = pattern.off > 1, canPlus = pattern.off < RepeatRule.MAX_CYCLE_DAYS, shape = shape, enabled = enabled,
                    )
                }
                item { shape ->
                    ValueRow(
                        title = stringResource(R.string.repeat_first_day_on), value = Formatters.dateShort(pattern.anchor),
                        icon = Icons.Outlined.CalendarMonth, shape = shape, enabled = enabled,
                        onClick = { haptics.tick(); pickingStart = true },
                    )
                }
            }
        }
    }
    if (pattern != RepeatRule.Pattern.Weekly) {
        val locale = currentLocale()
        val format = remember(locale) { DateTimeFormatter.ofPattern("EEE d", locale) }
        val text = if (upcoming.isEmpty()) stringResource(R.string.edit_never_rings)
        else stringResource(R.string.repeat_next_rings, upcoming.joinToString(", ") { format.format(it) })
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = if (upcoming.isEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            // Read out again when a stepper or the start date changes it.
            modifier = Modifier.padding(horizontal = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
        )
    }

    if (choosing) {
        PatternDialog(
            current = current,
            onPick = { choice ->
                choosing = false
                when (choice) {
                    is PatternChoice.Weeks -> onEveryWeeks(choice.n)
                    // Keeps an existing cycle; a new one starts at 4 on, 4 off.
                    PatternChoice.Cycle -> if (pattern !is RepeatRule.Pattern.Cycle) onCycle(DEFAULT_CYCLE, DEFAULT_CYCLE)
                }
            },
            onDismiss = { choosing = false },
        )
    }
    val anchor = (pattern as? RepeatRule.Pattern.EveryWeeks)?.anchor ?: (pattern as? RepeatRule.Pattern.Cycle)?.anchor
    if (pickingStart && anchor != null) {
        StartDateDialog(
            initial = anchor,
            onPick = { pickingStart = false; onStart(it) },
            onDismiss = { pickingStart = false },
        )
    }
}

private const val DEFAULT_CYCLE = 4

/** A start date may be up to a year back (a rota already running) or a year ahead, so a ring is found within the horizon. */
private const val START_RANGE_DAYS = 365L

@Composable
private fun choiceLabel(choice: PatternChoice): String = when (choice) {
    is PatternChoice.Weeks -> if (choice.n == 1) stringResource(R.string.repeat_pattern_weekly)
    else pluralStringResource(R.plurals.repeat_pattern_weeks, choice.n, choice.n)
    PatternChoice.Cycle -> stringResource(R.string.repeat_pattern_cycle)
}

@Composable
private fun PatternDialog(current: PatternChoice, onPick: (PatternChoice) -> Unit, onDismiss: () -> Unit) {
    val haptics = LocalWakeHaptics.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.repeat_pattern)) },
        text = {
            Column(Modifier.selectableGroup().verticalScroll(rememberScrollState())) {
                choices.forEach { choice ->
                    Row(
                        Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
                            .selectable(selected = choice == current, role = Role.RadioButton) { haptics.tick(); onPick(choice) },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RadioButton(selected = choice == current, onClick = null)
                        Text(choiceLabel(choice), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StartDateDialog(initial: LocalDate, onPick: (LocalDate) -> Unit, onDismiss: () -> Unit) {
    val today = LocalDate.now()
    val range = remember(today) { (today.toEpochDay() - START_RANGE_DAYS)..(today.toEpochDay() + START_RANGE_DAYS) }
    val selectable = remember(range) {
        object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long): Boolean = Math.floorDiv(utcTimeMillis, 86_400_000L) in range
            override fun isSelectableYear(year: Int): Boolean =
                year in LocalDate.ofEpochDay(range.first).year..LocalDate.ofEpochDay(range.last).year
        }
    }
    val start = initial.toEpochDay().coerceIn(range)
    val state = rememberDatePickerState(
        initialSelectedDateMillis = LocalDate.ofEpochDay(start).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli(),
        selectableDates = selectable,
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = {
                val ms = state.selectedDateMillis
                if (ms != null) onPick(Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate()) else onDismiss()
            }) { Text(stringResource(R.string.action_ok)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    ) { DatePicker(state) }
}
