package com.michaldrabik.repository.shows

import com.michaldrabik.common.Config
import com.michaldrabik.common.extensions.nowUtcMillis
import com.michaldrabik.data_local.LocalDataSource
import com.michaldrabik.data_local.utilities.TransactionsProvider
import com.michaldrabik.data_remote.RemoteDataSource
import com.michaldrabik.repository.mappers.Mappers
import com.michaldrabik.ui_model.IdImdb
import com.michaldrabik.ui_model.IdSlug
import com.michaldrabik.ui_model.IdTmdb
import com.michaldrabik.ui_model.IdTrakt
import com.michaldrabik.ui_model.IdTvdb
import com.michaldrabik.ui_model.Show
import com.michaldrabik.ui_model.ShowStatus
import javax.inject.Inject

class ShowDetailsRepository @Inject constructor(
  private val remoteSource: RemoteDataSource,
  private val localSource: LocalDataSource,
  private val transactions: TransactionsProvider,
  private val mappers: Mappers,
) {

  suspend fun load(
    idTrakt: IdTrakt,
    force: Boolean = false,
  ): Show {
    val localShow = localSource.shows.getById(idTrakt.id)
    if (idTrakt.id < 0L && localShow != null) {
      val base = mappers.show.fromDatabase(localShow)
      if (remoteSource.scrobConfig.isScrobConfigured &&
        localShow.idTmdb > 0L &&
        (force || localShow.overview.isBlank() || localShow.genres.isBlank() || localShow.idImdb.isBlank() || localShow.rating <= 0f || localShow.runtime <= 0)
      ) {
        val detail = runCatching { remoteSource.scrob.fetchShowDetail(localShow.idTmdb) }.getOrNull()
        if (detail != null) {
          val sm = detail.media
          val mappedStatus = when (detail.status.lowercase()) {
            "ended" -> ShowStatus.ENDED
            "canceled", "cancelled" -> ShowStatus.CANCELED
            "in production" -> ShowStatus.IN_PRODUCTION
            "planned" -> ShowStatus.PLANNED
            else -> base.status
          }
          val enriched = base.copy(
            ids = base.ids.copy(
              tvdb = IdTvdb(if (sm.tvdbId > 0L) sm.tvdbId else base.ids.tvdb.id),
              imdb = IdImdb(sm.imdbId.ifBlank { base.ids.imdb.id }),
            ),
            title = sm.title.ifBlank { base.title },
            year = if (sm.year > 0) sm.year else base.year,
            overview = sm.overview.ifBlank { base.overview },
            firstAired = sm.releaseDate.ifBlank { base.firstAired },
            runtime = if (sm.runtime > 0) sm.runtime else base.runtime,
            network = detail.network.ifBlank { base.network },
            rating = if (sm.tmdbRating > 0f) sm.tmdbRating else base.rating,
            genres = if (sm.genres.isNotEmpty()) sm.genres else base.genres,
            status = mappedStatus,
            updatedAt = nowUtcMillis(),
          )
          localSource.shows.upsert(listOf(mappers.show.toDatabase(enriched)))
          return enriched
        }
      }
      return base
    }
    if (force || localShow == null || nowUtcMillis() - localShow.updatedAt > Config.SHOW_DETAILS_CACHE_DURATION) {
      return try {
        val remoteShow = remoteSource.trakt.fetchShow(idTrakt.id)
        val show = mappers.show.fromNetwork(remoteShow)
        localSource.shows.upsert(listOf(mappers.show.toDatabase(show)))
        show
      } catch (t: Throwable) {
        if (localShow != null) mappers.show.fromDatabase(localShow) else throw t
      }
    }
    return mappers.show.fromDatabase(localShow)
  }

  suspend fun find(idImdb: IdImdb): Show? {
    val localShow = localSource.shows.getById(idImdb.id)
    if (localShow != null) {
      return mappers.show.fromDatabase(localShow)
    }
    return null
  }

  suspend fun find(idTmdb: IdTmdb): Show? {
    val localShow = localSource.shows.getByTmdbId(idTmdb.id)
    if (localShow != null) {
      return mappers.show.fromDatabase(localShow)
    }
    return null
  }

  suspend fun find(idSlug: IdSlug): Show? {
    val localShow = localSource.shows.getBySlug(idSlug.id)
    if (localShow != null) {
      return mappers.show.fromDatabase(localShow)
    }
    return null
  }

  suspend fun delete(idTrakt: IdTrakt) {
    with(localSource) {
      transactions.withTransaction {
        shows.deleteById(idTrakt.id)
        seasons.deleteAllForShow(idTrakt.id)
        episodes.deleteAllForShow(idTrakt.id)
      }
    }
  }
}
