package com.michaldrabik.ui_progress.progress.cases

import com.google.common.truth.Truth.assertThat
import com.michaldrabik.data_local.database.model.Episode
import com.michaldrabik.ui_model.ProgressNextEpisodeType
import org.junit.Test
import java.time.ZoneOffset
import java.time.ZonedDateTime

class ProgressNextEpisodeSelectionTest {

  private val now = ZonedDateTime.of(2026, 12, 19, 12, 0, 0, 0, ZoneOffset.UTC)
  private val upcomingLimit = now.plusDays(7).toInstant().toEpochMilli()

  private fun ep(
    season: Int,
    number: Int,
    watched: Boolean = false,
    firstAired: ZonedDateTime? = now.minusDays(30),
    lastWatchedAt: ZonedDateTime? = null,
  ) = Episode(
    idTrakt = season * 1000L + number,
    idSeason = season.toLong(),
    idShowTrakt = 1L,
    idShowTvdb = 1L,
    idShowImdb = "tt0000001",
    idShowTmdb = 1L,
    seasonNumber = season,
    episodeNumber = number,
    episodeNumberAbs = null,
    episodeOverview = "",
    title = "S${season}E$number",
    firstAired = firstAired,
    commentsCount = 0,
    rating = 0f,
    runtime = 60,
    votesCount = 0,
    isWatched = watched,
    lastExportedAt = null,
    lastWatchedAt = lastWatchedAt,
  )

  @Test
  fun `OLDEST returns S01E01 even when S46E01 is watched`() {
    val episodes = listOf(
      ep(1, 1, watched = false),
      ep(46, 1, watched = true, lastWatchedAt = now.minusDays(2)),
      ep(46, 2, watched = false),
    )

    val result = ProgressItemsCase.findNextEpisode(episodes, upcomingLimit, ProgressNextEpisodeType.OLDEST)

    assertThat(result?.seasonNumber).isEqualTo(1)
    assertThat(result?.episodeNumber).isEqualTo(1)
  }

  @Test
  fun `LATEST_RELEASED returns S46E02 when S46E01 is watched`() {
    val episodes = listOf(
      ep(1, 1, watched = false),
      ep(15, 4, watched = false),
      ep(46, 1, watched = true, lastWatchedAt = now.minusDays(5)),
      ep(46, 2, watched = false),
    )

    val result = ProgressItemsCase.findNextEpisode(episodes, upcomingLimit, ProgressNextEpisodeType.LATEST_RELEASED)

    assertThat(result?.seasonNumber).isEqualTo(46)
    assertThat(result?.episodeNumber).isEqualTo(2)
  }

  @Test
  fun `LATEST_RELEASED stays on S46E02 even after watching an older rerun`() {
    val episodes = listOf(
      ep(1, 1, watched = false),
      ep(15, 4, watched = true, lastWatchedAt = now.minusHours(1)),
      ep(15, 5, watched = false),
      ep(46, 1, watched = true, lastWatchedAt = now.minusDays(10)),
      ep(46, 2, watched = false),
    )

    val result = ProgressItemsCase.findNextEpisode(episodes, upcomingLimit, ProgressNextEpisodeType.LATEST_RELEASED)

    assertThat(result?.seasonNumber).isEqualTo(46)
    assertThat(result?.episodeNumber).isEqualTo(2)
  }

  @Test
  fun `LATEST_RELEASED returns null when caught up instead of falling back to S01E01`() {
    val episodes = listOf(
      ep(1, 1, watched = false),
      ep(52, 10, watched = true, lastWatchedAt = now.minusDays(1)),
      ep(52, 11, watched = false, firstAired = now.plusDays(30)),
    )

    val result = ProgressItemsCase.findNextEpisode(episodes, upcomingLimit, ProgressNextEpisodeType.LATEST_RELEASED)

    assertThat(result).isNull()
  }

  @Test
  fun `LATEST_RELEASED returns upcoming episode within limit`() {
    val episodes = listOf(
      ep(1, 1, watched = false),
      ep(52, 10, watched = true, lastWatchedAt = now.minusDays(1)),
      ep(52, 11, watched = false, firstAired = now.plusDays(3)),
    )

    val result = ProgressItemsCase.findNextEpisode(episodes, upcomingLimit, ProgressNextEpisodeType.LATEST_RELEASED)

    assertThat(result?.seasonNumber).isEqualTo(52)
    assertThat(result?.episodeNumber).isEqualTo(11)
  }

  @Test
  fun `LATEST_RELEASED falls back to S01E01 when nothing is watched yet`() {
    val episodes = listOf(
      ep(1, 1, watched = false),
      ep(46, 1, watched = false),
    )

    val result = ProgressItemsCase.findNextEpisode(episodes, upcomingLimit, ProgressNextEpisodeType.LATEST_RELEASED)

    assertThat(result?.seasonNumber).isEqualTo(1)
    assertThat(result?.episodeNumber).isEqualTo(1)
  }

