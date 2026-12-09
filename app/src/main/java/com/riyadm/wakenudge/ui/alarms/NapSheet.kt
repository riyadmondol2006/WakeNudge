package com.riyadm.wakenudge.ui.alarms

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Hotel
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.riyadm.wakenudge.R
import com.riyadm.wakenudge.core.TimeText
import com.riyadm.wakenudge.domain.scheduling.NapAlarm
import com.riyadm.wakenudge.ui.theme.pressScale
import com.riyadm.wakenudge.ui.theme.rememberInteractionSource
import com.riyadm.wakenudge.ui.util.currentLocale
import java.time.ZonedDateTime
import kotlinx.coroutines.delay

/** The list's Nap button, beside Add alarm: a word as well as an icon, since a bed alone could mean sleep tracking. */
@Composable
fun NapButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val interaction = rememberInteractionSource()
    val label = stringResource(R.string.nap_button_cd)
    ExtendedFloatingActionButton(
        onClick = onClick,
        interactionSource = interaction,
        icon = { Icon(Icons.Outlined.Hotel, null) },
        text = { Text(stringResource(R.string.nap_button)) },
        containerColor = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        elevation = FloatingActionButtonDefaults.elevation(0.dp, 0.dp, 0.dp, 0.dp),
        modifier = modifier.pressScale(interaction, 0.94f).semantics { contentDescription = label },
    )
}

/**
 * Picks a nap's length and shows the minute it will ring, kept current while the sheet is open. Scrolls, so the Start
 * button stays reachable in landscape and at the largest font size.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NapSheet(
    is24: Boolean,
    ringsAt: (minutes: Int) -> ZonedDateTime,
    onStart: (minutes: Int, label: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val resources = LocalResources.current
    val locale = currentLocale()
    var minutes by rememberSaveable { mutableIntStateOf(NapAlarm.DEFAULT_MINUTES) }
    // Ticks so "Rings at" moves on with the clock while the sheet stays open.
    var tick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            tick++
        }
    }
    val at = remember(minutes, tick) { ringsAt(minutes) }
    val atText = TimeText.format(at.toLocalTime(), is24, locale)

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                stringResource(R.string.nap_title), style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                stringResource(R.string.nap_body), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (m in NapAlarm.CHOICES) {
                    val spoken = resources.getQuantityString(R.plurals.spoken_minutes, m, m)
                    FilterChip(
                        selected = minutes == m,
                        onClick = { minutes = m },
                        label = { Text(stringResource(R.string.nap_minutes, m)) },
                        modifier = Modifier.semantics { contentDescription = spoken },
                    )
                }
            }
            Text(
                stringResource(R.string.nap_rings_at, atText),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.nap_cancel)) }
                val label = stringResource(R.string.nap_label)
                Button(onClick = { onStart(minutes, label) }) { Text(stringResource(R.string.nap_start)) }
            }
        }
    }
}
