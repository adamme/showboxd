package com.michaldrabik.ui_discover_movies

import android.os.Bundle
import android.view.View
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import com.michaldrabik.repository.scrob.ScrobSyncRepository
import com.michaldrabik.ui_base.BaseFragment
import com.michaldrabik.ui_base.common.OnTabReselectedListener
import com.michaldrabik.ui_base.utilities.extensions.doOnApplyWindowInsets
import com.michaldrabik.ui_base.utilities.extensions.navigateToSafe
import com.michaldrabik.ui_base.utilities.extensions.onClick
import com.michaldrabik.ui_base.utilities.viewBinding
import com.michaldrabik.ui_discover_movies.databinding.FragmentDiscoverMoviesBinding
import com.michaldrabik.ui_navigation.java.NavigationArgs.ARG_MOVIE_ID
import com.michaldrabik.ui_navigation.java.NavigationArgs.ARG_SHOW_ID
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
internal class DiscoverMoviesFragment :
  BaseFragment<DiscoverMoviesViewModel>(R.layout.fragment_discover_movies),
  OnTabReselectedListener {

  companion object {
    const val REQUEST_DISCOVER_FILTERS = "REQUEST_DISCOVER_FILTERS"
  }

  @Inject lateinit var scrobSyncRepository: ScrobSyncRepository

  private val binding by viewBinding(FragmentDiscoverMoviesBinding::bind)
  override val viewModel by viewModels<DiscoverMoviesViewModel>()
  override val navigationId = R.id.discoverMoviesFragment

  override fun onResume() {
    super.onResume()
    showNavigation()
  }

  override fun onViewCreated(
    view: View,
    savedInstanceState: Bundle?,
  ) {
    super.onViewCreated(view, savedInstanceState)
    setupView()
    setupInsets()
  }

  private fun setupView() {
    with(binding) {
      discoverMoviesTabsView.run {
        onModeSelected = { mode = it }
        selectMovies()
      }
      discoverMoviesSettingsButton.onClick {
        hideNavigation()
        navigateToSafe(R.id.actionDiscoverMoviesFragmentToSettingsFragment)
      }
      discoverMoviesSearchAddView.configure(
        repository = scrobSyncRepository,
        coroutineScope = viewLifecycleOwner.lifecycleScope,
        defaultMediaType = "movie",
        moviesOnly = false,
        onMovieAdded = { movie ->
          if (isResumed) {
            hideNavigation()
            navigateToSafe(
              R.id.actionDiscoverMoviesFragmentToMovieDetailsFragment,
              Bundle().apply { putLong(ARG_MOVIE_ID, movie.traktId) },
            )
          }
        },
        onShowAdded = { show ->
          if (isResumed) {
            hideNavigation()
            navigateToSafe(
              R.id.actionDiscoverMoviesFragmentToShowDetailsFragment,
              Bundle().apply { putLong(ARG_SHOW_ID, show.traktId) },
            )
          }
        },
        onOpenExistingMovie = { movie ->
          if (isResumed) {
            hideNavigation()
            navigateToSafe(
              R.id.actionDiscoverMoviesFragmentToMovieDetailsFragment,
              Bundle().apply { putLong(ARG_MOVIE_ID, movie.traktId) },
            )
          }
        },
        onOpenExistingShow = { show ->
          if (isResumed) {
            hideNavigation()
            navigateToSafe(
              R.id.actionDiscoverMoviesFragmentToShowDetailsFragment,
              Bundle().apply { putLong(ARG_SHOW_ID, show.traktId) },
            )
          }
        },
      )
    }
  }

  private fun setupInsets() {
    binding.discoverMoviesRoot.doOnApplyWindowInsets { view, insets, _, _ ->
      val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
      view.updatePadding(top = sysBars.top)
    }
  }

  override fun onTabReselected() {
    binding.discoverMoviesSearchAddView.focusSearch()
  }
}
