package com.michaldrabik.ui_show.sections.ratings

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
import com.michaldrabik.ui_show.R
import com.michaldrabik.ui_show.ShowDetailsViewModel
import com.michaldrabik.ui_show.databinding.FragmentShowDetailsRatingsBinding
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class ShowDetailsRatingsFragment : BaseFragment<ShowDetailsRatingsViewModel>(R.layout.fragment_show_details_ratings) {

  override val navigationId = R.id.showDetailsFragment
  private val binding by viewBinding(FragmentShowDetailsRatingsBinding::bind)

  private val parentViewModel by viewModels<ShowDetailsViewModel>({ requireParentFragment() })
  override val viewModel by viewModels<ShowDetailsRatingsViewModel>()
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
      { parentViewModel.parentShowState.collect { it?.let { viewModel.loadRatings(it) } } },
      { parentViewModel.parentFollowedState.collect { it?.let { viewModel.refreshRatings() } } },
      { viewModel.uiState.collect { render(it) } },
    )
  }

  private fun render(uiState: ShowDetailsRatingsUiState) {
    with(uiState) {
      with(binding) {
        ratings?.let { currentRatings ->
          if (lastBoundRatings == currentRatings && !isRefreshingRatings) {
            return
          }
          show?.let { currentShow ->
            if (currentShow.traktId > 0L) {
              showDetailsRatings.setPrimarySourceLabel("Trakt.tv")
              showDetailsRatings.onTraktClick = { openLink(ShowLink.TRAKT, currentShow.traktId.toString()) }
            } else {
              showDetailsRatings.setPrimarySourceLabel("TMDB")
              showDetailsRatings.onTraktClick = {
                if (currentShow.ids.tmdb.id > 0L) {
                  openWebUrl("https://www.themoviedb.org/tv/${currentShow.ids.tmdb.id}")
                }
              }
            }
            showDetailsRatings.onImdbClick = { openLink(ShowLink.IMDB, currentShow.ids.imdb.id) }
            showDetailsRatings.onMetaClick = { openLink(ShowLink.METACRITIC, currentShow.title) }
            showDetailsRatings.onRottenClick = { clickedRatings ->
              val url = MovieMetadataEnricher.normalizeRottenTomatoesUrl(clickedRatings.rottenTomatoesUrl)
              if (url != null) {
                openWebUrl(url) ?: openLink(ShowLink.ROTTEN, currentShow.title)
              } else {
                openLink(ShowLink.ROTTEN, currentShow.title)
              }
            }
          }
          lastBoundRatings = currentRatings
          showDetailsRatings.bind(currentRatings)
        }
      }
    }
  }

  private fun openLink(
    link: ShowLink,
    id: String,
    country: AppCountry = AppCountry.UNITED_STATES,
  ) {
    if (link == ShowLink.IMDB) {
      openImdbUrl(IdImdb(id)) ?: showSnack(MessageEvent.Info(R.string.errorCouldNotFindApp))
    } else {
      openWebUrl(link.getUri(id, country)) ?: showSnack(MessageEvent.Info(R.string.errorCouldNotFindApp))
    }
  }

  override fun setupBackPressed() = Unit
}
