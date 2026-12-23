package com.michaldrabik.repository.scrob

import com.google.common.truth.Truth.assertThat
import com.michaldrabik.data_local.database.model.Episode as EpisodeDb
import com.michaldrabik.data_local.database.model.Season as SeasonDb
import com.michaldrabik.data_remote.scrob.model.EnrichedMovieMetadata
import com.michaldrabik.data_remote.scrob.model.LifecycleStage
import com.michaldrabik.ui_model.IdTmdb
import com.michaldrabik.ui_model.IdTrakt
import com.michaldrabik.ui_model.Ids
import com.michaldrabik.ui_model.Movie
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.ZonedDateTime

class ScrobSyncWatchedAtTest {

  private val now = ZonedDateTime.of(2026, 12, 23, 0, 0, 0, 0, ZoneOffset.UTC)
  private val nowMs = now.toInstant().toEpochMilli()

  @Test
  fun `resolveSyncedEpisodeWatchedAt returns null when episode is unwatched`() {
    val result = ScrobSyncRepository.resolveSyncedEpisodeWatchedAt(
      isWatched = false,
      historyWatchedAt = now.minusDays(1),
      remoteEpisodeWatchedAt = now.minusDays(2),
      localWatchedAt = now.minusDays(3),
    )

    assertThat(result).isNull()
  }

  @Test
  fun `resolveSyncedEpisodeWatchedAt prefers exact history over remote episode and local`() {
    val historyDate = now.minusDays(2)
    val remoteDate = now.minusDays(5)
    val localDate = now.minusDays(10)

    val result = ScrobSyncRepository.resolveSyncedEpisodeWatchedAt(
      isWatched = true,
      historyWatchedAt = historyDate,
      remoteEpisodeWatchedAt = remoteDate,
      localWatchedAt = localDate,
    )

    assertThat(result).isEqualTo(historyDate)
  }

  @Test
  fun `resolveSyncedEpisodeWatchedAt preserves local watch date on earlier season when absent from history`() {
    val localSeason1Watch = now.minusDays(15)

    val result = ScrobSyncRepository.resolveSyncedEpisodeWatchedAt(
      isWatched = true,
      historyWatchedAt = null,
      remoteEpisodeWatchedAt = null,
      localWatchedAt = localSeason1Watch,
    )

    assertThat(result).isEqualTo(localSeason1Watch)
  }

  @Test
  fun `resolveSyncedEpisodeWatchedAt returns null instead of fabricating date when unknown`() {
    val result = ScrobSyncRepository.resolveSyncedEpisodeWatchedAt(
      isWatched = true,
      historyWatchedAt = null,
      remoteEpisodeWatchedAt = null,
      localWatchedAt = null,
    )

    assertThat(result).isNull()
  }

  @Test
  fun `shouldClearPhantomWatchedAt clears fabricated recent Season 3 date during full sync`() {
    val fabricatedTodayMs = now.minusHours(4).toInstant().toEpochMilli()
    val oldestHistoryMs = now.minusDays(90).toInstant().toEpochMilli()

    val shouldClear = ScrobSyncRepository.shouldClearPhantomWatchedAt(
      localWatchedAtMs = fabricatedTodayMs,
      nowMs = nowMs,
      quickMode = false,
      historyExhausted = false,
      oldestFetchedHistoryMs = oldestHistoryMs,
      showHasHistoryInWindow = true,
    )

    assertThat(shouldClear).isTrue()
  }

  @Test
  fun `shouldClearPhantomWatchedAt does NOT wipe older real 2026 watch during quickMode`() {
    val realEarlier2026Ms = now.minusDays(45).toInstant().toEpochMilli()
    val quickModeFloorMs = now.minusDays(5).toInstant().toEpochMilli()

    val shouldClear = ScrobSyncRepository.shouldClearPhantomWatchedAt(
      localWatchedAtMs = realEarlier2026Ms,
      nowMs = nowMs,
      quickMode = true,
      historyExhausted = false,
      oldestFetchedHistoryMs = quickModeFloorMs,
      showHasHistoryInWindow = false,
    )

    assertThat(shouldClear).isFalse()
  }

  @Test
  fun `shouldClearPhantomWatchedAt clears phantom date strictly inside quickMode window when show has real history`() {
    val fabricatedYesterdayMs = now.minusDays(1).toInstant().toEpochMilli()
    val quickModeFloorMs = now.minusDays(5).toInstant().toEpochMilli()

    val shouldClear = ScrobSyncRepository.shouldClearPhantomWatchedAt(
      localWatchedAtMs = fabricatedYesterdayMs,
      nowMs = nowMs,
      quickMode = true,
      historyExhausted = false,
      oldestFetchedHistoryMs = quickModeFloorMs,
      showHasHistoryInWindow = true,
    )

    assertThat(shouldClear).isTrue()
  }

