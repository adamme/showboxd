package com.michaldrabik.repository.shows

import com.michaldrabik.common.extensions.nowUtcMillis
import com.michaldrabik.data_local.LocalDataSource
import com.michaldrabik.data_local.database.model.WatchlistShow
import com.michaldrabik.data_local.utilities.TransactionsProvider
import com.michaldrabik.data_remote.RemoteDataSource
import com.michaldrabik.repository.mappers.Mappers
import com.michaldrabik.ui_model.IdTrakt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

class WatchlistShowsRepository @Inject constructor(
  private val localSource: LocalDataSource,
  private val remoteSource: RemoteDataSource,
  private val transactions: TransactionsProvider,
  private val mappers: Mappers,
) {

  private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  suspend fun loadAll() =
    localSource.watchlistShows
      .getAll()
      .map { mappers.show.fromDatabase(it) }

  suspend fun loadAllIds() = localSource.watchlistShows.getAllTraktIds()

  suspend fun load(id: IdTrakt) =
    localSource.watchlistShows.getById(id.id)?.let {
      mappers.show.fromDatabase(it)
    }

  suspend fun insert(id: IdTrakt) {
    val dbShow = WatchlistShow.fromTraktId(id.id, nowUtcMillis())
    with(localSource) {
      transactions.withTransaction {
        watchlistShows.insert(dbShow)
        myShows.deleteById(id.id)
        archiveShows.deleteById(id.id)
      }
    }
    val tmdbId = localSource.shows.getById(id.id)?.idTmdb ?: 0L
    if (tmdbId > 0L && remoteSource.scrobConfig.isScrobConfigured) {
      bgScope.launch {
        runCatching {
          val lists = remoteSource.scrob.ensureShowboxdLists(useCachedIfAvailable = true)
          val wl = lists.watchlist ?: remoteSource.scrob.ensureShowboxdLists(useCachedIfAvailable = false).watchlist
          if (wl != null) {
            remoteSource.scrob.addListItem(wl.id, tmdbId, "series")
          }
        }.onFailure { Timber.w(it, "Failed to push watchlist show to Scrob") }
      }
    }
  }

  suspend fun delete(id: IdTrakt) {
    val tmdbId = localSource.shows.getById(id.id)?.idTmdb ?: 0L
    localSource.watchlistShows.deleteById(id.id)
    if (tmdbId > 0L && remoteSource.scrobConfig.isScrobConfigured) {
      bgScope.launch {
        runCatching {
          val lists = remoteSource.scrob.ensureShowboxdLists(useCachedIfAvailable = true)
          val wl = lists.watchlist ?: remoteSource.scrob.ensureShowboxdLists(useCachedIfAvailable = false).watchlist
          if (wl != null) {
            remoteSource.scrob.removeMediaFromList(wl.id, tmdbId, "series")
          }
        }.onFailure { Timber.w(it, "Failed to remove watchlist show from Scrob") }
      }
    }
  }

  suspend fun exists(id: IdTrakt) = localSource.watchlistShows.checkExists(id.id)
}
