package com.michaldrabik.ui_discover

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
import com.michaldrabik.ui_base.utilities.extensions.visibleIf
import com.michaldrabik.ui_base.utilities.viewBinding
import com.michaldrabik.ui_discover.databinding.FragmentDiscoverBinding
import com.michaldrabik.ui_navigation.java.NavigationArgs.ARG_MOVIE_ID
import com.michaldrabik.ui_navigation.java.NavigationArgs.ARG_SHOW_ID
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
internal class DiscoverFragment :
  BaseFragment<DiscoverViewModel>(R.layout.fragment_discover),
  OnTabReselectedListener {

  companion object {
    const val REQUEST_DISCOVER_FILTERS = "REQUEST_DISCOVER_FILTERS"
  }

  @Inject lateinit var scrobSyncRepository: ScrobSyncRepository

  override val navigationId = R.id.discoverFragment
  override val viewModel by viewModels<DiscoverViewModel>()
  private val binding by viewBinding(FragmentDiscoverBinding::bind)

  override fun onViewCreated(
    view: View,
    savedInstanceState: Bundle?,
  ) {
    super.onViewCreated(view, savedInstanceState)
    setupView()
    setupInsets()
  }

  override fun onResume() {
    super.onResume()
    showNavigation()
  }

  private fun setupView() {
    with(binding) {
      discoverModeTabsView.run {
        visibleIf(moviesEnabled)
        onModeSelected = { mode = it }
        selectShows()
      }
      discoverSettingsButton.onClick {
        hideNavigation()
        navigateToSafe(R.id.actionDiscoverFragmentToSettingsFragment)
      }
      discoverSearchAddView.configure(
        repository = scrobSyncRepository,
        coroutineScope = viewLifecycleOwner.lifecycleScope,
        defaultMediaType = "all",
        moviesOnly = false,
        onMovieAdded = { movie ->
          if (isResumed) {
            hideNavigation()
            navigateToSafe(
              R.id.actionDiscoverFragmentToMovieDetailsFragment,
              Bundle().apply { putLong(ARG_MOVIE_ID, movie.traktId) },
            )
          }
        },
        onShowAdded = { show ->
          if (isResumed) {
            hideNavigation()
            navigateToSafe(
              R.id.actionDiscoverFragmentToShowDetailsFragment,
              Bundle().apply { putLong(ARG_SHOW_ID, show.traktId) },
            )
          }
        },
        onOpenExistingMovie = { movie ->
          if (isResumed) {
            hideNavigation()
            navigateToSafe(
              R.id.actionDiscoverFragmentToMovieDetailsFragment,
              Bundle().apply { putLong(ARG_MOVIE_ID, movie.traktId) },
            )
          }
        },
        onOpenExistingShow = { show ->
          if (isResumed) {
            hideNavigation()
            navigateToSafe(
              R.id.actionDiscoverFragmentToShowDetailsFragment,
              Bundle().apply { putLong(ARG_SHOW_ID, show.traktId) },
            )
          }
        },
      )
    }
  }

  private fun setupInsets() {
    binding.discoverRoot.doOnApplyWindowInsets { view, insets, _, _ ->
      val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
      view.updatePadding(top = sysBars.top)
    }
  }

  override fun onTabReselected() {
    binding.discoverSearchAddView.focusSearch()
  }
}