  @Test
  fun `shouldClearPhantomWatchedAt preserves very recent local watch under 2 minutes`() {
    val justWatchedMs = now.minusSeconds(30).toInstant().toEpochMilli()
    val oldestHistoryMs = now.minusDays(90).toInstant().toEpochMilli()

    val shouldClear = ScrobSyncRepository.shouldClearPhantomWatchedAt(
      localWatchedAtMs = justWatchedMs,
      nowMs = nowMs,
      quickMode = false,
      historyExhausted = true,
      oldestFetchedHistoryMs = oldestHistoryMs,
      showHasHistoryInWindow = true,
    )

    assertThat(shouldClear).isFalse()
  }

  @Test
  fun `shouldClearPhantomWatchedAt never clears when history fetch returned no events`() {
    val olderWatchMs = now.minusDays(10).toInstant().toEpochMilli()

    val shouldClear = ScrobSyncRepository.shouldClearPhantomWatchedAt(
      localWatchedAtMs = olderWatchMs,
      nowMs = nowMs,
      quickMode = false,
      historyExhausted = true,
      oldestFetchedHistoryMs = null,
      showHasHistoryInWindow = false,
    )

    assertThat(shouldClear).isFalse()
  }

  @Test
  fun `parseIsoToMillisOrNull returns null for blank or invalid timestamps`() {
    assertThat(ScrobSyncRepository.parseIsoToMillisOrNull(null)).isNull()
    assertThat(ScrobSyncRepository.parseIsoToMillisOrNull("")).isNull()
    assertThat(ScrobSyncRepository.parseIsoToMillisOrNull("not-a-date")).isNull()
    assertThat(ScrobSyncRepository.parseIsoToMillisOrNull("2026-12-23T00:00:00Z")).isEqualTo(nowMs)
  }

  @Test
  fun `isSeasonCompletedAndEnded rejects specials and ongoing seasons with future episodes`() {
    val today = LocalDate.of(2026, 12, 23)
    val specials = SeasonDb(
      idTrakt = 1L,
      idShowTrakt = 10L,
      seasonNumber = 0,
      seasonTitle = "Specials",
      seasonOverview = "",
      seasonFirstAired = now.minusYears(2),
      episodesCount = 1,
      episodesAiredCount = 1,
      rating = null,
      isWatched = true,
    )
    assertThat(ScrobSyncRepository.isSeasonCompletedAndEnded(specials, emptyList(), today)).isFalse()

    val ongoingSeason = specials.copy(idTrakt = 2L, seasonNumber = 1, episodesCount = 2)
    val eps = listOf(
      episodeDb(id = 101L, number = 1, isWatched = true, firstAired = now.minusDays(7)),
      episodeDb(id = 102L, number = 2, isWatched = true, firstAired = now.plusDays(7)),
    )
    assertThat(ScrobSyncRepository.isSeasonCompletedAndEnded(ongoingSeason, eps, today)).isFalse()
  }

  @Test
  fun `isSeasonCompletedAndEnded accepts fully watched ended season`() {
    val today = LocalDate.of(2026, 12, 23)
    val season = SeasonDb(
      idTrakt = 3L,
      idShowTrakt = 10L,
      seasonNumber = 1,
      seasonTitle = "Season 1",
      seasonOverview = "",
      seasonFirstAired = now.minusDays(30),
      episodesCount = 2,
      episodesAiredCount = 2,
      rating = null,
      isWatched = true,
    )
    val eps = listOf(
      episodeDb(id = 201L, number = 1, isWatched = true, firstAired = now.minusDays(20)),
      episodeDb(id = 202L, number = 2, isWatched = true, firstAired = now.minusDays(10)),
    )
    assertThat(ScrobSyncRepository.isSeasonCompletedAndEnded(season, eps, today)).isTrue()
  }

  private fun episodeDb(
    id: Long,
    number: Int,
    isWatched: Boolean,
    firstAired: ZonedDateTime?,
  ) = EpisodeDb(
    idTrakt = id,
    idSeason = 2L,
    idShowTrakt = 10L,
    idShowTvdb = 0L,
    idShowImdb = "",
    idShowTmdb = 0L,
    seasonNumber = 1,
    episodeNumber = number,
    episodeNumberAbs = null,
    episodeOverview = "",
    title = "Ep $number",
    firstAired = firstAired,
    commentsCount = 0,
    rating = 0f,
    runtime = 30,
    votesCount = 0,
    isWatched = isWatched,
    lastExportedAt = null,
    lastWatchedAt = if (isWatched) now.minusDays(1) else null,
  )

