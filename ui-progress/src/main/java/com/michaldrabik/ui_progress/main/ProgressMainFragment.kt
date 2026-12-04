package com.michaldrabik.ui_progress.main

import android.os.Bundle
import android.view.View
import androidx.activity.addCallback
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.clearFragmentResultListener
import androidx.fragment.app.setFragmentResultListener
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.viewpager.widget.ViewPager
import com.google.android.material.tabs.TabLayout
import com.michaldrabik.repository.scrob.ScrobSyncRepository
import com.michaldrabik.repository.scrob.UnprioritizedShowEntry
import com.michaldrabik.ui_base.BaseFragment
import com.michaldrabik.ui_base.common.OnScrollResetListener
import com.michaldrabik.ui_base.common.OnSearchClickListener
import com.michaldrabik.ui_base.common.OnShowsMoviesSyncedListener
import com.michaldrabik.ui_base.common.OnTabReselectedListener
import com.michaldrabik.ui_base.common.sheets.context_menu.ContextMenuBottomSheet
import com.michaldrabik.ui_base.common.sheets.date_selection.DateSelectionBottomSheet
import com.michaldrabik.ui_base.common.sheets.date_selection.DateSelectionBottomSheet.Companion.REQUEST_DATE_SELECTION
import com.michaldrabik.ui_base.common.sheets.date_selection.DateSelectionBottomSheet.Companion.RESULT_DATE_SELECTION
import com.michaldrabik.ui_base.common.sheets.date_selection.DateSelectionBottomSheet.Result
import com.michaldrabik.ui_base.common.sheets.ratings.RatingsBottomSheet
import com.michaldrabik.ui_base.common.views.ShowboxdShowPrioritizerDialog
import com.michaldrabik.ui_base.scrob.ShowboxdNotificationHelper
import com.michaldrabik.ui_base.utilities.events.Event
import com.michaldrabik.ui_base.utilities.extensions.add
import com.michaldrabik.ui_base.utilities.extensions.dimenToPx
import com.michaldrabik.ui_base.utilities.extensions.doOnApplyWindowInsets
import com.michaldrabik.ui_base.utilities.extensions.enableUi
import com.michaldrabik.ui_base.utilities.extensions.fadeIn
import com.michaldrabik.ui_base.utilities.extensions.fadeOut
import com.michaldrabik.ui_base.utilities.extensions.gone
import com.michaldrabik.ui_base.utilities.extensions.hideKeyboard
import com.michaldrabik.ui_base.utilities.extensions.launchAndRepeatStarted
import com.michaldrabik.ui_base.utilities.extensions.navigateToSafe
import com.michaldrabik.ui_base.utilities.extensions.nextPage
import com.michaldrabik.ui_base.utilities.extensions.onClick
import com.michaldrabik.ui_base.utilities.extensions.requireParcelable
import com.michaldrabik.ui_base.utilities.extensions.showKeyboard
import com.michaldrabik.ui_base.utilities.extensions.visible
import com.michaldrabik.ui_base.utilities.extensions.visibleIf
import com.michaldrabik.ui_base.utilities.viewBinding
import com.michaldrabik.ui_episodes.details.EpisodeDetailsBottomSheet
import com.michaldrabik.ui_model.Episode
import com.michaldrabik.ui_model.EpisodeBundle
import com.michaldrabik.ui_model.Season
import com.michaldrabik.ui_model.Show
import com.michaldrabik.ui_my_shows.main.FollowedShowsFragment.Companion.REQUEST_MY_SHOWS_FILTERS
import com.michaldrabik.ui_my_shows.main.ShowsCollectionHost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.michaldrabik.ui_navigation.java.NavigationArgs
import com.michaldrabik.ui_navigation.java.NavigationArgs.ACTION_EPISODE_TAB_SELECTED
import com.michaldrabik.ui_navigation.java.NavigationArgs.ARG_SHOW_ID
import com.michaldrabik.ui_navigation.java.NavigationArgs.REQUEST_EPISODE_DETAILS
import com.michaldrabik.ui_navigation.java.NavigationArgs.REQUEST_ITEM_MENU
import com.michaldrabik.ui_progress.R
import com.michaldrabik.ui_progress.databinding.FragmentProgressMainBinding
import com.michaldrabik.ui_progress.main.adapters.ProgressMainAdapter
import dagger.hilt.android.AndroidEntryPoint
import java.time.ZonedDateTime
import javax.inject.Inject
import com.michaldrabik.ui_base.R as BaseR
import com.michaldrabik.ui_my_shows.R as MyShowsR

