package com.michaldrabik.ui_statistics

import BaseMockTest
import TestData
import androidx.lifecycle.viewModelScope
import com.google.common.truth.Truth.assertThat
import com.michaldrabik.data_local.LocalDataSource
import com.michaldrabik.repository.TranslationsRepository
import com.michaldrabik.repository.images.ShowImagesProvider
import com.michaldrabik.repository.mappers.Mappers
import com.michaldrabik.repository.movies.MoviesRepository
import com.michaldrabik.repository.shows.ShowsRepository
import com.michaldrabik.ui_base.utilities.events.MessageEvent
import com.michaldrabik.ui_model.Genre
import com.michaldrabik.ui_model.IdTrakt
import com.michaldrabik.ui_model.Ids
import com.michaldrabik.ui_model.Image
import com.michaldrabik.ui_model.ImageFamily
import com.michaldrabik.ui_model.ImageSource
import com.michaldrabik.ui_model.ImageType
import com.michaldrabik.ui_model.Movie
import com.michaldrabik.ui_model.Show
import com.michaldrabik.ui_model.TraktRating
import com.michaldrabik.ui_statistics.cases.StatisticsLoadRatingsCase
import com.michaldrabik.ui_statistics.views.ratings.recycler.StatisticsRatingItem
import io.mockk.coEvery
import io.mockk.impl.annotations.MockK
import io.mockk.impl.annotations.RelaxedMockK
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

@OptIn(ExperimentalCoroutinesApi::class)
@Suppress("EXPERIMENTAL_API_USAGE")
class StatisticsViewModelTest : BaseMockTest() {

  @MockK lateinit var ratingsCase: StatisticsLoadRatingsCase
  @MockK lateinit var showsRepository: ShowsRepository
  @MockK lateinit var moviesRepository: MoviesRepository
  @MockK lateinit var translationsRepository: TranslationsRepository
  @MockK lateinit var imagesProvider: ShowImagesProvider
  @RelaxedMockK lateinit var database: LocalDataSource
  @RelaxedMockK lateinit var mappers: Mappers

  private lateinit var SUT: StatisticsViewModel

  private val stateResult = mutableListOf<StatisticsUiState>()
  private val messagesResult = mutableListOf<MessageEvent>()

  @Before
  override fun setUp() {
    super.setUp()

    coEvery { translationsRepository.getLanguage() } returns "en"
    coEvery { moviesRepository.myMovies.loadAll() } returns emptyList()
    coEvery { ratingsCase.loadRecentlyWatchedShows(any(), any()) } returns emptyList()
    coEvery { database.episodes.getAllByShowsIds(any()) } returns emptyList()
    coEvery { imagesProvider.findCachedImage(any(), any()) } returns Image.createAvailable(
      Ids.EMPTY,
      ImageType.POSTER,
      ImageFamily.SHOW,
      "",
      ImageSource.TMDB,
    )

    SUT = StatisticsViewModel(
      ratingsCase,
      showsRepository,
      moviesRepository,
      translationsRepository,
      imagesProvider,
      database,
      mappers,
    )
  }

  @After
  fun tearDown() {
    stateResult.clear()
    messagesResult.clear()
    SUT.viewModelScope.cancel()
  }

  @Test
  internal fun `Should load ratings`() =
    runTest {
      val movieItem = StatisticsRatingItem(Show.EMPTY, Image.createUnknown(ImageType.POSTER), false, TraktRating.EMPTY)
      coEvery { ratingsCase.loadRatings() } returns listOf(movieItem)

      val job = launch(UnconfinedTestDispatcher()) { SUT.uiState.toList(stateResult) }

      SUT.loadRatings()

      assertThat(stateResult.last().ratings?.size).isEqualTo(1)
      assertThat(stateResult.last().ratings).contains(movieItem)

      job.cancel()
    }

  @Test
  internal fun `Should load empty ratings in case of error`() =
    runTest {
      coEvery { ratingsCase.loadRatings() } throws Throwable("Test error")

      val job = launch(UnconfinedTestDispatcher()) { SUT.uiState.toList(stateResult) }

      SUT.loadRatings()

      assertThat(stateResult.last().ratings).isEmpty()

      job.cancel()
    }

