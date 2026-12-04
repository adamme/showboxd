package com.michaldrabik.repository.movies

import com.michaldrabik.common.extensions.nowUtc
import com.michaldrabik.common.extensions.nowUtcMillis
import com.michaldrabik.common.extensions.toMillis
import com.michaldrabik.common.extensions.toUtcZone
import com.michaldrabik.data_local.LocalDataSource
import com.michaldrabik.data_local.database.model.MyMovie
import com.michaldrabik.data_local.utilities.TransactionsProvider
import com.michaldrabik.data_remote.RemoteDataSource
import com.michaldrabik.repository.mappers.Mappers
import com.michaldrabik.repository.scrob.ScrobSyncRepository
import com.michaldrabik.ui_model.IdTrakt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.time.ZonedDateTime
import javax.inject.Inject

class MyMoviesRepository @Inject constructor(
  private val localSource: LocalDataSource,
  private val remoteSource: RemoteDataSource,
  private val transactions: TransactionsProvider,
  private val mappers: Mappers,
  private val scrobSyncRepository: ScrobSyncRepository,
) {

  private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  suspend fun load(id: IdTrakt) =
    localSource.myMovies.getById(id.id)?.let {
      mappers.movie.fromDatabase(it)
    }

  suspend fun loadAll() =
    localSource.myMovies
      .getAll()
      .map { mappers.movie.fromDatabase(it) }

  suspend fun loadAll(ids: List<IdTrakt>) =
    localSource.myMovies
      .getAll(ids.map { it.id })
      .map { mappers.movie.fromDatabase(it) }

  suspend fun loadAllRecent(amount: Int) =
    localSource.myMovies
      .getAllRecent(amount)
      .map { mappers.movie.fromDatabase(it) }

  suspend fun loadAllIds() = localSource.myMovies.getAllTraktIds()

  suspend fun insert(
    id: IdTrakt,
    customDate: ZonedDateTime?,
  ) {
    val watchedZdt = customDate?.toUtcZone() ?: nowUtc()
    val movie = MyMovie.fromTraktId(
      traktId = id.id,
      timestamp = watchedZdt.toMillis(),
    )
    transactions.withTransaction {
      with(localSource) {
        myMovies.deleteById(id.id)
        myMovies.insert(listOf(movie))
        watchlistMovies.deleteById(id.id)
        archiveMovies.deleteById(id.id)
      }
    }
    scrobSyncRepository.onLocalWatchChanged()
    scrobSyncRepository.notifyMovieCompletedByIdIfUnrated(id.id, watchedZdt.toMillis())
    val tmdbId = localSource.movies.getById(id.id)?.idTmdb ?: 0L
    if (tmdbId > 0L && remoteSource.scrobConfig.isScrobConfigured) {
      val watchedIso = watchedZdt.toInstant().toString()
      bgScope.launch {
        runCatching {
          remoteSource.scrob.postHistory(
            tmdbId = tmdbId,
            mediaType = "movie",
            watchedAtIso = watchedIso,
          )
        }.onFailure { Timber.w(it, "Failed to push watched movie to Scrob") }
      }
    }
  }

  suspend fun delete(id: IdTrakt) {
    val tmdbId = localSource.movies.getById(id.id)?.idTmdb ?: 0L
    scrobSyncRepository.clearMovieRatePromptById(id.id)
    localSource.myMovies.deleteById(id.id)
    scrobSyncRepository.onLocalWatchChanged()
    if (tmdbId > 0L && remoteSource.scrobConfig.isScrobConfigured) {
      withContext(Dispatchers.IO) {
        runCatching {
          remoteSource.scrob.deleteHistoryItem(tmdbId = tmdbId, mediaType = "movie")
        }.onFailure { Timber.w(it, "Failed to push unwatched movie to Scrob") }
      }
    }
  }

  suspend fun exists(id: IdTrakt) = localSource.myMovies.checkExists(id.id)
}
