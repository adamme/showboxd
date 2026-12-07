package com.michaldrabik.ui_base.scrob

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.work.WorkManager
import com.michaldrabik.data_remote.scrob.ScrobConfigProvider
import timber.log.Timber
import java.util.concurrent.TimeUnit

class ScrobSyncAlarmReceiver : BroadcastReceiver() {

  companion object {
    private const val ACTION_SYNC_ALARM = "com.showboxd.app.ACTION_SCROB_SYNC_ALARM"
    private const val REQUEST_CODE = 42_109

    fun intervalMillisForSchedule(scheduleKey: String): Long? =
      when (scheduleKey) {
        "MINUTES_5" -> TimeUnit.MINUTES.toMillis(5)
        "MINUTES_15" -> TimeUnit.MINUTES.toMillis(15)
        "HOURS_1" -> TimeUnit.HOURS.toMillis(1)
        "HOURS_6" -> TimeUnit.HOURS.toMillis(6)
        "HOURS_12" -> TimeUnit.HOURS.toMillis(12)
        "DAYS_1" -> TimeUnit.DAYS.toMillis(1)
        "DAYS_7" -> TimeUnit.DAYS.toMillis(7)
        else -> null
      }

    @SuppressLint("MissingPermission")
    fun scheduleNext(
      context: Context,
      scheduleKey: String,
    ) {
      val appCtx = context.applicationContext
      val alarmManager = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
      val intervalMs = intervalMillisForSchedule(scheduleKey)
      val intent = Intent(appCtx, ScrobSyncAlarmReceiver::class.java).apply {
        action = ACTION_SYNC_ALARM
      }
      val pendingIntent = PendingIntent.getBroadcast(
        appCtx,
        REQUEST_CODE,
        intent,
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
      )
      if (intervalMs == null) {
        alarmManager.cancel(pendingIntent)
        pendingIntent.cancel()
        return
      }
      val triggerAt = System.currentTimeMillis() + intervalMs
      val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()
      if (canExact) {
        alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pendingIntent)
      } else {
        alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pendingIntent)
      }
      Timber.d("ScrobSyncAlarmReceiver scheduled next sync in ${intervalMs / 60_000L}m (exact=$canExact)")
    }

    fun cancel(context: Context) {
      val appCtx = context.applicationContext
      val alarmManager = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
      val pi = PendingIntent.getBroadcast(
        appCtx,
        REQUEST_CODE,
        Intent(appCtx, ScrobSyncAlarmReceiver::class.java).apply { action = ACTION_SYNC_ALARM },
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE,
      ) ?: return
      alarmManager.cancel(pi)
      pi.cancel()
    }
  }

  override fun onReceive(
    context: Context,
    intent: Intent?,
  ) {
    val appCtx = context.applicationContext
    val prefs = appCtx.getSharedPreferences("PREFERENCES_SHOWBOXD_SCROB", Context.MODE_PRIVATE)
    val config = ScrobConfigProvider(prefs, appCtx.cacheDir)
    if (!config.isScrobConfigured) return

    val scheduleKey = config.scrobSyncScheduleName
    if (scheduleKey == "OFF") {
      cancel(appCtx)
      return
    }

    scheduleNext(appCtx, scheduleKey)

    val wm = WorkManager.getInstance(appCtx)
    ScrobSyncWorker.schedulePeriodic(wm, scheduleKey, cancelExisting = false, context = appCtx)
    ScrobSyncWorker.scheduleOneOff(
      workManager = wm,
      forceReplace = false,
      isSilent = true,
      quickMode = true,
      enrichWatchlist = false,
      expedited = true,
    )
  }
}
