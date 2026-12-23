package com.michaldrabik.ui_progress.calendar.helpers

import com.google.common.truth.Truth.assertThat
import com.michaldrabik.data_local.database.model.Episode
import com.michaldrabik.data_local.database.model.Season
import com.michaldrabik.ui_model.IdTrakt
import com.michaldrabik.ui_model.Ids
import com.michaldrabik.ui_model.Show
import org.junit.Test

class WatchlistAppenderTest {

  private val appender = WatchlistAppender()

  @Test
  fun `appendWatchlistShows appends shows even when existing seasons and episodes are empty`() {
    val show = Show.EMPTY.copy(
      ids = Ids.EMPTY.copy(trakt = IdTrakt(42L)),
      title = "Upcoming Show",
      firstAired = "2027-01-15T20:00:00Z",
    )
    val seasons = mutableListOf<Season>()
    val episodes = mutableListOf<Episode>()

    appender.appendWatchlistShows(
      shows = listOf(show),
      seasons = seasons,
      episodes = episodes,
    )

    assertThat(seasons).hasSize(1)
    assertThat(episodes).hasSize(1)
    assertThat(seasons.first().idTrakt).isEqualTo(1L)
    assertThat(episodes.first().idTrakt).isEqualTo(1L)
    assertThat(episodes.first().idShowTrakt).isEqualTo(42L)
  }

  @Test
  fun `appendWatchlistShows skips shows with blank firstAired`() {
    val show = Show.EMPTY.copy(
      ids = Ids.EMPTY.copy(trakt = IdTrakt(43L)),
      title = "TBA Show",
      firstAired = "",
    )
    val seasons = mutableListOf<Season>()
    val episodes = mutableListOf<Episode>()

    appender.appendWatchlistShows(listOf(show), seasons, episodes)

    assertThat(seasons).isEmpty()
    assertThat(episodes).isEmpty()
  }
}
