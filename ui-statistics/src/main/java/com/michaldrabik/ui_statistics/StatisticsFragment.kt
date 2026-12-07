package com.michaldrabik.ui_statistics

import android.os.Bundle
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.os.bundleOf
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.michaldrabik.ui_base.BaseFragment
import com.michaldrabik.ui_base.utilities.extensions.doOnApplyWindowInsets
import com.michaldrabik.ui_base.utilities.extensions.fadeIf
import com.michaldrabik.ui_base.utilities.extensions.onClick
import com.michaldrabik.ui_base.utilities.extensions.visibleIf
import com.michaldrabik.ui_base.utilities.viewBinding
import com.michaldrabik.ui_navigation.java.NavigationArgs.ARG_SHOW_ID
import com.michaldrabik.ui_statistics.databinding.FragmentStatisticsBinding
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.util.Locale

@AndroidEntryPoint
class StatisticsFragment : BaseFragment<StatisticsViewModel>(R.layout.fragment_statistics) {

  override val viewModel by viewModels<StatisticsViewModel>()

  private val binding by viewBinding(FragmentStatisticsBinding::bind)

  private var availableYears: List<Int> = emptyList()
  private var selectedYear: Int? = null

  override fun onViewCreated(
    view: View,
    savedInstanceState: Bundle?,
  ) {
    super.onViewCreated(view, savedInstanceState)
    setupView()
    setupInsets()

    viewLifecycleOwner.lifecycleScope.launch {
      repeatOnLifecycle(Lifecycle.State.STARTED) {
        with(viewModel) {
          launch { uiState.collect { render(it) } }
          if (!isInitialized) {
            loadData()
            isInitialized = true
          }
          loadRatings()
        }
      }
    }
  }

  private fun setupView() {
    with(binding) {
      statisticsToolbar.setOnClickListener { activity?.onBackPressed() }
      statisticsModeChips.setOnCheckedStateChangeListener { _, checkedIds ->
        val tab = when (checkedIds.firstOrNull()) {
          R.id.chipStatsMovies -> StatisticsTab.MOVIES
          R.id.chipStatsShows -> StatisticsTab.SHOWS
          else -> StatisticsTab.TOTAL
        }
        viewModel.selectTab(tab)
      }
      statisticsYearBtn.onClick { showYearPickerDialog() }
      statisticsMostWatchedShows.run {
        onLoadMoreClickListener = { addLimit -> viewModel.loadData(addLimit) }
        onShowClickListener = { openShowDetails(it.traktId) }
      }
      statisticsRatings.onShowClickListener = {
        openShowDetails(it.show.traktId)
      }
    }
  }

  private fun showYearPickerDialog() {
    val currentYr = java.time.ZonedDateTime.now().year
    val years = if (availableYears.isEmpty()) listOf(currentYr) else availableYears
    val labels = listOf("All Time") + years.map { it.toString() }
    val yearValues: List<Int?> = listOf(null) + years
    val checkedIndex = yearValues.indexOf(selectedYear).coerceAtLeast(0)

    MaterialAlertDialogBuilder(requireContext(), com.michaldrabik.ui_base.R.style.AlertDialog)
      .setTitle("Select Year")
      .setBackground(ContextCompat.getDrawable(requireContext(), com.michaldrabik.ui_base.R.drawable.bg_dialog))
      .setSingleChoiceItems(labels.toTypedArray(), checkedIndex) { dialog, idx ->
        viewModel.selectYear(yearValues[idx])
        dialog.dismiss()
      }
      .setNegativeButton(com.michaldrabik.ui_base.R.string.textCancel, null)
      .show()
  }

  private fun setupInsets() {
    binding.root.doOnApplyWindowInsets { view, insets, padding, _ ->
      val inset = insets.getInsets(WindowInsetsCompat.Type.systemBars())
      view.updatePadding(
        top = padding.top + inset.top,
        bottom = padding.bottom + inset.bottom,
      )
    }
  }

