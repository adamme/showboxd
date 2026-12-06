package com.michaldrabik.ui_show.sections.ratings.cases

import com.michaldrabik.common.dispatchers.CoroutineDispatchers
import com.michaldrabik.repository.RatingsRepository
import com.michaldrabik.repository.scrob.ScrobSyncRepository
import com.michaldrabik.ui_model.Show
import dagger.hilt.android.scopes.ViewModelScoped
import kotlinx.coroutines.withContext
import javax.inject.Inject

@ViewModelScoped
class ShowDetailsRatingCase @Inject constructor(
  private val dispatchers: CoroutineDispatchers,
  private val ratingsRepository: RatingsRepository,
  private val scrobSyncRepository: ScrobSyncRepository,
) {

  suspend fun loadRating(show: Show) =
    withContext(dispatchers.IO) {
      ratingsRepository.shows.loadRatings(listOf(show)).firstOrNull()
    }

  suspend fun loadCachedExternalRatings(show: Show) =
    withContext(dispatchers.IO) {
      ratingsRepository.shows.external.loadCachedRatings(show)
    }

  suspend fun loadExternalRatings(show: Show) =
    withContext(dispatchers.IO) {
      ratingsRepository.shows.external.loadRatings(show)
    }

  suspend fun loadSeriesAverageStars(showTraktId: Long): Float? =
    withContext(dispatchers.IO) {
      scrobSyncRepository
        .loadShowSeasonRatingsSummary(listOf(showTraktId))[showTraktId]
        ?.seriesAverageStars
    }
}
