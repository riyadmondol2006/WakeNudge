package com.riyadm.wakenudge.ui.edit

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Wallpaper
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.riyadm.wakenudge.R
import com.riyadm.wakenudge.data.extras.LaunchableApps
import com.riyadm.wakenudge.data.extras.RingPictureStore
import com.riyadm.wakenudge.domain.extras.AppChoice
import com.riyadm.wakenudge.domain.extras.AppChoices
import com.riyadm.wakenudge.domain.model.Alarm
import com.riyadm.wakenudge.ui.components.SettingRow
import com.riyadm.wakenudge.ui.components.SettingsGroup

/** What the editor knows about the alarm's picture: none, being looked at, shown, or named but not on this phone. */
private sealed interface PictureState {
    data object None : PictureState
    data object Loading : PictureState
    data class Ready(val thumbnail: ImageBitmap) : PictureState
    data object Missing : PictureState
}

/** The alarm's app: none, being looked up, one that can be opened (with its name), or one that cannot. */
private sealed interface AppState {
    data object None : AppState
    data object Loading : AppState
    data class Chosen(val label: String) : AppState
    data object Missing : AppState
}

/**
 * "Picture and app", in More options: a picture behind the ring screen (from the system photo picker, which needs no
 * storage permission) and an app to open once the alarm is dismissed (from the apps on the home screen).
 */
@Composable
fun AlarmExtrasCard(
    alarm: Alarm,
    enabled: Boolean,
    pictures: RingPictureStore,
    apps: LaunchableApps,
    pictureBusy: Boolean,
    onPicture: (android.net.Uri) -> Unit,
    onRemovePicture: () -> Unit,
    onApp: (String?) -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var choosing by rememberSaveable { mutableStateOf(false) }
    val thumbPx = with(LocalDensity.current) { THUMB_HEIGHT.dp.roundToPx() * 2 }

    val picture by produceState<PictureState>(PictureState.Loading, alarm.ringBackground) {
        val name = alarm.ringBackground
        value = if (name == null) PictureState.None else PictureState.Loading
        if (name != null) {
            value = pictures.load(name, thumbPx, thumbPx)?.let { PictureState.Ready(it.asImageBitmap()) } ?: PictureState.Missing
        }
    }
    val app by produceState<AppState>(AppState.Loading, alarm.afterDismissApp) {
        val pkg = alarm.afterDismissApp
        value = if (pkg == null) AppState.None else AppState.Loading
        if (pkg != null) value = apps.labelIfLaunchable(pkg)?.let { AppState.Chosen(it) } ?: AppState.Missing
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let(onPicture) }

    val summary = listOfNotNull(
        when (picture) {
            is PictureState.Ready -> stringResource(R.string.extras_picture_on)
            PictureState.Missing -> stringResource(R.string.extras_picture_missing)
            else -> null
        },
        when (val a = app) {
            is AppState.Chosen -> stringResource(R.string.extras_app_opens, a.label)
            AppState.Missing -> stringResource(R.string.extras_app_missing)
            else -> null
        },
    ).ifEmpty { listOf(stringResource(R.string.state_off)) }.joinToString(stringResource(R.string.cat_separator))

    CategoryCard(
        icon = Icons.Outlined.Wallpaper,
        title = stringResource(R.string.extras_title),
        summary = summary,
        expanded = expanded,
        onToggle = { expanded = !expanded },
    ) {
        SettingsGroup {
            item { shape ->
                SettingRow(
                    title = stringResource(R.string.extras_picture),
                    subtitle = stringResource(if (picture == PictureState.Missing) R.string.extras_picture_missing_hint else R.string.extras_picture_hint),
                    icon = Icons.Outlined.Wallpaper,
                    shape = shape,
                    enabled = enabled,
                    below = {
                        PictureControls(
                            picture = picture, busy = pictureBusy, enabled = enabled,
                            onChoose = { launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                            onRemove = onRemovePicture,
                        )
                    },
                )
            }
            item { shape ->
                SettingRow(
                    title = stringResource(R.string.extras_app),
                    subtitle = when (val a = app) {
                        is AppState.Chosen -> stringResource(R.string.extras_app_opens, a.label)
                        AppState.Missing -> stringResource(R.string.extras_app_missing_hint)
                        else -> stringResource(R.string.extras_app_hint)
                    },
                    icon = Icons.Outlined.Apps,
                    shape = shape,
                    enabled = enabled,
                    below = {
                        ButtonsRow {
                            OutlinedButton(onClick = { choosing = true }, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text(stringResource(if (alarm.afterDismissApp == null) R.string.extras_app_choose else R.string.extras_app_change))
                            }
                            if (alarm.afterDismissApp != null) {
                                OutlinedButton(onClick = { onApp(null) }, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) {
                                    Text(stringResource(R.string.extras_app_remove))
                                }
                            }
                        }
                    },
                )
            }
        }
    }

    if (choosing) {
        AppChooserDialog(
            apps = apps,
            onPick = { pkg -> choosing = false; onApp(pkg) },
            onDismiss = { choosing = false },
        )
    }
}

private const val THUMB_HEIGHT = 120

@Composable
private fun ButtonsRow(content: @Composable () -> Unit) {
    // Wraps at a large font size or on a narrow screen instead of squeezing the labels.
    FlowRow(
        Modifier.fillMaxWidth().padding(top = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) { content() }
}

@Composable
private fun PictureControls(picture: PictureState, busy: Boolean, enabled: Boolean, onChoose: () -> Unit, onRemove: () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        if (picture is PictureState.Ready) {
            val description = stringResource(R.string.extras_picture_preview)
            Image(
                picture.thumbnail, contentDescription = description, contentScale = ContentScale.Crop,
                modifier = Modifier.padding(top = 12.dp).size(width = (THUMB_HEIGHT * 0.6f).dp, height = THUMB_HEIGHT.dp).clip(RoundedCornerShape(12.dp)),
            )
        }
        if (busy) {
            val copying = stringResource(R.string.extras_picture_copying)
            Row(
                Modifier.padding(top = 12.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(12.dp))
                Text(copying, style = MaterialTheme.typography.bodyMedium)
            }
        }
        ButtonsRow {
            OutlinedButton(onClick = onChoose, enabled = enabled && !busy, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(if (picture == PictureState.None) R.string.extras_picture_choose else R.string.extras_picture_change))
            }
            if (picture != PictureState.None) {
                OutlinedButton(onClick = onRemove, enabled = enabled && !busy, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.extras_picture_remove))
                }
            }
        }
    }
}

