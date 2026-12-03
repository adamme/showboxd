package com.michaldrabik.repository.movies.ratings

import com.michaldrabik.common.ConfigVariant
import com.michaldrabik.common.extensions.nowUtcMillis
import com.michaldrabik.data_local.LocalDataSource
import com.michaldrabik.data_remote.RemoteDataSource
import com.michaldrabik.repository.mappers.Mappers
import com.michaldrabik.ui_model.Movie
import com.michaldrabik.ui_model.Ratings
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MoviesExternalRatingsRepository @Inject constructor(
  private val remoteSource: RemoteDataSource,
  private val localSource: LocalDataSource,
  private val mappers: Mappers,
) {

  suspend fun loadRatings(movie: Movie): Ratings {
    val localRatings = localSource.movieRatings.getById(movie.traktId)
    localRatings?.let {
      val hasAnyExternal = !it.imdb.isNullOrBlank() && (!it.metascore.isNullOrBlank() || !it.rottenTomatoes.isNullOrBlank())
      if (hasAnyExternal && nowUtcMillis() - it.updatedAt < ConfigVariant.RATINGS_CACHE_DURATION) {
        return mappers.ratings.fromDatabase(it)
      }
    }

    val primaryVal = if (movie.rating > 0f) String.format(Locale.ENGLISH, "%.1f", movie.rating) else null
    val remoteRatings = if (movie.traktId > 0L) {
      runCatching {
        remoteSource.trakt
          .fetchMovieRatings(movie.traktId)
          .let { mappers.ratings.fromNetwork(it) }
          .copy(trakt = Ratings.Value(primaryVal, false))
      }.getOrNull()
    } else {
      null
    } ?: run {
      val scores = remoteSource.enricher.fetchExternalScores(
        isSeries = false,
        tmdbId = movie.ids.tmdb.id,
        imdbId = movie.ids.imdb.id,
        title = movie.title,
        year = movie.year,
        existingTmdbRating = movie.rating,
      )
      Ratings(
        trakt = Ratings.Value(scores.tmdbScore ?: primaryVal, false),
        imdb = Ratings.Value(scores.imdbScore, false),
        metascore = Ratings.Value(scores.metascore, false),
        rottenTomatoes = Ratings.Value(scores.rottenTomatoesScore, false),
        rottenTomatoesUrl = scores.rottenTomatoesUrl,
      )
    }

    val dbRatings = mappers.ratings.toMovieDatabase(movie.ids.trakt, remoteRatings)
    localSource.movieRatings.upsert(dbRatings)

    return remoteRatings
  }
}
