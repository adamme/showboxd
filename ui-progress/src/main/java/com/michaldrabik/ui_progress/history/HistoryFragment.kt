package com.michaldrabik.ui_progress.history

import android.os.Bundle
import android.view.View
import androidx.core.os.bundleOf
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.fragment.app.setFragmentResultListener
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.michaldrabik.repository.scrob.DiaryEntry
import com.michaldrabik.repository.scrob.DiaryEntryType
import com.michaldrabik.ui_base.BaseFragment
import com.michaldrabik.ui_base.common.OnScrollResetListener
import com.michaldrabik.ui_base.common.OnSearchClickListener
import com.michaldrabik.ui_base.common.sheets.ratings.RatingsBottomSheet
import com.michaldrabik.ui_base.utilities.extensions.dimenToPx
import com.michaldrabik.ui_base.utilities.extensions.doOnApplyWindowInsets
import com.michaldrabik.ui_base.utilities.extensions.navigateToSafe
import com.michaldrabik.ui_base.utilities.viewBinding
import com.michaldrabik.ui_model.Movie
import com.michaldrabik.ui_model.Show
import com.michaldrabik.ui_navigation.java.NavigationArgs
import com.michaldrabik.ui_progress.R
import com.michaldrabik.ui_progress.databinding.FragmentHistoryBinding
import com.michaldrabik.ui_progress.main.ProgressMainViewModel
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch

@AndroidEntryPoint
internal class HistoryFragment :
  BaseFragment<HistoryViewModel>(R.layout.fragment_history),
  OnSearchClickListener,
  OnScrollResetListener {

  override val viewModel by viewModels<HistoryViewModel>()
  private val parentViewModel by viewModels<ProgressMainViewModel>({ requireParentFragment() })
  private val binding by viewBinding(FragmentHistoryBinding::bind)

  override fun onViewCreated(
    view: View,
    savedInstanceState: Bundle?,
  ) {
    super.onViewCreated(view, savedInstanceState)
    setupDiaryView()
    setupInsets()

    viewLifecycleOwner.lifecycleScope.launch {
      viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
        with(parentViewModel) {
          launch {
            uiState.collect {
              viewModel.handleParentAction(it)
              binding.historyMasterDiary.setSearchQuery(it.searchQuery.orEmpty())
            }
          }
        }
        with(viewModel) {
          launch { uiState.collect { render(it) } }
          launch { messageFlow.collect { showSnack(it) } }
        }
      }
    }
  }

  override fun onResume() {
    super.onResume()
    (parentFragment as? com.michaldrabik.ui_progress.main.ProgressMainFragment)?.resetTranslations(duration = 0L)
    viewModel.loadEntries()
  }

  private fun setupDiaryView() {
    binding.historyMasterDiary.getRecycler().isNestedScrollingEnabled = false
    binding.historyMasterDiary.configure(
      onFilterChanged = { viewModel.setFilter(it) },
      onEntryRateClick = { openRateSheet(it) },
      onEntryDetailsClick = { openDetails(it) },
      onHeartToggle = { viewModel.toggleHeart(it) },
      onLogWatchClick = {
        binding.historyMasterDiary.showQuickLogDialog(
          repository = viewModel.scrobSyncRepository,
          scope = viewLifecycleOwner.lifecycleScope,
          onRateMovie = { movie -> openRateMovie(movie) },
          onOpenShow = { show -> openShowDetails(show) },
        )
      },
    )
  }

  private fun openRateSheet(entry: DiaryEntry) {
    val bundle = when (entry.type) {
      DiaryEntryType.MOVIE -> {
        val movie = entry.movie ?: return
        RatingsBottomSheet.createBundle(
          id = movie.ids.trakt,
          type = RatingsBottomSheet.Options.Type.MOVIE,
        )
      }
      DiaryEntryType.SEASON -> {
        val season = entry.season ?: return
        RatingsBottomSheet.createBundle(
          id = season.ids.trakt,
          type = RatingsBottomSheet.Options.Type.SEASON,
          seasonNumber = entry.seasonNumber ?: season.number,
        )
      }
    }
    requireParentFragment().setFragmentResultListener(NavigationArgs.REQUEST_RATING) { _, _ ->
      viewModel.loadEntries()
    }
    navigateToSafe(R.id.actionProgressFragmentToRating, bundle)
  }

  private fun openRateMovie(movie: Movie) {
    requireParentFragment().setFragmentResultListener(NavigationArgs.REQUEST_RATING) { _, _ ->
      viewModel.loadEntries()
    }
    val bundle = RatingsBottomSheet.createBundle(
      id = movie.ids.trakt,
      type = RatingsBottomSheet.Options.Type.MOVIE,
      isNewWatchLog = true,
    )
    navigateToSafe(R.id.actionProgressFragmentToRating, bundle)
  }

  private fun openDetails(entry: DiaryEntry) {
    when (entry.type) {
      DiaryEntryType.MOVIE -> {
        val movie = entry.movie ?: return
        navigateToSafe(
          R.id.actionProgressFragmentToMovieDetailsFragment,
          bundleOf(NavigationArgs.ARG_MOVIE_ID to movie.traktId),
        )
      }
      DiaryEntryType.SEASON -> {
        val show = entry.show ?: return
        openShowDetails(show)
      }
    }
  }

  private fun openShowDetails(show: Show) {
    navigateToSafe(
      R.id.actionProgressFragmentToShowDetailsFragment,
      bundleOf(NavigationArgs.ARG_SHOW_ID to show.traktId),
    )
  }

  private fun setupInsets() {
    val headerPadding = if (moviesEnabled) {
      R.dimen.progressCalendarTabsViewPadding
    } else {
      R.dimen.progressCalendarTabsViewPaddingNoModes
    }
    binding.historyRoot.doOnApplyWindowInsets { _, insets, padding, _ ->
      val tabletOffset = if (isTablet) dimenToPx(R.dimen.spaceMedium) else 0
      val inset = insets.getInsets(WindowInsetsCompat.Type.systemBars())
      binding.historyMasterDiary.setHeaderTopPadding(inset.top + tabletOffset + dimenToPx(headerPadding))
      binding.historyMasterDiary.getRecycler().updatePadding(
        bottom = inset.bottom + padding.bottom + dimenToPx(com.michaldrabik.ui_base.R.dimen.bottomNavigationHeightPadded),
      )
    }
  }

  override fun onEnterSearch() {
    binding.historyMasterDiary.translationY = dimenToPx(R.dimen.progressSearchLocalOffset).toFloat()
    binding.historyMasterDiary.getRecycler().smoothScrollToPosition(0)
  }

  override fun onExitSearch() {
    binding.historyMasterDiary.translationY = 0F
    binding.historyMasterDiary.getRecycler().smoothScrollToPosition(0)
  }

  private fun render(uiState: HistoryUiState) {
    binding.historyMasterDiary.render(
      entries = uiState.entries,
      filter = uiState.filter,
      isLoading = uiState.isLoading,
    )
    if (uiState.resetScrollEvent?.consume() == true) {
      binding.historyMasterDiary.getRecycler().smoothScrollToPosition(0)
    }
  }

  override fun onScrollReset() = binding.historyMasterDiary.getRecycler().smoothScrollToPosition(0)

  override fun setupBackPressed() = Unit
}
