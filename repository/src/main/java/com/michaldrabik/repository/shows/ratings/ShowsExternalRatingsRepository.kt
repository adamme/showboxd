package com.michaldrabik.repository.shows.ratings

import com.michaldrabik.common.ConfigVariant
import com.michaldrabik.common.extensions.nowUtcMillis
import com.michaldrabik.data_local.LocalDataSource
import com.michaldrabik.data_remote.RemoteDataSource
import com.michaldrabik.data_remote.scrob.MovieMetadataEnricher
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

  suspend fun loadCachedRatings(show: Show): Ratings? {
    val primaryVal = if (show.rating > 0f) String.format(Locale.ENGLISH, "%.1f", show.rating) else null
    val local = localSource.showRatings.getById(show.traktId) ?: return null

    val traktVal = local.trakt?.takeIf { it.isNotBlank() } ?: primaryVal
    val imdbVal = local.imdb?.takeIf { it.isNotBlank() }
    val metaVal = local.metascore?.takeIf { it.isNotBlank() }
    val rtVal = local.rottenTomatoes?.takeIf { it.isNotBlank() }
    val rtUrl = MovieMetadataEnricher.normalizeRottenTomatoesUrl(local.rottenTomatoesUrl)

    val isFresh = nowUtcMillis() - local.updatedAt < ConfigVariant.RATINGS_CACHE_DURATION
    val allExternalPresent = !imdbVal.isNullOrBlank() && !metaVal.isNullOrBlank() && !rtVal.isNullOrBlank()
    val settleMissing = isFresh || allExternalPresent

    return Ratings(
      trakt = Ratings.Value(traktVal, false),
      imdb = Ratings.Value(imdbVal, imdbVal.isNullOrBlank() && !settleMissing),
      metascore = Ratings.Value(metaVal, metaVal.isNullOrBlank() && !settleMissing),
      rottenTomatoes = Ratings.Value(rtVal, rtVal.isNullOrBlank() && !settleMissing),
      rottenTomatoesUrl = rtUrl,
    )
  }

  suspend fun loadRatings(show: Show): Ratings {
    val primaryVal = if (show.rating > 0f) String.format(Locale.ENGLISH, "%.1f", show.rating) else null
    val localRatings = localSource.showRatings.getById(show.traktId)

    val cachedImdb = localRatings?.imdb?.takeIf { it.isNotBlank() }
    val cachedMeta = localRatings?.metascore?.takeIf { it.isNotBlank() }
    val cachedRt = localRatings?.rottenTomatoes?.takeIf { it.isNotBlank() }
    val cachedRtUrl = MovieMetadataEnricher.normalizeRottenTomatoesUrl(localRatings?.rottenTomatoesUrl)
    val cachedTrakt = localRatings?.trakt?.takeIf { it.isNotBlank() } ?: primaryVal

    val hasCompleteCache = !cachedImdb.isNullOrBlank() &&
      !cachedMeta.isNullOrBlank() &&
      !cachedRt.isNullOrBlank() &&
      !cachedRtUrl.isNullOrBlank()
    val isFreshRow = localRatings != null && (nowUtcMillis() - localRatings.updatedAt < ConfigVariant.RATINGS_CACHE_DURATION)
    if ((isFreshRow && !cachedRtUrl.isNullOrBlank()) || hasCompleteCache) {
      return Ratings(
        trakt = Ratings.Value(cachedTrakt, false),
        imdb = Ratings.Value(cachedImdb, false),
        metascore = Ratings.Value(cachedMeta, false),
        rottenTomatoes = Ratings.Value(cachedRt, false),
        rottenTomatoesUrl = cachedRtUrl,
      )
    }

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

    val mergedImdb = traktRatings?.imdb?.value?.takeIf { it.isNotBlank() } ?: cachedImdb
    val mergedMeta = traktRatings?.metascore?.value?.takeIf { it.isNotBlank() } ?: cachedMeta
    val mergedRt = traktRatings?.rottenTomatoes?.value?.takeIf { it.isNotBlank() } ?: cachedRt
    val mergedRtUrl = MovieMetadataEnricher.normalizeRottenTomatoesUrl(traktRatings?.rottenTomatoesUrl) ?: cachedRtUrl

    val needsEnricher = mergedImdb.isNullOrBlank() ||
      mergedMeta.isNullOrBlank() ||
      mergedRt.isNullOrBlank() ||
      mergedRtUrl.isNullOrBlank()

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
        trakt = Ratings.Value(
          traktRatings?.trakt?.value?.takeIf { it.isNotBlank() }
            ?: scores.tmdbScore?.takeIf { it.isNotBlank() }
            ?: cachedTrakt,
          false,
        ),
        imdb = Ratings.Value(mergedImdb ?: scores.imdbScore, false),
        metascore = Ratings.Value(mergedMeta ?: scores.metascore, false),
        rottenTomatoes = Ratings.Value(mergedRt ?: scores.rottenTomatoesScore, false),
        rottenTomatoesUrl = mergedRtUrl ?: scores.rottenTomatoesUrl,
      )
    } else {
      Ratings(
        trakt = Ratings.Value(traktRatings?.trakt?.value?.takeIf { it.isNotBlank() } ?: cachedTrakt, false),
        imdb = Ratings.Value(mergedImdb, false),
        metascore = Ratings.Value(mergedMeta, false),
        rottenTomatoes = Ratings.Value(mergedRt, false),
        rottenTomatoesUrl = mergedRtUrl,
      )
    }

    val dbRatings = mappers.ratings.toShowDatabase(show.ids.trakt, remoteRatings)
    localSource.showRatings.upsert(dbRatings)

    return remoteRatings
  }
}
