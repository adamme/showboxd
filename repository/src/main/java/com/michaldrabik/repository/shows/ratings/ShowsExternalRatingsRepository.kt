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
      val hasAnyExternal = !it.imdb.isNullOrBlank() && (!it.metascore.isNullOrBlank() || !it.rottenTomatoes.isNullOrBlank())
      if (hasAnyExternal && nowUtcMillis() - it.updatedAt < ConfigVariant.RATINGS_CACHE_DURATION) {
        return mappers.ratings.fromDatabase(it)
      }
    }

    val primaryVal = if (show.rating > 0f) String.format(Locale.ENGLISH, "%.1f", show.rating) else null
    val traktRatings = if (show.traktId > 0L) {
      runCatching {
        remoteSource.trakt
          .fetchShowRatings(show.traktId)
          .let { mappers.ratings.fromNetwork(it) }
          .copy(trakt = Ratings.Value(primaryVal, false))
      }.getOrNull()
    } else {
      null
    }

    val needsEnricher = traktRatings == null ||
      traktRatings.imdb?.value.isNullOrBlank() ||
      traktRatings.metascore?.value.isNullOrBlank() ||
      traktRatings.rottenTomatoes?.value.isNullOrBlank()

    val remoteRatings = if (needsEnricher) {
      val scores = remoteSource.enricher.fetchExternalScores(
        isSeries = true,
        tmdbId = show.ids.tmdb.id,
        imdbId = show.ids.imdb.id,
        title = show.title,
        year = show.year,
        existingTmdbRating = show.rating,
      )
      Ratings(
        trakt = traktRatings?.trakt?.takeIf { !it.value.isNullOrBlank() }
          ?: Ratings.Value(scores.tmdbScore ?: primaryVal, false),
        imdb = traktRatings?.imdb?.takeIf { !it.value.isNullOrBlank() }
          ?: Ratings.Value(scores.imdbScore, false),
        metascore = traktRatings?.metascore?.takeIf { !it.value.isNullOrBlank() }
          ?: Ratings.Value(scores.metascore, false),
        rottenTomatoes = traktRatings?.rottenTomatoes?.takeIf { !it.value.isNullOrBlank() }
          ?: Ratings.Value(scores.rottenTomatoesScore, false),
        rottenTomatoesUrl = traktRatings?.rottenTomatoesUrl?.takeIf { !it.isNullOrBlank() }
          ?: scores.rottenTomatoesUrl,
      )
    } else {
      traktRatings!!
    }

    val dbRatings = mappers.ratings.toShowDatabase(show.ids.trakt, remoteRatings)
    localSource.showRatings.upsert(dbRatings)

    return remoteRatings
  }
}
