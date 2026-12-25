package com.michaldrabik.ui_my_movies.main

import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.fragment.app.setFragmentResultListener
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.michaldrabik.data_remote.scrob.ScrobConfigProvider
import com.michaldrabik.data_remote.scrob.model.LifecycleStage
import com.michaldrabik.data_remote.scrob.model.MoviePriority
import com.michaldrabik.repository.scrob.ScrobSyncRepository
import com.michaldrabik.repository.scrob.WatchlistMovieEntry
import com.michaldrabik.repository.settings.SettingsRepository
import com.michaldrabik.ui_base.common.OnScrollResetListener
import com.michaldrabik.ui_base.events.EventsManager
import com.michaldrabik.ui_base.events.ReloadData
import com.michaldrabik.ui_base.events.ScrobSyncComplete
import com.michaldrabik.ui_base.utilities.extensions.dimenToPx
import com.michaldrabik.ui_base.utilities.extensions.doOnApplyWindowInsets
import com.michaldrabik.ui_base.utilities.extensions.onClick
import com.michaldrabik.ui_base.utilities.extensions.visibleIf
import com.michaldrabik.ui_model.Genre
import com.michaldrabik.ui_my_movies.R
import com.michaldrabik.ui_my_movies.filters.genre.CollectionFiltersGenreBottomSheet.Companion.REQUEST_COLLECTION_FILTERS_GENRE
import com.michaldrabik.ui_progress_movies.databinding.ViewMoviesBrowsePageBinding
import com.michaldrabik.ui_progress_movies.main.BrowseFilterMode
import com.michaldrabik.ui_progress_movies.main.BrowseMoviesAdapter
import com.michaldrabik.ui_progress_movies.main.ShowboxdMoviesHelper
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject
import com.michaldrabik.ui_base.R as BaseR
import com.michaldrabik.ui_progress_movies.R as ProgressMoviesR

