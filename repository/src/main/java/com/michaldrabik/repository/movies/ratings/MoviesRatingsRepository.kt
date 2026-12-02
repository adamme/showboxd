package com.michaldrabik.repository.movies.ratings

import com.michaldrabik.common.extensions.dateIsoStringFromMillis
import com.michaldrabik.common.extensions.nowUtc
import com.michaldrabik.common.extensions.toMillis
import com.michaldrabik.common.extensions.toUtcZone
import com.michaldrabik.data_local.LocalDataSource
import com.michaldrabik.data_local.database.model.Rating
import com.michaldrabik.data_remote.RemoteDataSource
import com.michaldrabik.data_remote.trakt.AuthorizedTraktRemoteDataSource
import com.michaldrabik.repository.mappers.Mappers
import com.michaldrabik.ui_model.Movie
import com.michaldrabik.ui_model.TraktRating
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import timber.log.Timber
import java.time.temporal.ChronoUnit.SECONDS
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MoviesRatingsRepository @Inject constructor(
  val external: MoviesExternalRatingsRepository,
  private val remoteSource: AuthorizedTraktRemoteDataSource,
  private val appRemoteSource: RemoteDataSource,
  private val localSource: LocalDataSource,
  private val mappers: Mappers,
) {

  companion object {
    private const val TYPE_MOVIE = "movie"
  }

  private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  suspend fun preloadRatings() {
    val remoteRatings = remoteSource.fetchMoviesRatings()
    val localRatings = localSource.ratings
      .getAllByType(TYPE_MOVIE)
      .map { mappers.userRatings.fromDatabase(it) }

    val entities = remoteRatings
      .filter { it.rated_at != null && it.movie.ids.trakt != null }
      .map { mappers.userRatings.toDatabaseMovie(it) }
      .filter { remoteRating ->
        val localRating = localRatings.find { remoteRating.idTrakt == it.idTrakt.id }
        if (localRating != null) {
          return@filter localRating.ratedAt
            .toUtcZone()
            .truncatedTo(SECONDS)
            .isBefore(remoteRating.ratedAt.toUtcZone().truncatedTo(SECONDS))
        }
        true
      }

    localSource.ratings.replaceAll(entities, TYPE_MOVIE)
  }

  suspend fun loadMoviesRatings(): List<TraktRating> {
    val ratings = localSource.ratings.getAllByType(TYPE_MOVIE)
    return ratings.map {
      mappers.userRatings.fromDatabase(it)
    }
  }

  suspend fun loadRatings(movies: List<Movie>): List<TraktRating> {
    val ratings = mutableListOf<Rating>()
    movies.chunked(250).forEach { chunk ->
      val items = localSource.ratings.getAllByType(chunk.map { it.traktId }, TYPE_MOVIE)
      ratings.addAll(items)
    }
    return ratings.map {
      mappers.userRatings.fromDatabase(it)
    }
  }

  suspend fun addRating(
    movie: Movie,
    rating: Int,
    withSync: Boolean,
  ) {
    val ratedAt = nowUtc()
    val entity = mappers.userRatings.toDatabaseMovie(movie, rating, ratedAt)
    localSource.ratings.replace(entity)

    bgScope.launch {
      if (withSync && movie.traktId > 0L) {
        runCatching {
          remoteSource.postRating(
            mappers.movie.toNetwork(movie),
            rating,
            dateIsoStringFromMillis(ratedAt.toMillis()),
          )
        }.onFailure { Timber.w(it) }
      }
      if (appRemoteSource.scrobConfig.isScrobConfigured && movie.ids.tmdb.id > 0L) {
        runCatching {
          appRemoteSource.scrob.postRatingStars("movie", movie.ids.tmdb.id, rating / 2f)
        }.onFailure { Timber.w(it) }
      }
    }
  }

  suspend fun deleteRating(
    movie: Movie,
    withSync: Boolean,
  ) {
    localSource.ratings.deleteByType(movie.traktId, TYPE_MOVIE)

    bgScope.launch {
      if (withSync && movie.traktId > 0L) {
        runCatching {
          remoteSource.deleteRating(
            mappers.movie.toNetwork(movie),
          )
        }.onFailure { Timber.w(it) }
      }
      if (appRemoteSource.scrobConfig.isScrobConfigured && movie.ids.tmdb.id > 0L) {
        runCatching {
          appRemoteSource.scrob.deleteRating("movie", movie.ids.tmdb.id)
        }.onFailure { Timber.w(it) }
      }
    }
  }
}
