package com.riyadm.wakenudge.engine.notify

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.riyadm.wakenudge.MainActivity
import com.riyadm.wakenudge.R
import com.riyadm.wakenudge.core.TimeText
import com.riyadm.wakenudge.domain.model.Alarm
import com.riyadm.wakenudge.domain.model.CountdownTimer
import com.riyadm.wakenudge.domain.model.TimerState
import com.riyadm.wakenudge.di.AppScope
import com.riyadm.wakenudge.domain.model.TimeFormat
import com.riyadm.wakenudge.domain.repository.SettingsRepository
import com.riyadm.wakenudge.engine.ActionReceiver
import com.riyadm.wakenudge.engine.LedgerEntry
import com.riyadm.wakenudge.engine.TonightProblem
import com.riyadm.wakenudge.engine.TonightProblemKind
import com.riyadm.wakenudge.engine.describe
import com.riyadm.wakenudge.health.HealthFixKind
import com.riyadm.wakenudge.missions.MissionInfo
import com.riyadm.wakenudge.engine.RingPhase
import com.riyadm.wakenudge.engine.RingSession
import com.riyadm.wakenudge.engine.RingTarget
import com.riyadm.wakenudge.ui.ring.RingActivity
import com.riyadm.wakenudge.ui.ring.SafeRingActivity
import com.riyadm.wakenudge.ui.ring.WakeCheckActivity
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

object Channels {
    const val RING = "ring_v1"
    const val UPCOMING = "upcoming_v1"
    const val SNOOZED = "snoozed_v2"
    const val MISSED = "missed_v1"
    const val WAKE_CHECK = "wake_check_v1"
    const val TIMER_RUNNING = "timer_running_v2"
    const val TIMER_DONE = "timer_done_v1"
    const val BEDTIME = "bedtime_v1"
    const val PROBLEMS = "problems_v1"
    const val RING_FALLBACK = "ring_fallback_v1"
}

object NotificationIds {
    const val RING = 1001
    const val BEDTIME = 1002
    const val SCHEDULING_PROBLEM = 1003
    const val LOW_BATTERY = 1004
    const val TONIGHT_PROBLEM = 1005
    fun snoozed(alarmId: Long) = 20_000 + (alarmId and 0xFFFF).toInt()
    fun upcoming(alarmId: Long) = 30_000 + (alarmId and 0xFFFF).toInt()
    fun wakeCheck(alarmId: Long) = 40_000 + (alarmId and 0xFFFF).toInt()
    fun missed(alarmId: Long) = 50_000 + (alarmId and 0xFFFF).toInt()
    fun timer(timerId: Long) = 60_000 + (timerId and 0xFFFF).toInt()
}

object Actions {
    private const val P = "com.riyadm.wakenudge.action."
    const val SNOOZE = P + "SNOOZE"
    const val DISMISS = P + "DISMISS"
    const val SNOOZE_WAKE_NOW = P + "SNOOZE_WAKE_NOW"
    const val SKIP_NEXT = P + "SKIP_NEXT"
    const val WAKE_CHECK_OK = P + "WAKE_CHECK_OK"
    const val WAKE_CHECK_CANCEL = P + "WAKE_CHECK_CANCEL"
    const val TIMER_PAUSE = P + "TIMER_PAUSE"
    const val TIMER_RESUME = P + "TIMER_RESUME"
    const val TIMER_ADD_MINUTE = P + "TIMER_ADD_MINUTE"
    const val TIMER_RESET = P + "TIMER_RESET"
    const val TIMER_STOP = P + "TIMER_STOP"
    const val EXTRA_ID = "id"
    const val EXTRA_AT = "at"
    const val EXTRA_EVENT_ID = "event_id"
}

