package com.michaldrabik.ui_settings.sections.notifications.cases

import com.michaldrabik.common.dispatchers.CoroutineDispatchers
import com.michaldrabik.data_remote.scrob.ScrobConfigProvider
import com.michaldrabik.repository.settings.SettingsRepository
import com.michaldrabik.ui_base.notifications.AnnouncementManager
import com.michaldrabik.ui_model.NotificationDelay
import com.michaldrabik.ui_model.Settings
import dagger.hilt.android.scopes.ViewModelScoped
import kotlinx.coroutines.withContext
import javax.inject.Inject

data class MovieReleaseNotificationPrefs(
  val notifyTheaters: Boolean,
  val notifyVodStreaming: Boolean,
  val notifyHour: Int,
  val notifyMinute: Int,
)

@ViewModelScoped
class SettingsNotificationsMainCase @Inject constructor(
  private val dispatchers: CoroutineDispatchers,
  private val settingsRepository: SettingsRepository,
  private val announcementManager: AnnouncementManager,
  private val scrobConfig: ScrobConfigProvider,
) {

  suspend fun getSettings(): Settings =
    withContext(dispatchers.IO) {
      settingsRepository.load()
    }

  fun getMovieReleasePrefs(): MovieReleaseNotificationPrefs =
    MovieReleaseNotificationPrefs(
      notifyTheaters = scrobConfig.notifyMovieTheaters,
      notifyVodStreaming = scrobConfig.notifyMovieVodStreaming,
      notifyHour = scrobConfig.movieReleaseNotifyHour,
      notifyMinute = scrobConfig.movieReleaseNotifyMinute,
    )

  suspend fun enableNotifications(enable: Boolean) {
    val settings = settingsRepository.load()
    settings.let {
      val new = it.copy(episodesNotificationsEnabled = enable)
      settingsRepository.update(new)

      announcementManager.refreshShowsAnnouncements()
      announcementManager.refreshMoviesAnnouncements()
    }
  }

  suspend fun setWhenToNotify(delay: NotificationDelay) {
    val settings = settingsRepository.load()
    settings.let {
      val new = it.copy(episodesNotificationsDelay = delay)
      settingsRepository.update(new)
      announcementManager.refreshShowsAnnouncements()
    }
  }

  suspend fun setMovieReleaseCategories(
    theaters: Boolean,
    vodStreaming: Boolean,
  ) {
    scrobConfig.notifyMovieTheaters = theaters
    scrobConfig.notifyMovieVodStreaming = vodStreaming
    announcementManager.refreshMoviesAnnouncements()
  }

  suspend fun setMovieReleaseTime(
    hour: Int,
    minute: Int,
  ) {
    scrobConfig.movieReleaseNotifyHour = hour
    scrobConfig.movieReleaseNotifyMinute = minute
    announcementManager.refreshMoviesAnnouncements()
  }
}
