package com.michaldrabik.ui_base.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.Data
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import com.michaldrabik.ui_base.notifications.schedulers.ShowAnnouncementScheduler
import timber.log.Timber

class AnnouncementAlarmReceiver : BroadcastReceiver() {

  override fun onReceive(
    context: Context,
    intent: Intent?,
  ) {
    if (intent == null) return
    val title = intent.getStringExtra(AnnouncementWorker.DATA_TITLE)
    val content = intent.getStringExtra(AnnouncementWorker.DATA_CONTENT)
    val channel = intent.getStringExtra(AnnouncementWorker.DATA_CHANNEL)
    if (title.isNullOrBlank() || channel.isNullOrBlank()) return

    val data = Data.Builder()
      .putLong(AnnouncementWorker.DATA_SHOW_ID, intent.getLongExtra(AnnouncementWorker.DATA_SHOW_ID, -1L))
      .putLong(AnnouncementWorker.DATA_MOVIE_ID, intent.getLongExtra(AnnouncementWorker.DATA_MOVIE_ID, -1L))
      .putString(AnnouncementWorker.DATA_TITLE, title)
      .putString(AnnouncementWorker.DATA_CONTENT, content)
      .putString(AnnouncementWorker.DATA_CHANNEL, channel)
      .apply {
        intent.getStringExtra(AnnouncementWorker.DATA_IMAGE_URL)?.let {
          putString(AnnouncementWorker.DATA_IMAGE_URL, it)
        }
        intent.getStringExtra(AnnouncementWorker.DATA_DEDUP_KEY)?.let {
          putString(AnnouncementWorker.DATA_DEDUP_KEY, it)
        }
      }
      .build()

    val request = OneTimeWorkRequestBuilder<AnnouncementWorker>()
      .setInputData(data)
      .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
      .addTag(ShowAnnouncementScheduler.ANNOUNCEMENT_WORK_TAG)
      .build()

    Timber.d("AnnouncementAlarmReceiver firing expedited notification for $title")
    WorkManager.getInstance(context.applicationContext).enqueue(request)
  }
}