/** Builds and posts every notification the app shows. Channels are created lazily and idempotently. */
@Singleton
class Notifier @Inject constructor(
    @ApplicationContext private val context: Context,
    settings: SettingsRepository,
    @AppScope scope: CoroutineScope,
) {
    private val manager = NotificationManagerCompat.from(context)

    @Volatile
    private var timeFormat = TimeFormat.SYSTEM

    init {
        scope.launch { settings.settings.collect { timeFormat = it.timeFormat } }
    }

    fun ensureChannels() {
        val nm = context.getSystemService(NotificationManager::class.java)
        val alarmAttrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        fun channel(id: String, nameRes: Int, descRes: Int, importance: Int, block: NotificationChannel.() -> Unit = {}) =
            NotificationChannel(id, context.getString(nameRes), importance).apply {
                description = context.getString(descRes)
                setShowBadge(false)
                block()
            }
        nm.createNotificationChannels(
            listOf(
                channel(Channels.RING, R.string.channel_ring, R.string.channel_ring_desc, NotificationManager.IMPORTANCE_HIGH) {
                    setSound(null, null)
                    enableVibration(false)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                },
                channel(Channels.UPCOMING, R.string.channel_upcoming, R.string.channel_upcoming_desc, NotificationManager.IMPORTANCE_LOW),
                channel(Channels.SNOOZED, R.string.channel_snoozed, R.string.channel_snoozed_desc, NotificationManager.IMPORTANCE_DEFAULT) {
                    setSound(null, null)
                    enableVibration(false)
                },
                channel(Channels.MISSED, R.string.channel_missed, R.string.channel_missed_desc, NotificationManager.IMPORTANCE_HIGH),
                channel(Channels.WAKE_CHECK, R.string.channel_wake_check, R.string.channel_wake_check_desc, NotificationManager.IMPORTANCE_HIGH) {
                    setSound(Settings.System.DEFAULT_ALARM_ALERT_URI, alarmAttrs)
                    enableVibration(true)
                    vibrationPattern = longArrayOf(0, 400, 200, 400, 200, 400)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                },
                channel(Channels.TIMER_RUNNING, R.string.channel_timer_running, R.string.channel_timer_running_desc, NotificationManager.IMPORTANCE_DEFAULT) {
                    setSound(null, null)
                    enableVibration(false)
                },
                channel(Channels.TIMER_DONE, R.string.channel_timer_done, R.string.channel_timer_done_desc, NotificationManager.IMPORTANCE_HIGH) {
                    setSound(null, null)
                    enableVibration(false)
                },
                channel(Channels.BEDTIME, R.string.channel_bedtime, R.string.channel_bedtime_desc, NotificationManager.IMPORTANCE_DEFAULT),
                channel(Channels.PROBLEMS, R.string.channel_problems, R.string.channel_problems_desc, NotificationManager.IMPORTANCE_HIGH),
                // Rings by itself: used only when the ring service could not be started and no app code can play the sound.
                channel(Channels.RING_FALLBACK, R.string.channel_ring_fallback, R.string.channel_ring_fallback_desc, NotificationManager.IMPORTANCE_HIGH) {
                    setSound(Settings.System.DEFAULT_ALARM_ALERT_URI, alarmAttrs)
                    enableVibration(true)
                    vibrationPattern = longArrayOf(0, 600, 300, 600, 300, 600)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                },
            ),
        )
        nm.deleteNotificationChannel("timer_running_v1")
        nm.deleteNotificationChannel("snoozed_v1")
    }

    // ---- ringing alarm -------------------------------------------------------------------------------------

    /** [fullScreen] false posts it as a plain heads-up: a re-alert that must not launch the ring screen over anything. */
    fun ring(session: RingSession, alertAgain: Boolean = false, fullScreen: Boolean = true): Notification {
        val alarm = session.alarm
        val title = when {
            session.isTimer -> alarm.label.ifBlank { context.getString(R.string.timer_default_name) }
            else -> alarm.label.ifBlank { context.getString(R.string.notif_alarm_default_title) }
        }
        val is24 = is24Hour()
        val text = when {
            session.isTimer -> context.getString(R.string.notif_timer_done_text)
            session.phase == RingPhase.SUNRISE -> context.getString(R.string.notif_sunrise_text)
            else -> TimeText.format(alarm.hour, alarm.minute, is24)
        }
        // Safe mode: the ring screen crashed more than once, so the plain one stands in for it.
        val open = if (session.safeMode) safeRingIntent() else ringActivityIntent()
        val builder = NotificationCompat.Builder(context, Channels.RING)
            .setSmallIcon(R.drawable.ic_stat_alarm)
            .setContentTitle(title)
            .setContentText(text)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            .setOnlyAlertOnce(!alertAgain)
            .setShowWhen(true)
            .setWhen(session.scheduledAt.takeIf { it > 0 } ?: System.currentTimeMillis())
            .setContentIntent(open)
        if (fullScreen) builder.setFullScreenIntent(open, true)

        if (session.phase == RingPhase.RINGING && session.safeMode && !session.isTimer) {
            // Only an alarm that ends with one tap anyway is snoozed or dismissed here; any other opens the plain screen.
            val oneTap = alarm.dismissesWithOneTap
            if (session.canSnooze) {
                val snoozeHere = alarm.missions.isEmpty() && alarm.snoozeMissions.isEmpty()
                builder.addAction(0, context.getString(R.string.action_snooze), if (snoozeHere) broadcast(Actions.SNOOZE, alarm.id, eventId = session.eventId) else open)
            }
            builder.addAction(
                0,
                context.getString(if (oneTap) R.string.action_dismiss else R.string.action_solve_to_dismiss),
                if (oneTap) broadcast(Actions.DISMISS, alarm.id, eventId = session.eventId) else open,
            )
        } else if (session.phase == RingPhase.RINGING) {
            if (session.isTimer) {
                builder.addAction(0, context.getString(R.string.action_add_minute), broadcast(Actions.TIMER_ADD_MINUTE, session.timerId))
                builder.addAction(0, context.getString(R.string.action_stop), broadcast(Actions.TIMER_STOP, session.timerId))
            } else {
                if (session.canSnooze) {
                    // An alarm with a mission is only snoozed from its screen; the notification takes you there.
                    val snoozeHere = alarm.missions.isEmpty() && alarm.snoozeMissions.isEmpty()
                    builder.addAction(
                        0,
                        context.getString(R.string.action_snooze),
                        if (snoozeHere) broadcast(Actions.SNOOZE, alarm.id, eventId = session.eventId) else open,
                    )
                }
                val dismissDirect = alarm.dismissesWithOneTap
                builder.addAction(
                    0,
                    context.getString(if (dismissDirect) R.string.action_dismiss else R.string.action_solve_to_dismiss),
                    if (dismissDirect) broadcast(Actions.DISMISS, alarm.id, eventId = session.eventId) else open,
                )
            }
        }
        return builder.build()
    }

    fun postRing(session: RingSession, alertAgain: Boolean = false, fullScreen: Boolean = true) {
        post(NotificationIds.RING, ring(session, alertAgain, fullScreen))
    }

    /** Last-resort alarm when the foreground service could not be started: the system itself plays the sound. */
    fun postRingFallback() {
        post(NotificationIds.RING, ringFallback())
    }

    /**
     * A notification that sounds the alarm on its own: the alarm tone on the alarm stream, repeating until it is
     * dismissed or replaced (FLAG_INSISTENT). Without the ring service nothing else could make a sound.
     */
    fun ringFallback(): Notification = NotificationCompat.Builder(context, Channels.RING_FALLBACK)
        .setSmallIcon(R.drawable.ic_stat_alarm)
        .setContentTitle(context.getString(R.string.notif_alarm_default_title))
        .setCategory(NotificationCompat.CATEGORY_ALARM)
        .setPriority(NotificationCompat.PRIORITY_MAX)
        .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        .setOngoing(true)
        .setSound(Settings.System.DEFAULT_ALARM_ALERT_URI, android.media.AudioManager.STREAM_ALARM)
        .setVibrate(longArrayOf(0, 600, 300, 600, 300, 600))
        .setContentIntent(ringActivityIntent())
        .setFullScreenIntent(ringActivityIntent(), true)
        .build()
        .also { it.flags = it.flags or Notification.FLAG_INSISTENT }

    /**
     * Placeholder shown within the 5-second foreground-service deadline, before the session is loaded. In safe mode
     * (the ring screen crashed more than once) it must not launch that screen either: the placeholder is posted on
     * every restart of a rescued ring, and with a full-screen intent it relaunched the crashing screen each time.
     */
    fun ringPlaceholder(safeMode: Boolean = false): Notification = NotificationCompat.Builder(context, Channels.RING)
        .setSmallIcon(R.drawable.ic_stat_alarm)
        .setContentTitle(context.getString(R.string.notif_alarm_default_title))
        .setCategory(NotificationCompat.CATEGORY_ALARM)
        .setPriority(NotificationCompat.PRIORITY_MAX)
        .setOngoing(true)
        .setContentIntent(if (safeMode) safeRingIntent() else ringActivityIntent())
        .setFullScreenIntent(if (safeMode) safeRingIntent() else ringActivityIntent(), true)
        .build()

    fun cancelRing() = manager.cancel(NotificationIds.RING)

    // ---- snooze / missed / upcoming ------------------------------------------------------------------------

    fun showSnoozed(alarm: Alarm, untilMillis: Long, eventId: Long = RingTarget.ANY_EVENT) {
        val title = alarm.label.ifBlank { context.getString(R.string.notif_alarm_default_title) }
        val until = TimeText.format(Instant.ofEpochMilli(untilMillis).atZone(ZoneId.systemDefault()).toLocalTime(), is24Hour())
        val snoozedTitle = context.getString(R.string.notif_snoozed_title, title)
        val b = NotificationCompat.Builder(context, Channels.SNOOZED)
            .setSmallIcon(R.drawable.ic_stat_alarm)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setRequestPromotedOngoing(true)
            .setContentIntent(mainIntent(alarm.id))
            .addAction(0, context.getString(R.string.action_wake_now), broadcast(Actions.SNOOZE_WAKE_NOW, alarm.id))
        // MetricStyle.apply() is a visual no-op below API 37; keep the title/text/chronometer fallback there and omit the duplicate title on 37+.
        if (Build.VERSION.SDK_INT >= 37) {
            val value = NotificationCompat.Metric.TimeDifference.forTimer(
                Instant.ofEpochMilli(untilMillis),
                NotificationCompat.Metric.TimeDifference.FORMAT_CHRONOMETER,
            )
            b.setStyle(NotificationCompat.MetricStyle().addMetric(NotificationCompat.Metric(value, snoozedTitle)).setCriticalMetric(0))
            b.addExtras(Bundle().apply { putBoolean("android.app.preferSmallIcon", true) })
        } else {
            b.setContentTitle(snoozedTitle)
                .setContentText(context.getString(R.string.notif_snoozed_text, until))
                .setWhen(untilMillis)
                .setShowWhen(true)
                .setUsesChronometer(true)
                .setChronometerCountDown(true)
        }
        // Like the ring notification: an alarm that needs a mission or a hold is ended on the ring screen, not here.
        if (alarm.dismissesWithOneTap) {
            b.addAction(0, context.getString(R.string.action_dismiss), broadcast(Actions.DISMISS, alarm.id, eventId = eventId))
        }
        post(NotificationIds.snoozed(alarm.id), b.build())
    }

    fun cancelSnoozed(alarmId: Long) = manager.cancel(NotificationIds.snoozed(alarmId))

    fun showMissed(alarm: Alarm, scheduledAt: Long) {
        val when_ = TimeText.format(Instant.ofEpochMilli(scheduledAt).atZone(ZoneId.systemDefault()).toLocalTime(), is24Hour())
        val b = NotificationCompat.Builder(context, Channels.MISSED)
            .setSmallIcon(R.drawable.ic_stat_alarm)
            .setContentTitle(context.getString(R.string.notif_missed_title))
            .setContentText(
                if (alarm.label.isBlank()) context.getString(R.string.notif_missed_text_unlabeled, when_)
                else context.getString(R.string.notif_missed_text, alarm.label, when_),
            )
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setContentIntent(mainIntent(alarm.id))
        post(NotificationIds.missed(alarm.id), b.build())
    }

    fun showUpcoming(alarm: Alarm, atMillis: Long, canSkip: Boolean) {
        val whenText = TimeText.format(Instant.ofEpochMilli(atMillis).atZone(ZoneId.systemDefault()).toLocalTime(), is24Hour())
        val b = NotificationCompat.Builder(context, Channels.UPCOMING)
            .setSmallIcon(R.drawable.ic_stat_alarm)
            .setContentTitle(context.getString(R.string.notif_upcoming_title, whenText))
            .setContentText(alarm.label.ifBlank { context.getString(R.string.notif_alarm_default_title) })
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setWhen(atMillis)
            .setTimeoutAfter((atMillis - System.currentTimeMillis()).coerceAtLeast(1_000))
            .setContentIntent(mainIntent(alarm.id))
        if (canSkip) b.addAction(0, context.getString(R.string.action_skip_next), broadcast(Actions.SKIP_NEXT, alarm.id, atMillis))
        post(NotificationIds.upcoming(alarm.id), b.build())
    }

    fun cancelUpcoming(alarmId: Long) = manager.cancel(NotificationIds.upcoming(alarmId))

    // ---- "Still awake?" ------------------------------------------------------------------------------------

    fun showWakeCheck(alarm: Alarm, deadlineAt: Long, eventId: Long) {
        val full = PendingIntent.getActivity(
            context, 3,
            Intent(context, WakeCheckActivity::class.java)
                .putExtra(Actions.EXTRA_ID, alarm.id)
                .putExtra(WakeCheckActivity.EXTRA_DEADLINE, deadlineAt)
                .putExtra(WakeCheckActivity.EXTRA_PROOF, alarm.wakeCheck.requireProof)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val b = NotificationCompat.Builder(context, Channels.WAKE_CHECK)
            .setSmallIcon(R.drawable.ic_stat_alarm)
            .setContentTitle(context.getString(R.string.notif_wake_check_title))
            .setContentText(
                if (alarm.label.isBlank()) context.getString(R.string.notif_wake_check_text_unlabeled)
                else context.getString(R.string.notif_wake_check_text, alarm.label),
            )
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setWhen(deadlineAt)
            .setUsesChronometer(true)
            .setChronometerCountDown(true)
            .setTimeoutAfter((deadlineAt - System.currentTimeMillis()).coerceAtLeast(1_000))
            .setContentIntent(full)
            .setFullScreenIntent(full, true)
        if (alarm.wakeCheck.requireProof) {
            // Nothing a sleeper can tap from the shade: the check is answered on its screen, with a round of Focus Tap.
            b.setContentText(context.getString(R.string.notif_wake_check_text_proof))
        } else {
            b.addAction(0, context.getString(R.string.action_im_awake), broadcast(Actions.WAKE_CHECK_OK, alarm.id))
                .addAction(0, context.getString(R.string.action_cancel_check), broadcast(Actions.WAKE_CHECK_CANCEL, alarm.id))
        }
        post(NotificationIds.wakeCheck(alarm.id), b.build())
    }

    fun cancelWakeCheck(alarmId: Long) = manager.cancel(NotificationIds.wakeCheck(alarmId))

    // ---- timers --------------------------------------------------------------------------------------------

    fun showTimerRunning(timer: CountdownTimer, promote: Boolean = timer.state == TimerState.RUNNING) {
        val title = timer.label.ifBlank { context.getString(R.string.timer_default_name) }
        val isRunning = timer.state == TimerState.RUNNING
        val shouldPromote = isRunning && promote
        val b = NotificationCompat.Builder(context, Channels.TIMER_RUNNING)
            .setSmallIcon(R.drawable.ic_stat_timer)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setRequestPromotedOngoing(shouldPromote)
            .setContentIntent(mainIntent(0, MainActivity.ACTION_SHOW_TIMERS))
        // MetricStyle.apply() is a visual no-op below API 37; keep the chronometer fallback there and omit the duplicate title on 37+.
        if (Build.VERSION.SDK_INT >= 37) {
            val value = if (isRunning) {
                NotificationCompat.Metric.TimeDifference.forTimer(
                    Instant.ofEpochMilli(timer.endsAtMillis),
                    NotificationCompat.Metric.TimeDifference.FORMAT_CHRONOMETER,
                )
            } else {
                NotificationCompat.Metric.TimeDifference.forPausedTimer(
                    Duration.ofMillis(timer.remainingMs.coerceAtLeast(0L)),
                    NotificationCompat.Metric.TimeDifference.FORMAT_CHRONOMETER,
                )
            }
            val label = if (isRunning) title else context.getString(R.string.notif_timer_paused, TimeText.clockDuration(timer.remainingMs))
            b.setStyle(NotificationCompat.MetricStyle().addMetric(NotificationCompat.Metric(value, label)).setCriticalMetric(0))
            b.addExtras(Bundle().apply { putBoolean("android.app.preferSmallIcon", true) })
        } else {
            b.setContentTitle(title)
            if (isRunning) {
                b.setWhen(timer.endsAtMillis).setUsesChronometer(true).setChronometerCountDown(true).setShowWhen(true)
            } else {
                b.setContentText(context.getString(R.string.notif_timer_paused, TimeText.clockDuration(timer.remainingMs)))
                b.setShowWhen(false)
            }
        }
        if (isRunning) {
            b.addAction(0, context.getString(R.string.action_pause), broadcast(Actions.TIMER_PAUSE, timer.id))
            b.addAction(0, context.getString(R.string.action_add_minute), broadcast(Actions.TIMER_ADD_MINUTE, timer.id))
        } else {
            b.addAction(0, context.getString(R.string.action_resume), broadcast(Actions.TIMER_RESUME, timer.id))
        }
        b.addAction(0, context.getString(R.string.action_reset), broadcast(Actions.TIMER_RESET, timer.id))
        post(NotificationIds.timer(timer.id), b.build())
    }

    fun cancelTimer(timerId: Long) = manager.cancel(NotificationIds.timer(timerId))

    // ---- bedtime -------------------------------------------------------------------------------------------

    fun showBedtime(bedtime: LocalTime, wake: LocalTime?) {
        val is24 = is24Hour()
        val b = NotificationCompat.Builder(context, Channels.BEDTIME)
            .setSmallIcon(R.drawable.ic_stat_alarm)
            .setContentTitle(context.getString(R.string.notif_bedtime_title))
            .setContentText(
                if (wake != null) context.getString(R.string.notif_bedtime_text_with_alarm, TimeText.format(bedtime, is24), TimeText.format(wake, is24))
                else context.getString(R.string.notif_bedtime_text, TimeText.format(bedtime, is24)),
            )
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(mainIntent(0, MainActivity.ACTION_SHOW_SLEEP))
        post(NotificationIds.BEDTIME, b.build())
    }

    // ---- problems the user should hear about ---------------------------------------------------------------

    /** The battery is low and not charging some hours before an alarm; gone by itself once the alarm time has passed. */
    fun showLowBattery(percent: Int, wake: LocalTime, wakeAtMillis: Long) {
        val b = NotificationCompat.Builder(context, Channels.PROBLEMS)
            .setSmallIcon(R.drawable.ic_stat_alarm)
            .setContentTitle(context.getString(R.string.notif_low_battery_title))
            .setContentText(context.getString(R.string.notif_low_battery_text, percent, TimeText.format(wake, is24Hour())))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(mainIntent(0))
        val left = wakeAtMillis - System.currentTimeMillis()
        if (left > 0) b.setTimeoutAfter(left)
        post(NotificationIds.LOW_BATTERY, b.build())
    }

    /**
     * The evening check found something that could stop the alarm at [atMillis]. Names the most serious problem, with the
     * button that fixes it; the rest are in Alarm Health. Gone by itself once the alarm time has passed.
     */
    fun showTonightProblem(alarm: Alarm, atMillis: Long, problem: TonightProblem, more: Int) {
        val whenText = TimeText.format(Instant.ofEpochMilli(atMillis).atZone(ZoneId.systemDefault()).toLocalTime(), is24Hour())
        val title = alarm.label.ifBlank { whenText }
        val line = tonightLine(problem)
        val text = if (more > 0) context.getString(R.string.notif_tonight_with_more, line, context.resources.getQuantityString(R.plurals.notif_tonight_more, more, more)) else line
        val button = problem.fix?.let { healthFixIntent(it) } ?: mainIntent(alarm.id)
        val b = NotificationCompat.Builder(context, Channels.PROBLEMS)
            .setSmallIcon(R.drawable.ic_stat_alarm)
            .setContentTitle(context.getString(R.string.notif_tonight_title, title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(mainIntent(0, MainActivity.ACTION_SHOW_HEALTH))
            .addAction(0, context.getString(if (problem.fix != null) R.string.notif_tonight_fix else R.string.notif_tonight_open_alarm), button)
        val left = atMillis - System.currentTimeMillis()
        if (left > 0) b.setTimeoutAfter(left)
        post(NotificationIds.TONIGHT_PROBLEM, b.build())
    }

    fun cancelTonightProblem() = manager.cancel(NotificationIds.TONIGHT_PROBLEM)

    private fun tonightLine(problem: TonightProblem): String = tonightProblemLine(context, problem)

    /**
     * Says why an alarm rang late or did not ring. Takes the place of its plain "missed" notice, so one alarm gets one
     * notification, and opens Alarm Health, where the ledger has the rest.
     */
    fun showRingExplained(entry: LedgerEntry) {
        val whenText = TimeText.format(Instant.ofEpochMilli(entry.scheduledAt).atZone(ZoneId.systemDefault()).toLocalTime(), is24Hour())
        val text = entry.describe(context.resources)
        val b = NotificationCompat.Builder(context, Channels.MISSED)
            .setSmallIcon(R.drawable.ic_stat_alarm)
            .setContentTitle(context.getString(if (entry.rang) R.string.notif_ledger_late_title else R.string.notif_ledger_missed_title, entry.label.ifBlank { whenText }))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .setAutoCancel(true)
            .setContentIntent(mainIntent(0, MainActivity.ACTION_SHOW_HEALTH))
        post(NotificationIds.missed(entry.alarmId), b.build())
    }

    /** Some alarms could not be armed (the OS refused or ran out of room); Alarm Health has the details. */
    fun showSchedulingProblem(unarmed: Int) {
        val b = NotificationCompat.Builder(context, Channels.PROBLEMS)
            .setSmallIcon(R.drawable.ic_stat_alarm)
            .setContentTitle(context.getString(R.string.notif_scheduling_problem_title))
            .setContentText(context.resources.getQuantityString(R.plurals.notif_scheduling_problem_text, unarmed, unarmed))
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(mainIntent(0))
        post(NotificationIds.SCHEDULING_PROBLEM, b.build())
    }

    /** Alarms were armed only with an inexact wake-up (the exact-alarm permission is off): they may ring late. */
    fun showAlarmsMayBeLate() {
        val b = NotificationCompat.Builder(context, Channels.PROBLEMS)
            .setSmallIcon(R.drawable.ic_stat_alarm)
            .setContentTitle(context.getString(R.string.notif_alarms_late_title))
            .setContentText(context.getString(R.string.notif_alarms_late_text))
            .setStyle(NotificationCompat.BigTextStyle().bigText(context.getString(R.string.notif_alarms_late_text)))
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(mainIntent(0))
        post(NotificationIds.SCHEDULING_PROBLEM, b.build())
    }

    fun cancelSchedulingProblem() = manager.cancel(NotificationIds.SCHEDULING_PROBLEM)

    // ---- can the ring screen appear by itself? ---------------------------------------------------------------

    /**
     * Whether the full-screen alarm may fail to appear on its own: notifications are off, the ring channel is blocked
     * or the full-screen permission was revoked. The sound does not depend on any of it, but the ring service then
     * opens the screen itself as a best effort and lights the display.
     */
    fun ringScreenMayNotAppear(): Boolean {
        val enabled = runCatching { manager.areNotificationsEnabled() }.getOrDefault(true)
        val nm = context.getSystemService(NotificationManager::class.java)
        val importance = runCatching { nm.getNotificationChannel(Channels.RING)?.importance }.getOrNull()
        val fullScreen = Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || runCatching { nm.canUseFullScreenIntent() }.getOrDefault(true)
        return RingUiFallback.mayNotAppear(Build.VERSION.SDK_INT, enabled, importance, fullScreen)
    }

    /** The intent the ring screen is launched with (same flags the notification uses); the plain one in safe mode. */
    fun ringScreenIntent(safeMode: Boolean = false): Intent =
        Intent(context, if (safeMode) SafeRingActivity::class.java else RingActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)

    // ---- plumbing ------------------------------------------------------------------------------------------

    /** Posts only when the user has allowed notifications (Android 13+); never throws. */
    private fun post(id: Int, notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        runCatching { manager.notify(id, notification) }
    }

    private fun is24Hour(): Boolean = TimeText.is24Hour(context, timeFormat)

    private fun ringActivityIntent(): PendingIntent = PendingIntent.getActivity(
        context, 1,
        Intent(context, RingActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun safeRingIntent(): PendingIntent = PendingIntent.getActivity(
        context, 5, ringScreenIntent(safeMode = true), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun mainIntent(alarmId: Long, action: String = MainActivity.ACTION_SHOW_ALARMS): PendingIntent = PendingIntent.getActivity(
        context, 2,
        Intent(context, MainActivity::class.java).setAction(action).putExtra(Actions.EXTRA_ID, alarmId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** Through the app rather than straight to Settings, so a phone without that exact screen gets the closest one it has. */
    private fun healthFixIntent(fix: HealthFixKind): PendingIntent = PendingIntent.getActivity(
        context, 4,
        Intent(context, MainActivity::class.java).setAction(MainActivity.ACTION_HEALTH_FIX).putExtra(MainActivity.EXTRA_HEALTH_FIX, fix.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /**
     * [at] is the ring the action was shown for, when the action is about one particular ring (skip). [eventId] is the
     * occurrence a ring's button belongs to, so a notification left from an earlier ring cannot end a later one.
     */
    private fun broadcast(action: String, id: Long, at: Long = 0, eventId: Long = RingTarget.ANY_EVENT): PendingIntent = PendingIntent.getBroadcast(
        context, 0,
        Intent(context, ActionReceiver::class.java).setAction(action)
            .setData(android.net.Uri.parse("wakenudge://action/$action/$id"))
            .putExtra(Actions.EXTRA_ID, id)
            .putExtra(Actions.EXTRA_AT, at)
            .putExtra(Actions.EXTRA_EVENT_ID, eventId),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}

/** One line naming what could stop tonight's alarm; the notification and the alarm list say it the same way. */
fun tonightProblemLine(context: Context, problem: TonightProblem): String {
    val mission = problem.mission?.let { context.getString(MissionInfo.titleRes(it)) }.orEmpty()
    return when (problem.kind) {
        TonightProblemKind.SILENCED_BY_DND -> context.getString(R.string.notif_tonight_dnd)
        TonightProblemKind.EXACT_ALARMS_OFF -> context.getString(R.string.notif_tonight_exact)
        TonightProblemKind.MISSION_NEEDS_PERMISSION -> context.getString(R.string.notif_tonight_permission, mission)
        TonightProblemKind.MISSION_NEEDS_NFC -> context.getString(R.string.notif_tonight_nfc, mission)
        TonightProblemKind.MISSION_NOT_SET_UP -> context.getString(R.string.notif_tonight_not_set_up, mission)
        TonightProblemKind.MISSION_NO_HARDWARE -> context.getString(R.string.notif_tonight_no_hardware, mission)
        TonightProblemKind.NOTIFICATIONS_OFF -> context.getString(R.string.notif_tonight_notifications)
        TonightProblemKind.FULL_SCREEN_OFF -> context.getString(R.string.notif_tonight_full_screen)
        TonightProblemKind.BACKGROUND_RESTRICTED -> context.getString(R.string.notif_tonight_background)
        TonightProblemKind.LOW_BATTERY -> context.getString(R.string.notif_tonight_low_battery)
        // Put right before anyone is told; if that failed, the scheduling notice says so.
        TonightProblemKind.TRIGGER_MISSING -> context.getString(R.string.notif_tonight_exact)
    }
}
