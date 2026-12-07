package com.michaldrabik.repository.movies

import com.michaldrabik.common.Config
import com.michaldrabik.common.extensions.nowUtcMillis
import com.michaldrabik.data_local.LocalDataSource
import com.michaldrabik.data_local.database.model.MoviesSyncLog
import com.michaldrabik.data_remote.RemoteDataSource
import com.michaldrabik.repository.mappers.Mappers
import com.michaldrabik.ui_model.IdImdb
import com.michaldrabik.ui_model.IdSlug
import com.michaldrabik.ui_model.IdTmdb
import com.michaldrabik.ui_model.IdTrakt
import com.michaldrabik.ui_model.Movie
import java.time.LocalDate
import javax.inject.Inject

class MovieDetailsRepository @Inject constructor(
  private val remoteSource: RemoteDataSource,
  private val localSource: LocalDataSource,
  private val mappers: Mappers,
) {

  suspend fun load(
    idTrakt: IdTrakt,
    force: Boolean = false,
  ): Movie {
    val local = localSource.movies.getById(idTrakt.id)
    if (idTrakt.id < 0L && local != null) {
      val base = mappers.movie.fromDatabase(local)
      if (remoteSource.scrobConfig.isScrobConfigured &&
        local.idTmdb > 0L &&
        (force || local.overview.isBlank() || local.genres.isBlank() || local.idImdb.isBlank() || local.rating <= 0f || local.runtime <= 0)
      ) {
        val sm = runCatching { remoteSource.scrob.fetchMovieDetail(local.idTmdb) }.getOrNull()
        if (sm != null) {
          val parsedRelease = sm.releaseDate.take(10).takeIf { it.length == 10 }?.let {
            runCatching { LocalDate.parse(it) }.getOrNull()
          }
          val enriched = base.copy(
            ids = base.ids.copy(imdb = IdImdb(sm.imdbId.ifBlank { base.ids.imdb.id })),
            title = sm.title.ifBlank { base.title },
            year = if (sm.year > 0) sm.year else base.year,
            overview = sm.overview.ifBlank { base.overview },
            released = parsedRelease ?: base.released,
            runtime = if (sm.runtime > 0) sm.runtime else base.runtime,
            rating = if (sm.tmdbRating > 0f) sm.tmdbRating else base.rating,
            genres = if (sm.genres.isNotEmpty()) sm.genres else base.genres,
            updatedAt = nowUtcMillis(),
          )
          localSource.movies.upsert(listOf(mappers.movie.toDatabase(enriched)))
          return enriched
        }
      }
      return base
    }
    if (force || local == null || nowUtcMillis() - local.updatedAt > Config.MOVIE_DETAILS_CACHE_DURATION) {
      return try {
        val remote = remoteSource.trakt.fetchMovie(idTrakt.id)
        val movie = mappers.movie.fromNetwork(remote)
        localSource.movies.upsert(listOf(mappers.movie.toDatabase(movie)))
        localSource.moviesSyncLog.upsert(MoviesSyncLog(movie.traktId, nowUtcMillis()))
        movie
      } catch (t: Throwable) {
        if (local != null) mappers.movie.fromDatabase(local) else throw t
      }
    }
    return mappers.movie.fromDatabase(local)
  }

  suspend fun find(idImdb: IdImdb): Movie? {
    val localMovie = localSource.movies.getById(idImdb.id)
    if (localMovie != null) {
      return mappers.movie.fromDatabase(localMovie)
    }
    return null
  }

  suspend fun find(idTmdb: IdTmdb): Movie? {
    val localMovie = localSource.movies.getByTmdbId(idTmdb.id)
    if (localMovie != null) {
      return mappers.movie.fromDatabase(localMovie)
    }
    return null
  }

  suspend fun find(idSlug: IdSlug): Movie? {
    val localMovie = localSource.movies.getBySlug(idSlug.id)
    if (localMovie != null) {
      return mappers.movie.fromDatabase(localMovie)
    }
    return null
  }

  suspend fun delete(idTrakt: IdTrakt) = localSource.movies.deleteById(idTrakt.id)
}
