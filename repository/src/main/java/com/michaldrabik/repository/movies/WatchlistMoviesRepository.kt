package com.michaldrabik.repository.movies

import com.michaldrabik.common.extensions.nowUtcMillis
import com.michaldrabik.data_local.LocalDataSource
import com.michaldrabik.data_local.database.model.WatchlistMovie
import com.michaldrabik.data_local.utilities.TransactionsProvider
import com.michaldrabik.data_remote.RemoteDataSource
import com.michaldrabik.data_remote.scrob.model.MoviePriority
import com.michaldrabik.repository.mappers.Mappers
import com.michaldrabik.ui_model.IdTrakt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject

class WatchlistMoviesRepository @Inject constructor(
  private val localSource: LocalDataSource,
  private val remoteSource: RemoteDataSource,
  private val transactions: TransactionsProvider,
  private val mappers: Mappers,
) {

  suspend fun loadAll() =
    localSource.watchlistMovies
      .getAll()
      .map { mappers.movie.fromDatabase(it) }

  suspend fun loadAllIds() = localSource.watchlistMovies.getAllTraktIds()

  suspend fun load(id: IdTrakt) =
    localSource.watchlistMovies.getById(id.id)?.let {
      mappers.movie.fromDatabase(it)
    }

  suspend fun insert(id: IdTrakt) {
    val wasInMyMovies = localSource.myMovies.checkExists(id.id)
    val tmdbId = localSource.movies.getById(id.id)?.idTmdb ?: 0L
    val movie = WatchlistMovie.fromTraktId(id.id, nowUtcMillis())
    transactions.withTransaction {
      with(localSource) {
        watchlistMovies.insert(movie)
        myMovies.deleteById(movie.idTrakt)
        archiveMovies.deleteById(movie.idTrakt)
      }
    }
    if (tmdbId > 0L && remoteSource.scrobConfig.isScrobConfigured) {
      withContext(NonCancellable + Dispatchers.IO) {
        runCatching {
          val wl = remoteSource.scrob.ensureShowboxdLists(useCachedIfAvailable = true).watchlist
            ?: remoteSource.scrob.ensureShowboxdLists(useCachedIfAvailable = false).watchlist
          if (wl != null) {
            remoteSource.scrob.addListItem(wl.id, tmdbId, "movie")
          }
          if (wasInMyMovies) {
            remoteSource.scrob.deleteHistoryItem(tmdbId = tmdbId, mediaType = "movie")
          }
        }.onFailure { Timber.w(it, "Failed to push watchlist movie to Scrob") }
      }
    }
  }

  suspend fun delete(id: IdTrakt) {
    val tmdbId = localSource.movies.getById(id.id)?.idTmdb ?: 0L
    localSource.watchlistMovies.deleteById(id.id)
    if (tmdbId > 0L) {
      val currentPrio = remoteSource.scrobConfig.getPriorityMap()
      if (currentPrio.containsKey(tmdbId)) {
        remoteSource.scrobConfig.savePriorityMap(currentPrio - tmdbId)
      }
      val currentPinned = remoteSource.scrobConfig.getPinnedTop5Ids()
      if (currentPinned.contains(tmdbId)) {
        remoteSource.scrobConfig.setPinnedTop5Ids(currentPinned - tmdbId)
      }
      if (remoteSource.scrobConfig.isScrobConfigured) {
        withContext(Dispatchers.IO) {
          runCatching {
            remoteSource.scrob.setMoviePriority(tmdbId, MoviePriority.WONT_WATCH)
            if (currentPinned.contains(tmdbId)) {
              remoteSource.scrob.setPinned(tmdbId, false)
            }
          }.onFailure { Timber.w(it, "Failed to remove watchlist movie from Scrob") }
        }
      }
    }
  }

  suspend fun exists(id: IdTrakt) = localSource.watchlistMovies.checkExists(id.id)
}