@AndroidEntryPoint
class ProgressMainFragment :
  BaseFragment<ProgressMainViewModel>(R.layout.fragment_progress_main),
  OnShowsMoviesSyncedListener,
  OnTabReselectedListener,
  ShowsCollectionHost {

  private val _collectionSearchQuery = MutableStateFlow<String?>(null)
  override val collectionSearchQuery: StateFlow<String?> = _collectionSearchQuery
  override val preloadTabs: StateFlow<Boolean> get() = viewModel.preloadTabs

  companion object {
    private const val TRANSLATION_DURATION = 225L
  }

  override val navigationId = R.id.progressMainFragment

  override val viewModel by viewModels<ProgressMainViewModel>()
  private val binding by viewBinding(FragmentProgressMainBinding::bind)

  @Inject lateinit var scrobSyncRepository: ScrobSyncRepository

  private var adapter: ProgressMainAdapter? = null

  private var currentPage = ProgressMainAdapter.PAGE_PROGRESS
  private var lastShowsSubPage = ProgressMainAdapter.PAGE_PROGRESS
  private var isSyncingTabs = false
  private var isSearching = false
  private var unprioBannerDismissed = false
  private var unprioritizedShows: List<UnprioritizedShowEntry> = emptyList()
  private var openPrioritizerOnLoad = false

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    if (arguments?.getBoolean(ShowboxdNotificationHelper.EXTRA_OPEN_SHOW_PRIORITIZER) == true) {
      openPrioritizerOnLoad = true
      arguments?.remove(ShowboxdNotificationHelper.EXTRA_OPEN_SHOW_PRIORITIZER)
    }
    savedInstanceState?.let {
      currentPage = it.getInt("ARG_PAGE", ProgressMainAdapter.PAGE_PROGRESS)
      lastShowsSubPage = it.getInt("ARG_LAST_SHOWS_SUB_PAGE", ProgressMainAdapter.PAGE_PROGRESS)
    }
  }

  override fun onViewCreated(
    view: View,
    savedInstanceState: Bundle?,
  ) {
    super.onViewCreated(view, savedInstanceState)
    setupView()
    setupPager()
    setupInsets()

    launchAndRepeatStarted(
      { viewModel.uiState.collect { render(it) } },
      { viewModel.messageFlow.collect { showSnack(it) } },
      { viewModel.eventFlow.collect { handleEvent(it) } },
      doAfterLaunch = {
        viewLifecycleOwner.lifecycleScope.launch {
          viewModel.preloadTabs.first { it }
          delay(150)
          if (view != null && isAdded) {
            binding.progressMainPager.offscreenPageLimit = ProgressMainAdapter.PAGES_COUNT
          }
          delay(350)
          withContext(Dispatchers.IO) {
            runCatching { scrobSyncRepository.prewarmMoviesAndDiary() }
          }
        }
      },
    )

    setFragmentResultListener(REQUEST_MY_SHOWS_FILTERS) { _, _ ->
      viewModel.loadProgress()
    }
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    outState.putInt("ARG_PAGE", currentPage)
    outState.putInt("ARG_LAST_SHOWS_SUB_PAGE", lastShowsSubPage)
  }

  override fun onResume() {
    super.onResume()
    showNavigation()
    viewModel.loadProgress()
  }

  override fun onPause() {
    enableUi()
    super.onPause()
  }

  override fun onDestroyView() {
    with(binding) {
      progressMainTopTabs.clearOnTabSelectedListeners()
      progressMainTabs.clearOnTabSelectedListeners()
      progressMainPager.removeOnPageChangeListener(pageChangeListener)
      progressMainPager.adapter = null
    }
    adapter = null
    super.onDestroyView()
  }

  private fun setupView() {
    with(binding) {
      progressMainSearchIcon.onClick {
        if (!isSearching) enterSearch() else exitSearch()
      }

      progressMainSettingsBtn.onClick { openSettings() }

      progressMainSearchLocalView.onCloseClickListener = { exitSearch() }

      progressMainUnprioActionBtn.onClick {
        openShowPrioritizer()
      }
      progressMainUnprioDismissBtn.onClick {
        unprioBannerDismissed = true
        progressMainUnprioBanner.gone()
      }
    }
  }

  private fun openShowPrioritizer() {
    if (unprioritizedShows.isEmpty()) return
    ShowboxdShowPrioritizerDialog.show(
      context = requireContext(),
      unprioritized = unprioritizedShows,
      repository = scrobSyncRepository,
      scope = viewLifecycleOwner.lifecycleScope,
      onOpenShow = { show -> openShowDetails(show) },
      onDone = { viewModel.loadProgress() },
    )
  }

  private fun setupPager() {
    adapter = ProgressMainAdapter(childFragmentManager, requireContext())
    with(binding) {
      progressMainTopTabs.removeAllTabs()
      progressMainTopTabs.addTab(progressMainTopTabs.newTab().setText(getString(BaseR.string.textShows)))
      progressMainTopTabs.addTab(progressMainTopTabs.newTab().setText(getString(R.string.tabCalendar)))
      progressMainTopTabs.addTab(progressMainTopTabs.newTab().setText(getString(MyShowsR.string.menuWatchlist)))

      progressMainTabs.removeAllTabs()
      progressMainTabs.addTab(progressMainTabs.newTab().setText(getString(R.string.tabProgress)))
      progressMainTabs.addTab(progressMainTabs.newTab().setText(getString(MyShowsR.string.menuMyShows)))
      progressMainTabs.addTab(progressMainTabs.newTab().setText(getString(MyShowsR.string.menuHidden)))

      progressMainPager.run {
        adapter = this@ProgressMainFragment.adapter
        offscreenPageLimit = 1
        setCurrentItem(currentPage, false)
        addOnPageChangeListener(pageChangeListener)
      }

      progressMainTopTabs.addOnTabSelectedListener(
        object : TabLayout.OnTabSelectedListener {
          override fun onTabSelected(tab: TabLayout.Tab?) {
            if (isSyncingTabs || tab == null) return
            when (tab.position) {
              0 -> progressMainPager.setCurrentItem(lastShowsSubPage, true)
              1 -> progressMainPager.setCurrentItem(ProgressMainAdapter.PAGE_CALENDAR, true)
              2 -> progressMainPager.setCurrentItem(ProgressMainAdapter.PAGE_WATCHLIST, true)
            }
          }

          override fun onTabUnselected(tab: TabLayout.Tab?) = Unit

          override fun onTabReselected(tab: TabLayout.Tab?) = Unit
        },
      )

      progressMainTabs.addOnTabSelectedListener(
        object : TabLayout.OnTabSelectedListener {
          override fun onTabSelected(tab: TabLayout.Tab?) {
            if (isSyncingTabs || tab == null) return
            lastShowsSubPage = tab.position
            progressMainPager.setCurrentItem(tab.position, true)
          }

          override fun onTabUnselected(tab: TabLayout.Tab?) = Unit

          override fun onTabReselected(tab: TabLayout.Tab?) = Unit
        },
      )

      syncTabSelection(currentPage)
    }
  }

  private fun syncTabSelection(position: Int) {
    isSyncingTabs = true
    try {
      with(binding) {
        when {
          position <= ProgressMainAdapter.PAGE_DROPPED -> {
            lastShowsSubPage = position
            progressMainTopTabs.getTabAt(0)?.select()
            progressMainSubBar.visible()
            progressMainTabs.getTabAt(position)?.select()
          }
          position == ProgressMainAdapter.PAGE_CALENDAR -> {
            progressMainTopTabs.getTabAt(1)?.select()
            progressMainSubBar.gone()
          }
          else -> {
            progressMainTopTabs.getTabAt(2)?.select()
            progressMainSubBar.gone()
          }
        }
      }
    } finally {
      isSyncingTabs = false
    }
  }

  private fun setupInsets() {
    binding.progressMainRoot.doOnApplyWindowInsets { view, insets, _, _ ->
      val tabletOffset = if (isTablet) dimenToPx(R.dimen.spaceMedium) else 0
      val statusBarSize = insets.getInsets(WindowInsetsCompat.Type.systemBars()).top + tabletOffset
      view.updatePadding(top = statusBarSize)
    }
  }

  override fun setupBackPressed() {
    val dispatcher = requireActivity().onBackPressedDispatcher
    dispatcher.addCallback(viewLifecycleOwner) {
      if (isSearching) {
        exitSearch()
      } else {
        isEnabled = false
        activity?.onBackPressed()
      }
    }
  }

  fun openTraktSync() {
    hideNavigation()
    exitSearch()
    navigateToSafe(R.id.actionProgressFragmentToTraktSyncFragment)
  }

  override fun openShowDetails(show: Show) {
    with(binding) {
      hideNavigation()
      progressMainRoot
        .fadeOut(150) {
          if (findNavControl()?.currentDestination?.id == R.id.progressMainFragment) {
            val bundle = Bundle().apply { putLong(ARG_SHOW_ID, show.traktId) }
            navigateToSafe(R.id.actionProgressFragmentToShowDetailsFragment, bundle)
            exitSearch()
          } else {
            showNavigation()
            progressMainRoot.fadeIn(50).add(animations)
          }
        }.add(animations)
    }
  }

  override fun openShowMenu(show: Show) {
    setFragmentResultListener(REQUEST_ITEM_MENU) { requestKey, _ ->
      if (requestKey == REQUEST_ITEM_MENU) {
        viewModel.loadProgress()
      }
      clearFragmentResultListener(REQUEST_ITEM_MENU)
    }
    val bundle = ContextMenuBottomSheet.createBundle(show.ids.trakt, showPinButtons = true)
    navigateToSafe(R.id.actionProgressFragmentToItemMenu, bundle)
  }

  override fun resetCollectionTranslations() = resetTranslations()

  override fun openSortOrderDialog(args: Bundle) {
    navigateToSafe(R.id.actionProgressFragmentToSortOrder, args)
  }

  override fun openNetworksDialog(args: Bundle) {
    navigateToSafe(R.id.actionProgressFragmentToNetworks, args)
  }

  override fun openGenresDialog(args: Bundle) {
    navigateToSafe(R.id.actionProgressFragmentToGenres, args)
  }

  override fun openMyShowsFilters() {
    navigateToSafe(R.id.actionProgressFragmentToMyShowsFilters)
  }

  fun openEpisodeDetails(
    show: Show,
    episode: Episode,
    season: Season,
  ) {
    setFragmentResultListener(REQUEST_EPISODE_DETAILS) { _, bundle ->
      when {
        bundle.containsKey(ACTION_EPISODE_TAB_SELECTED) -> {
          val selectedEpisode = bundle.requireParcelable<Episode>(ACTION_EPISODE_TAB_SELECTED)
          openEpisodeDetails(show, selectedEpisode, season)
        }
      }
    }
    viewModel.onEpisodeDetails(show, episode)
  }

  fun openDateSelectionDialog(episodeBundle: EpisodeBundle) {
    fun openRateDialogIfNeeded(customDate: ZonedDateTime? = null) {
      viewModel.setWatchedEpisode(episodeBundle, customDate)
    }

    setFragmentResultListener(REQUEST_DATE_SELECTION) { _, bundle ->
      when (val result = bundle.requireParcelable<Result>(RESULT_DATE_SELECTION)) {
        is Result.Now -> openRateDialogIfNeeded()
        is Result.CustomDate -> openRateDialogIfNeeded(result.date)
        is Result.ReleaseDate -> openRateDialogIfNeeded(result.date)
      }
    }
    val options = DateSelectionBottomSheet.createBundle(episodeBundle.episode.firstAired)
    navigateToSafe(R.id.actionProgressFragmentToDateSelection, options)
  }

  private fun openSettings() {
    hideNavigation()
    exitSearch()
    navigateToSafe(R.id.actionProgressFragmentToSettingsFragment)
  }

  private fun enterSearch() {
    with(binding) {
      progressMainSearchLocalView.fadeIn(150)
      with(progressMainSearchLocalView.binding.searchViewLocalInput) {
        setText("")
        doAfterTextChanged {
          val query = it?.toString()
          viewModel.onSearchQuery(query)
          _collectionSearchQuery.value = query
        }
        visible()
        showKeyboard()
        requestFocus()
      }
    }
    isSearching = true
    childFragmentManager.fragments.forEach { (it as? OnSearchClickListener)?.onEnterSearch() }
  }

  private fun exitSearch() {
    isSearching = false
    childFragmentManager.fragments.forEach { (it as? OnSearchClickListener)?.onExitSearch() }
    with(binding) {
      progressMainSearchLocalView.gone()
      with(progressMainSearchLocalView.binding.searchViewLocalInput) {
        setText("")
        _collectionSearchQuery.value = null
        gone()
        hideKeyboard()
        clearFocus()
      }
    }
  }

  fun toggleCalendarMode() {
    exitSearch()
    onScrollReset()
    viewModel.toggleCalendarMode()
  }

  override fun onShowsMoviesSyncFinished() = viewModel.loadProgress()

  override fun onTabReselected() {
    if (view == null) return
    binding.progressMainPager.nextPage()
    onScrollReset()
  }

  fun resetTranslations(duration: Long = TRANSLATION_DURATION) = Unit

  private fun onScrollReset() =
    childFragmentManager.fragments.forEach { (it as? OnScrollResetListener)?.onScrollReset() }

  private fun render(uiState: ProgressMainUiState) {
    binding.progressMainSyncProgress.visibleIf(uiState.isSyncing)
    unprioritizedShows = uiState.unprioritizedShows
    val count = unprioritizedShows.size
    if (count > 0 && openPrioritizerOnLoad) {
      openPrioritizerOnLoad = false
      openShowPrioritizer()
    }
    binding.progressMainUnprioBanner.visibleIf(count > 0 && !unprioBannerDismissed)
    if (count > 0) {
      binding.progressMainUnprioText.text = if (count == 1) {
        "\"${unprioritizedShows.first().show.title}\" in watchlist needs a priority"
      } else {
        "$count watchlist shows need a priority"
      }
    }
  }

  private fun handleEvent(event: Event<*>) {
    when (event) {
      is OpenEpisodeDetails -> {
        val bundle = EpisodeDetailsBottomSheet.createBundle(
          showIds = event.show.ids,
          episode = event.episode,
          seasonEpisodesIds = null,
          isWatched = event.isWatched,
          showTabs = true,
        )
        navigateToSafe(R.id.actionProgressFragmentToEpisodeDetails, bundle)
      }
      is OpenRateSeason -> {
        setFragmentResultListener(NavigationArgs.REQUEST_RATING) { _, _ ->
          viewModel.loadProgress()
          clearFragmentResultListener(NavigationArgs.REQUEST_RATING)
        }
        val bundle = RatingsBottomSheet.createBundle(
          id = event.season.ids.trakt,
          type = RatingsBottomSheet.Options.Type.SEASON,
          seasonNumber = event.season.number,
        )
        navigateToSafe(R.id.actionProgressFragmentToRating, bundle)
      }
    }
  }

  private val pageChangeListener = object : ViewPager.OnPageChangeListener {
    override fun onPageSelected(position: Int) {
      if (currentPage != position) {
        currentPage = position
      }
      syncTabSelection(position)
    }

    override fun onPageScrolled(
      position: Int,
      positionOffset: Float,
      positionOffsetPixels: Int,
    ) = Unit

    override fun onPageScrollStateChanged(state: Int) = Unit
  }
}
