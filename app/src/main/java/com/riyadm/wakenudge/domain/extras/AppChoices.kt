package com.riyadm.wakenudge.domain.extras

import com.riyadm.wakenudge.domain.model.AppPackages
import java.util.Locale

/** An app that can be chosen to open after an alarm: its package and the name under its icon. */
data class AppChoice(val packageName: String, val label: String)

/** The list behind the app chooser: one entry per app, sorted by name, searchable. */
object AppChoices {
    /**
     * [raw] is every launcher icon. An app with two icons is one choice, since it is the package that gets opened (its
     * main screen). This app and malformed package names are left out; an app without a name shows its package.
     */
    fun prepare(raw: List<AppChoice>, ownPackage: String): List<AppChoice> = raw
        .asSequence()
        .filter { it.packageName != ownPackage && AppPackages.isValid(it.packageName) }
        .map { if (it.label.isBlank()) it.copy(label = it.packageName) else it.copy(label = it.label.trim()) }
        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER, AppChoice::label).thenBy(AppChoice::packageName))
        .distinctBy { it.packageName }
        .toList()

    /** The apps whose name or package contains [query], ignoring case; all of them for a blank query. */
    fun search(list: List<AppChoice>, query: String): List<AppChoice> {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return list
        return list.filter { it.label.lowercase(Locale.ROOT).contains(q) || it.packageName.lowercase(Locale.ROOT).contains(q) }
    }
}
