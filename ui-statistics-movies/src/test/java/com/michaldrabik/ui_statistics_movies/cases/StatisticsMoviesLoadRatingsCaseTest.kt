package com.michaldrabik.ui_statistics_movies.cases

import BaseMockTest
import com.google.common.truth.Truth.assertThat
import com.michaldrabik.repository.RatingsRepository
import com.michaldrabik.repository.images.MovieImagesProvider
import com.michaldrabik.repository.movies.MoviesRepository
import com.michaldrabik.ui_model.IdTrakt
import com.michaldrabik.ui_model.Ids
import com.michaldrabik.ui_model.Image
import com.michaldrabik.ui_model.ImageType
import com.michaldrabik.ui_model.Movie
import com.michaldrabik.ui_model.TraktRating
import com.michaldrabik.ui_statistics_movies.views.ratings.recycler.StatisticsMoviesRatingItem
import io.mockk.coEvery
import io.mockk.impl.annotations.MockK
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

@Suppress("EXPERIMENTAL_API_USAGE")
class StatisticsMoviesLoadRatingsCaseTest : BaseMockTest() {

  @MockK lateinit var moviesRepository: MoviesRepository
  @MockK lateinit var ratingsRepository: RatingsRepository
  @MockK lateinit var movieImagesProvider: MovieImagesProvider

  private lateinit var SUT: StatisticsMoviesLoadRatingsCase

  @Before
  override fun setUp() {
    super.setUp()

    SUT = StatisticsMoviesLoadRatingsCase(
      moviesRepository,
      ratingsRepository,
      movieImagesProvider,
    )
  }

  @Test
  fun `Should load sorted ratings properly`() =
    runTest {
      val now = ZonedDateTime.now(ZoneId.systemDefault())
      val t1 = now.withDayOfYear(1).toInstant().toEpochMilli()
      val t2 = t1 + 1_000L
      val t3 = t1 + 2_000L
      val lastYear = now.minusYears(1).toInstant().toEpochMilli()

      val ratings = listOf(
        TraktRating.EMPTY.copy(IdTrakt(1), ratedAt = now.minusDays(3)),
        TraktRating.EMPTY.copy(IdTrakt(2), ratedAt = now.minusDays(2)),
        TraktRating.EMPTY.copy(IdTrakt(3), ratedAt = now.minusDays(1)),
        TraktRating.EMPTY.copy(IdTrakt(6), ratedAt = now),
      )

      val movies = listOf(
        Movie.EMPTY.copy(ids = Ids.EMPTY.copy(trakt = IdTrakt(1)), createdAt = t1),
        Movie.EMPTY.copy(ids = Ids.EMPTY.copy(trakt = IdTrakt(2)), createdAt = t2),
        Movie.EMPTY.copy(ids = Ids.EMPTY.copy(trakt = IdTrakt(3)), createdAt = t3),
        Movie.EMPTY.copy(ids = Ids.EMPTY.copy(trakt = IdTrakt(4)), createdAt = t1),
        Movie.EMPTY.copy(ids = Ids.EMPTY.copy(trakt = IdTrakt(5)), createdAt = t2),
        Movie.EMPTY.copy(ids = Ids.EMPTY.copy(trakt = IdTrakt(6)), createdAt = lastYear),
      )

      val image = Image.createUnknown(ImageType.POSTER)

      coEvery { ratingsRepository.movies.loadMoviesRatings() } returns ratings
      coEvery { moviesRepository.myMovies.loadAll() } returns movies
      coEvery { movieImagesProvider.findCachedImage(any(), any()) } returns image

      val result = SUT.loadRatings()

      assertThat(result).hasSize(3)
      assertThat(result).containsExactly(
        StatisticsMoviesRatingItem(movies[2], image, false, ratings[2]),
        StatisticsMoviesRatingItem(movies[1], image, false, ratings[1]),
        StatisticsMoviesRatingItem(movies[0], image, false, ratings[0]),
      ).inOrder()
    }
}
