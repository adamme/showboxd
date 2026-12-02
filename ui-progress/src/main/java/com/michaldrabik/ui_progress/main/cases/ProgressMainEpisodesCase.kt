package com.michaldrabik.ui_progress.main.cases

import com.michaldrabik.common.dispatchers.CoroutineDispatchers
import com.michaldrabik.data_local.LocalDataSource
import com.michaldrabik.data_local.sources.EpisodesLocalDataSource
import com.michaldrabik.repository.EpisodesManager
import com.michaldrabik.repository.settings.SettingsSpoilersRepository
import com.michaldrabik.ui_base.trakt.quicksync.QuickSyncManager
import com.michaldrabik.ui_model.Episode
import com.michaldrabik.ui_model.EpisodeBundle
import com.michaldrabik.ui_model.Show
import dagger.hilt.android.scopes.ViewModelScoped
import kotlinx.coroutines.withContext
import java.time.ZonedDateTime
import javax.inject.Inject

@ViewModelScoped
class ProgressMainEpisodesCase @Inject constructor(
  private val dispatchers: CoroutineDispatchers,
  private val episodesManager: EpisodesManager,
  private val quickSyncManager: QuickSyncManager,
  private val spoilersSettings: SettingsSpoilersRepository,
  private val localDataSource: EpisodesLocalDataSource,
  private val localSource: LocalDataSource,
) {

  suspend fun setEpisodeWatched(
    bundle: EpisodeBundle,
    customDate: ZonedDateTime?,
  ): Boolean {
    episodesManager.setEpisodeWatched(bundle, customDate)
    quickSyncManager.scheduleEpisodes(
      showId = bundle.show.traktId,
      episodesIds = listOf(bundle.episode.ids.trakt.id),
      customDate = customDate,
    )
    return withContext(dispatchers.IO) {
      if (bundle.season.number <= 0) return@withContext false
      val seasonDb = localSource.seasons.getById(bundle.season.ids.trakt.id) ?: return@withContext false
      seasonDb.isWatched &&
        seasonDb.episodesCount > 0 &&
        localSource.episodes.getAllForSeason(seasonDb.idTrakt).count { it.isWatched } >= seasonDb.episodesCount
    }
  }

  suspend fun isWatched(
    show: Show,
    episode: Episode,
  ): Boolean {
    return withContext(dispatchers.IO) {
      // No need to query DB if spoilers settings are all off in that case.
      if (!(
          spoilersSettings.isEpisodesTitleHidden ||
            spoilersSettings.isEpisodesDescriptionHidden ||
            spoilersSettings.isEpisodesImageHidden ||
            spoilersSettings.isEpisodesRatingHidden
        )
      ) {
        return@withContext false
      }
      return@withContext localDataSource.isEpisodeWatched(show.traktId, episode.ids.trakt.id)
    }
  }
}
