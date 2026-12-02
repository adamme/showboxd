package com.michaldrabik.repository.shows.ratings

import com.michaldrabik.common.ConfigVariant
import com.michaldrabik.common.extensions.nowUtcMillis
import com.michaldrabik.data_local.LocalDataSource
import com.michaldrabik.data_remote.RemoteDataSource
import com.michaldrabik.repository.mappers.Mappers
import com.michaldrabik.ui_model.Ratings
import com.michaldrabik.ui_model.Show
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ShowsExternalRatingsRepository @Inject constructor(
  private val remoteSource: RemoteDataSource,
  private val localSource: LocalDataSource,
  private val mappers: Mappers,
) {

  suspend fun loadRatings(show: Show): Ratings {
    val localRatings = localSource.showRatings.getById(show.traktId)
    localRatings?.let {
      val hasAnyExternal = !it.imdb.isNullOrBlank() || !it.metascore.isNullOrBlank() || !it.rottenTomatoes.isNullOrBlank()
      if (hasAnyExternal && nowUtcMillis() - it.updatedAt < ConfigVariant.RATINGS_CACHE_DURATION) {
        return mappers.ratings.fromDatabase(it)
      }
    }

    val primaryVal = if (show.rating > 0f) String.format(Locale.ENGLISH, "%.1f", show.rating) else null
    val remoteRatings = if (show.traktId > 0L) {
      runCatching {
        remoteSource.trakt
          .fetchShowRatings(show.traktId)
          .let { mappers.ratings.fromNetwork(it) }
          .copy(trakt = Ratings.Value(primaryVal, false))
      }.getOrNull()
    } else {
      null
    } ?: run {
      val scores = remoteSource.enricher.fetchExternalScores(
        isSeries = true,
        tmdbId = show.ids.tmdb.id,
        imdbId = show.ids.imdb.id,
        title = show.title,
        year = show.year,
        existingTmdbRating = show.rating,
      )
      Ratings(
        trakt = Ratings.Value(scores.tmdbScore ?: primaryVal, false),
        imdb = Ratings.Value(scores.imdbScore, false),
        metascore = Ratings.Value(scores.metascore, false),
        rottenTomatoes = Ratings.Value(scores.rottenTomatoesScore, false),
        rottenTomatoesUrl = scores.rottenTomatoesUrl,
      )
    }

    val dbRatings = mappers.ratings.toShowDatabase(show.ids.trakt, remoteRatings)
    localSource.showRatings.upsert(dbRatings)

    return remoteRatings
  }
}