@AndroidEntryPoint
class BrowseMoviesTabFragment :
  Fragment(ProgressMoviesR.layout.view_movies_browse_page),
  OnScrollResetListener {

  private val parentViewModel by viewModels<FollowedMoviesViewModel>({ requireParentFragment() })

  @Inject lateinit var scrobSyncRepository: ScrobSyncRepository
  @Inject lateinit var scrobConfig: ScrobConfigProvider
  @Inject lateinit var eventsManager: EventsManager
  @Inject lateinit var settingsRepository: SettingsRepository

  private var _binding: ViewMoviesBrowsePageBinding? = null
  private val binding get() = _binding!!

  private var browseAdapter: BrowseMoviesAdapter? = null
  private var allEntries: List<WatchlistMovieEntry> = emptyList()
  private var localQuery: String = ""
  private var parentQuery: String = ""
  private var browseFilter: BrowseFilterMode = BrowseFilterMode.ALL
  private var priorityFilter: MoviePriority? = null
  private var minAudienceRating: Int = 0
  private var selectedGenres: List<Genre> = emptyList()
  private var loadJob: Job? = null
  private var lastRenderedService: com.michaldrabik.data_remote.scrob.model.AudienceRatingService? = null
  private var lastRenderedSortMode: com.michaldrabik.data_remote.scrob.model.BrowseSortMode? = null

  override fun onViewCreated(
    view: View,
    savedInstanceState: Bundle?,
  ) {
    super.onViewCreated(view, savedInstanceState)
    _binding = ViewMoviesBrowsePageBinding.bind(view)
    setupInsets()
    setupBrowsePage()
    scrobSyncRepository.peekCachedWatchlistMovieEntries()?.let { cached ->
      allEntries = cached
      renderList()
    }

    viewLifecycleOwner.lifecycleScope.launch {
      viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
        launch {
          parentViewModel.uiState.collect { state ->
            val q = state.searchQuery.orEmpty()
            if (parentQuery != q) {
              parentQuery = q
              renderList()
            }
          }
        }
        launch {
          eventsManager.events.collect { event ->
            if (event is ReloadData || event is ScrobSyncComplete) {
              reloadData(force = true)
            }
          }
        }
        launch {
          scrobSyncRepository.syncVersion.drop(1).collect {
            reloadData(force = true)
          }
        }
      }
    }
  }

  override fun onResume() {
    super.onResume()
    selectedGenres = settingsRepository.filters.watchlistMoviesGenres
    updateGenreChipUi()
    updatePriorityRatingChipUi()
    reloadData(force = false)
    scrobSyncRepository.triggerWatchlistMoviesDetailHydrationIfNeeded()
  }

  override fun onDestroyView() {
    loadJob?.cancel()
    _binding = null
    browseAdapter = null
    super.onDestroyView()
  }

  private fun setupInsets() {
    binding.root.doOnApplyWindowInsets { _, insets, _, _ ->
      val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars())
      binding.root.updatePadding(
        top = requireContext().dimenToPx(R.dimen.spaceSmall),
      )
      val bottomPad = requireContext().dimenToPx(R.dimen.myMoviesBottomPadding) + sys.bottom
      binding.browseRecycler.clipToPadding = false
      binding.browseRecycler.updatePadding(bottom = bottomPad)
      binding.browseFastScroller.updatePadding(bottom = bottomPad)
    }
  }

  private fun setupBrowsePage() {
    browseAdapter = BrowseMoviesAdapter(
      ratingServiceProvider = { scrobConfig.audienceRatingService },
      onItemClick = { entry ->
        val parent = parentFragment as? FollowedMoviesFragment
        ShowboxdMoviesHelper.showBrowseMovieDetailDialog(
          context = requireContext(),
          entry = entry,
          repository = scrobSyncRepository,
          scope = viewLifecycleOwner.lifecycleScope,
          ratingService = scrobConfig.audienceRatingService,
          onPriorityApplied = { chosen, movie ->
            if (chosen == MoviePriority.COMPLETED) {
              parent?.openRateMovie(movie)
            } else {
              Toast.makeText(requireContext(), "Updated \"${movie.title}\" -> ${chosen.label}", Toast.LENGTH_SHORT).show()
            }
            parentViewModel.refreshData()
          },
          onPinToggled = { parentViewModel.refreshData() },
          onOpenFullMoviePage = { movie -> parent?.openMovieDetails(movie) },
          onMatchFixed = { parentViewModel.refreshData() },
        )
      },
      onItemLongClick = { entry ->
        val isPinned = entry.isPinnedTop5
        MaterialAlertDialogBuilder(requireContext(), BaseR.style.AlertDialog)
          .setBackground(ContextCompat.getDrawable(requireContext(), BaseR.drawable.bg_dialog))
          .setTitle(if (isPinned) "Unpin Movie?" else "Pin Movie?")
          .setMessage(
            if (isPinned) {
              "Unpin \"${entry.movie.title}\" from the top of Browse?"
            } else {
              "Pin \"${entry.movie.title}\" to the top of released movies in Browse?"
            },
          )
          .setPositiveButton(if (isPinned) "Unpin" else "Pin") { _, _ ->
            val nowPinned = scrobSyncRepository.toggleTop5Pin(entry.movie.ids.tmdb.id)
            Toast.makeText(
              requireContext(),
              if (nowPinned) "Pinned \"${entry.movie.title}\" to top of released movies" else "Unpinned \"${entry.movie.title}\"",
              Toast.LENGTH_SHORT,
            ).show()
            parentViewModel.refreshData()
          }
          .setNegativeButton(BaseR.string.textCancel, null)
          .show()
      },
    )

    with(binding) {
      (browseSearchInput.parent?.parent as? View)?.visibility = View.GONE
      browseRecycler.layoutManager = LinearLayoutManager(requireContext())
      browseRecycler.setHasFixedSize(true)
      browseRecycler.setItemViewCacheSize(20)
      browseRecycler.itemAnimator = null
      browseRecycler.adapter = browseAdapter
      browseFastScroller.attachToRecyclerView(browseRecycler)

      browseSearchInput.doAfterTextChanged { editable ->
        localQuery = editable?.toString().orEmpty()
        browseSearchClearBtn.visibleIf(localQuery.isNotEmpty())
        renderList()
      }

      browseSearchClearBtn.onClick {
        browseSearchInput.setText("")
      }

      browseFilter = when (scrobConfig.moviesBrowseFilterMode) {
        "WATCH_NOW" -> BrowseFilterMode.WATCH_NOW
        "HIDE_UNRELEASED" -> BrowseFilterMode.HIDE_UNRELEASED
        else -> BrowseFilterMode.ALL
      }
      priorityFilter = when (scrobConfig.moviesBrowsePriorityFilter) {
        "HIGH" -> MoviePriority.HIGH
        "MEDIUM" -> MoviePriority.MEDIUM
        "LOW" -> MoviePriority.LOW
        else -> null
      }
      minAudienceRating = scrobConfig.moviesBrowseMinRating

      val initialChipId = when (browseFilter) {
        BrowseFilterMode.WATCH_NOW -> ProgressMoviesR.id.chipBrowseWatchNow
        BrowseFilterMode.HIDE_UNRELEASED -> ProgressMoviesR.id.chipBrowseHideUnreleased
        else -> ProgressMoviesR.id.chipBrowseAll
      }
      browseFilterChips.check(initialChipId)

      browseFilterChips.setOnCheckedStateChangeListener { _, checkedIds ->
        browseFilter = when (checkedIds.firstOrNull()) {
          ProgressMoviesR.id.chipBrowseWatchNow -> BrowseFilterMode.WATCH_NOW
          ProgressMoviesR.id.chipBrowseHideUnreleased -> BrowseFilterMode.HIDE_UNRELEASED
          else -> BrowseFilterMode.ALL
        }
        scrobConfig.moviesBrowseFilterMode = when (browseFilter) {
          BrowseFilterMode.WATCH_NOW -> "WATCH_NOW"
          BrowseFilterMode.HIDE_UNRELEASED -> "HIDE_UNRELEASED"
          else -> "ALL"
        }
        renderList()
      }

      updatePriorityRatingChipUi()
      chipBrowseHigh.onClick {
        ShowboxdMoviesHelper.showPriorityAndRatingFilterDialog(
          context = requireContext(),
          currentPriority = priorityFilter,
          currentMinRating = minAudienceRating,
          ratingService = scrobConfig.audienceRatingService,
        ) { chosenPriority, chosenMinRating ->
          priorityFilter = chosenPriority
          minAudienceRating = chosenMinRating
          scrobConfig.moviesBrowsePriorityFilter = chosenPriority?.name ?: "ALL"
          scrobConfig.moviesBrowseMinRating = chosenMinRating
          updatePriorityRatingChipUi()
          renderList()
        }
      }

      selectedGenres = settingsRepository.filters.watchlistMoviesGenres
      updateGenreChipUi()
      chipBrowseGenres.onClick {
        requireParentFragment().setFragmentResultListener(REQUEST_COLLECTION_FILTERS_GENRE) { _, _ ->
          selectedGenres = settingsRepository.filters.watchlistMoviesGenres
          updateGenreChipUi()
          renderList()
        }
        (parentFragment as? FollowedMoviesFragment)?.openGenresDialog()
      }
    }
  }

  private fun updatePriorityRatingChipUi() {
    val chip = _binding?.chipBrowseHigh ?: return
    val active = priorityFilter != null || minAudienceRating > 0
    chip.text = ShowboxdMoviesHelper.formatPriorityRatingChipLabel(
      priority = priorityFilter,
      minRating = minAudienceRating,
      service = scrobConfig.audienceRatingService,
    )
    chip.setChipBackgroundColorResource(
      if (active) BaseR.color.showboxd_chip_checked_bg else BaseR.color.showboxd_chip_unchecked_bg,
    )
    chip.setChipStrokeColorResource(
      if (active) BaseR.color.showboxd_chip_checked_stroke else BaseR.color.showboxd_chip_unchecked_stroke,
    )
    chip.setTextColor(
      ContextCompat.getColor(
        requireContext(),
        if (active) BaseR.color.showboxd_chip_checked_text else BaseR.color.showboxd_chip_unchecked_text,
      ),
    )
  }

  private fun updateGenreChipUi() {
    val chip = _binding?.chipBrowseGenres ?: return
    val active = selectedGenres.isNotEmpty()
    chip.text = when (selectedGenres.size) {
      0 -> "Genres ▾"
      1 -> "${getString(selectedGenres.first().displayName)} ▾"
      else -> "Genres (${selectedGenres.size}) ▾"
    }
    chip.setChipBackgroundColorResource(
      if (active) BaseR.color.showboxd_chip_checked_bg else BaseR.color.showboxd_chip_unchecked_bg,
    )
    chip.setChipStrokeColorResource(
      if (active) BaseR.color.showboxd_chip_checked_stroke else BaseR.color.showboxd_chip_unchecked_stroke,
    )
    chip.setTextColor(
      ContextCompat.getColor(
        requireContext(),
        if (active) BaseR.color.showboxd_chip_checked_text else BaseR.color.showboxd_chip_unchecked_text,
      ),
    )
  }

  private fun reloadData(force: Boolean = true) {
    if (view == null || !isAdded) return
    if (!force && allEntries.isNotEmpty() && scrobSyncRepository.isWatchlistMoviesCacheFresh()) {
      renderList()
      return
    }
    loadJob?.cancel()
    loadJob = viewLifecycleOwner.lifecycleScope.launch {
      try {
        val loaded = scrobSyncRepository.loadWatchlistMovieEntries(forceRefreshMetadata = false)
        val currentService = scrobConfig.audienceRatingService
        val currentSortMode = scrobConfig.browseSortMode
        val serviceChanged = lastRenderedService != currentService
        val sortModeChanged = lastRenderedSortMode != currentSortMode
        val changed = allEntries.size != loaded.size || allEntries != loaded
        allEntries = loaded
        if (_binding != null && isAdded && (changed || serviceChanged || sortModeChanged || browseAdapter?.itemCount == 0)) {
          lastRenderedService = currentService
          lastRenderedSortMode = currentSortMode
          renderList()
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Throwable) {
        Timber.e(e, "Failed to load Browse entries")
      }
    }
  }

  private fun renderList() {
    val b = _binding ?: return
    val effectiveQuery = parentQuery.ifBlank { localQuery }
    val genreSlugs = selectedGenres.map { it.slug.lowercase() }.toSet()
    if ("christmas" in genreSlugs) {
      scrobSyncRepository.triggerChristmasBackfill()
    }
    val filtered = ShowboxdMoviesHelper.filterAndSortBrowse(
      allEntries = allEntries,
      query = effectiveQuery,
      filterMode = browseFilter,
      selectedGenreSlugs = genreSlugs,
      priorityFilter = priorityFilter,
      minAudienceRating = minAudienceRating,
      ratingService = scrobConfig.audienceRatingService,
      sortMode = scrobConfig.browseSortMode,
    )
    browseAdapter?.submitList(filtered)

    val highCount = allEntries.count { it.priority == MoviePriority.HIGH }
    val newCount = allEntries.count { it.enriched.stage == LifecycleStage.NEW_RELEASE }
    b.browseSummaryText.text = "${filtered.size} shown · $highCount High · $newCount New releases"
    b.browseEmptyText.visibleIf(filtered.isEmpty())
    b.browseFastScroller.refresh()
  }

  override fun onScrollReset() {
    _binding?.browseRecycler?.smoothScrollToPosition(0)
  }
}