  @Test
  fun `resolveVodNotificationKeyIfDue only notifies on exact VOD release day at or after notify time`() {
    val nowAt10am = ZonedDateTime.of(2026, 12, 23, 10, 0, 0, 0, ZoneOffset.UTC)
    val nowAt7am = ZonedDateTime.of(2026, 12, 23, 7, 0, 0, 0, ZoneOffset.UTC)
    val movie = Movie.EMPTY.copy(
      ids = Ids.EMPTY.copy(trakt = IdTrakt(10L), tmdb = IdTmdb(555L)),
      title = "Runner",
    )

    // Released on VOD 30 days ago (still in 180-day NEW_RELEASE window) -> must NOT notify
    val oldVodMeta = EnrichedMovieMetadata(
      tmdbId = 555L,
      title = "Runner",
      vodDate = "2026-11-23",
      stage = LifecycleStage.NEW_RELEASE,
    )
    assertThat(
      ScrobSyncRepository.resolveVodNotificationKeyIfDue(
        meta = oldVodMeta,
        movie = movie,
        nowLocal = nowAt10am,
        notifyHour = 9,
        notifyMinute = 0,
        notifyVodEnabled = true,
        episodesNotificationsEnabled = true,
        existingNotifiedKeys = emptySet(),
      ),
    ).isNull()

    // No VOD date (theatrical only) -> must NOT notify
    val noVodMeta = oldVodMeta.copy(vodDate = "", releaseDate = "2026-10-01", isStreamingFirst = false)
    assertThat(
      ScrobSyncRepository.resolveVodNotificationKeyIfDue(
        meta = noVodMeta,
        movie = movie,
        nowLocal = nowAt10am,
        notifyHour = 9,
        notifyMinute = 0,
        notifyVodEnabled = true,
        episodesNotificationsEnabled = true,
        existingNotifiedKeys = emptySet(),
      ),
    ).isNull()

    // VOD date is today, but before configured 9:00 notify hour -> wait for AnnouncementManager
    val todayVodMeta = oldVodMeta.copy(vodDate = "2026-12-23")
    assertThat(
      ScrobSyncRepository.resolveVodNotificationKeyIfDue(
        meta = todayVodMeta,
        movie = movie,
        nowLocal = nowAt7am,
        notifyHour = 9,
        notifyMinute = 0,
        notifyVodEnabled = true,
        episodesNotificationsEnabled = true,
        existingNotifiedKeys = emptySet(),
      ),
    ).isNull()

    // VOD date is today and at/after 9:00 -> notifies with date-independent dedup key
    val key = ScrobSyncRepository.resolveVodNotificationKeyIfDue(
      meta = todayVodMeta,
      movie = movie,
      nowLocal = nowAt10am,
      notifyHour = 9,
      notifyMinute = 0,
      notifyVodEnabled = true,
      episodesNotificationsEnabled = true,
      existingNotifiedKeys = emptySet(),
    )
    assertThat(key).isEqualTo("555:VOD_STREAMING")

    // Already notified (same key or legacy date-suffixed key from earlier VOD date) -> never notifies a second time
    assertThat(
      ScrobSyncRepository.resolveVodNotificationKeyIfDue(
        meta = todayVodMeta,
        movie = movie,
        nowLocal = nowAt10am,
        notifyHour = 9,
        notifyMinute = 0,
        notifyVodEnabled = true,
        episodesNotificationsEnabled = true,
        existingNotifiedKeys = setOf("555:VOD_STREAMING"),
      ),
    ).isNull()
    assertThat(
      ScrobSyncRepository.resolveVodNotificationKeyIfDue(
        meta = todayVodMeta,
        movie = movie,
        nowLocal = nowAt10am,
        notifyHour = 9,
        notifyMinute = 0,
        notifyVodEnabled = true,
        episodesNotificationsEnabled = true,
        existingNotifiedKeys = setOf("555:VOD_STREAMING:2026-11-15"),
      ),
    ).isNull()

    // VOD notifications disabled -> returns null
    assertThat(
      ScrobSyncRepository.resolveVodNotificationKeyIfDue(
        meta = todayVodMeta,
        movie = movie,
        nowLocal = nowAt10am,
        notifyHour = 9,
        notifyMinute = 0,
        notifyVodEnabled = false,
        episodesNotificationsEnabled = true,
        existingNotifiedKeys = emptySet(),
      ),
    ).isNull()
  }
}
