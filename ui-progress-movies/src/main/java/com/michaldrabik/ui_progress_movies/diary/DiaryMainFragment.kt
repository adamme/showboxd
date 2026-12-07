package com.michaldrabik.ui_progress_movies.diary

import android.os.Bundle
import android.view.View
import androidx.activity.addCallback
import androidx.core.content.ContextCompat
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
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.michaldrabik.data_remote.scrob.ScrobConfigProvider
import com.michaldrabik.repository.scrob.DiaryEntry
import com.michaldrabik.repository.scrob.DiaryEntryType
import com.michaldrabik.repository.scrob.DiaryFilter
import com.michaldrabik.repository.scrob.ScrobSyncRepository
import com.michaldrabik.ui_base.BaseFragment
import com.michaldrabik.ui_base.common.OnShowsMoviesSyncedListener
import com.michaldrabik.ui_base.common.OnTabReselectedListener
import com.michaldrabik.ui_base.common.sheets.ratings.RatingsBottomSheet
import com.michaldrabik.ui_base.scrob.ScrobSyncWorker
import com.michaldrabik.ui_base.utilities.extensions.dimenToPx
import com.michaldrabik.ui_base.utilities.extensions.doOnApplyWindowInsets
import com.michaldrabik.ui_base.utilities.extensions.fadeIn
import com.michaldrabik.ui_base.utilities.extensions.gone
import com.michaldrabik.ui_base.utilities.extensions.hideKeyboard
import com.michaldrabik.ui_base.utilities.extensions.navigateToSafe
import com.michaldrabik.ui_base.utilities.extensions.onClick
import com.michaldrabik.ui_base.utilities.extensions.showKeyboard
import com.michaldrabik.ui_base.utilities.extensions.visible
import com.michaldrabik.ui_base.utilities.extensions.visibleIf
import com.michaldrabik.ui_base.utilities.viewBinding
import com.michaldrabik.ui_model.Movie
import com.michaldrabik.ui_model.Show
import com.michaldrabik.ui_navigation.java.NavigationArgs
import com.michaldrabik.ui_progress_movies.R
import com.michaldrabik.ui_progress_movies.databinding.FragmentDiaryMainBinding
import com.michaldrabik.ui_progress_movies.main.RewindCardsAdapter
import dagger.Lazy
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject
import com.michaldrabik.ui_base.R as BaseR

