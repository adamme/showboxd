package com.michaldrabik.ui_progress_movies.main

import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.addCallback
import androidx.core.os.bundleOf
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.clearFragmentResultListener
import androidx.fragment.app.setFragmentResultListener
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.PagerSnapHelper
import androidx.recyclerview.widget.RecyclerView
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.core.content.ContextCompat
import com.bumptech.glide.Glide
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.michaldrabik.data_remote.scrob.ScrobConfigProvider
import com.michaldrabik.data_remote.scrob.model.LifecycleStage
import com.michaldrabik.data_remote.scrob.model.MoviePriority
import com.michaldrabik.repository.scrob.DiaryEntry
import com.michaldrabik.repository.scrob.DiaryEntryType
import com.michaldrabik.repository.scrob.DiaryFilter
import com.michaldrabik.repository.scrob.ScrobSyncRepository
import com.michaldrabik.repository.scrob.WatchlistMovieEntry
import com.michaldrabik.ui_base.BaseFragment
import com.michaldrabik.ui_base.common.OnShowsMoviesSyncedListener
import com.michaldrabik.ui_base.common.OnTabReselectedListener
import com.michaldrabik.ui_base.common.sheets.context_menu.ContextMenuBottomSheet
import com.michaldrabik.ui_base.common.sheets.date_selection.DateSelectionBottomSheet
import com.michaldrabik.ui_base.common.sheets.date_selection.DateSelectionBottomSheet.Companion.REQUEST_DATE_SELECTION
import com.michaldrabik.ui_base.common.sheets.date_selection.DateSelectionBottomSheet.Result
import com.michaldrabik.ui_base.common.sheets.ratings.RatingsBottomSheet
import com.michaldrabik.ui_base.scrob.ScrobSyncWorker
import com.michaldrabik.ui_base.utilities.extensions.dimenToPx
import com.michaldrabik.ui_base.utilities.extensions.doOnApplyWindowInsets
import com.michaldrabik.ui_base.utilities.extensions.hideKeyboard
import com.michaldrabik.ui_base.utilities.extensions.navigateToSafe
import com.michaldrabik.ui_base.utilities.extensions.onClick
import com.michaldrabik.ui_base.utilities.extensions.requireParcelable
import com.michaldrabik.ui_base.utilities.extensions.visibleIf
import com.michaldrabik.ui_base.utilities.viewBinding
import com.michaldrabik.ui_model.Movie
import com.michaldrabik.ui_model.Show
import com.michaldrabik.ui_navigation.java.NavigationArgs
import com.michaldrabik.ui_progress_movies.R
import com.michaldrabik.ui_progress_movies.databinding.FragmentProgressMainMoviesBinding
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import timber.log.Timber
import java.text.SimpleDateFormat
import java.time.ZoneOffset.UTC
import java.time.ZonedDateTime
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import com.michaldrabik.ui_base.R as BaseR

