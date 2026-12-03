package com.michaldrabik.ui_statistics.cases

import BaseMockTest
import TestData
import com.google.common.truth.Truth.assertThat
import com.michaldrabik.data_local.LocalDataSource
import com.michaldrabik.repository.RatingsRepository
import com.michaldrabik.repository.images.ShowImagesProvider
import com.michaldrabik.repository.mappers.Mappers
import com.michaldrabik.repository.shows.ShowsRepository
import com.michaldrabik.ui_model.IdTrakt
import com.michaldrabik.ui_model.Ids
import com.michaldrabik.ui_model.Image
import com.michaldrabik.ui_model.ImageType
import com.michaldrabik.ui_model.Show
import com.michaldrabik.ui_model.TraktRating
import com.michaldrabik.ui_statistics.views.ratings.recycler.StatisticsRatingItem
import io.mockk.coEvery
import io.mockk.impl.annotations.MockK
import io.mockk.impl.annotations.RelaxedMockK
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

@Suppress("EXPERIMENTAL_API_USAGE")
class StatisticsLoadRatingsCaseTest : BaseMockTest() {

  @MockK lateinit var showsRepository: ShowsRepository
  @MockK lateinit var ratingsRepository: RatingsRepository
  @MockK lateinit var showImagesProvider: ShowImagesProvider
  @RelaxedMockK lateinit var localSource: LocalDataSource
  @RelaxedMockK lateinit var mappers: Mappers

  private lateinit var SUT: StatisticsLoadRatingsCase

  @Before
  override fun setUp() {
    super.setUp()

    SUT = StatisticsLoadRatingsCase(
      showsRepository,
      ratingsRepository,
      showImagesProvider,
      localSource,
      mappers,
    )
  }

  @Test
  fun `Should load recently watched shows strictly by watch date in year`() =
    runTest {
      val now = ZonedDateTime.now(ZoneId.systemDefault())
      val ratings = listOf(
        TraktRating.EMPTY.copy(IdTrakt(1), rating = 9, ratedAt = now),
        TraktRating.EMPTY.copy(IdTrakt(3), rating = 8, ratedAt = now),
        TraktRating.EMPTY.copy(IdTrakt(4), rating = 10, ratedAt = now), // rated now but NOT watched now
      )

      val shows = listOf(
        Show.EMPTY.copy(Ids.EMPTY.copy(trakt = IdTrakt(1))),
        Show.EMPTY.copy(Ids.EMPTY.copy(trakt = IdTrakt(2))), // watched recently without rating
        Show.EMPTY.copy(Ids.EMPTY.copy(trakt = IdTrakt(3))),
        Show.EMPTY.copy(Ids.EMPTY.copy(trakt = IdTrakt(4))),
      )

      val watchedEpisodes = listOf(
        TestData.createEpisode().copy(idShowTrakt = 1, isWatched = true, lastWatchedAt = now.minusDays(2)),
        TestData.createEpisode().copy(idShowTrakt = 2, isWatched = true, lastWatchedAt = now.minusDays(1)),
        TestData.createEpisode().copy(idShowTrakt = 3, isWatched = true, lastWatchedAt = now),
        TestData.createEpisode().copy(idShowTrakt = 4, isWatched = true, lastWatchedAt = now.minusYears(2)),
      )

      val image = Image.createUnknown(ImageType.POSTER)

      coEvery { ratingsRepository.shows.loadShowsRatings() } returns ratings
      coEvery { showsRepository.myShows.loadAll() } returns shows
      coEvery { showsRepository.hiddenShows.loadAll() } returns emptyList()
      coEvery { localSource.episodes.getAllWatchedForShows(any()) } returns watchedEpisodes
      coEvery { localSource.ratings.getAllByType("season") } returns emptyList()
      coEvery { showImagesProvider.findCachedImage(any(), any()) } returns image

      val result = SUT.loadRatings()

      assertThat(result.map { it.show.traktId }).containsExactly(3L, 2L, 1L).inOrder()
      assertThat(result[0].rating.rating).isEqualTo(8)
      assertThat(result[1].rating.rating).isEqualTo(0)
      assertThat(result[2].rating.rating).isEqualTo(9)
    }
}
