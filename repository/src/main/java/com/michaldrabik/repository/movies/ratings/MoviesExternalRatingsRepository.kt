package com.michaldrabik.repository.movies.ratings

import com.michaldrabik.common.ConfigVariant
import com.michaldrabik.common.extensions.nowUtcMillis
import com.michaldrabik.data_local.LocalDataSource
import com.michaldrabik.data_remote.RemoteDataSource
import com.michaldrabik.data_remote.scrob.MovieMetadataEnricher
import com.michaldrabik.repository.mappers.Mappers
import com.michaldrabik.ui_model.Movie
import com.michaldrabik.ui_model.Ratings
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MoviesExternalRatingsRepository @Inject constructor(
  private val remoteSource: RemoteDataSource,
  private val localSource: LocalDataSource,
  private val mappers: Mappers,
) {

  suspend fun loadCachedRatings(movie: Movie): Ratings? {
    val primaryVal = if (movie.rating > 0f) String.format(Locale.ENGLISH, "%.1f", movie.rating) else null
    val local = localSource.movieRatings.getById(movie.traktId)
    val cacheMap = remoteSource.scrobConfig.getMetadataCacheMap()
    val cacheKey = remoteSource.enricher.cacheKeyFor(movie.ids.tmdb.id, movie.ids.imdb.id, movie.title, movie.year)
    val cached = cacheMap[cacheKey]

    val traktVal = local?.trakt?.takeIf { it.isNotBlank() }
      ?: cached?.optString("tmdbScore")?.trim()?.takeIf { it.isNotBlank() }
      ?: primaryVal
    val imdbVal = local?.imdb?.takeIf { it.isNotBlank() }
      ?: cached?.optString("imdbScore")?.trim()?.takeIf { it.isNotBlank() }
    val metaVal = local?.metascore?.takeIf { it.isNotBlank() }
      ?: cached?.optString("metascore")?.trim()?.takeIf { it.isNotBlank() }
    val rtVal = local?.rottenTomatoes?.takeIf { it.isNotBlank() }
      ?: cached?.optString("rtAudienceScore")?.trim()?.takeIf { it.isNotBlank() }
    val rtUrl = MovieMetadataEnricher.normalizeRottenTomatoesUrl(local?.rottenTomatoesUrl)
      ?: MovieMetadataEnricher.normalizeRottenTomatoesUrl(cached?.optString("rtUrl"))

    val hasAnyExternal = !imdbVal.isNullOrBlank() || !metaVal.isNullOrBlank() || !rtVal.isNullOrBlank()
    if (!hasAnyExternal && local == null) return null

    val isFresh = local != null && (nowUtcMillis() - local.updatedAt < ConfigVariant.RATINGS_CACHE_DURATION)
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

  suspend fun loadRatings(movie: Movie): Ratings {
    val primaryVal = if (movie.rating > 0f) String.format(Locale.ENGLISH, "%.1f", movie.rating) else null
    val localRatings = localSource.movieRatings.getById(movie.traktId)
    val cacheMap = remoteSource.scrobConfig.getMetadataCacheMap()
    val cacheKey = remoteSource.enricher.cacheKeyFor(movie.ids.tmdb.id, movie.ids.imdb.id, movie.title, movie.year)
    val cached = cacheMap[cacheKey]

    val cachedImdb = localRatings?.imdb?.takeIf { it.isNotBlank() }
      ?: cached?.optString("imdbScore")?.trim()?.takeIf { it.isNotBlank() }
    val cachedMeta = localRatings?.metascore?.takeIf { it.isNotBlank() }
      ?: cached?.optString("metascore")?.trim()?.takeIf { it.isNotBlank() }
    val cachedRt = localRatings?.rottenTomatoes?.takeIf { it.isNotBlank() }
      ?: cached?.optString("rtAudienceScore")?.trim()?.takeIf { it.isNotBlank() }
    val cachedRtUrl = MovieMetadataEnricher.normalizeRottenTomatoesUrl(localRatings?.rottenTomatoesUrl)
      ?: MovieMetadataEnricher.normalizeRottenTomatoesUrl(cached?.optString("rtUrl"))
    val cachedTrakt = localRatings?.trakt?.takeIf { it.isNotBlank() }
      ?: cached?.optString("tmdbScore")?.trim()?.takeIf { it.isNotBlank() }
      ?: primaryVal

    val hasCompleteCache = !cachedImdb.isNullOrBlank() &&
      !cachedMeta.isNullOrBlank() &&
      !cachedRt.isNullOrBlank() &&
      !cachedRtUrl.isNullOrBlank()
    val isFreshRow = localRatings != null && (nowUtcMillis() - localRatings.updatedAt < ConfigVariant.RATINGS_CACHE_DURATION)
    if ((isFreshRow && !cachedRtUrl.isNullOrBlank()) || hasCompleteCache) {
      val resolved = Ratings(
        trakt = Ratings.Value(cachedTrakt, false),
        imdb = Ratings.Value(cachedImdb, false),
        metascore = Ratings.Value(cachedMeta, false),
        rottenTomatoes = Ratings.Value(cachedRt, false),
        rottenTomatoesUrl = cachedRtUrl,
      )
      if (localRatings == null ||
        localRatings.imdb.isNullOrBlank() && !cachedImdb.isNullOrBlank() ||
        localRatings.metascore.isNullOrBlank() && !cachedMeta.isNullOrBlank() ||
        localRatings.rottenTomatoes.isNullOrBlank() && !cachedRt.isNullOrBlank() ||
        localRatings.rottenTomatoesUrl.isNullOrBlank() && !cachedRtUrl.isNullOrBlank()
      ) {
        localSource.movieRatings.upsert(mappers.ratings.toMovieDatabase(movie.ids.trakt, resolved))
      }
      return resolved
    }

    val traktRatings = if (movie.traktId > 0L) {
      runCatching {
        remoteSource.trakt
          .fetchMovieRatings(movie.traktId)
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
        isSeries = false,
        tmdbId = movie.ids.tmdb.id,
        imdbId = movie.ids.imdb.id,
        title = movie.title,
        year = movie.year,
        existingTmdbRating = movie.rating,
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

    val dbRatings = mappers.ratings.toMovieDatabase(movie.ids.trakt, remoteRatings)
    localSource.movieRatings.upsert(dbRatings)

    return remoteRatings
  }
}