  @Test
  internal fun `Should compute Total Movies Shows subpages year selector and YoY hours`() =
    runTest {
      val zone = ZoneId.systemDefault()
      val thisYear = ZonedDateTime.now(zone)
      val lastYear = thisYear.minusYears(1)

      val shows = listOf(
        Show.EMPTY.copy(ids = Ids.EMPTY.copy(trakt = IdTrakt(1)), runtime = 30, genres = listOf("drama")),
        Show.EMPTY.copy(ids = Ids.EMPTY.copy(trakt = IdTrakt(2)), runtime = 30, genres = listOf("comedy")),
      )
      coEvery { showsRepository.myShows.loadAll() } returns shows
      coEvery { showsRepository.watchlistShows.loadAll() } returns emptyList()
      coEvery { showsRepository.hiddenShows.loadAll() } returns emptyList()

      coEvery { database.episodes.getAllByShowsIds(any()) } returns listOf(
        TestData.createEpisode().copy(idShowTrakt = 1, seasonNumber = 1, episodeNumber = 1, runtime = 0, isWatched = true, lastWatchedAt = thisYear),
        TestData.createEpisode().copy(idShowTrakt = 1, seasonNumber = 1, episodeNumber = 2, runtime = 60, isWatched = true, lastWatchedAt = thisYear),
        TestData.createEpisode().copy(idShowTrakt = 2, seasonNumber = 1, episodeNumber = 1, runtime = 120, isWatched = true, lastWatchedAt = lastYear),
      )

      val thisYearMs = thisYear.toInstant().toEpochMilli()
      val lastYearMs = lastYear.toInstant().toEpochMilli()
      coEvery { moviesRepository.myMovies.loadAll() } returns listOf(
        Movie.EMPTY.copy(
          ids = Ids.EMPTY.copy(trakt = IdTrakt(10)),
          runtime = 120,
          genres = listOf("action", "drama"),
          createdAt = thisYearMs,
          updatedAt = thisYearMs,
        ),
        Movie.EMPTY.copy(
          ids = Ids.EMPTY.copy(trakt = IdTrakt(11)),
          runtime = 60,
          genres = listOf("action"),
          createdAt = lastYearMs,
          updatedAt = lastYearMs,
        ),
      )

      val job = launch(UnconfinedTestDispatcher()) { SUT.uiState.toList(stateResult) }

      SUT.loadData(limit = 0, initialDelay = 0)

      val totalThisYear = stateResult.last()
      assertThat(totalThisYear.selectedTab).isEqualTo(StatisticsTab.TOTAL)
      assertThat(totalThisYear.selectedYear).isEqualTo(thisYear.year)
      assertThat(totalThisYear.availableYears).containsExactly(thisYear.year, lastYear.year).inOrder()
      // Show 1 ep1 falls back to show.runtime (30m) + ep2 (60m) = 90m, plus 120m movie = 210m
      assertThat(totalThisYear.totalTimeSpentMinutes).isEqualTo(210)
      assertThat(totalThisYear.totalWatchedMovies).isEqualTo(1)
      assertThat(totalThisYear.totalWatchedEpisodes).isEqualTo(2)
      assertThat(totalThisYear.totalCompletedSeasons).isEqualTo(1)
      assertThat(totalThisYear.totalCompletedSeries).isEqualTo(1)
      assertThat(totalThisYear.yoyDeltaMinutes).isEqualTo(30)
      assertThat(totalThisYear.yoyComparisonText).isEqualTo("${lastYear.year}: 3 hours (~0 days) · 30 min more")
      assertThat(totalThisYear.topGenres).containsAtLeast(Genre.DRAMA, Genre.ACTION)

      SUT.selectTab(StatisticsTab.MOVIES)
      val moviesOnly = stateResult.last()
      assertThat(moviesOnly.totalTimeSpentMinutes).isEqualTo(120)
      assertThat(moviesOnly.yoyDeltaMinutes).isEqualTo(60)
      assertThat(moviesOnly.yoyComparisonText).isEqualTo("${lastYear.year}: 1 hour (~0 days) · 1 hour more")

      SUT.selectTab(StatisticsTab.SHOWS)
      val showsOnly = stateResult.last()
      assertThat(showsOnly.totalTimeSpentMinutes).isEqualTo(90)
      assertThat(showsOnly.yoyDeltaMinutes).isEqualTo(-30)
      assertThat(showsOnly.yoyComparisonText).isEqualTo("${lastYear.year}: 2 hours (~0 days) · 30 min less")

      SUT.selectYear(lastYear.year)
      SUT.selectTab(StatisticsTab.TOTAL)
      val totalLastYear = stateResult.last()
      assertThat(totalLastYear.selectedYear).isEqualTo(lastYear.year)
      assertThat(totalLastYear.totalTimeSpentMinutes).isEqualTo(180)

      SUT.selectYear(null)
      val allTime = stateResult.last()
      assertThat(allTime.selectedYear).isNull()
      assertThat(allTime.totalTimeSpentMinutes).isEqualTo(390)
      assertThat(allTime.totalCompletedSeasons).isEqualTo(2)
      assertThat(allTime.totalCompletedSeries).isEqualTo(2)
      assertThat(allTime.yoyComparisonText).isNull()

      job.cancel()
    }

