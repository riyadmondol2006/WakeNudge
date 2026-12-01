package com.riyadm.wakenudge.data.extras

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.util.LruCache
import androidx.core.graphics.drawable.toBitmap
import com.riyadm.wakenudge.domain.extras.AppChoice
import com.riyadm.wakenudge.domain.extras.AppChoices
import com.riyadm.wakenudge.domain.model.AppPackages
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The apps on the home screen, for "Open an app when I dismiss it". Only launcher apps are visible to WakeNudge (a
 * `<queries>` entry in the manifest), which is all this needs. Every call fails to null or an empty list.
 */
@Singleton
class LaunchableApps @Inject constructor(@ApplicationContext private val context: Context) {
    private val pm: PackageManager get() = context.packageManager
    private val icons = LruCache<String, Bitmap>(ICON_CACHE)

    /** Every launcher app but this one, one entry each, sorted by name. */
    suspend fun all(): List<AppChoice> = withContext(Dispatchers.IO) {
        runCatching {
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val raw = pm.queryIntentActivities(home, 0).map { info ->
                AppChoice(info.activityInfo.packageName, runCatching { info.loadLabel(pm).toString() }.getOrDefault(""))
            }
            AppChoices.prepare(raw, context.packageName)
        }.getOrDefault(emptyList())
    }

    /** The intent that opens [packageName]'s main screen, or null when it is gone, disabled or has none. */
    fun launchIntent(packageName: String?): Intent? {
        if (!AppPackages.isValid(packageName)) return null
        return runCatching { pm.getLaunchIntentForPackage(packageName!!) }.getOrNull()
    }

    /** The name of [packageName] if it can be opened, or null ("app not installed"). */
    suspend fun labelIfLaunchable(packageName: String?): String? = withContext(Dispatchers.IO) {
        if (launchIntent(packageName) == null) return@withContext null
        runCatching { pm.getApplicationInfo(packageName!!, 0).loadLabel(pm).toString() }.getOrNull()?.ifBlank { packageName }
    }

    /** The icon of [packageName] at [sizePx], cached. */
    suspend fun icon(packageName: String, sizePx: Int): Bitmap? {
        icons.get(packageName)?.let { return it }
        return withContext(Dispatchers.IO) {
            runCatching { pm.getApplicationIcon(packageName).toBitmap(sizePx, sizePx) }.getOrNull()?.also { icons.put(packageName, it) }
        }
    }

    private companion object {
        const val ICON_CACHE = 120
    }
}
