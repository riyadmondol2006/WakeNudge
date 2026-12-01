package com.riyadm.wakenudge.domain.extras

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppChoicesTest {

    private val own = "com.riyadm.wakenudge"

    @Test fun `apps are listed once each, by name, without this app`() {
        val raw = listOf(
            AppChoice("org.example.zeta", "Zeta"),
            AppChoice("org.example.alpha", "alpha"),
            AppChoice(own, "WakeNudge"),
            // An app with two launcher icons (say, a phone app with Contacts) is one choice: it is the package that opens.
            AppChoice("org.example.phone", "Phone"),
            AppChoice("org.example.phone", "Contacts"),
            AppChoice("org.example.Beta", "Beta"),
        )
        val list = AppChoices.prepare(raw, own)
        assertEquals(listOf("alpha", "Beta", "Contacts", "Zeta"), list.map { it.label })
        assertEquals(list.map { it.packageName }.distinct(), list.map { it.packageName })
    }

    @Test fun `a blank name shows the package, and a malformed package is left out`() {
        val list = AppChoices.prepare(listOf(AppChoice("org.example.tool", "  "), AppChoice("bad package", "Bad")), own)
        assertEquals(listOf(AppChoice("org.example.tool", "org.example.tool")), list)
    }

    @Test fun `search matches the name or the package, ignoring case and spaces around it`() {
        val list = AppChoices.prepare(
            listOf(AppChoice("org.example.news", "Daily News"), AppChoice("org.example.calendar", "Calendar"), AppChoice("org.other.reader", "Reader")),
            own,
        )
        assertEquals(listOf("Daily News"), AppChoices.search(list, " news ").map { it.label })
        assertEquals(listOf("Calendar", "Daily News"), AppChoices.search(list, "EXAMPLE").map { it.label })
        assertEquals(list, AppChoices.search(list, "   "))
        assertTrue(AppChoices.search(list, "nothing like it").isEmpty())
    }

    @Test fun `a long list stays sorted and searchable`() {
        val raw = (1..2_000).map { AppChoice("org.example.app$it", "App $it") }.shuffled(kotlin.random.Random(7))
        val list = AppChoices.prepare(raw, own)
        assertEquals(2_000, list.size)
        assertEquals(list.sortedBy { it.label.lowercase() }, list)
        assertEquals(listOf("App 1999"), AppChoices.search(list, "app 1999").map { it.label })
    }
}
