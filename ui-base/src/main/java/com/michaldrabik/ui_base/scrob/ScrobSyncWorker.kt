package com.michaldrabik.ui_base.scrob

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.michaldrabik.data_remote.scrob.ScrobConfigProvider
import com.michaldrabik.repository.scrob.ScrobSyncRepository
import com.michaldrabik.ui_base.events.EventsManager
import com.michaldrabik.ui_base.events.ScrobSyncComplete
import com.michaldrabik.ui_base.notifications.AnnouncementManager
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import timber.log.Timber
import java.util.concurrent.TimeUnit

@HiltWorker
class ScrobSyncWorker @AssistedInject constructor(
  @Assisted appContext: Context,
  @Assisted workerParams: WorkerParameters,
  private val scrobConfig: ScrobConfigProvider,
  private val scrobSyncRepository: ScrobSyncRepository,
  private val notificationHelper: ShowboxdNotificationHelper,
  private val announcementManager: AnnouncementManager,
  private val eventsManager: EventsManager,
) : CoroutineWorker(appContext, workerParams) {

  companion object {
    const val TAG_ID = "SHOWBOXD_SCROB_SYNC"
    const val TAG_PERIODIC = "SHOWBOXD_SCROB_SYNC_PERIODIC"
    const val TAG_ONE_OFF = "SHOWBOXD_SCROB_SYNC_ONE_OFF"
    const val TAG_MANUAL = "SHOWBOXD_SCROB_SYNC_MANUAL"

    private const val INPUT_QUICK_MODE = "INPUT_QUICK_MODE"
    private const val INPUT_ENRICH_WATCHLIST = "INPUT_ENRICH_WATCHLIST"
    private const val INPUT_IS_SILENT = "INPUT_IS_SILENT"

    fun scheduleOneOff(
      workManager: WorkManager,
      forceReplace: Boolean = false,
      isSilent: Boolean = false,
      quickMode: Boolean = false,
      enrichWatchlist: Boolean = !quickMode,
      expedited: Boolean = !isSilent,
    ) {
      val builder = OneTimeWorkRequestBuilder<ScrobSyncWorker>()
        .setConstraints(
          Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .setRequiresBatteryNotLow(false)
            .setRequiresStorageNotLow(false)
            .build(),
        )
        .setInputData(
          workDataOf(
            INPUT_QUICK_MODE to quickMode,
            INPUT_ENRICH_WATCHLIST to enrichWatchlist,
            INPUT_IS_SILENT to isSilent,
          ),
        )
        .addTag(TAG_ID)
        .addTag(TAG_ONE_OFF)
      if (expedited) {
        builder.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
      }
      if (!isSilent) {
        builder.addTag(TAG_MANUAL)
      }
      val request = builder.build()
      workManager.enqueueUniqueWork(
        TAG_ONE_OFF,
        if (forceReplace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
        request,
      )
    }

    fun scheduleBackgroundIfStale(
      workManager: WorkManager,
      scrobConfig: ScrobConfigProvider,
      minIntervalMs: Long = 15_000L,
      context: Context? = null,
    ) {
      if (!scrobConfig.isScrobConfigured) return
      schedulePeriodic(workManager, scrobConfig.scrobSyncScheduleName, cancelExisting = false, context = context)
      val elapsed = System.currentTimeMillis() - scrobConfig.lastScrobSyncAt
      if (scrobConfig.lastScrobSyncAt <= 0L || elapsed >= minIntervalMs) {
        scheduleOneOff(
          workManager = workManager,
          forceReplace = false,
          isSilent = true,
          quickMode = scrobConfig.lastScrobSyncAt > 0L,
          enrichWatchlist = false,
          expedited = true,
        )
      }
    }

    fun schedulePeriodic(
      workManager: WorkManager,
      scheduleKey: String,
      cancelExisting: Boolean = true,
      context: Context? = null,
    ) {
      if (scheduleKey == "OFF") {
        workManager.cancelUniqueWork(TAG_PERIODIC)
        context?.let { ScrobSyncAlarmReceiver.cancel(it) }
        return
      }
      val minutes = when (scheduleKey) {
        "MINUTES_5" -> 15L
        "MINUTES_15" -> 15L
        "HOURS_1" -> 60L
        "HOURS_6" -> 360L
        "HOURS_12" -> 720L
        "DAYS_1" -> 1440L
        "DAYS_7" -> 10080L
        else -> return
      }
      context?.let { ScrobSyncAlarmReceiver.scheduleNext(it, scheduleKey) }
      if (cancelExisting) {
        workManager.cancelUniqueWork(TAG_PERIODIC)
      }
      val request = PeriodicWorkRequestBuilder<ScrobSyncWorker>(minutes, TimeUnit.MINUTES)
        .setConstraints(
          Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build(),
        )
        .setInputData(
          workDataOf(
            INPUT_QUICK_MODE to false,
            INPUT_ENRICH_WATCHLIST to true,
            INPUT_IS_SILENT to true,
          ),
        )
        .apply {
          if (!cancelExisting) {
            setInitialDelay(minutes, TimeUnit.MINUTES)
          }
        }
        .addTag(TAG_ID)
        .addTag(TAG_PERIODIC)
        .build()
      workManager.enqueueUniquePeriodicWork(
        TAG_PERIODIC,
        if (cancelExisting) ExistingPeriodicWorkPolicy.UPDATE else ExistingPeriodicWorkPolicy.KEEP,
        request,
      )
    }
  }

  override suspend fun doWork(): Result {
    if (!scrobConfig.isScrobConfigured) return Result.success()
    val quickMode = inputData.getBoolean(INPUT_QUICK_MODE, false)
    val enrichWatchlist = inputData.getBoolean(INPUT_ENRICH_WATCHLIST, !quickMode)
    return try {
      val summary = scrobSyncRepository.syncAll(
        enrichWatchlist = enrichWatchlist,
        quickMode = quickMode,
      )
      runCatching { announcementManager.refreshShowsAnnouncements() }
      runCatching { announcementManager.refreshMoviesAnnouncements() }
      runCatching { ScrobSyncAlarmReceiver.scheduleNext(applicationContext, scrobConfig.scrobSyncScheduleName) }
      notificationHelper.notifyFromSyncSummary(summary)
      eventsManager.sendEvent(ScrobSyncComplete)
      Result.success()
    } catch (t: Throwable) {
      Timber.e(t, "ScrobSyncWorker failed")
      if (runAttemptCount < 2) Result.retry() else Result.failure()
    }
  }
}
