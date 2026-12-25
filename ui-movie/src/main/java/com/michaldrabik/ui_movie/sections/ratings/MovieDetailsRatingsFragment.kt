package com.michaldrabik.ui_movie.sections.ratings

import android.os.Bundle
import android.view.View
import androidx.fragment.app.viewModels
import com.michaldrabik.data_remote.scrob.MovieMetadataEnricher
import com.michaldrabik.ui_base.BaseFragment
import com.michaldrabik.ui_base.common.AppCountry
import com.michaldrabik.ui_base.utilities.events.MessageEvent
import com.michaldrabik.ui_base.utilities.extensions.launchAndRepeatStarted
import com.michaldrabik.ui_base.utilities.extensions.openImdbUrl
import com.michaldrabik.ui_base.utilities.extensions.openWebUrl
import com.michaldrabik.ui_base.utilities.viewBinding
import com.michaldrabik.ui_model.IdImdb
import com.michaldrabik.ui_model.Ratings
import com.michaldrabik.ui_movie.MovieDetailsViewModel
import com.michaldrabik.ui_movie.R
import com.michaldrabik.ui_movie.databinding.FragmentMovieDetailsRatingsBinding
import com.michaldrabik.ui_movie.helpers.MovieLink
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MovieDetailsRatingsFragment :
  BaseFragment<MovieDetailsRatingsViewModel>(
    R.layout.fragment_movie_details_ratings,
  ) {

  private val parentViewModel by viewModels<MovieDetailsViewModel>({ requireParentFragment() })
  override val viewModel by viewModels<MovieDetailsRatingsViewModel>()
  private val binding by viewBinding(FragmentMovieDetailsRatingsBinding::bind)
  private var lastBoundRatings: Ratings? = null

  override fun onDestroyView() {
    lastBoundRatings = null
    super.onDestroyView()
  }

  override fun onViewCreated(
    view: View,
    savedInstanceState: Bundle?,
  ) {
    super.onViewCreated(view, savedInstanceState)
    launchAndRepeatStarted(
      { parentViewModel.parentMovieState.collect { it?.let { viewModel.loadRatings(it) } } },
      { parentViewModel.parentFollowedState.collect { it?.let { viewModel.refreshRatings() } } },
      { viewModel.uiState.collect { render(it) } },
    )
  }

  private fun render(uiState: MovieDetailsRatingsUiState) {
    with(uiState) {
      with(binding) {
        ratings?.let { currentRatings ->
          if (lastBoundRatings == currentRatings && !isRefreshingRatings) {
            return
          }
          movie?.let { currentMovie ->
            if (currentMovie.traktId > 0L) {
              movieDetailsRatings.setPrimarySourceLabel("Trakt.tv")
              movieDetailsRatings.onTraktClick = { openMovieLink(MovieLink.TRAKT, currentMovie.traktId.toString()) }
            } else {
              movieDetailsRatings.setPrimarySourceLabel("TMDB")
              movieDetailsRatings.onTraktClick = {
                if (currentMovie.ids.tmdb.id > 0L) {
                  openWebUrl("https://www.themoviedb.org/movie/${currentMovie.ids.tmdb.id}")
                }
              }
            }
            movieDetailsRatings.onImdbClick = { openMovieLink(MovieLink.IMDB, currentMovie.ids.imdb.id) }
            movieDetailsRatings.onMetaClick = { openMovieLink(MovieLink.METACRITIC, currentMovie.title) }
            movieDetailsRatings.onRottenClick = { clickedRatings ->
              val url = MovieMetadataEnricher.normalizeRottenTomatoesUrl(clickedRatings.rottenTomatoesUrl)
              if (url != null) {
                openWebUrl(url) ?: openMovieLink(MovieLink.ROTTEN, currentMovie.title)
              } else {
                openMovieLink(MovieLink.ROTTEN, currentMovie.title)
              }
            }
          }
          lastBoundRatings = currentRatings
          movieDetailsRatings.bind(currentRatings)
        }
      }
    }
  }

  private fun openMovieLink(
    link: MovieLink,
    id: String,
    country: AppCountry = AppCountry.UNITED_STATES,
  ) {
    if (link == MovieLink.IMDB) {
      openImdbUrl(IdImdb(id)) ?: showSnack(MessageEvent.Info(R.string.errorCouldNotFindApp))
    } else {
      openWebUrl(link.getUri(id, country)) ?: showSnack(MessageEvent.Info(R.string.errorCouldNotFindApp))
    }
  }

  override fun setupBackPressed() = Unit
}
