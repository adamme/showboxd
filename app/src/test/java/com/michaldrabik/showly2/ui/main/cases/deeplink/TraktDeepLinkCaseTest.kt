package com.michaldrabik.showly2.ui.main.cases.deeplink

import BaseMockTest
import com.google.common.truth.Truth.assertThat
import com.michaldrabik.data_local.sources.MoviesLocalDataSource
import com.michaldrabik.data_local.sources.ShowsLocalDataSource
import com.michaldrabik.data_remote.trakt.TraktRemoteDataSource
import com.michaldrabik.repository.mappers.Mappers
import com.michaldrabik.repository.movies.MovieDetailsRepository
import com.michaldrabik.repository.shows.ShowDetailsRepository
import com.michaldrabik.showly2.utilities.deeplink.DeepLinkResolver
import com.michaldrabik.ui_model.IdSlug
import com.michaldrabik.ui_model.IdTrakt
import com.michaldrabik.ui_model.Ids
import com.michaldrabik.ui_model.Movie
import com.michaldrabik.ui_model.Show
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.impl.annotations.MockK
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test

class TraktDeepLinkCaseTest : BaseMockTest() {

  @MockK lateinit var traktRemoteSource: TraktRemoteDataSource
  @MockK lateinit var showsLocalSource: ShowsLocalDataSource
  @MockK lateinit var moviesLocalSource: MoviesLocalDataSource
  @MockK lateinit var showDetailsRepository: ShowDetailsRepository
  @MockK lateinit var movieDetailsRepository: MovieDetailsRepository
  @MockK lateinit var mappers: Mappers

  private lateinit var SUT: TraktDeepLinkCase

  @Before
  override fun setUp() {
    super.setUp()
    SUT = TraktDeepLinkCase(
      traktRemoteSource = traktRemoteSource,
      showsLocalSource = showsLocalSource,
      moviesLocalSource = moviesLocalSource,
      showDetailsRepository = showDetailsRepository,
      movieDetailsRepository = movieDetailsRepository,
      mappers = mappers,
    )
  }

  @Test
  fun `findById returns cached show without calling Trakt remote`() =
    runTest {
      val localShow = Show.EMPTY.copy(ids = Ids.EMPTY.copy(trakt = IdTrakt(1L), slug = IdSlug("kim-possible")))
      coEvery { showDetailsRepository.find(IdSlug("kim-possible")) } returns localShow

      val result = SUT.findById(IdSlug("kim-possible"), DeepLinkResolver.TRAKT_TYPE_TV)

      assertThat(result.show).isEqualTo(localShow)
      coVerify(exactly = 0) { traktRemoteSource.fetchShow(any<String>()) }
    }

  @Test
  fun `findById returns cached movie without calling Trakt remote`() =
    runTest {
      val localMovie = Movie.EMPTY.copy(ids = Ids.EMPTY.copy(trakt = IdTrakt(2L), slug = IdSlug("inception-2010")))
      coEvery { movieDetailsRepository.find(IdSlug("inception-2010")) } returns localMovie

      val result = SUT.findById(IdSlug("inception-2010"), DeepLinkResolver.TRAKT_TYPE_MOVIE)

      assertThat(result.movie).isEqualTo(localMovie)
      coVerify(exactly = 0) { traktRemoteSource.fetchMovie(any<String>()) }
    }
}
