package com.michaldrabik.ui_my_movies.common.helpers

import com.michaldrabik.data_local.LocalDataSource
import com.michaldrabik.data_local.database.model.MovieRatings
import com.michaldrabik.data_remote.scrob.MovieMetadataEnricher
import com.michaldrabik.data_remote.scrob.ScrobConfigProvider
import com.michaldrabik.data_remote.scrob.model.AudienceRatingService
import com.michaldrabik.ui_model.Movie
import org.json.JSONObject
import javax.inject.Inject

class MovieAudienceRatingResolver @Inject constructor(
  private val scrobConfig: ScrobConfigProvider,
  private val localSource: LocalDataSource,
  private val enricher: MovieMetadataEnricher,
) {

  data class Context(
    val service: AudienceRatingService,
    val cacheMap: Map<String, JSONObject>,
    val ratingsByTraktId: Map<Long, MovieRatings>,
  )

  suspend fun loadContext(): Context =
    Context(
      service = scrobConfig.audienceRatingService,
      cacheMap = scrobConfig.getMetadataCacheMap(),
      ratingsByTraktId = localSource.movieRatings.getAll().associateBy { it.idTrakt },
    )

  fun resolve(
    movie: Movie,
    ctx: Context,
  ): String? {
    val dbRatings = ctx.ratingsByTraktId[movie.traktId]
    val enriched = enricher.getCachedOrFallback(
      cacheMap = ctx.cacheMap,
      tmdbId = movie.ids.tmdb.id,
      imdbId = movie.ids.imdb.id,
      title = movie.title,
      year = movie.year,
    )
    return MovieMetadataEnricher.resolveAudienceScore(
      service = ctx.service,
      enriched = enriched,
      fallbackTmdbRating = movie.rating,
      fallbackImdb = dbRatings?.imdb,
      fallbackMeta = dbRatings?.metascore,
      fallbackRt = dbRatings?.rottenTomatoes,
    ).takeIf { it.isNotBlank() }
  }
}
