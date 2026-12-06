package com.michaldrabik.ui_my_shows.common.helpers

import com.michaldrabik.data_local.LocalDataSource
import com.michaldrabik.data_local.database.model.ShowRatings
import com.michaldrabik.data_remote.scrob.ScrobConfigProvider
import com.michaldrabik.data_remote.scrob.model.AudienceRatingService
import com.michaldrabik.ui_model.Show
import java.util.Locale
import javax.inject.Inject

class ShowAudienceRatingResolver @Inject constructor(
  private val scrobConfig: ScrobConfigProvider,
  private val localSource: LocalDataSource,
) {

  data class Context(
    val service: AudienceRatingService,
    val ratingsByTraktId: Map<Long, ShowRatings>,
  )

  suspend fun loadContext(): Context =
    Context(
      service = scrobConfig.audienceRatingService,
      ratingsByTraktId = localSource.showRatings.getAll().associateBy { it.idTrakt },
    )

  fun resolve(
    show: Show,
    ctx: Context,
  ): String? {
    val dbRatings = ctx.ratingsByTraktId[show.traktId]
    return when (ctx.service) {
      AudienceRatingService.ROTTEN_TOMATOES -> dbRatings?.rottenTomatoes?.trim().orEmpty()
      AudienceRatingService.IMDB -> dbRatings?.imdb?.trim().orEmpty()
      AudienceRatingService.TMDB -> dbRatings?.trakt?.trim().orEmpty().ifBlank {
        if (show.rating > 0f) String.format(Locale.ENGLISH, "%.1f", show.rating) else ""
      }
      AudienceRatingService.METASCORE -> dbRatings?.metascore?.trim().orEmpty()
    }.takeIf { it.isNotBlank() }
  }
}
