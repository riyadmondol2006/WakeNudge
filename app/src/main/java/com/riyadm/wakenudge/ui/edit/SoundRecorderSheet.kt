package com.riyadm.wakenudge.ui.edit

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.riyadm.wakenudge.R
import com.riyadm.wakenudge.domain.extras.RecordedSoundRules
import com.riyadm.wakenudge.engine.audio.SoundPreviewer
import com.riyadm.wakenudge.ui.edit.SoundRecorderViewModel.Notice
import com.riyadm.wakenudge.ui.edit.SoundRecorderViewModel.Phase
import com.riyadm.wakenudge.ui.theme.LocalWakeHaptics

/**
 * Records the user's own alarm sound: Record and Stop (a tap each, nothing to hold), a level meter, a 30-second limit,
 * then Play, Record again and Use this. Opened from the sound picker; the microphone is used only while this is on screen.
 */
@Composable
fun SoundRecorderSheet(
    previewer: SoundPreviewer,
    onUse: (uri: String) -> Unit,
    onDismiss: () -> Unit,
    viewModel: SoundRecorderViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val haptics = LocalWakeHaptics.current
    val ui by viewModel.ui.collectAsState()
    val refusal by viewModel.refusal.collectAsState()
    val playing by previewer.playing.collectAsState()
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    fun close() {
        previewer.stop()
        viewModel.close()
        onDismiss()
    }

    // Foreground only: leaving the screen ends a take, and nothing of it is kept.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        previewer.stop()
        viewModel.leftScreen()
    }
    DisposableEffect(viewModel) { onDispose { previewer.stop(); viewModel.close() } }
    // A ring comes first: the take's playback stops too.
    LaunchedEffect(refusal) { if (refusal == RecordedSoundRules.MicRefusal.RINGING) previewer.stop() }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) viewModel.record() else viewModel.permissionDenied()
    }

    fun startRecording() {
        haptics.tick()
        previewer.stop()
        if (micGranted(context)) viewModel.record() else permission.launch(Manifest.permission.RECORD_AUDIO)
    }

    ModalBottomSheet(onDismissRequest = ::close, sheetState = sheet) {
        Column(
            Modifier
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.rec_title), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
            Text(stringResource(R.string.rec_hint), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.rec_privacy), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

            val recording = ui.phase == Phase.RECORDING
            Button(
                onClick = { if (recording) { haptics.tick(); viewModel.stop() } else startRecording() },
                enabled = ui.phase != Phase.SAVING,
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                colors = if (recording) ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError) else ButtonDefaults.buttonColors(),
            ) {
                Icon(if (recording) Icons.Filled.Stop else Icons.Filled.Mic, null, Modifier.padding(end = 8.dp))
                Text(stringResource(if (recording) R.string.rec_stop else if (ui.take != null) R.string.rec_again else R.string.rec_record))
            }

            if (recording || ui.phase == Phase.SAVING) {
                // The meter is for the eye; the time below says the same for a screen reader.
                LinearProgressIndicator(progress = { if (recording) ui.level else 0f }, modifier = Modifier.fillMaxWidth().clearAndSetSemantics { })
                val elapsed = DateUtils.formatElapsedTime(ui.elapsedMs / 1000)
                val limit = DateUtils.formatElapsedTime(RecordedSoundRules.MAX_SECONDS.toLong())
                Text(
                    if (ui.phase == Phase.SAVING) stringResource(R.string.rec_saving) else stringResource(R.string.rec_elapsed, elapsed, limit),
                    style = MaterialTheme.typography.titleMedium,
                )
            }

            ui.notice?.let { notice ->
                val notAllowed = notice == Notice.MIC_UNAVAILABLE && !micGranted(context)
                Text(
                    stringResource(if (notAllowed) R.string.rec_mic_not_allowed else noticeText(notice)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                if (notAllowed) {
                    TextButton(onClick = {
                        runCatching {
                            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
                        }
                    }) { Text(stringResource(R.string.rec_open_settings)) }
                }
            }

            val take = ui.take
            if (take != null && ui.phase == Phase.READY) {
                Text(
                    pluralStringResource(R.plurals.rec_sound_title, take.seconds, take.seconds),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                Text(stringResource(R.string.rec_ready_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val isPlaying = playing == take.uri
                OutlinedButton(
                    onClick = { previewer.playUri(take.uri, maxMs = (RecordedSoundRules.MAX_SECONDS + 1) * 1000L) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(if (isPlaying) Icons.Filled.Stop else Icons.Filled.PlayArrow, null, Modifier.padding(end = 8.dp))
                    Text(stringResource(if (isPlaying) R.string.rec_stop_playing else R.string.rec_play))
                }
                Button(
                    onClick = {
                        haptics.tick()
                        previewer.stop()
                        viewModel.used()
                        onUse(take.uri)
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    Icon(Icons.Outlined.Check, null, Modifier.padding(end = 8.dp))
                    Text(stringResource(R.string.rec_use))
                }
            }
            androidx.compose.foundation.layout.Spacer(Modifier.padding(bottom = 16.dp))
        }
    }
}

private fun micGranted(context: Context) =
    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

private fun noticeText(notice: Notice) = when (notice) {
    Notice.TOO_SHORT -> R.string.rec_too_short
    Notice.TOO_QUIET -> R.string.rec_too_quiet
    Notice.FAILED -> R.string.rec_failed
    Notice.MIC_UNAVAILABLE -> R.string.rec_mic_unavailable
    Notice.RINGING -> R.string.rec_refused_ringing
    Notice.TRACKING -> R.string.rec_refused_tracking
    Notice.STOPPED_FOR_RING -> R.string.rec_stopped_ringing
    Notice.STOPPED_FOR_TRACKING -> R.string.rec_stopped_tracking
}
