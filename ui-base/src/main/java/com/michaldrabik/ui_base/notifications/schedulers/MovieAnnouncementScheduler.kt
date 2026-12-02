package com.michaldrabik.ui_base.notifications.schedulers

import android.content.Context
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.michaldrabik.common.Config
import com.michaldrabik.common.extensions.dateFromMillis
import com.michaldrabik.common.extensions.nowUtcMillis
import com.michaldrabik.repository.TranslationsRepository
import com.michaldrabik.repository.images.MovieImagesProvider
import com.michaldrabik.repository.settings.SettingsRepository
import com.michaldrabik.ui_base.fcm.NotificationChannel
import com.michaldrabik.ui_base.notifications.AnnouncementWorker
import com.michaldrabik.ui_model.ImageStatus
import com.michaldrabik.ui_model.ImageType
import com.michaldrabik.ui_model.Movie
import com.michaldrabik.ui_model.Translation
import dagger.hilt.android.qualifiers.ApplicationContext
import timber.log.Timber
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import javax.inject.Inject

enum class MovieReleaseCategory {
  THEATERS,
  VOD_STREAMING,
}

class MovieAnnouncementScheduler @Inject constructor(
  @ApplicationContext private val context: Context,
  private val settingsRepository: SettingsRepository,
  private val moviesImagesProvider: MovieImagesProvider,
  private val translationsRepository: TranslationsRepository,
) {

  companion object {
    const val ANNOUNCEMENT_MOVIE_WORK_TAG = "ANNOUNCEMENT_MOVIE_WORK_TAG"
  }

  private val logFormatter by lazy { DateTimeFormatter.ofPattern("EEEE, dd MMM yyyy, HH:mm") }

  suspend fun scheduleAnnouncement(
    context: Context,
    movie: Movie,
    language: String,
    category: MovieReleaseCategory,
    isNetflix: Boolean,
    delayMillis: Long,
    dedupKey: String,
  ) {
    var translation: Translation? = null
    if (language != Config.DEFAULT_LANGUAGE) {
      translation = translationsRepository.loadTranslation(movie, language, onlyLocal = true)
    }

    val movieTitle = if (translation?.hasTitle == true) translation.title else movie.title
    val contentText = when (category) {
      MovieReleaseCategory.THEATERS -> "Now playing in theaters today."
      MovieReleaseCategory.VOD_STREAMING -> buildString {
        append("Now available on VOD / Streaming")
        if (isNetflix) append(" (Netflix)")
        append(" today.")
      }
    }

    val data = Data.Builder().apply {
      putLong(AnnouncementWorker.DATA_MOVIE_ID, movie.traktId)
      putString(AnnouncementWorker.DATA_CHANNEL, NotificationChannel.MOVIES_ANNOUNCEMENTS.name)
      putString(AnnouncementWorker.DATA_TITLE, movieTitle)
      putString(AnnouncementWorker.DATA_CONTENT, contentText)
      putString(AnnouncementWorker.DATA_DEDUP_KEY, dedupKey)

      val posterImage = moviesImagesProvider.findCachedImage(movie, ImageType.POSTER)
      if (posterImage.status == ImageStatus.AVAILABLE) {
        putString(AnnouncementWorker.DATA_IMAGE_URL, posterImage.fullFileUrl)
      } else {
        val fanartImage = moviesImagesProvider.findCachedImage(movie, ImageType.FANART)
        if (fanartImage.status == ImageStatus.AVAILABLE) {
          putString(AnnouncementWorker.DATA_IMAGE_URL, fanartImage.fullFileUrl)
        }
      }
    }

    val request = OneTimeWorkRequestBuilder<AnnouncementWorker>()
      .setInputData(data.build())
      .setInitialDelay(delayMillis.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
      .addTag(ANNOUNCEMENT_MOVIE_WORK_TAG)
      .build()

    WorkManager.getInstance(context).enqueueUniqueWork(
      "MOVIE_RELEASE_$dedupKey",
      ExistingWorkPolicy.REPLACE,
      request,
    )

    val logTime = logFormatter.format(dateFromMillis(nowUtcMillis() + delayMillis.coerceAtLeast(0L)))
    Timber.d("Movie release notification ($category) set for ${movie.title}: $logTime UTC")
  }
}
