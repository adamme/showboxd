package com.michaldrabik.ui_statistics.cases

import com.michaldrabik.data_local.LocalDataSource
import com.michaldrabik.repository.RatingsRepository
import com.michaldrabik.repository.images.ShowImagesProvider
import com.michaldrabik.repository.mappers.Mappers
import com.michaldrabik.repository.shows.ShowsRepository
import com.michaldrabik.ui_model.IdTrakt
import com.michaldrabik.ui_model.ImageType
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
    }
    val watchedThisYearShowIds = watchedEpisodes
      .filter { it.lastWatchedAt?.withZoneSameInstant(localZone)?.year == currentYear }
      .map { it.idShowTrakt }
      .toSet()

    val showRatings = ratingsRepository.shows.loadShowsRatings()
      .filter { rating ->
        rating.idTrakt.id in showsById &&
          (rating.ratedAt.withZoneSameInstant(localZone).year == currentYear || rating.idTrakt.id in watchedThisYearShowIds)
      }

    val seasonRatingEntities = localSource.ratings.getAllByType("season")
    val seasonsById = if (seasonRatingEntities.isNotEmpty()) {
      localSource.seasons.getAll(seasonRatingEntities.map { it.idTrakt }).associateBy { it.idTrakt }
    } else {
      emptyMap()
    }
    val seasonRatingsMappedToShow = seasonRatingEntities.mapNotNull { ratingDb ->
      val season = seasonsById[ratingDb.idTrakt] ?: return@mapNotNull null
      val showId = season.idShowTrakt
      if (showId !in showsById) return@mapNotNull null
      val ratedYear = ratingDb.ratedAt.withZoneSameInstant(localZone).year
      if (ratedYear != currentYear && showId !in watchedThisYearShowIds) return@mapNotNull null
      TraktRating(
        idTrakt = IdTrakt(showId),
        rating = ratingDb.rating,
        ratedAt = ratingDb.ratedAt,
      )
    }

    val bestRatingPerShow = (showRatings + seasonRatingsMappedToShow)
      .groupBy { it.idTrakt.id }
      .values
      .mapNotNull { group -> group.maxByOrNull { it.ratedAt.toInstant().toEpochMilli() } }
      .sortedByDescending { it.ratedAt }
      .take(LIMIT)

    return bestRatingPerShow.mapNotNull { rating ->
      val show = showsById[rating.idTrakt.id] ?: return@mapNotNull null
      StatisticsRatingItem(
        isLoading = false,
        show = show,
        image = imagesProvider.findCachedImage(show, ImageType.POSTER),
        rating = rating,
      )
    }
  }
}
