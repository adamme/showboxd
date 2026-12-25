package com.michaldrabik.repository

import com.google.common.truth.Truth.assertThat
import com.michaldrabik.common.extensions.nowUtcMillis
import com.michaldrabik.data_local.database.model.MovieRatings
import com.michaldrabik.data_local.database.model.ShowRatings
import com.michaldrabik.data_local.sources.MovieRatingsLocalDataSource
import com.michaldrabik.data_local.sources.ShowRatingsLocalDataSource
import com.michaldrabik.data_remote.scrob.MovieMetadataEnricher
import com.michaldrabik.data_remote.scrob.ScrobConfigProvider
import com.michaldrabik.repository.common.BaseMockTest
import com.michaldrabik.repository.movies.ratings.MoviesExternalRatingsRepository
import com.michaldrabik.repository.shows.ratings.ShowsExternalRatingsRepository
import com.michaldrabik.ui_model.IdImdb
import com.michaldrabik.ui_model.IdTmdb
import com.michaldrabik.ui_model.IdTrakt
import com.michaldrabik.ui_model.Ids
import com.michaldrabik.ui_model.Movie
import com.michaldrabik.ui_model.Show
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test

class RatingsExternalUrlResolutionTest : BaseMockTest() {

  private lateinit var enricher: MovieMetadataEnricher
  private lateinit var scrobConfig: ScrobConfigProvider
  private lateinit var movieRatingsDao: MovieRatingsLocalDataSource
  private lateinit var showRatingsDao: ShowRatingsLocalDataSource
  private lateinit var moviesRepo: MoviesExternalRatingsRepository
  private lateinit var showsRepo: ShowsExternalRatingsRepository

  @Before
  override fun setUp() {
    super.setUp()
    enricher = mockk(relaxed = true)
    scrobConfig = mockk(relaxed = true)
    movieRatingsDao = mockk(relaxed = true)
    showRatingsDao = mockk(relaxed = true)
    every { cloud.enricher } returns enricher
    every { cloud.scrobConfig } returns scrobConfig
    every { database.movieRatings } returns movieRatingsDao
    every { database.showRatings } returns showRatingsDao
    every { scrobConfig.getMetadataCacheMap() } returns mutableMapOf()
    every { enricher.cacheKeyFor(any(), any(), any(), any()) } returns "tmdb:100"
    moviesRepo = MoviesExternalRatingsRepository(cloud, database, mappers)
    showsRepo = ShowsExternalRatingsRepository(cloud, database, mappers)
  }

  @Test
  fun `movies loadRatings resolves missing rottenTomatoesUrl even when DB row is fresh`() =
    runTest {
      val now = nowUtcMillis()
      val movie = Movie.EMPTY.copy(
        ids = Ids.EMPTY.copy(trakt = IdTrakt(-100L), tmdb = IdTmdb(100L), imdb = IdImdb("tt0100000")),
        title = "Test Movie",
        year = 2025,
        rating = 7.5f,
      )
      coEvery { movieRatingsDao.getById(-100L) } returns MovieRatings(
        idTrakt = -100L,
        trakt = "7.5",
        imdb = "7.8",
        metascore = "80",
        rottenTomatoes = "91%",
        rottenTomatoesUrl = null,
        createdAt = now,
        updatedAt = now,
      )
      coEvery {
        enricher.fetchExternalScores(
          isSeries = false,
          tmdbId = 100L,
          imdbId = "tt0100000",
          title = "Test Movie",
          year = 2025,
          existingTmdbRating = 7.5f,
        )
      } returns MovieMetadataEnricher.ExternalScoresResult(
        rottenTomatoesUrl = "https://www.rottentomatoes.com/m/test_movie",
      )
      coEvery { movieRatingsDao.upsert(any()) } returns Unit

      val ratings = moviesRepo.loadRatings(movie)

      assertThat(ratings.rottenTomatoes?.value).isEqualTo("91%")
      assertThat(ratings.rottenTomatoesUrl).isEqualTo("https://www.rottentomatoes.com/m/test_movie")
      coVerify(exactly = 1) {
        enricher.fetchExternalScores(
          isSeries = false,
          tmdbId = 100L,
          imdbId = "tt0100000",
          title = "Test Movie",
          year = 2025,
          existingTmdbRating = 7.5f,
        )
      }
      coVerify(exactly = 1) {
        movieRatingsDao.upsert(
          match { it.idTrakt == -100L && it.rottenTomatoesUrl == "https://www.rottentomatoes.com/m/test_movie" },
        )
      }
    }

  @Test
  fun `movies loadRatings normalizes relative RT URL and short-circuits complete fresh cache`() =
    runTest {
      val now = nowUtcMillis()
      val movie = Movie.EMPTY.copy(
        ids = Ids.EMPTY.copy(trakt = IdTrakt(-101L), tmdb = IdTmdb(101L)),
        title = "Cached Movie",
        year = 2024,
        rating = 8.0f,
      )
      coEvery { movieRatingsDao.getById(-101L) } returns MovieRatings(
        idTrakt = -101L,
        trakt = "8.0",
        imdb = "8.1",
        metascore = "85",
        rottenTomatoes = "94%",
        rottenTomatoesUrl = "/m/cached_movie",
        createdAt = now,
        updatedAt = now,
      )

      val ratings = moviesRepo.loadRatings(movie)

      assertThat(ratings.rottenTomatoesUrl).isEqualTo("https://www.rottentomatoes.com/m/cached_movie")
      coVerify(exactly = 0) {
        enricher.fetchExternalScores(any(), any(), any(), any(), any(), any())
      }
    }

  @Test
  fun `shows loadRatings resolves missing rottenTomatoesUrl even when DB row is fresh`() =
    runTest {
      val now = nowUtcMillis()
      val show = Show.EMPTY.copy(
        ids = Ids.EMPTY.copy(trakt = IdTrakt(-200L), tmdb = IdTmdb(200L), imdb = IdImdb("tt0200000")),
        title = "Test Show",
        year = 2024,
        rating = 8.4f,
      )
      coEvery { showRatingsDao.getById(-200L) } returns ShowRatings(
        idTrakt = -200L,
        trakt = "8.4",
        imdb = "8.6",
        metascore = "88",
        rottenTomatoes = "96%",
        rottenTomatoesUrl = "",
        createdAt = now,
        updatedAt = now,
      )
      coEvery {
        enricher.fetchExternalScores(
          isSeries = true,
          tmdbId = 200L,
          imdbId = "tt0200000",
          title = "Test Show",
          year = 2024,
          existingTmdbRating = 8.4f,
        )
      } returns MovieMetadataEnricher.ExternalScoresResult(
        rottenTomatoesUrl = "https://www.rottentomatoes.com/tv/test_show",
      )
      coEvery { showRatingsDao.upsert(any()) } returns Unit

      val ratings = showsRepo.loadRatings(show)

      assertThat(ratings.rottenTomatoes?.value).isEqualTo("96%")
      assertThat(ratings.rottenTomatoesUrl).isEqualTo("https://www.rottentomatoes.com/tv/test_show")
      coVerify(exactly = 1) {
        showRatingsDao.upsert(
          match { it.idTrakt == -200L && it.rottenTomatoesUrl == "https://www.rottentomatoes.com/tv/test_show" },
        )
      }
    }
}