  private fun render(uiState: StatisticsUiState) {
    uiState.run {
      this@StatisticsFragment.availableYears = availableYears
      this@StatisticsFragment.selectedYear = selectedYear
      val formatter = NumberFormat.getNumberInstance(Locale.ENGLISH)

      with(binding) {
        val yearLabel = selectedYear?.toString() ?: "All Time"
        statisticsToolbar.title = "${getString(R.string.textStatistics)} · $yearLabel"
        statisticsYearBtn.text = "$yearLabel ▾"

        when (selectedTab) {
          StatisticsTab.TOTAL -> if (!chipStatsTotal.isChecked) chipStatsTotal.isChecked = true
          StatisticsTab.MOVIES -> if (!chipStatsMovies.isChecked) chipStatsMovies.isChecked = true
          StatisticsTab.SHOWS -> if (!chipStatsShows.isChecked) chipStatsShows.isChecked = true
        }

        statisticsTotalTimeSpent.bind(
          timeMinutes = totalTimeSpentMinutes ?: 0,
          yoyText = yoyComparisonText,
          yoyDeltaMinutes = yoyDeltaMinutes,
        )

        when (selectedTab) {
          StatisticsTab.TOTAL -> {
            val mvText = formatter.format(totalWatchedMovies)
            val epText = formatter.format(totalWatchedEpisodes ?: 0)
            val seasonsLabel = if (totalCompletedSeasons == 1) "season" else "seasons"
            val seasonsText = formatter.format(totalCompletedSeasons)
            val seriesText = formatter.format(totalCompletedSeries)
            statisticsTotalEpisodes.bindSummary(
              titleText = "Total Watched",
              primaryText = "$mvText movies · $epText episodes",
              secondaryText = "$seasonsText $seasonsLabel · $seriesText series completed",
            )
          }
          StatisticsTab.MOVIES -> {
            val mvText = formatter.format(totalWatchedMovies)
            statisticsTotalEpisodes.bindSummary(
              titleText = "Total Movies Watched",
              primaryText = "$mvText movies",
              secondaryText = if (selectedYear != null) "watched in $selectedYear." else "watched all time.",
            )
          }
          StatisticsTab.SHOWS -> {
            val epText = formatter.format(totalWatchedEpisodes ?: 0)
            val seasonsLabel = if (totalCompletedSeasons == 1) "season" else "seasons"
            val seasonsText = formatter.format(totalCompletedSeasons)
            val seriesText = formatter.format(totalCompletedSeries)
            statisticsTotalEpisodes.bindSummary(
              titleText = "Total Watched",
              primaryText = "$epText episodes",
              secondaryText = "$seasonsText $seasonsLabel · $seriesText series completed",
            )
          }
        }

        statisticsRatingsBreakdown.bind(ratingBreakdown)
        statisticsRatingsBreakdown.visibleIf(ratingBreakdown.totalRated > 0)

        statisticsTopGenres.bind(topGenres ?: emptyList())
        statisticsTopGenres.visibleIf(!topGenres.isNullOrEmpty())

        val showShowsCards = selectedTab != StatisticsTab.MOVIES
        val showsList = mostWatchedShows ?: emptyList()
        statisticsMostWatchedShows.bind(showsList, mostWatchedTotalCount ?: 0)
        statisticsMostWatchedShows.visibleIf(showShowsCards && showsList.isNotEmpty())

        val ratingItems = ratings ?: emptyList()
        statisticsRatings.bind(ratingItems)
        statisticsRatings.visibleIf(showShowsCards && ratingItems.isNotEmpty())

        if (isLoaded) {
          statisticsContent.fadeIf(!isEmpty)
          statisticsEmptyView.rootLayout.fadeIf(isEmpty)
        }
      }
    }
  }

  private fun openShowDetails(traktId: Long) {
    val bundle = bundleOf(ARG_SHOW_ID to traktId)
    navigateTo(R.id.actionStatisticsFragmentToShowDetailsFragment, bundle)
  }
}