@AndroidEntryPoint
class ProgressMoviesMainFragment :
  BaseFragment<ProgressMoviesMainViewModel>(R.layout.fragment_progress_main_movies),
  OnShowsMoviesSyncedListener,
  OnTabReselectedListener {

  companion object {
    private const val ARG_TAB = "ARG_SHOWBOXD_MOVIES_TAB"
    private const val TAB_TONIGHT = 0
    private const val TAB_BROWSE = 1
    private const val TAB_ADD = 2
  }

  override val navigationId = R.id.progressMoviesMainFragment

  override val viewModel by viewModels<ProgressMoviesMainViewModel>()
  private val binding by viewBinding(FragmentProgressMainMoviesBinding::bind)

  @Inject lateinit var scrobSyncRepository: ScrobSyncRepository
  @Inject lateinit var scrobConfig: ScrobConfigProvider
  @Inject lateinit var workManager: WorkManager

  private var currentTab = TAB_TONIGHT
  private var allWatchlistEntries: List<WatchlistMovieEntry> = emptyList()
  private var tonightTop5: List<WatchlistMovieEntry> = emptyList()
  private var currentTonightRealIndex = 0

  private var browseQuery = ""
  private var browseFilter = BrowseFilterMode.ALL
  private var browsePriorityFilter: MoviePriority? = null
  private var browseMinAudienceRating: Int = 0

  private var lastRandomPickId: Long? = null
  private var randomRollCount = 0
  private var loadJob: Job? = null

  private var tonightAdapter: TonightCarouselAdapter? = null
  private var tonightLayoutManager: LinearLayoutManager? = null
  private var browseAdapter: BrowseMoviesAdapter? = null
  private var renderedThumbStates: List<Long> = emptyList()

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val argTab = arguments?.getInt(ARG_TAB, -1)?.takeIf { it >= 0 }
    if (argTab != null) {
      arguments?.remove(ARG_TAB)
    }
    currentTab = (savedInstanceState?.getInt(ARG_TAB, argTab ?: TAB_TONIGHT) ?: (argTab ?: TAB_TONIGHT))
      .coerceIn(TAB_TONIGHT, TAB_ADD)
  }

  override fun onViewCreated(
    view: View,
    savedInstanceState: Bundle?,
  ) {
    super.onViewCreated(view, savedInstanceState)
    setupHeader()
    setupTabs()
    setupTonightPage()
    setupBrowsePage()
    setupAddPage()
    setupInsets()

    selectTab(currentTab)

    viewLifecycleOwner.lifecycleScope.launch {
      viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
        launch {
          viewModel.uiState.collect { uiState ->
            if (view == null || !isAdded) return@collect
            binding.progressMoviesSyncProgress.visibleIf(uiState.isSyncing)
          }
        }
        launch {
          scrobSyncRepository.syncVersion.drop(1).collect {
            if (view == null || !isAdded) return@collect
            reloadAllData(forceMetadata = false)
          }
        }
      }
    }

    workManager.getWorkInfosByTagLiveData(ScrobSyncWorker.TAG_MANUAL).observe(viewLifecycleOwner) { works ->
      if (view == null || !isAdded) return@observe
      val running = works.any { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED }
      binding.progressMoviesSyncProgress.visibleIf(running)
      if (!running) {
        binding.progressMoviesSwipeRefresh.isRefreshing = false
      }
    }
  }

  override fun onDestroyView() {
    loadJob?.cancel()
    loadJob = null
    tonightAdapter = null
    tonightLayoutManager = null
    browseAdapter = null
    renderedThumbStates = emptyList()
    super.onDestroyView()
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    outState.putInt(ARG_TAB, currentTab)
  }

  override fun onResume() {
    super.onResume()
    showNavigation()
    reloadAllData(forceMetadata = false)
  }

  private fun setupHeader() {
    with(binding) {
      progressMoviesModeTabs.run {
        visibleIf(moviesEnabled)
        onModeSelected = { mode = it }
        selectMovies()
      }
      progressMoviesSettingsBtn.onClick {
        hideNavigation()
        navigateToSafe(R.id.actionProgressMoviesFragmentToSettingsFragment)
      }
      progressMoviesSwipeRefresh.setOnRefreshListener {
        triggerSyncNow()
      }
      progressMoviesSwipeRefresh.setOnChildScrollUpCallback { _, _ ->
        when (currentTab) {
          TAB_BROWSE -> pageBrowse.browseRecycler.canScrollVertically(-1)
          TAB_ADD -> pageAdd.getRecycler().canScrollVertically(-1)
          else -> false
        }
      }
    }
  }

  private fun setupTabs() {
    binding.moviesMainTabChips.setOnCheckedStateChangeListener { _, checkedIds ->
      val next = when (checkedIds.firstOrNull()) {
        R.id.chipTabBrowse -> TAB_BROWSE
        R.id.chipTabAdd -> TAB_ADD
        else -> TAB_TONIGHT
      }
      selectTab(next)
    }
  }

  private fun selectTab(tabIndex: Int) {
    currentTab = tabIndex
    with(binding) {
      when (tabIndex) {
        TAB_TONIGHT -> if (!chipTabTonight.isChecked) chipTabTonight.isChecked = true
        TAB_BROWSE -> if (!chipTabBrowse.isChecked) chipTabBrowse.isChecked = true
        TAB_ADD -> if (!chipTabAdd.isChecked) chipTabAdd.isChecked = true
      }
      pageTonight.root.visibleIf(tabIndex == TAB_TONIGHT)
      pageBrowse.root.visibleIf(tabIndex == TAB_BROWSE)
      pageAdd.visibleIf(tabIndex == TAB_ADD)

      if (tabIndex != TAB_BROWSE && tabIndex != TAB_ADD) {
        root.hideKeyboard()
      }
    }
  }

  private fun setupTonightPage() {
    val lm = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
    tonightLayoutManager = lm
    val snapHelper = PagerSnapHelper()
    tonightAdapter = TonightCarouselAdapter(
      onPosterClick = { clickedRealIdx ->
        showTonightEnlargedModal(clickedRealIdx)
      },
    )

    with(binding.pageTonight) {
      tonightCarouselRecycler.layoutManager = lm
      tonightCarouselRecycler.adapter = tonightAdapter
      snapHelper.attachToRecyclerView(tonightCarouselRecycler)

      tonightCarouselRecycler.addOnScrollListener(object : RecyclerView.OnScrollListener() {
        override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
          if (newState == RecyclerView.SCROLL_STATE_IDLE) {
            val snapped = snapHelper.findSnapView(lm) ?: return
            val pos = lm.getPosition(snapped)
            val count = tonightAdapter?.realCount() ?: 0
            if (count > 0) {
              currentTonightRealIndex = ((pos % count) + count) % count
              renderTonightFocusedMeta()
            }
          }
        }
      })

      tonightPrevBtn.onClick { stepTonightCarousel(-1) }
      tonightNextBtn.onClick { stepTonightCarousel(1) }

      tonightNewTop5Btn.onClick {
        tonightTop5 = scrobSyncRepository.shuffleTonightTop5(allWatchlistEntries)
        currentTonightRealIndex = 0
        rebuildTonightAndBrowse()
      }

      tonightRandomTop5Btn.onClick {
        showRandomTonightPick(fromTop5Only = true)
      }

      tonightRandomHighBtn.onClick {
        showRandomTonightPick(fromTop5Only = false)
      }
    }
  }

  private fun stepTonightCarousel(delta: Int) {
    val count = tonightTop5.size
    if (count <= 1) return
    val lm = tonightLayoutManager ?: return
    val currentVirtual = lm.findFirstCompletelyVisibleItemPosition()
      .takeIf { it != RecyclerView.NO_POSITION }
      ?: lm.findFirstVisibleItemPosition()
      .takeIf { it != RecyclerView.NO_POSITION }
      ?: return
    val targetVirtual = (currentVirtual + delta).coerceAtLeast(0)
    binding.pageTonight.tonightCarouselRecycler.smoothScrollToPosition(targetVirtual)
    currentTonightRealIndex = ((targetVirtual % count) + count) % count
    renderTonightFocusedMeta()
  }

  private fun jumpTonightToRealIndex(realIndex: Int) {
    val count = tonightTop5.size
    if (count == 0) return
    val lm = tonightLayoutManager ?: return
    val currentVirtual = lm.findFirstVisibleItemPosition().takeIf { it >= 0 } ?: ((Int.MAX_VALUE / 2) - ((Int.MAX_VALUE / 2) % count))
    val base = currentVirtual - (((currentVirtual % count) + count) % count)
    val targetVirtual = base + realIndex
    binding.pageTonight.tonightCarouselRecycler.smoothScrollToPosition(targetVirtual)
    currentTonightRealIndex = realIndex
    renderTonightFocusedMeta()
  }

  private fun showTonightEnlargedModal(initialIndex: Int) {
    if (tonightTop5.isEmpty()) return
    val modalPool = tonightTop5.toMutableList()
    ShowboxdMoviesHelper.showEnlargedPosterModal(
      context = requireContext(),
      pool = modalPool,
      initialIndex = initialIndex,
      ratingService = scrobConfig.audienceRatingService,
      secondaryButtonText = { entry -> if (entry.isPinnedTop5) "Unpin from Browse" else "Pin to Browse" },
      onSecondaryClick = { entry, refreshModal ->
        val nowPinned = scrobSyncRepository.toggleTop5Pin(entry.movie.ids.tmdb.id)
        val idx = modalPool.indexOfFirst { it.movie.traktId == entry.movie.traktId }
        if (idx >= 0) modalPool[idx] = modalPool[idx].copy(isPinnedTop5 = nowPinned)
        Toast.makeText(
          requireContext(),
          if (nowPinned) "Pinned \"${entry.movie.title}\" to top of released movies" else "Unpinned \"${entry.movie.title}\"",
          Toast.LENGTH_SHORT,
        ).show()
        reloadAllData(forceMetadata = false)
        refreshModal()
      },
      onOpenDetails = { entry -> openMovieDetails(entry.movie) },
    )
  }

  private fun showRandomTonightPick(fromTop5Only: Boolean) {
    val picked = scrobSyncRepository.pickRandomTonightMovie(
      entries = allWatchlistEntries,
      fromTop5Only = fromTop5Only,
      excludeTraktId = lastRandomPickId,
      rollCount = randomRollCount,
    )
    randomRollCount++
    if (picked == null) {
      Toast.makeText(
        requireContext(),
        if (fromTop5Only) "No released films available in Top 5 yet." else "No High-priority streaming/VOD films ready.",
        Toast.LENGTH_SHORT,
      ).show()
      return
    }
    lastRandomPickId = picked.movie.traktId
    val currentRef = mutableListOf(picked)
    ShowboxdMoviesHelper.showEnlargedPosterModal(
      context = requireContext(),
      pool = currentRef,
      initialIndex = 0,
      ratingService = scrobConfig.audienceRatingService,
      secondaryButtonText = { "🎲 Roll Again" },
      onSecondaryClick = { _, refreshModal ->
        val next = scrobSyncRepository.pickRandomTonightMovie(
          entries = allWatchlistEntries,
          fromTop5Only = fromTop5Only,
          excludeTraktId = lastRandomPickId,
          rollCount = randomRollCount++,
        ) ?: picked
        lastRandomPickId = next.movie.traktId
        currentRef[0] = next
        refreshModal()
      },
      onOpenDetails = { entry -> openMovieDetails(entry.movie) },
    )
  }

  private fun setupBrowsePage() {
    browseAdapter = BrowseMoviesAdapter(
      ratingServiceProvider = { scrobConfig.audienceRatingService },
      onItemClick = { entry ->
        ShowboxdMoviesHelper.showBrowseMovieDetailDialog(
          context = requireContext(),
          entry = entry,
          repository = scrobSyncRepository,
          scope = viewLifecycleOwner.lifecycleScope,
          ratingService = scrobConfig.audienceRatingService,
          onPriorityApplied = { chosen, movie ->
            if (chosen == MoviePriority.COMPLETED) {
              openRateMovie(movie)
            } else {
              Toast.makeText(requireContext(), "Updated \"${movie.title}\" -> ${chosen.label}", Toast.LENGTH_SHORT).show()
            }
            reloadAllData(forceMetadata = false)
          },
          onPinToggled = {
            reloadAllData(forceMetadata = false)
          },
          onOpenFullMoviePage = { movie -> openMovieDetails(movie) },
          onMatchFixed = {
            reloadAllData(forceMetadata = false)
          },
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
            reloadAllData(forceMetadata = false)
          }
          .setNegativeButton(BaseR.string.textCancel, null)
          .show()
      },
    )

    with(binding.pageBrowse) {
      browseRecycler.layoutManager = LinearLayoutManager(requireContext())
      browseRecycler.adapter = browseAdapter
      browseFastScroller.attachToRecyclerView(browseRecycler)

      browseSearchInput.doAfterTextChanged { editable ->
        browseQuery = editable?.toString().orEmpty()
        browseSearchClearBtn.visibleIf(browseQuery.isNotEmpty())
        renderBrowseList()
      }

      browseSearchClearBtn.onClick {
        browseSearchInput.setText("")
      }

      browseFilter = when (scrobConfig.moviesBrowseFilterMode) {
        "WATCH_NOW" -> BrowseFilterMode.WATCH_NOW
        "HIDE_UNRELEASED" -> BrowseFilterMode.HIDE_UNRELEASED
        else -> BrowseFilterMode.ALL
      }
      browsePriorityFilter = when (scrobConfig.moviesBrowsePriorityFilter) {
        "HIGH" -> MoviePriority.HIGH
        "MEDIUM" -> MoviePriority.MEDIUM
        "LOW" -> MoviePriority.LOW
        else -> null
      }
      browseMinAudienceRating = scrobConfig.moviesBrowseMinRating

      val initialChipId = when (browseFilter) {
        BrowseFilterMode.WATCH_NOW -> R.id.chipBrowseWatchNow
        BrowseFilterMode.HIDE_UNRELEASED -> R.id.chipBrowseHideUnreleased
        else -> R.id.chipBrowseAll
      }
      browseFilterChips.check(initialChipId)

      browseFilterChips.setOnCheckedStateChangeListener { _, checkedIds ->
        browseFilter = when (checkedIds.firstOrNull()) {
          R.id.chipBrowseWatchNow -> BrowseFilterMode.WATCH_NOW
          R.id.chipBrowseHideUnreleased -> BrowseFilterMode.HIDE_UNRELEASED
          else -> BrowseFilterMode.ALL
        }
        scrobConfig.moviesBrowseFilterMode = when (browseFilter) {
          BrowseFilterMode.WATCH_NOW -> "WATCH_NOW"
          BrowseFilterMode.HIDE_UNRELEASED -> "HIDE_UNRELEASED"
          else -> "ALL"
        }
        renderBrowseList()
      }

      fun updatePrioChip() {
        val active = browsePriorityFilter != null || browseMinAudienceRating > 0
        chipBrowseHigh.text = ShowboxdMoviesHelper.formatPriorityRatingChipLabel(
          priority = browsePriorityFilter,
          minRating = browseMinAudienceRating,
          service = scrobConfig.audienceRatingService,
        )
        chipBrowseHigh.setChipBackgroundColorResource(
          if (active) BaseR.color.showboxd_chip_checked_bg else BaseR.color.showboxd_chip_unchecked_bg,
        )
        chipBrowseHigh.setChipStrokeColorResource(
          if (active) BaseR.color.showboxd_chip_checked_stroke else BaseR.color.showboxd_chip_unchecked_stroke,
        )
        chipBrowseHigh.setTextColor(
          ContextCompat.getColor(
            requireContext(),
            if (active) BaseR.color.showboxd_chip_checked_text else BaseR.color.showboxd_chip_unchecked_text,
          ),
        )
      }
      updatePrioChip()
      chipBrowseHigh.onClick {
        ShowboxdMoviesHelper.showPriorityAndRatingFilterDialog(
          context = requireContext(),
          currentPriority = browsePriorityFilter,
          currentMinRating = browseMinAudienceRating,
          ratingService = scrobConfig.audienceRatingService,
        ) { chosenPriority, chosenMinRating ->
          browsePriorityFilter = chosenPriority
          browseMinAudienceRating = chosenMinRating
          scrobConfig.moviesBrowsePriorityFilter = chosenPriority?.name ?: "ALL"
          scrobConfig.moviesBrowseMinRating = chosenMinRating
          updatePrioChip()
          renderBrowseList()
        }
      }
    }
  }

  private fun setupAddPage() {
    binding.pageAdd.configure(
      repository = scrobSyncRepository,
      coroutineScope = viewLifecycleOwner.lifecycleScope,
      defaultMediaType = "movie",
      moviesOnly = false,
      onMovieAdded = { reloadAllData(forceMetadata = false) },
      onShowAdded = { reloadAllData(forceMetadata = false) },
      onOpenExistingMovie = { movie -> openMovieDetails(movie) },
      onOpenExistingShow = { show -> openShowDetails(show) },
    )
  }

  private fun setupInsets() {
    binding.progressMoviesRoot.doOnApplyWindowInsets { view, insets, _, _ ->
      val tabletOffset = if (isTablet) dimenToPx(BaseR.dimen.spaceMedium) else 0
      val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars())
      view.updatePadding(
        top = sys.top + tabletOffset,
        bottom = sys.bottom + dimenToPx(BaseR.dimen.bottomNavigationHeightPadded),
      )
    }
  }

  private fun reloadAllData(forceMetadata: Boolean) {
    if (view == null || !isAdded) return
    loadJob?.cancel()
    loadJob = viewLifecycleOwner.lifecycleScope.launch {
      if (allWatchlistEntries.isEmpty() && view != null && isAdded) {
        binding.pageTonight.tonightProgress.visibility = View.VISIBLE
      }
      try {
        allWatchlistEntries = scrobSyncRepository.loadWatchlistMovieEntries(forceRefreshMetadata = forceMetadata)
        if (view == null || !isAdded) return@launch
        rebuildTonightAndBrowse()
        binding.pageTonight.tonightProgress.visibility = View.GONE
      } catch (e: CancellationException) {
        throw e
      } catch (e: Throwable) {
        Timber.e(e, "Failed to reload movies data")
      } finally {
        if (view != null && isAdded) {
          binding.pageTonight.tonightProgress.visibility = View.GONE
        }
      }
    }
  }

  private fun rebuildTonightAndBrowse() {
    tonightTop5 = scrobSyncRepository.buildTonightTop5(allWatchlistEntries)
    val count = tonightTop5.size
    with(binding.pageTonight) {
      tonightEmptyContainer.visibleIf(count == 0)
      tonightCarouselFrame.visibleIf(count > 0)
      tonightInfoContainer.visibleIf(count > 0)
      tonightPrevBtn.visibleIf(count > 1)
      tonightNextBtn.visibleIf(count > 1)

      tonightAdapter?.submitList(tonightTop5)
      if (count > 0) {
        currentTonightRealIndex = currentTonightRealIndex.coerceIn(0, count - 1)
        val centerStart = ((Int.MAX_VALUE / 2) - ((Int.MAX_VALUE / 2) % count)) + currentTonightRealIndex
        tonightCarouselRecycler.scrollToPosition(centerStart)
        renderTonightFocusedMeta()
      }

      val highWatchNowCount = allWatchlistEntries.count {
        it.priority == MoviePriority.HIGH && it.isWatchNow
      }
      tonightRandomHighBtn.text = "🎲 All High ($highWatchNowCount)"
    }
    renderBrowseList()
  }

  private fun renderTonightFocusedMeta() {
    val count = tonightTop5.size
    if (count == 0) return
    val idx = currentTonightRealIndex.coerceIn(0, count - 1)
    val entry = tonightTop5[idx]

    with(binding.pageTonight) {
      tonightTitle.text = ShowboxdMoviesHelper.titleWithYear(entry)
      val score = ShowboxdMoviesHelper.resolveAudienceScore(scrobConfig.audienceRatingService, entry)
      val hasScore = score.isNotEmpty()
      val hasNetflix = entry.enriched.isNetflix
      tonightMetaRow.visibleIf(hasScore || hasNetflix)
      tonightPopcornIcon.visibleIf(hasScore)
      tonightScoreText.visibleIf(hasScore)
      tonightScoreText.text = score
      tonightNetflixText.visibleIf(hasNetflix)
      (tonightNetflixText.layoutParams as? LinearLayout.LayoutParams)?.marginStart =
        if (hasScore) (8 * resources.displayMetrics.density).toInt() else 0

      val density = resources.displayMetrics.density
      if (tonightDotsRow.childCount != count) {
        tonightDotsRow.removeAllViews()
        val dotH = (7 * density).toInt()
        val dotMargin = (3 * density).toInt()
        repeat(count) {
          val dot = View(requireContext()).apply {
            layoutParams = LinearLayout.LayoutParams((7 * density).toInt(), dotH).apply {
              setMargins(dotMargin, 0, dotMargin, 0)
            }
            setBackgroundResource(R.drawable.bg_pill_gray)
          }
          tonightDotsRow.addView(dot)
        }
      }
      for (i in 0 until count) {
        val dot = tonightDotsRow.getChildAt(i) ?: continue
        val isActive = i == idx
        val targetW = ((if (isActive) 20 else 7) * density).toInt()
        val lp = dot.layoutParams as? LinearLayout.LayoutParams
        if (lp != null && lp.width != targetW) {
          lp.width = targetW
          dot.layoutParams = lp
        }
        dot.backgroundTintList = ColorStateList.valueOf(
          if (isActive) Color.parseColor("#B97A18") else Color.parseColor("#6E6A63"),
        )
      }

      val currentThumbStates = tonightTop5.map { it.movie.traktId }
      if (renderedThumbStates != currentThumbStates || tonightThumbsRow.childCount != count) {
        renderedThumbStates = currentThumbStates
        tonightThumbsRow.removeAllViews()
        val thumbW = (40 * density).toInt()
        val thumbH = (58 * density).toInt()
        val thumbMargin = (4 * density).toInt()
        tonightTop5.forEachIndexed { i, item ->
          val wrapper = android.widget.FrameLayout(requireContext()).apply {
            layoutParams = LinearLayout.LayoutParams(thumbW, thumbH).apply {
              setMargins(thumbMargin, 0, thumbMargin, 0)
            }
            setOnClickListener { jumpTonightToRealIndex(i) }
          }
          val img = ImageView(requireContext()).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundResource(BaseR.drawable.bg_media_view_placeholder)
            layoutParams = android.widget.FrameLayout.LayoutParams(
              android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
              android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
            )
          }
          val poster = ShowboxdMoviesHelper.resolvePosterUrl(item.enriched.posterUrl)
          if (poster.isNotBlank()) {
            Glide.with(img).load(poster).centerCrop().into(img)
          }
          wrapper.addView(img)
          tonightThumbsRow.addView(wrapper)
        }
      }
      for (i in 0 until tonightThumbsRow.childCount) {
        val img = tonightThumbsRow.getChildAt(i) ?: continue
        val isActive = i == idx
        img.alpha = if (isActive) 1.0f else 0.55f
        val targetScale = if (isActive) 1.06f else 1.0f
        img.scaleX = targetScale
        img.scaleY = targetScale
      }
    }
  }

  private fun renderBrowseList() {
    val filtered = ShowboxdMoviesHelper.filterAndSortBrowse(
      allEntries = allWatchlistEntries,
      query = browseQuery,
      filterMode = browseFilter,
      priorityFilter = browsePriorityFilter,
      minAudienceRating = browseMinAudienceRating,
      ratingService = scrobConfig.audienceRatingService,
      sortMode = scrobConfig.browseSortMode,
    )
    browseAdapter?.submitList(filtered)

    val highCount = allWatchlistEntries.count { it.priority == MoviePriority.HIGH }
    val newCount = allWatchlistEntries.count { it.enriched.stage == LifecycleStage.NEW_RELEASE }

    with(binding.pageBrowse) {
      browseSummaryText.text = "${filtered.size} shown · $highCount High · $newCount New releases"
      browseEmptyText.visibleIf(filtered.isEmpty())
      browseFastScroller.refresh()
    }
  }

  private fun openRateMovie(movie: Movie) {
    setFragmentResultListener(NavigationArgs.REQUEST_RATING) { _, _ ->
      clearFragmentResultListener(NavigationArgs.REQUEST_RATING)
      reloadAllData(forceMetadata = false)
    }
    val bundle = RatingsBottomSheet.createBundle(
      id = movie.ids.trakt,
      type = RatingsBottomSheet.Options.Type.MOVIE,
      isNewWatchLog = true,
    )
    navigateToSafe(R.id.actionProgressMoviesFragmentToRating, bundle)
  }

  private fun triggerSyncNow() {
    if (view == null || !isAdded) return
    if (scrobConfig.isScrobConfigured) {
      ScrobSyncWorker.scheduleOneOff(
        workManager = workManager,
        forceReplace = false,
        isSilent = false,
        quickMode = false,
        enrichWatchlist = true,
      )
    } else {
      binding.progressMoviesSwipeRefresh.isRefreshing = false
      navigateToSafe(R.id.actionProgressMoviesFragmentToSettingsFragment)
    }
  }

  override fun setupBackPressed() {
    val dispatcher = requireActivity().onBackPressedDispatcher
    dispatcher.addCallback(viewLifecycleOwner) {
      if (currentTab != TAB_TONIGHT) {
        selectTab(TAB_TONIGHT)
      } else {
        isEnabled = false
        activity?.onBackPressed()
      }
    }
  }

  fun openMovieDetails(movie: Movie) {
    hideNavigation()
    val bundle = bundleOf(NavigationArgs.ARG_MOVIE_ID to movie.ids.trakt.id)
    navigateToSafe(R.id.actionProgressMoviesFragmentToMovieDetailsFragment, bundle)
  }

  fun openShowDetails(show: Show) {
    hideNavigation()
    val bundle = bundleOf(NavigationArgs.ARG_SHOW_ID to show.traktId)
    navigateToSafe(R.id.actionProgressMoviesFragmentToShowDetailsFragment, bundle)
  }

  fun openMovieMenu(
    movie: Movie,
    showPinButtons: Boolean = true,
  ) {
    setFragmentResultListener(NavigationArgs.REQUEST_ITEM_MENU) { requestKey, _ ->
      if (requestKey == NavigationArgs.REQUEST_ITEM_MENU) {
        reloadAllData(forceMetadata = false)
      }
      clearFragmentResultListener(NavigationArgs.REQUEST_ITEM_MENU)
    }
    val bundle = ContextMenuBottomSheet.createBundle(movie.ids.trakt, showPinButtons)
    navigateToSafe(R.id.actionProgressMoviesFragmentToItemMenu, bundle)
  }

  fun openDateSelectionDialog(movie: Movie) {
    setFragmentResultListener(REQUEST_DATE_SELECTION) { _, bundle ->
      when (
        val result = bundle.requireParcelable<Result>(
          DateSelectionBottomSheet.RESULT_DATE_SELECTION,
        )
      ) {
        is Result.Now -> viewModel.setWatchedMovie(movie, null)
        is Result.CustomDate -> viewModel.setWatchedMovie(movie, result.date)
        is Result.ReleaseDate -> viewModel.setWatchedMovie(movie, result.date)
      }
    }
    val options = DateSelectionBottomSheet.createBundle(
      movie.released?.atStartOfDay(java.time.ZoneId.systemDefault()),
    )
    navigateToSafe(R.id.actionProgressMoviesFragmentToDateSelection, options)
  }

  fun openTraktSync() {
    hideNavigation()
    navigateToSafe(R.id.actionProgressMoviesFragmentToTraktSyncFragment)
  }

  fun toggleCalendarMode() {
    viewModel.toggleCalendarMode()
  }

  fun resetTranslations(duration: Long = 225L) {
    if (view == null) return
  }

  override fun onShowsMoviesSyncFinished() = reloadAllData(forceMetadata = false)

  override fun onTabReselected() {
    if (view == null) return
    val next = (currentTab + 1) % 3
    selectTab(next)
  }
}
