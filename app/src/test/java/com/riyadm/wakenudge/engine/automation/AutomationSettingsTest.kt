package com.riyadm.wakenudge.engine.automation

import com.riyadm.wakenudge.core.WakeJson
import com.riyadm.wakenudge.domain.model.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomationSettingsTest {
    @Test fun `off by default, also for settings saved before the switch existed`() {
        assertFalse(AppSettings().automationEvents)
        val old = WakeJson.instance.encodeToString(AppSettings.serializer(), AppSettings()).replace(",\"automationEvents\":false", "")
        assertFalse(WakeJson.instance.decodeFromString(AppSettings.serializer(), old).automationEvents)
    }

    @Test fun `a backup does not record it`() {
        assertFalse(AppSettings(automationEvents = true).withoutUpdateState().automationEvents)
    }

    @Test fun `a restore keeps what this phone has, either way`() {
        assertFalse(AppSettings(automationEvents = true).withUpdateStateOf(AppSettings(automationEvents = false)).automationEvents)
        assertTrue(AppSettings(automationEvents = false).withUpdateStateOf(AppSettings(automationEvents = true)).automationEvents)
        // Everything else still comes from the file.
        assertEquals(true, AppSettings(showSeconds = true).withUpdateStateOf(AppSettings(automationEvents = true)).showSeconds)
    }
}