@AndroidEntryPoint
class DiaryMainFragment :
  BaseFragment<DiaryMainViewModel>(R.layout.fragment_diary_main),
  OnShowsMoviesSyncedListener,
  OnTabReselectedListener {

  companion object {
    private const val ARG_DIARY_TAB = "ARG_SHOWBOXD_DIARY_SUBTAB"
    private const val TAB_ALL = 0
    private const val TAB_MOVIES = 1
    private const val TAB_SHOWS = 2
    private const val TAB_REWIND = 3
  }

  override val navigationId = R.id.diaryMainFragment

  override val viewModel by viewModels<DiaryMainViewModel>()
  private val binding by viewBinding(FragmentDiaryMainBinding::bind)

  @Inject lateinit var scrobSyncRepository: ScrobSyncRepository
  @Inject lateinit var scrobConfig: ScrobConfigProvider
  @Inject lateinit var workManager: Lazy<WorkManager>

  private var currentTab = TAB_ALL
  private var diaryFilter = DiaryFilter.ALL
  private var isRatingFilterActive = false
  private var isSearching = false
  private var cachedEntries: List<DiaryEntry> = emptyList()
  private var rewindsLoaded = false
  private var rewindAdapter: RewindCardsAdapter? = null
  private var loadJob: Job? = null
  private var rewindJob: Job? = null
  private var backfillJob: Job? = null

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val argTab = arguments?.getInt(ARG_DIARY_TAB, -1)?.takeIf { it in TAB_ALL..TAB_REWIND }
    if (argTab != null) {
      arguments?.remove(ARG_DIARY_TAB)
    }
    currentTab = argTab
      ?: savedInstanceState?.getInt(ARG_DIARY_TAB, TAB_ALL)?.coerceIn(TAB_ALL, TAB_REWIND)
      ?: TAB_ALL
  }

  override fun onViewCreated(
    view: View,
    savedInstanceState: Bundle?,
  ) {
    super.onViewCreated(view, savedInstanceState)
    rewindsLoaded = false
    scrobSyncRepository.peekCachedDiaryEntries()?.let { cached ->
      cachedEntries = cached
    }
    setupHeader()
    setupDiaryView()
    setupRewindPage()
    scrobSyncRepository.peekCachedRewinds()?.let { cachedRw ->
      rewindsLoaded = true
      rewindAdapter?.submitList(cachedRw)
      binding.pageDiaryRewind.rewindEmptyContainer.visibleIf(cachedRw.isEmpty())
    }
    setupTabs()
    setupInsets()
    selectTab(currentTab)
    view.post { consumePendingRateSheetArgument() }

    viewLifecycleOwner.lifecycleScope.launch {
      viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
        launch {
          scrobSyncRepository.syncVersion.drop(1).collect {
            if (view == null || !isAdded) return@collect
            rewindsLoaded = false
            reloadDiary(force = true)
          }
        }
      }
    }

    viewLifecycleOwner.lifecycleScope.launch {
      delay(1_500)
      if (view == null || !isAdded) return@launch
      workManager.get().getWorkInfosByTagLiveData(ScrobSyncWorker.TAG_MANUAL).observe(viewLifecycleOwner) { works ->
        if (view == null || !isAdded) return@observe
        val running = works.any { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED }
        binding.diarySyncProgress.visibleIf(running && !binding.diarySwipeRefresh.isRefreshing)
        if (!running) {
          binding.diarySwipeRefresh.isRefreshing = false
        }
      }
    }
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    outState.putInt(ARG_DIARY_TAB, currentTab)
  }

  override fun onResume() {
    super.onResume()
    showNavigation()
    val argTab = arguments?.getInt(ARG_DIARY_TAB, -1)?.takeIf { it in TAB_ALL..TAB_REWIND }
    if (argTab != null) {
      arguments?.remove(ARG_DIARY_TAB)
      selectTab(argTab)
    }
    reloadDiary(force = false)
    consumePendingRateSheetArgument()
  }

  private fun consumePendingRateSheetArgument() {
    if (view == null || !isAdded) return
    @Suppress("DEPRECATION")
    val pendingOptions = arguments?.getParcelable<RatingsBottomSheet.Options>(NavigationArgs.ARG_OPTIONS) ?: return
    arguments?.remove(NavigationArgs.ARG_OPTIONS)
    setFragmentResultListener(NavigationArgs.REQUEST_RATING) { _, _ ->
      clearFragmentResultListener(NavigationArgs.REQUEST_RATING)
      reloadDiary(force = true)
    }
    navigateToSafe(R.id.actionDiaryMainFragmentToRating, bundleOf(NavigationArgs.ARG_OPTIONS to pendingOptions))
  }

  override fun onDestroyView() {
    loadJob?.cancel()
    loadJob = null
    rewindJob?.cancel()
    rewindJob = null
    backfillJob?.cancel()
    backfillJob = null
    rewindAdapter = null
    super.onDestroyView()
  }

  private fun setupHeader() {
    with(binding) {
      diaryLogWatchBtn.onClick {
        diaryMasterView.showQuickLogDialog(
          repository = scrobSyncRepository,
          scope = viewLifecycleOwner.lifecycleScope,
          onRateMovie = { movie -> openRateNewMovie(movie) },
          onOpenShow = { show -> openShowDetails(show) },
        )
      }
      diarySearchBtn.onClick {
        if (!isSearching) enterSearch() else exitSearch()
      }
      diarySearchLocalView.onCloseClickListener = { exitSearch() }
      diarySearchLocalView.binding.searchViewLocalInput.doAfterTextChanged { editable ->
        binding.diaryMasterView.setSearchQuery(editable?.toString().orEmpty())
      }
      diaryStatsBtn.onClick {
        hideNavigation()
        exitSearch()
        navigateToSafe(R.id.actionDiaryMainFragmentToStatisticsFragment)
      }
      diarySettingsBtn.onClick {
        hideNavigation()
        exitSearch()
        navigateToSafe(R.id.actionDiaryMainFragmentToSettingsFragment)
      }
      diarySwipeRefresh.setOnRefreshListener { triggerSyncNow() }
      diarySwipeRefresh.setOnChildScrollUpCallback { _, _ ->
        when (currentTab) {
          TAB_REWIND -> pageDiaryRewind.rewindRecycler.canScrollVertically(-1)
          else -> diaryMasterView.getRecycler().canScrollVertically(-1)
        }
      }
    }
  }

  private fun setupTabs() {
    with(binding) {
      diaryMainTabChips.setOnCheckedStateChangeListener { _, checkedIds ->
        val next = when (checkedIds.firstOrNull()) {
          R.id.chipDiaryTabMovies -> TAB_MOVIES
          R.id.chipDiaryTabShows -> TAB_SHOWS
          R.id.chipDiaryTabRewind -> TAB_REWIND
          else -> TAB_ALL
        }
        selectTab(next)
      }
      chipDiaryMainRatingFilter.onClick { diaryMasterView.openRatingFilterDialog() }
      chipDiaryMainResetFilter.onClick { diaryMasterView.resetRatingAndHeartFilters() }
    }
  }

  private fun selectTab(tabIndex: Int) {
    currentTab = tabIndex
    with(binding) {
      when (tabIndex) {
        TAB_MOVIES -> if (!chipDiaryTabMovies.isChecked) chipDiaryTabMovies.isChecked = true
        TAB_SHOWS -> if (!chipDiaryTabShows.isChecked) chipDiaryTabShows.isChecked = true
        TAB_REWIND -> if (!chipDiaryTabRewind.isChecked) chipDiaryTabRewind.isChecked = true
        else -> if (!chipDiaryTabAll.isChecked) chipDiaryTabAll.isChecked = true
      }

      val isRewind = tabIndex == TAB_REWIND
      diaryMasterView.visibleIf(!isRewind)
      pageDiaryRewind.root.visibleIf(isRewind)
      diaryLogWatchBtn.visibleIf(!isRewind)
      diarySearchBtn.visibleIf(!isRewind)
      chipDiaryMainRatingFilter.visibleIf(!isRewind)
      chipDiaryMainResetFilter.visibleIf(!isRewind && isRatingFilterActive)
      if (isRewind && isSearching) {
        exitSearch()
      }

      if (!isRewind) {
        val nextFilter = when (tabIndex) {
          TAB_MOVIES -> DiaryFilter.MOVIES
          TAB_SHOWS -> DiaryFilter.SHOWS
          else -> DiaryFilter.ALL
        }
        diaryFilter = nextFilter
        if (cachedEntries.isNotEmpty()) {
          diaryMasterView.render(cachedEntries, diaryFilter, isLoading = false)
        }
      } else if (!rewindsLoaded) {
        loadRewindsIfNeeded()
      }
    }
  }

  private fun setupDiaryView() {
    binding.diaryMasterView.setExternalFilterBarEnabled(true)
    binding.diaryMasterView.onRatingFilterUiChanged = { label, active ->
      isRatingFilterActive = active
      with(binding) {
        chipDiaryMainRatingFilter.text = label
        chipDiaryMainRatingFilter.setChipBackgroundColorResource(
          if (active) BaseR.color.showboxd_chip_checked_bg else BaseR.color.showboxd_chip_unchecked_bg,
        )
        chipDiaryMainRatingFilter.setChipStrokeColorResource(
          if (active) BaseR.color.showboxd_chip_checked_stroke else BaseR.color.showboxd_chip_unchecked_stroke,
        )
        chipDiaryMainRatingFilter.setTextColor(
          ContextCompat.getColor(
            requireContext(),
            if (active) BaseR.color.showboxd_chip_checked_text else BaseR.color.showboxd_chip_unchecked_text,
          ),
        )
        chipDiaryMainResetFilter.visibleIf(active && currentTab != TAB_REWIND)
      }
    }
    binding.diaryMasterView.configure(
      onFilterChanged = { filter ->
        diaryFilter = filter
        if (cachedEntries.isNotEmpty()) {
          binding.diaryMasterView.render(cachedEntries, diaryFilter, isLoading = false)
        } else {
          reloadDiary()
        }
      },
      onEntryRateClick = { entry -> openRateDiaryEntry(entry) },
      onEntryDetailsClick = { entry -> openDiaryDetails(entry) },
      onHeartToggle = { entry -> toggleDiaryHeart(entry) },
      onLogWatchClick = {
        binding.diaryMasterView.showQuickLogDialog(
          repository = scrobSyncRepository,
          scope = viewLifecycleOwner.lifecycleScope,
          onRateMovie = { movie -> openRateNewMovie(movie) },
          onOpenShow = { show -> openShowDetails(show) },
        )
      },
    )
  }

  private fun setupRewindPage() {
    rewindAdapter = RewindCardsAdapter(
      onPosterClick = { item ->
        item.movie?.let { openMovieDetails(it) }
        item.show?.let { openShowDetails(it) }
      },
    )
    with(binding.pageDiaryRewind) {
      rewindRecycler.layoutManager = LinearLayoutManager(requireContext())
      rewindRecycler.adapter = rewindAdapter
      rewindRecycler.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
        rewindAdapter?.updateViewport(v.width, v.height)
      }
    }
  }

  private fun setupInsets() {
    binding.diaryMainRoot.doOnApplyWindowInsets { view, insets, _, _ ->
      val tabletOffset = if (isTablet) dimenToPx(BaseR.dimen.spaceMedium) else 0
      val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars())
      view.updatePadding(
        top = sys.top + tabletOffset,
        bottom = sys.bottom + dimenToPx(BaseR.dimen.bottomNavigationHeightPadded),
      )
    }
  }

  private fun loadRewindsIfNeeded() {
    if (view == null || !isAdded) return
    rewindJob?.cancel()
    rewindJob = viewLifecycleOwner.lifecycleScope.launch {
      runCatching {
        val rewinds = scrobSyncRepository.peekCachedRewinds() ?: scrobSyncRepository.computeRewinds()
        if (view == null || !isAdded) return@launch
        rewindsLoaded = true
        rewindAdapter?.submitList(rewinds)
        binding.pageDiaryRewind.rewindEmptyContainer.visibleIf(rewinds.isEmpty())
      }.onFailure { if (it !is CancellationException) Timber.w(it, "Failed to compute Rewinds") }
    }
  }

  private fun reloadDiary(force: Boolean = true) {
    if (view == null || !isAdded) return
    if (!force && cachedEntries.isNotEmpty() && scrobSyncRepository.isDiaryCacheFresh()) {
      if (currentTab == TAB_REWIND && !rewindsLoaded) {
        loadRewindsIfNeeded()
      }
      return
    }
    loadJob?.cancel()
    loadJob = viewLifecycleOwner.lifecycleScope.launch {
      try {
        val entries = scrobSyncRepository.loadMasterDiaryEntries(DiaryFilter.ALL)
        if (view == null || !isAdded) return@launch
        val changed = cachedEntries.size != entries.size ||
          cachedEntries.indices.any { i -> !cachedEntries[i].hasSameUiContent(entries[i]) }
        cachedEntries = entries
        if (changed || binding.diaryMasterView.getRecycler().adapter?.itemCount == 0) {
          com.michaldrabik.ui_base.common.views.ShowboxdMasterDiaryView.prewarmDefaultRows(entries)
          binding.diaryMasterView.render(entries, diaryFilter, isLoading = false)
        }

        if (currentTab == TAB_REWIND) {
          loadRewindsIfNeeded()
        }
        backfillJob?.cancel()
        backfillJob = viewLifecycleOwner.lifecycleScope.launch {
          delay(5_000)
          scrobSyncRepository.triggerAudienceScoreBackfill()
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Throwable) {
        Timber.e(e, "Failed to reload top-level Diary and Rewind")
      }
    }
  }

  private fun openRateNewMovie(movie: Movie) {
    setFragmentResultListener(NavigationArgs.REQUEST_RATING) { _, _ ->
      clearFragmentResultListener(NavigationArgs.REQUEST_RATING)
      reloadDiary()
    }
    val bundle = RatingsBottomSheet.createBundle(
      id = movie.ids.trakt,
      type = RatingsBottomSheet.Options.Type.MOVIE,
      isNewWatchLog = true,
    )
    navigateToSafe(R.id.actionDiaryMainFragmentToRating, bundle)
  }

  private fun openRateDiaryEntry(entry: DiaryEntry) {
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
    setFragmentResultListener(NavigationArgs.REQUEST_RATING) { _, _ ->
      clearFragmentResultListener(NavigationArgs.REQUEST_RATING)
      reloadDiary()
    }
    navigateToSafe(R.id.actionDiaryMainFragmentToRating, bundle)
  }

  private fun openDiaryDetails(entry: DiaryEntry) {
    when (entry.type) {
      DiaryEntryType.MOVIE -> entry.movie?.let { openMovieDetails(it) }
      DiaryEntryType.SEASON -> entry.show?.let { openShowDetails(it) }
    }
  }

  private fun toggleDiaryHeart(entry: DiaryEntry) {
    if (view == null || !isAdded) return
    viewLifecycleOwner.lifecycleScope.launch {
      try {
        val (tmdbId, mediaType) = when (entry.type) {
          DiaryEntryType.MOVIE -> (entry.movie?.ids?.tmdb?.id ?: 0L) to "movie"
          DiaryEntryType.SEASON -> (entry.show?.ids?.tmdb?.id ?: 0L) to "series"
        }
        if (tmdbId > 0L) {
          scrobSyncRepository.toggleHeart(tmdbId, mediaType)
          if (view != null && isAdded) reloadDiary()
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Throwable) {
        Timber.e(e, "Failed to toggle diary heart")
      }
    }
  }

  private fun openMovieDetails(movie: Movie) {
    hideNavigation()
    val bundle = bundleOf(NavigationArgs.ARG_MOVIE_ID to movie.ids.trakt.id)
    navigateToSafe(R.id.actionDiaryMainFragmentToMovieDetailsFragment, bundle)
  }

  private fun openShowDetails(show: Show) {
    hideNavigation()
    val bundle = bundleOf(NavigationArgs.ARG_SHOW_ID to show.traktId)
    navigateToSafe(R.id.actionDiaryMainFragmentToShowDetailsFragment, bundle)
  }

  private fun triggerSyncNow() {
    if (view == null || !isAdded) return
    if (scrobConfig.isScrobConfigured) {
      val wm = workManager.get()
      ScrobSyncWorker.scheduleOneOff(
        workManager = wm,
        forceReplace = false,
        isSilent = false,
        quickMode = false,
        enrichWatchlist = true,
      )
    } else {
      binding.diarySwipeRefresh.isRefreshing = false
      navigateToSafe(R.id.actionDiaryMainFragmentToSettingsFragment)
    }
  }

  private fun enterSearch() {
    if (view == null || isSearching) return
    isSearching = true
    with(binding) {
      diarySearchLocalView.fadeIn(150)
      with(diarySearchLocalView.binding.searchViewLocalInput) {
        setText("")
        visible()
        showKeyboard()
        requestFocus()
      }
    }
  }

  private fun exitSearch() {
    if (view == null || !isSearching) return
    isSearching = false
    with(binding) {
      diarySearchLocalView.gone()
      with(diarySearchLocalView.binding.searchViewLocalInput) {
        setText("")
        gone()
        hideKeyboard()
        clearFocus()
      }
      diaryMasterView.setSearchQuery("")
    }
  }

  override fun setupBackPressed() {
    val dispatcher = requireActivity().onBackPressedDispatcher
    dispatcher.addCallback(viewLifecycleOwner) {
      if (isSearching) {
        exitSearch()
      } else if (currentTab != TAB_ALL) {
        selectTab(TAB_ALL)
      } else {
        isEnabled = false
        activity?.onBackPressed()
      }
    }
  }

  override fun onShowsMoviesSyncFinished() = reloadDiary()

  override fun onTabReselected() {
    if (view == null) return
    val next = (currentTab + 1) % 4
    selectTab(next)
  }
}
