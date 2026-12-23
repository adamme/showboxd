package com.michaldrabik.ui_base.common.sheets.ratings

import androidx.lifecycle.viewModelScope
import com.google.common.truth.Truth.assertThat
import com.michaldrabik.common_test.MainDispatcherRule
import com.michaldrabik.data_local.LocalDataSource
import com.michaldrabik.repository.mappers.Mappers
import com.michaldrabik.repository.scrob.ScrobSyncRepository
import com.michaldrabik.ui_base.common.sheets.ratings.RatingsBottomSheet.Options.Type
import com.michaldrabik.ui_base.common.sheets.ratings.cases.RatingsEpisodeCase
import com.michaldrabik.ui_base.common.sheets.ratings.cases.RatingsMovieCase
import com.michaldrabik.ui_base.common.sheets.ratings.cases.RatingsSeasonCase
import com.michaldrabik.ui_base.common.sheets.ratings.cases.RatingsShowCase
import com.michaldrabik.ui_model.IdTrakt
import com.michaldrabik.ui_model.TraktRating
import io.mockk.MockKAnnotations
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.impl.annotations.MockK
import io.mockk.just
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RatingsSheetViewModelTest {

  @get:Rule
  val mainDispatcherRule = MainDispatcherRule()

  @MockK lateinit var showRatingsCase: RatingsShowCase
  @MockK lateinit var movieRatingsCase: RatingsMovieCase
  @MockK lateinit var episodeRatingsCase: RatingsEpisodeCase
  @MockK lateinit var seasonRatingsCase: RatingsSeasonCase
  @MockK lateinit var localSource: LocalDataSource
  @MockK lateinit var mappers: Mappers
  @MockK lateinit var scrobSyncRepository: ScrobSyncRepository

  private lateinit var SUT: RatingsSheetViewModel
  private val stateResult = mutableListOf<RatingsUiState>()

  @Before
  fun setUp() {
    MockKAnnotations.init(this)
    SUT = RatingsSheetViewModel(
      showRatingsCase = showRatingsCase,
      movieRatingsCase = movieRatingsCase,
      episodeRatingsCase = episodeRatingsCase,
      seasonRatingsCase = seasonRatingsCase,
      localSource = localSource,
      mappers = mappers,
      scrobSyncRepository = scrobSyncRepository,
    )
  }

  @After
  fun tearDown() {
    stateResult.clear()
    SUT.viewModelScope.cancel()
  }

  @Test
  fun `episode rating does not resolve show tmdbId or unheart a show on remove`() =
    runTest {
      coEvery { episodeRatingsCase.loadRating(IdTrakt(99L)) } returns TraktRating.EMPTY
      coEvery { episodeRatingsCase.deleteRating(IdTrakt(99L)) } just Runs

      val job = launch(UnconfinedTestDispatcher()) { SUT.uiState.toList(stateResult) }

      SUT.loadRating(IdTrakt(99L), Type.EPISODE)
      SUT.removeRating(IdTrakt(99L), Type.EPISODE)

      coVerify(exactly = 0) { localSource.shows.getById(any<Long>()) }
      verify(exactly = 0) { scrobSyncRepository.isHearted(any(), any()) }
      coVerify(exactly = 0) { scrobSyncRepository.toggleHeart(any(), any()) }

      job.cancel()
    }

  @Test
  fun `failed loadRating leaves uiState rating null instead of emitting empty rating`() =
    runTest {
      coEvery { localSource.movies.getById(123L) } returns null
      coEvery { localSource.myMovies.getById(123L) } returns null
      coEvery { movieRatingsCase.loadRating(IdTrakt(123L)) } throws RuntimeException("Network error")

      val job = launch(UnconfinedTestDispatcher()) { SUT.uiState.toList(stateResult) }

      SUT.loadRating(IdTrakt(123L), Type.MOVIE)

      assertThat(stateResult.last().rating).isNull()

      job.cancel()
    }
}
