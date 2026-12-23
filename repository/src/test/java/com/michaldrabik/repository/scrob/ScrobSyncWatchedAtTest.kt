package com.michaldrabik.repository.scrob

import com.google.common.truth.Truth.assertThat
import org.junit.Test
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
}
