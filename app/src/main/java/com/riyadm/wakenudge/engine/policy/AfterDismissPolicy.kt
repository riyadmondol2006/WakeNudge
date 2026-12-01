package com.riyadm.wakenudge.engine.policy

import com.riyadm.wakenudge.domain.model.AppPackages
import com.riyadm.wakenudge.engine.RingKind

/**
 * "Open an app when I dismiss it": which endings open the alarm's app, and what happens when it is time to. Pure, so the
 * rules are tested on the JVM; the ring screen does the opening, after the ring has ended (see RingActivity).
 */
object AfterDismissPolicy {
    /** How a ring ended, as the ring screen saw it. */
    enum class Ending {
        /** Dismissed on the ring screen: the slide, the hold, the missions, or a volume key set to dismiss. */
        DISMISSED,

        /** The way out (the hold or its chain of tasks): the ring is over and the person is up, so it counts. */
        WAY_OUT,
        SNOOZED,
        TIMED_OUT,

        /** An Emergency pause never ends a ring; listed so it is plainly not an ending that opens anything. */
        EMERGENCY_PAUSE,

        /** Ended somewhere else (the notification, another ring taking over): the screen may not be in front. */
        ELSEWHERE,
    }

    /** Rings of a real alarm. A re-ring from "Still awake?" is one: the person fell asleep again and has to start over. */
    private val alarmRings = setOf(RingKind.PRIMARY, RingKind.SNOOZE_RETURN, RingKind.BACKUP, RingKind.WAKE_CHECK_RERING)

    /** The package to open after this ring ended this way, or null. A test ring and a timer never open one. */
    fun appToOpen(kind: RingKind, ending: Ending, packageName: String?): String? {
        if (kind !in alarmRings) return null
        if (ending != Ending.DISMISSED && ending != Ending.WAY_OUT) return null
        return packageName?.takeIf { AppPackages.isValid(it) }
    }

    sealed interface Launch {
        data class Open(val packageName: String) : Launch

        /** Not installed, disabled, or without a screen to start: nothing is opened. */
        data object NotInstalled : Launch

        /** The ring screen is not in front any more, so Android would refuse to start another app from it. */
        data object NotInFront : Launch

        /** Another alarm started ringing meanwhile: its screen comes first, and nothing is opened over it. */
        data object AnotherRing : Launch
        data object Nothing : Launch
    }

    /** Whether to start [packageName] now. Only a visible ring screen may start another app; a background start is refused. */
    fun launch(packageName: String?, launchable: Boolean, screenVisible: Boolean, anotherRingOn: Boolean): Launch = when {
        packageName == null -> Launch.Nothing
        anotherRingOn -> Launch.AnotherRing
        !launchable -> Launch.NotInstalled
        !screenVisible -> Launch.NotInFront
        else -> Launch.Open(packageName)
    }

    /** The diagnostics line for [launch]. It names the alarm but never the app: the log can be shared. */
    fun logMessage(launch: Launch, alarmId: Long): String? = when (launch) {
        is Launch.Open -> "alarm $alarmId dismissed; opening its app"
        Launch.NotInstalled -> "alarm $alarmId dismissed; its app is not installed or cannot be opened"
        Launch.NotInFront -> "alarm $alarmId dismissed; its app was not opened because the ring screen was no longer in front"
        Launch.AnotherRing -> "alarm $alarmId dismissed; its app was not opened because another alarm is ringing"
        Launch.Nothing -> null
    }
}