/** The apps on the home screen, searchable, as a full-screen list so a long one stays easy to use. */
@Composable
private fun AppChooserDialog(apps: LaunchableApps, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val all by produceState<List<AppChoice>?>(null) { value = apps.all() }
    val shown = remember(all, query) { all?.let { AppChoices.search(it, query) } }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, stringResource(R.string.extras_apps_close)) }
                    Text(
                        stringResource(R.string.extras_apps_title), style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f).padding(start = 8.dp).semantics { heading() },
                    )
                }
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it.take(60) },
                    label = { Text(stringResource(R.string.extras_apps_search)) },
                    leadingIcon = { Icon(Icons.Outlined.Search, null) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                )
                when {
                    shown == null -> {
                        val loading = stringResource(R.string.extras_apps_loading)
                        Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(Modifier.semantics { contentDescription = loading })
                        }
                    }
                    shown.isEmpty() -> Text(
                        stringResource(R.string.extras_apps_none), style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.padding(24.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
                        items(shown, key = { it.packageName }) { choice -> AppRow(choice, apps) { onPick(choice.packageName) } }
                    }
                }
            }
        }
    }
}

@Composable
private fun AppRow(choice: AppChoice, apps: LaunchableApps, onClick: () -> Unit) {
    val iconPx = with(LocalDensity.current) { 40.dp.roundToPx() }
    val icon by produceState<ImageBitmap?>(null, choice.packageName) { value = apps.icon(choice.packageName, iconPx)?.asImageBitmap() }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
            // The name next to it says what it is; the icon is decoration.
            icon?.let { Image(it, contentDescription = null, modifier = Modifier.size(40.dp)) }
        }
        Spacer(Modifier.width(16.dp))
        Text(
            choice.label, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).widthIn(min = 0.dp),
        )
    }
}
