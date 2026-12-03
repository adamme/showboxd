package com.michaldrabik.ui_statistics.cases

import BaseMockTest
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
  fun `Should load sorted ratings properly`() =
    runTest {
      val yr = ZonedDateTime.now(ZoneId.systemDefault()).year
      val ratings = listOf(
        TraktRating.EMPTY.copy(IdTrakt(1), ratedAt = ZonedDateTime.of(yr, 1, 1, 1, 1, 1, 1, ZoneId.systemDefault())),
        TraktRating.EMPTY.copy(IdTrakt(2), ratedAt = ZonedDateTime.of(yr, 2, 1, 1, 1, 1, 1, ZoneId.systemDefault())),
        TraktRating.EMPTY.copy(IdTrakt(3), ratedAt = ZonedDateTime.of(yr, 3, 1, 1, 1, 1, 1, ZoneId.systemDefault())),
      )

      val shows = listOf(
        Show.EMPTY.copy(Ids.EMPTY.copy(trakt = IdTrakt(1))),
        Show.EMPTY.copy(Ids.EMPTY.copy(trakt = IdTrakt(2))),
        Show.EMPTY.copy(Ids.EMPTY.copy(trakt = IdTrakt(3))),
        Show.EMPTY.copy(Ids.EMPTY.copy(trakt = IdTrakt(4))),
        Show.EMPTY.copy(Ids.EMPTY.copy(trakt = IdTrakt(5))),
      )

      val image = Image.createUnknown(ImageType.POSTER)

      coEvery { ratingsRepository.shows.loadShowsRatings() } returns ratings
      coEvery { showsRepository.myShows.loadAll() } returns shows
      coEvery { showsRepository.hiddenShows.loadAll() } returns emptyList()
      coEvery { localSource.episodes.getAllWatchedForShows(any()) } returns emptyList()
      coEvery { localSource.ratings.getAllByType("season") } returns emptyList()
      coEvery { showImagesProvider.findCachedImage(any(), any()) } returns image

      val result = SUT.loadRatings()

      assertThat(result).hasSize(3)
      assertThat(result).containsExactly(
        StatisticsRatingItem(shows[2], image, false, ratings[2]),
        StatisticsRatingItem(shows[1], image, false, ratings[1]),
        StatisticsRatingItem(shows[0], image, false, ratings[0]),
      ).inOrder()
    }
}
