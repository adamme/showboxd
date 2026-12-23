package com.michaldrabik.repository

import com.google.common.truth.Truth.assertThat
import com.michaldrabik.common.extensions.toMillis
import com.michaldrabik.data_local.database.model.Episode as EpisodeDb
import com.michaldrabik.data_local.database.model.Season as SeasonDb
import com.michaldrabik.data_local.sources.EpisodesLocalDataSource
import com.michaldrabik.data_local.sources.EpisodesSyncLogLocalDataSource
import com.michaldrabik.data_local.sources.SeasonsLocalDataSource
import com.michaldrabik.repository.common.BaseMockTest
import com.michaldrabik.repository.scrob.ScrobSyncRepository
import com.michaldrabik.repository.shows.ShowsRepository
import com.michaldrabik.ui_model.Episode
import com.michaldrabik.ui_model.EpisodeBundle
import com.michaldrabik.ui_model.IdTrakt
import com.michaldrabik.ui_model.Ids
import com.michaldrabik.ui_model.Season
import com.michaldrabik.ui_model.SeasonBundle
import com.michaldrabik.ui_model.Show
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.impl.annotations.MockK
import io.mockk.just
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import java.time.ZoneOffset
import java.time.ZonedDateTime

class EpisodesManagerTest : BaseMockTest() {

  @MockK lateinit var showsRepository: ShowsRepository
  @MockK lateinit var episodesLocalSource: EpisodesLocalDataSource
  @MockK lateinit var seasonsLocalSource: SeasonsLocalDataSource
  @MockK lateinit var syncLogLocalSource: EpisodesSyncLogLocalDataSource
  @MockK lateinit var scrobSyncRepository: ScrobSyncRepository

  private lateinit var SUT: EpisodesManager

  private val show = Show.EMPTY.copy(ids = Ids.EMPTY.copy(trakt = IdTrakt(10L)))
  private val season1 = Season.EMPTY.copy(
    ids = Ids.EMPTY.copy(trakt = IdTrakt(100L)),
    number = 1,
    episodeCount = 2,
  )
  private val t1 = ZonedDateTime.of(2026, 5, 1, 12, 0, 0, 0, ZoneOffset.UTC)
  private val t2 = ZonedDateTime.of(2026, 6, 1, 12, 0, 0, 0, ZoneOffset.UTC)

  @Before
  override fun setUp() {
    super.setUp()
    every { cloud.scrobConfig.isScrobConfigured } returns false
    every { scrobSyncRepository.onLocalWatchChanged() } just Runs
    every { scrobSyncRepository.clearSeasonRatePrompt(any(), any()) } just Runs
    SUT = EpisodesManager(
      showsRepository = showsRepository,
      episodesLocalSource = episodesLocalSource,
      seasonsLocalSource = seasonsLocalSource,
      syncLogLocalSource = syncLogLocalSource,
      remoteSource = cloud,
      transactions = transactions,
      mappers = mappers,
      scrobSyncRepository = scrobSyncRepository,
    )
  }

  @Test
  fun `setEpisodeUnwatched recalculates show lastWatchedAt from remaining watched episodes`() =
    runTest {
      val ep1Db = episodeDb(1001L, 100L, 1, 1, isWatched = true, lastWatchedAt = t1)
      val ep2 = Episode.EMPTY.copy(
        ids = Ids.EMPTY.copy(trakt = IdTrakt(1002L)),
        season = 1,
        number = 2,
        lastWatchedAt = t2,
      )
      val ep2UnwatchedDb = episodeDb(1002L, 100L, 1, 2, isWatched = false, lastWatchedAt = null)

      coEvery { seasonsLocalSource.getById(100L) } returns null
      coEvery { showsRepository.myShows.load(IdTrakt(10L)) } returns show
      coEvery { episodesLocalSource.upsert(any()) } just Runs
      coEvery { episodesLocalSource.getAllForSeason(100L) } returns listOf(ep1Db, ep2UnwatchedDb)
      coEvery { seasonsLocalSource.upsert(any()) } just Runs
      coEvery { episodesLocalSource.getAllByShowId(10L) } returns listOf(ep1Db, ep2UnwatchedDb)
      coEvery { showsRepository.myShows.updateWatchedAt(10L, any()) } just Runs

      SUT.setEpisodeUnwatched(EpisodeBundle(ep2, season1, show))

      coVerify { showsRepository.myShows.updateWatchedAt(10L, t1.toMillis()) }
    }

  @Test
  fun `setSeasonUnwatched resets show lastWatchedAt to 0 when no watched episodes remain`() =
    runTest {
      val ep1Db = episodeDb(1001L, 100L, 1, 1, isWatched = true, lastWatchedAt = t1)
      val ep1UnwatchedDb = ep1Db.copy(isWatched = false, lastWatchedAt = null)

      coEvery { episodesLocalSource.getAllForSeason(100L) } returns listOf(ep1Db)
      coEvery { showsRepository.myShows.load(IdTrakt(10L)) } returns show
      coEvery { episodesLocalSource.upsert(any()) } just Runs
      coEvery { seasonsLocalSource.update(any()) } just Runs
      coEvery { episodesLocalSource.getAllByShowId(10L) } returns listOf(ep1UnwatchedDb)
      coEvery { showsRepository.myShows.updateWatchedAt(10L, any()) } just Runs

      SUT.setSeasonUnwatched(SeasonBundle(season1, show))

      coVerify { showsRepository.myShows.updateWatchedAt(10L, 0L) }
    }

  @Test
  fun `invalidateSeasons does not mark empty remote season as watched`() =
    runTest {
      val emptyRemoteSeason = Season.EMPTY.copy(
        ids = Ids.EMPTY.copy(trakt = IdTrakt(200L)),
        number = 2,
        episodes = emptyList(),
      )
      val upsertedSeasons = slot<List<SeasonDb>>()

      coEvery { seasonsLocalSource.getAllByShowId(10L) } returns emptyList()
      coEvery { episodesLocalSource.getAllByShowId(10L) } returns emptyList()
      coEvery { episodesLocalSource.deleteAllForShow(10L) } just Runs
      coEvery { seasonsLocalSource.deleteAllForShow(10L) } just Runs
      coEvery { seasonsLocalSource.upsert(capture(upsertedSeasons)) } just Runs
      coEvery { episodesLocalSource.upsertChunked(any()) } just Runs
      coEvery { syncLogLocalSource.upsert(any()) } just Runs

      SUT.invalidateSeasons(show, listOf(emptyRemoteSeason))

      assertThat(upsertedSeasons.captured).hasSize(1)
      assertThat(upsertedSeasons.captured.first().isWatched).isFalse()
    }

  private fun episodeDb(
    id: Long,
    seasonId: Long,
    seasonNumber: Int,
    episodeNumber: Int,
    isWatched: Boolean,
    lastWatchedAt: ZonedDateTime?,
  ) = EpisodeDb(
    idTrakt = id,
    idSeason = seasonId,
    idShowTrakt = 10L,
    idShowTvdb = 0L,
    idShowImdb = "",
    idShowTmdb = 0L,
    seasonNumber = seasonNumber,
    episodeNumber = episodeNumber,
    episodeNumberAbs = null,
    episodeOverview = "",
    title = "Ep $episodeNumber",
    firstAired = t1.minusDays(10),
    commentsCount = 0,
    rating = 0f,
    runtime = 30,
    votesCount = 0,
    isWatched = isWatched,
    lastExportedAt = null,
    lastWatchedAt = lastWatchedAt,
  )
}
