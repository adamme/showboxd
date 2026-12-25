package com.michaldrabik.ui_base.notifications

import com.google.common.truth.Truth.assertThat
import com.michaldrabik.ui_base.notifications.schedulers.MovieReleaseCategory
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class AnnouncementManagerTest {

  private val zone = ZoneId.of("America/New_York")
  private val morning = ZonedDateTime.of(2026, 12, 25, 8, 0, 0, 0, zone)

  @Test
  fun `separate theatrical and vod dates schedule both alerts at configured notify hour`() {
    val alerts = AnnouncementManager.computeMovieAnnouncementAlerts(
      movieTmdbId = 500L,
      movieTraktId = -500L,
      movieReleased = LocalDate.of(2026, 12, 25),
      enrichedReleaseDate = "2026-12-25",
      enrichedVodDate = "Jan 10, 2027",
      isStreamingFirst = false,
      notifyTheaters = true,
      notifyVod = true,
      notifyHour = 12,
      notifyMinute = 0,
      notifiedSet = emptySet(),
      nowLocal = morning,
    )

    assertThat(alerts).hasSize(2)
    val theaters = alerts.first { it.category == MovieReleaseCategory.THEATERS }
    val vod = alerts.first { it.category == MovieReleaseCategory.VOD_STREAMING }
    assertThat(theaters.dedupKey).isEqualTo("500:THEATERS")
    assertThat(theaters.delayMillis).isEqualTo(4L * 3600L * 1000L)
    assertThat(vod.dedupKey).isEqualTo("500:VOD_STREAMING")
    assertThat(vod.releaseDate).isEqualTo(LocalDate.of(2027, 1, 10))
  }

  @Test
  fun `same-day theatrical and vod or streaming-first only schedules single VOD alert`() {
    val sameDay = AnnouncementManager.computeMovieAnnouncementAlerts(
      movieTmdbId = 501L,
      movieTraktId = -501L,
      movieReleased = LocalDate.of(2026, 12, 25),
      enrichedReleaseDate = "2026-12-25",
      enrichedVodDate = "Dec 25, 2026",
      isStreamingFirst = false,
      notifyTheaters = true,
      notifyVod = true,
      notifyHour = 12,
      notifyMinute = 0,
      notifiedSet = emptySet(),
      nowLocal = morning,
    )
    assertThat(sameDay.map { it.category }).containsExactly(MovieReleaseCategory.VOD_STREAMING)

    val streamingFirst = AnnouncementManager.computeMovieAnnouncementAlerts(
      movieTmdbId = 502L,
      movieTraktId = -502L,
      movieReleased = LocalDate.of(2026, 12, 25),
      enrichedReleaseDate = "2026-12-25",
      enrichedVodDate = "",
      isStreamingFirst = true,
      notifyTheaters = true,
      notifyVod = true,
      notifyHour = 12,
      notifyMinute = 0,
      notifiedSet = emptySet(),
      nowLocal = morning,
    )
    assertThat(streamingFirst.map { it.category }).containsExactly(MovieReleaseCategory.VOD_STREAMING)
  }

  @Test
  fun `skips already-notified keys past notify times and dates beyond 30-day horizon`() {
    val alreadyNotified = AnnouncementManager.computeMovieAnnouncementAlerts(
      movieTmdbId = 600L,
      movieTraktId = -600L,
      movieReleased = LocalDate.of(2026, 12, 25),
      enrichedReleaseDate = "2026-12-25",
      enrichedVodDate = "Dec 28, 2026",
      isStreamingFirst = false,
      notifyTheaters = true,
      notifyVod = true,
      notifyHour = 12,
      notifyMinute = 0,
      notifiedSet = setOf("600:THEATERS", "600:VOD_STREAMING:2026-12-28"),
      nowLocal = morning,
    )
    assertThat(alreadyNotified).isEmpty()

    val afternoon = ZonedDateTime.of(2026, 12, 25, 13, 0, 0, 0, zone)
    val pastToday = AnnouncementManager.computeMovieAnnouncementAlerts(
      movieTmdbId = 601L,
      movieTraktId = -601L,
      movieReleased = LocalDate.of(2026, 12, 25),
      enrichedReleaseDate = "2026-12-25",
      enrichedVodDate = "",
      isStreamingFirst = true,
      notifyTheaters = true,
      notifyVod = true,
      notifyHour = 12,
      notifyMinute = 0,
      notifiedSet = emptySet(),
      nowLocal = afternoon,
    )
    assertThat(pastToday).isEmpty()

    val beyondHorizon = AnnouncementManager.computeMovieAnnouncementAlerts(
      movieTmdbId = 602L,
      movieTraktId = -602L,
      movieReleased = LocalDate.of(2027, 2, 10),
      enrichedReleaseDate = "2027-02-10",
      enrichedVodDate = "",
      isStreamingFirst = true,
      notifyTheaters = true,
      notifyVod = true,
      notifyHour = 12,
      notifyMinute = 0,
      notifiedSet = emptySet(),
      nowLocal = morning,
    )
    assertThat(beyondHorizon).isEmpty()
  }
}