  @Test
  internal fun `Should compute ratingsBreakdown buckets and prefer season ratings over show rating`() =
    runTest {
      val zone = ZoneId.systemDefault()
      val thisYear = ZonedDateTime.now(zone)
      val thisYearMs = thisYear.toInstant().toEpochMilli()

      val showWithSeasonRating = Show.EMPTY.copy(
        ids = Ids.EMPTY.copy(trakt = IdTrakt(100)),
        runtime = 45,
        genres = listOf("drama"),
      )
      val showFallbackRating = Show.EMPTY.copy(
        ids = Ids.EMPTY.copy(trakt = IdTrakt(101)),
        runtime = 30,
        genres = listOf("comedy"),
      )
      coEvery { showsRepository.myShows.loadAll() } returns listOf(showWithSeasonRating, showFallbackRating)
      coEvery { showsRepository.watchlistShows.loadAll() } returns emptyList()
      coEvery { showsRepository.hiddenShows.loadAll() } returns emptyList()
      coEvery { database.episodes.getAllByShowsIds(any()) } returns listOf(
        TestData.createEpisode().copy(
          idShowTrakt = 100,
          idSeason = 1001,
          seasonNumber = 1,
          episodeNumber = 1,
          isWatched = true,
          lastWatchedAt = thisYear,
        ),
        TestData.createEpisode().copy(
          idShowTrakt = 101,
          idSeason = 1011,
          seasonNumber = 1,
          episodeNumber = 1,
          isWatched = true,
          lastWatchedAt = thisYear,
        ),
      )
      coEvery { moviesRepository.myMovies.loadAll() } returns listOf(
        Movie.EMPTY.copy(
          ids = Ids.EMPTY.copy(trakt = IdTrakt(200)),
          runtime = 110,
          createdAt = thisYearMs,
          updatedAt = thisYearMs,
        ),
      )
      fun ratingRow(
        id: Long,
        type: String,
        value: Int,
      ) = com.michaldrabik.data_local.database.model.Rating(
          idTrakt = id,
          type = type,
          rating = value,
          seasonNumber = null,
          episodeNumber = null,
          ratedAt = thisYear,
          createdAt = thisYear,
          updatedAt = thisYear,
        )
      coEvery { database.ratings.getAllByType("movie") } returns listOf(ratingRow(200L, "movie", 8))
      coEvery { database.ratings.getAllByType("season") } returns listOf(ratingRow(1001L, "season", 10))
      coEvery { database.ratings.getAllByType("show") } returns listOf(
        ratingRow(100L, "show", 2),
        ratingRow(101L, "show", 6),
      )

      val job = launch(UnconfinedTestDispatcher()) { SUT.uiState.toList(stateResult) }
      SUT.loadData(limit = 0, initialDelay = 0)

      val total = stateResult.last().ratingBreakdown!!
      // Movie: 8 (4.0★), Show 100 uses season rating 10 (5.0★) ignoring show rating 2, Show 101 uses 6 (3.0★)
      assertThat(total.totalRated).isEqualTo(3)
      assertThat(total.countsByRating).containsExactly(6, 1, 8, 1, 10, 1)
      assertThat(total.averageStars).isWithin(0.01f).of(4.0f)

      SUT.selectTab(StatisticsTab.MOVIES)
      val moviesOnly = stateResult.last().ratingBreakdown!!
      assertThat(moviesOnly.totalRated).isEqualTo(1)
      assertThat(moviesOnly.countsByRating).containsExactly(8, 1)
      assertThat(moviesOnly.averageStars).isWithin(0.01f).of(4.0f)

      SUT.selectTab(StatisticsTab.SHOWS)
      val showsOnly = stateResult.last().ratingBreakdown!!
      assertThat(showsOnly.totalRated).isEqualTo(2)
      assertThat(showsOnly.countsByRating).containsExactly(6, 1, 10, 1)
      assertThat(showsOnly.averageStars).isWithin(0.01f).of(4.0f)

      job.cancel()
    }
}
