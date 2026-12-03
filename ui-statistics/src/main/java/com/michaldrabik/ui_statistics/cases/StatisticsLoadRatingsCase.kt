package com.michaldrabik.ui_statistics.cases

import com.michaldrabik.data_local.LocalDataSource
import com.michaldrabik.data_local.database.model.Episode
import com.michaldrabik.repository.RatingsRepository
import com.michaldrabik.repository.images.ShowImagesProvider
import com.michaldrabik.repository.mappers.Mappers
import com.michaldrabik.repository.shows.ShowsRepository
import com.michaldrabik.ui_model.IdTrakt
import com.michaldrabik.ui_model.ImageType
import com.michaldrabik.ui_model.Show
import com.michaldrabik.ui_model.TraktRating
import com.michaldrabik.ui_statistics.views.ratings.recycler.StatisticsRatingItem
import dagger.hilt.android.scopes.ViewModelScoped
import java.time.ZoneId
import java.time.ZonedDateTime
import javax.inject.Inject

@ViewModelScoped
class StatisticsLoadRatingsCase @Inject constructor(
  private val showsRepository: ShowsRepository,
  private val ratingsRepository: RatingsRepository,
  private val imagesProvider: ShowImagesProvider,
  private val localSource: LocalDataSource,
  private val mappers: Mappers,
) {

  companion object {
    private const val LIMIT = 25
  }

  suspend fun loadRatings(): List<StatisticsRatingItem> {
    val localZone = ZoneId.systemDefault()
    val currentYear = ZonedDateTime.now(localZone).year

    val myShows = showsRepository.myShows.loadAll()
    val hiddenShows = showsRepository.hiddenShows.loadAll()
    val showsById = (myShows + hiddenShows).distinctBy { it.traktId }.associateBy { it.traktId }
    if (showsById.isEmpty()) return emptyList()

    val watchedEpisodes = showsById.keys.chunked(500).flatMap { batch ->
      localSource.episodes.getAllWatchedForShows(batch)
    }.filter { it.lastWatchedAt?.withZoneSameInstant(localZone)?.year == currentYear }

    return loadRecentlyWatchedShows(showsById, watchedEpisodes)
  }

  suspend fun loadRecentlyWatchedShows(
    showsById: Map<Long, Show>,
    watchedEpisodesInYear: List<Episode>,
  ): List<StatisticsRatingItem> {
    if (showsById.isEmpty() || watchedEpisodesInYear.isEmpty()) return emptyList()

    val latestWatchByShow = watchedEpisodesInYear
      .mapNotNull { ep ->
        val showId = ep.idShowTrakt
        val watchedAt = ep.lastWatchedAt ?: return@mapNotNull null
        if (showId !in showsById) return@mapNotNull null
        showId to watchedAt
      }
      .groupBy { it.first }
      .mapValues { (_, pairs) -> pairs.maxOf { it.second } }

    if (latestWatchByShow.isEmpty()) return emptyList()

    val showRatings = runCatching { ratingsRepository.shows.loadShowsRatings() }
      .getOrDefault(emptyList())
      .associateBy { it.idTrakt.id }

    val seasonRatingEntities = localSource.ratings.getAllByType("season")
    val seasonsById = if (seasonRatingEntities.isNotEmpty()) {
      localSource.seasons.getAll(seasonRatingEntities.map { it.idTrakt }).associateBy { it.idTrakt }
    } else {
      emptyMap()
    }
    val seasonRatingByShowId = seasonRatingEntities.mapNotNull { ratingDb ->
      val season = seasonsById[ratingDb.idTrakt] ?: return@mapNotNull null
      season.idShowTrakt to TraktRating(
        idTrakt = IdTrakt(season.idShowTrakt),
        rating = ratingDb.rating,
        ratedAt = ratingDb.ratedAt,
      )
    }.groupBy { it.first }
      .mapValues { (_, items) -> items.maxByOrNull { it.second.ratedAt.toInstant().toEpochMilli() }?.second }

    val recentShows = latestWatchByShow.entries
      .sortedByDescending { it.value.toInstant().toEpochMilli() }
      .take(LIMIT)

    return recentShows.mapNotNull { (showId, watchedAt) ->
      val show = showsById[showId] ?: return@mapNotNull null
      val rating = showRatings[showId]
        ?: seasonRatingByShowId[showId]
        ?: TraktRating(idTrakt = show.ids.trakt, rating = 0, ratedAt = watchedAt)
      StatisticsRatingItem(
        isLoading = false,
        show = show,
        image = imagesProvider.findCachedImage(show, ImageType.POSTER),
        rating = rating,
      )
    }
  }
}
