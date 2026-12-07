package com.michaldrabik.ui_base.notifications.schedulers

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.work.Data
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.michaldrabik.common.Config
import com.michaldrabik.common.extensions.dateFromMillis
import com.michaldrabik.common.extensions.nowUtcMillis
import com.michaldrabik.common.extensions.toMillis
import com.michaldrabik.data_local.database.model.Show
import com.michaldrabik.repository.TranslationsRepository
import com.michaldrabik.repository.images.ShowImagesProvider
import com.michaldrabik.repository.mappers.Mappers
import com.michaldrabik.ui_base.R
import com.michaldrabik.ui_base.fcm.NotificationChannel
import com.michaldrabik.ui_base.notifications.AnnouncementAlarmReceiver
import com.michaldrabik.ui_base.notifications.AnnouncementWorker
import com.michaldrabik.ui_model.ImageStatus
import com.michaldrabik.ui_model.ImageType
import com.michaldrabik.ui_model.NotificationDelay
import com.michaldrabik.ui_model.Translation
import dagger.hilt.android.qualifiers.ApplicationContext
import timber.log.Timber
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import javax.inject.Inject

class ShowAnnouncementScheduler @Inject constructor(
  @ApplicationContext private val context: Context,
  private val showsImagesProvider: ShowImagesProvider,
  private val translationsRepository: TranslationsRepository,
  private val mappers: Mappers,
) {

  companion object {
    const val ANNOUNCEMENT_WORK_TAG = "ANNOUNCEMENT_WORK_TAG"
    private const val PREFS_NAME = "PREFERENCES_EPISODE_ALARMS"
    private const val KEY_ALARM_IDS = "SCHEDULED_ALARM_IDS"
  }

  private val logFormatter by lazy { DateTimeFormatter.ofPattern("EEEE, dd MMM yyyy, HH:mm") }

  fun cancelAllAlarms() {
    val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
    val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    val existing = prefs.getStringSet(KEY_ALARM_IDS, emptySet()).orEmpty()
    existing.forEach { rawId ->
      val reqCode = rawId.toIntOrNull() ?: return@forEach
      val pi = PendingIntent.getBroadcast(
        context,
        reqCode,
        Intent(context, AnnouncementAlarmReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE,
      )
      if (pi != null) {
        alarmManager.cancel(pi)
        pi.cancel()
      }
    }
    prefs.edit().remove(KEY_ALARM_IDS).apply()
  }

  @SuppressLint("MissingPermission")
  suspend fun scheduleAnnouncement(
    showDb: Show,
    episodeNumber: Int,
    episodeSeasonNumber: Int,
    episodeDate: ZonedDateTime,
    delay: NotificationDelay,
    language: String,
  ) {
    val show = mappers.show.fromDatabase(showDb)

    var translation: Translation? = null
    if (language != Config.DEFAULT_LANGUAGE) {
      translation = translationsRepository.loadTranslation(show, language, onlyLocal = true)
    }

    val title = if (translation?.hasTitle == true) translation.title else show.title
    val episode = context.getString(R.string.textSeasonEpisode, episodeSeasonNumber, episodeNumber)
    val notifTitle = "$title - $episode"
    val stringResId = when (episodeNumber) {
      1 -> if (delay.isBefore()) R.string.textNewSeasonAvailableSoon else R.string.textNewSeasonAvailable
      else -> if (delay.isBefore()) R.string.textNewEpisodeAvailableSoon else R.string.textNewEpisodeAvailable
    }
    val notifContent = context.getString(stringResId)

    val imageUrl = run {
      val posterImage = showsImagesProvider.findCachedImage(show, ImageType.POSTER)
      if (posterImage.status == ImageStatus.AVAILABLE) {
        posterImage.fullFileUrl
      } else {
        val fanartImage = showsImagesProvider.findCachedImage(show, ImageType.FANART)
        if (fanartImage.status == ImageStatus.AVAILABLE) fanartImage.fullFileUrl else null
      }
    }

    val nowMs = nowUtcMillis()
    val triggerAtMillis = (episodeDate.toMillis() + delay.delayMs).coerceAtLeast(nowMs)
    val delayed = (triggerAtMillis - nowMs).coerceAtLeast(0L)

    val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
    if (alarmManager != null) {
      val reqCode = ("ep:${showDb.idTrakt}:$episodeSeasonNumber:$episodeNumber").hashCode()
      val intent = Intent(context, AnnouncementAlarmReceiver::class.java).apply {
        putExtra(AnnouncementWorker.DATA_SHOW_ID, showDb.idTrakt)
        putExtra(AnnouncementWorker.DATA_TITLE, notifTitle)
        putExtra(AnnouncementWorker.DATA_CONTENT, notifContent)
        putExtra(AnnouncementWorker.DATA_CHANNEL, NotificationChannel.EPISODES_ANNOUNCEMENTS.name)
        if (!imageUrl.isNullOrBlank()) {
          putExtra(AnnouncementWorker.DATA_IMAGE_URL, imageUrl)
        }
      }
      val pendingIntent = PendingIntent.getBroadcast(
        context,
        reqCode,
        intent,
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
      )
      val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()
      if (canExact) {
        alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
      } else {
        alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
      }
      val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
      val ids = (prefs.getStringSet(KEY_ALARM_IDS, emptySet()) ?: emptySet()).toMutableSet()
      ids.add(reqCode.toString())
      prefs.edit().putStringSet(KEY_ALARM_IDS, ids).apply()

      val logTime = logFormatter.format(dateFromMillis(triggerAtMillis))
      Timber.d("Air-time alarm notification set for ${show.title} ($episode): $logTime UTC (exact=$canExact)")
      return
    }

    val data = Data.Builder().apply {
      putLong(AnnouncementWorker.DATA_SHOW_ID, showDb.idTrakt)
      putString(AnnouncementWorker.DATA_TITLE, notifTitle)
      putString(AnnouncementWorker.DATA_CHANNEL, NotificationChannel.EPISODES_ANNOUNCEMENTS.name)
      putString(AnnouncementWorker.DATA_CONTENT, notifContent)
      if (!imageUrl.isNullOrBlank()) {
        putString(AnnouncementWorker.DATA_IMAGE_URL, imageUrl)
      }
    }

    val request = OneTimeWorkRequestBuilder<AnnouncementWorker>()
      .setInputData(data.build())
      .setInitialDelay(delayed, TimeUnit.MILLISECONDS)
      .addTag(ANNOUNCEMENT_WORK_TAG)
      .build()

    WorkManager.getInstance(context).enqueue(request)

    val logTime = logFormatter.format(dateFromMillis(triggerAtMillis))
    Timber.d("Notification set for ${show.title}: $logTime UTC")
  }
}
