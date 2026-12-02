package com.michaldrabik.ui_statistics_movies.cases

import com.michaldrabik.repository.RatingsRepository
import com.michaldrabik.repository.images.MovieImagesProvider
import com.michaldrabik.repository.movies.MoviesRepository
import com.michaldrabik.ui_model.ImageType
import com.michaldrabik.ui_statistics_movies.views.ratings.recycler.StatisticsMoviesRatingItem
import dagger.hilt.android.scopes.ViewModelScoped
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import javax.inject.Inject

@ViewModelScoped
class StatisticsMoviesLoadRatingsCase @Inject constructor(
  private val moviesRepository: MoviesRepository,
  private val ratingsRepository: RatingsRepository,
  private val imagesProvider: MovieImagesProvider,
) {

  companion object {
    private const val LIMIT = 25
  }

  suspend fun loadRatings(): List<StatisticsMoviesRatingItem> {
    val localZone = ZoneId.systemDefault()
    val currentYear = ZonedDateTime.now(localZone).year

    val myMoviesThisYear = moviesRepository.myMovies
      .loadAll()
      .groupBy { it.traktId }
      .values
      .mapNotNull { rows -> rows.maxByOrNull { maxOf(it.createdAt, it.updatedAt) } }
      .filter { movie ->
        val watchMs = movie.createdAt.takeIf { it > 0L }
          ?: movie.updatedAt.takeIf { it > 0L }
          ?: return@filter false
        Instant.ofEpochMilli(watchMs).atZone(localZone).year == currentYear
      }
      .associateBy { it.traktId }

    if (myMoviesThisYear.isEmpty()) return emptyList()

    val ratings = ratingsRepository.movies.loadMoviesRatings()

    return ratings
      .mapNotNull { rating ->
        val movie = myMoviesThisYear[rating.idTrakt.id] ?: return@mapNotNull null
        val watchMs = movie.createdAt.takeIf { it > 0L } ?: movie.updatedAt
        watchMs to StatisticsMoviesRatingItem(
          isLoading = false,
          movie = movie,
          image = imagesProvider.findCachedImage(movie, ImageType.POSTER),
          rating = rating,
        )
      }
      .sortedByDescending { it.first }
      .take(LIMIT)
      .map { it.second }
  }
}