  @Test
  fun `LAST_WATCHED follows most recent watch timestamp forward from S46 to S48`() {
    val episodes = listOf(
      ep(1, 1, watched = false),
      ep(46, 1, watched = true, lastWatchedAt = now.minusDays(7)),
      ep(46, 2, watched = false),
      ep(48, 1, watched = true, lastWatchedAt = now.minusDays(1)),
      ep(48, 2, watched = false),
    )

    val result = ProgressItemsCase.findNextEpisode(episodes, upcomingLimit, ProgressNextEpisodeType.LAST_WATCHED)

    assertThat(result?.seasonNumber).isEqualTo(48)
    assertThat(result?.episodeNumber).isEqualTo(2)
  }

  @Test
  fun `LAST_WATCHED follows most recent watch timestamp even when jumping to earlier season`() {
    val episodes = listOf(
      ep(1, 1, watched = false),
      ep(46, 1, watched = true, lastWatchedAt = now.minusHours(2)),
      ep(46, 2, watched = false),
      ep(48, 1, watched = true, lastWatchedAt = now.minusDays(10)),
      ep(48, 2, watched = false),
    )

    val result = ProgressItemsCase.findNextEpisode(episodes, upcomingLimit, ProgressNextEpisodeType.LAST_WATCHED)

    assertThat(result?.seasonNumber).isEqualTo(46)
    assertThat(result?.episodeNumber).isEqualTo(2)
  }

  @Test
  fun `LAST_WATCHED breaks identical watch timestamps by highest season and episode`() {
    val bulkWatchedAt = now.minusDays(2)
    val episodes = listOf(
      ep(46, 1, watched = true, lastWatchedAt = bulkWatchedAt),
      ep(46, 2, watched = true, lastWatchedAt = bulkWatchedAt),
      ep(46, 3, watched = true, lastWatchedAt = bulkWatchedAt),
      ep(47, 1, watched = false),
    )

    val result = ProgressItemsCase.findNextEpisode(episodes, upcomingLimit, ProgressNextEpisodeType.LAST_WATCHED)

    assertThat(result?.seasonNumber).isEqualTo(47)
    assertThat(result?.episodeNumber).isEqualTo(1)
  }

  @Test
  fun `LAST_WATCHED returns null when most recently watched is the latest aired`() {
    val episodes = listOf(
      ep(1, 1, watched = false),
      ep(52, 10, watched = true, lastWatchedAt = now.minusHours(3)),
    )

    val result = ProgressItemsCase.findNextEpisode(episodes, upcomingLimit, ProgressNextEpisodeType.LAST_WATCHED)

    assertThat(result).isNull()
  }

  @Test
  fun `LAST_WATCHED falls back to S01E01 when nothing is watched yet`() {
    val episodes = listOf(
      ep(1, 1, watched = false),
      ep(48, 1, watched = false),
    )

    val result = ProgressItemsCase.findNextEpisode(episodes, upcomingLimit, ProgressNextEpisodeType.LAST_WATCHED)

    assertThat(result?.seasonNumber).isEqualTo(1)
    assertThat(result?.episodeNumber).isEqualTo(1)
  }

  @Test
  fun `LAST_WATCHED picks Season 1 next when S1 was watched most recently and S3 has null watch date`() {
    val episodes = listOf(
      ep(1, 1, watched = true, lastWatchedAt = now.minusDays(30)),
      ep(1, 2, watched = false),
      ep(1, 5, watched = true, lastWatchedAt = now.minusHours(3)),
      ep(1, 6, watched = false),
      ep(2, 4, watched = true, lastWatchedAt = now.minusDays(60)),
      ep(2, 5, watched = false),
      ep(3, 2, watched = true, lastWatchedAt = null),
      ep(3, 3, watched = false),
    )

    val result = ProgressItemsCase.findNextEpisode(episodes, upcomingLimit, ProgressNextEpisodeType.LAST_WATCHED)

    assertThat(result?.seasonNumber).isEqualTo(1)
    assertThat(result?.episodeNumber).isEqualTo(6)
  }

  @Test
  fun `specials season 0 is ignored in all modes`() {
    val episodes = listOf(
      ep(0, 1, watched = false),
      ep(0, 2, watched = true, lastWatchedAt = now),
      ep(1, 1, watched = false),
    )

    for (mode in ProgressNextEpisodeType.entries) {
      val result = ProgressItemsCase.findNextEpisode(episodes, upcomingLimit, mode)
      assertThat(result?.seasonNumber).isEqualTo(1)
      assertThat(result?.episodeNumber).isEqualTo(1)
    }
  }
}
