package com.michaldrabik.ui_my_shows.watchlist

import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.postDelayed
import androidx.core.view.updatePadding
import androidx.fragment.app.setFragmentResultListener
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView.Adapter.StateRestorationPolicy
import androidx.recyclerview.widget.RecyclerView.LayoutManager
import androidx.recyclerview.widget.SimpleItemAnimator
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.michaldrabik.common.Config.LISTS_GRID_SPAN
import com.michaldrabik.data_remote.scrob.model.MoviePriority
import com.michaldrabik.repository.scrob.ScrobSyncRepository
import com.michaldrabik.repository.scrob.UnprioritizedShowEntry
import com.michaldrabik.repository.settings.SettingsViewModeRepository
import com.michaldrabik.ui_base.BaseFragment
import com.michaldrabik.ui_base.common.ListViewMode.LIST_NORMAL
import com.michaldrabik.ui_base.common.OnScrollResetListener
import com.michaldrabik.ui_base.common.OnSearchClickListener
import com.michaldrabik.ui_base.common.sheets.sort_order.SortOrderBottomSheet
import com.michaldrabik.ui_base.common.views.ShowboxdSearchAddView
import com.michaldrabik.ui_base.common.views.ShowboxdShowPrioritizerDialog
import com.michaldrabik.ui_base.utilities.extensions.dimenToPx
import com.michaldrabik.ui_base.utilities.extensions.doOnApplyWindowInsets
import com.michaldrabik.ui_base.utilities.extensions.fadeIf
import com.michaldrabik.ui_base.utilities.extensions.launchAndRepeatStarted
import com.michaldrabik.ui_base.utilities.extensions.navigateToSafe
import com.michaldrabik.ui_base.utilities.extensions.onClick
import com.michaldrabik.ui_base.utilities.extensions.visibleIf
import com.michaldrabik.ui_base.utilities.extensions.withSpanSizeLookup
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import com.michaldrabik.ui_base.utilities.viewBinding
import com.michaldrabik.ui_my_shows.main.FollowedShowsUiState
import com.michaldrabik.ui_my_shows.main.ShowsCollectionHost
import com.michaldrabik.ui_model.Show
import com.michaldrabik.ui_model.SortOrder
import com.michaldrabik.ui_model.SortOrder.DATE_ADDED
import com.michaldrabik.ui_model.SortOrder.NAME
import com.michaldrabik.ui_model.SortOrder.NEWEST
import com.michaldrabik.ui_model.SortOrder.PRIORITY
import com.michaldrabik.ui_model.SortOrder.RANDOM
import com.michaldrabik.ui_model.SortOrder.RATING
import com.michaldrabik.ui_model.SortOrder.USER_RATING
import com.michaldrabik.ui_model.SortType
import com.michaldrabik.ui_my_shows.R
import com.michaldrabik.ui_my_shows.common.filters.CollectionFiltersOrigin.WATCHLIST_SHOWS
import com.michaldrabik.ui_my_shows.common.filters.genre.CollectionFiltersGenreBottomSheet
import com.michaldrabik.ui_my_shows.common.filters.genre.CollectionFiltersGenreBottomSheet.Companion.REQUEST_COLLECTION_FILTERS_GENRE
import com.michaldrabik.ui_my_shows.common.filters.network.CollectionFiltersNetworkBottomSheet
import com.michaldrabik.ui_my_shows.common.filters.network.CollectionFiltersNetworkBottomSheet.Companion.REQUEST_COLLECTION_FILTERS_NETWORK
import com.michaldrabik.ui_my_shows.common.layout.CollectionShowLayoutManagerProvider
import com.michaldrabik.ui_my_shows.common.layout.CollectionShowListItemDecoration
import com.michaldrabik.ui_my_shows.common.recycler.CollectionAdapter
import com.michaldrabik.ui_my_shows.common.recycler.CollectionListItem
import com.michaldrabik.ui_my_shows.common.recycler.CollectionListItem.FiltersItem
import com.michaldrabik.ui_my_shows.common.recycler.CollectionListItem.ShowItem
import com.michaldrabik.ui_my_shows.databinding.FragmentWatchlistBinding
import com.michaldrabik.ui_my_shows.main.FollowedShowsFragment
import com.michaldrabik.ui_my_shows.main.FollowedShowsViewModel
import com.michaldrabik.ui_navigation.java.NavigationArgs.ARG_SELECTED_SORT_ORDER
import com.michaldrabik.ui_navigation.java.NavigationArgs.ARG_SELECTED_SORT_TYPE
import com.michaldrabik.ui_navigation.java.NavigationArgs.REQUEST_SORT_ORDER
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class WatchlistFragment :
  BaseFragment<WatchlistViewModel>(R.layout.fragment_watchlist),
  OnScrollResetListener,
  OnSearchClickListener {

  @Inject lateinit var settings: SettingsViewModeRepository
  @Inject lateinit var scrobSyncRepository: ScrobSyncRepository

  override val navigationId = R.id.followedShowsFragment
  private val binding by viewBinding(FragmentWatchlistBinding::bind)

  private val showsHost: ShowsCollectionHost?
    get() = parentFragment as? ShowsCollectionHost
  override val viewModel by viewModels<WatchlistViewModel>()

  private var adapter: CollectionAdapter? = null
  private var layoutManager: LayoutManager? = null
  private var isSearching = false
  private var hasLoadedOnce = false
  private var unprioritizedShows: List<UnprioritizedShowEntry> = emptyList()
  private val tabletGridSpanSize by lazy { settings.tabletGridSpanSize }

  override fun onViewCreated(
    view: View,
    savedInstanceState: Bundle?,
  ) {
    super.onViewCreated(view, savedInstanceState)
    hasLoadedOnce = false
    setupInsets()
    setupRecycler()
    binding.watchlistUnprioActionBtn.onClick {
      if (unprioritizedShows.isEmpty()) return@onClick
      ShowboxdShowPrioritizerDialog.show(
        context = requireContext(),
        unprioritized = unprioritizedShows,
        repository = scrobSyncRepository,
        scope = viewLifecycleOwner.lifecycleScope,
        onOpenShow = { show -> openShowDetails(show) },
        onDone = {
          viewModel.loadShows()
          refreshUnprioritizedBanner()
        },
      )
    }

    binding.watchlistPriorityChips.setOnCheckedStateChangeListener { _, checkedIds ->
      viewModel.setHighPriorityOnly(checkedIds.firstOrNull() == R.id.chipWatchlistHigh)
    }
    binding.watchlistAddShowBtn.onClick { openAddShowDialog() }

    launchAndRepeatStarted(
      { showsHost?.collectionSearchQuery?.collect { viewModel.onParentState(FollowedShowsUiState(searchQuery = it)) } },
      { viewModel.uiState.collect { render(it) } },
      {
        showsHost?.preloadTabs?.first { it }
        if (!hasLoadedOnce) {
          hasLoadedOnce = true
          viewModel.loadShows()
          refreshUnprioritizedBanner()
        }
      },
    )
  }

  override fun onResume() {
    super.onResume()
    if (hasLoadedOnce) {
      viewModel.loadShows()
      refreshUnprioritizedBanner()
    }
  }

  private fun refreshUnprioritizedBanner() {
    viewLifecycleOwner.lifecycleScope.launch {
      val list = runCatching { scrobSyncRepository.loadUnprioritizedWatchlistShows() }.getOrDefault(emptyList())
      if (view == null || !isAdded) return@launch
      unprioritizedShows = list
      val count = list.size
      binding.watchlistUnprioBanner.visibleIf(count > 0)
      if (count > 0) {
        binding.watchlistUnprioText.text = if (count == 1) {
          "\"${list.first().show.title}\" needs a priority"
        } else {
          "$count watchlist shows need a priority"
        }
      }
    }
  }

  private fun setupRecycler() {
    layoutManager = CollectionShowLayoutManagerProvider
      .provideLayoutManger(requireContext(), LIST_NORMAL, tabletGridSpanSize)
    adapter = CollectionAdapter(
      itemClickListener = { openShowDetails(it.show) },
      itemLongClickListener = { item -> showWatchlistQuickActions(item) },
      sortChipClickListener = ::openSortOrderDialog,
      upcomingChipClickListener = viewModel::toggleUpcomingFilter,
      listViewChipClickListener = {},
      networksChipClickListener = ::openNetworksDialog,
      genresChipClickListener = ::openGenresDialog,
      missingImageListener = viewModel::loadMissingImage,
      missingTranslationListener = viewModel::loadMissingTranslation,
      listChangeListener = {
        binding.watchlistRecycler.scrollToPosition(0)
        showsHost?.resetCollectionTranslations()
      },
    ).apply {
      stateRestorationPolicy = StateRestorationPolicy.PREVENT_WHEN_EMPTY
    }
    binding.watchlistRecycler.apply {
      setHasFixedSize(true)
      adapter = this@WatchlistFragment.adapter
      layoutManager = this@WatchlistFragment.layoutManager
      (itemAnimator as SimpleItemAnimator).supportsChangeAnimations = false
      addItemDecoration(CollectionShowListItemDecoration(requireContext(), R.dimen.spaceSmall))
    }
    binding.watchlistFastScroller.attachToRecyclerView(binding.watchlistRecycler)
  }

  private fun setupInsets() {
    val isInFollowedShows = parentFragment is FollowedShowsFragment
    with(binding) {
      root.doOnApplyWindowInsets { _, insets, padding, _ ->
        val tabletOffset = if (isTablet) dimenToPx(R.dimen.spaceMedium) else 0
        val inset = insets.getInsets(WindowInsetsCompat.Type.systemBars())
        if (isInFollowedShows) {
          watchlistContent.updatePadding(
            top = padding.top + inset.top + tabletOffset + dimenToPx(R.dimen.collectionTabsViewPadding),
          )
        }
        val topPad = dimenToPx(R.dimen.spaceSmall)
        val bottomPad = dimenToPx(R.dimen.myShowsBottomPadding) + inset.bottom
        watchlistRecycler.updatePadding(
          top = topPad,
          bottom = bottomPad,
        )
        watchlistFastScroller.updatePadding(
          top = topPad,
          bottom = bottomPad,
        )
        (watchlistUnprioBanner.layoutParams as? android.view.ViewGroup.MarginLayoutParams)?.bottomMargin =
          dimenToPx(R.dimen.myShowsBottomPadding) + inset.bottom
      }
    }
  }

  private fun render(uiState: WatchlistUiState) {
    uiState.run {
      viewMode.let {
        if (adapter?.listViewMode != it) {
          layoutManager = CollectionShowLayoutManagerProvider
            .provideLayoutManger(requireContext(), it, tabletGridSpanSize)
          adapter?.listViewMode = it
          binding.watchlistRecycler.let { recycler ->
            recycler.layoutManager = layoutManager
            recycler.adapter = adapter
          }
        }
      }
      items.let {
        val notifyChange = resetScroll?.consume() == true
        adapter?.setItems(it, notifyChange = notifyChange)
        binding.watchlistFastScroller.refresh()
        (layoutManager as? GridLayoutManager)?.withSpanSizeLookup { pos ->
          when (adapter?.getItems()?.get(pos)) {
            is FiltersItem -> {
              when (viewMode) {
                LIST_NORMAL -> if (isTablet) tabletGridSpanSize else LISTS_GRID_SPAN
              }
            }
            is ShowItem -> {
              1
            }
            else -> {
              throw Error("Unsupported span size!")
            }
          }
        }
        binding.watchlistEmptyView.root.fadeIf(it.isEmpty() && !isSearching)
      }
      sortOrder?.let { event ->
        event.consume()?.let { openSortOrderDialog(it.first, it.second) }
      }
    }
  }

  private fun openShowDetails(show: Show) {
    showsHost?.openShowDetails(show)
  }

  private fun openShowMenu(show: Show) {
    showsHost?.openShowMenu(show)
  }

  private fun showWatchlistQuickActions(item: CollectionListItem) {
    val showItem = item as? ShowItem ?: return
    val show = showItem.show
    val pinLabel = if (showItem.isPinned) "Unpin from Top" else "Pin to Top"
    val actions = arrayOf(
      pinLabel,
      "Set Priority: High",
      "Set Priority: Medium",
      "Set Priority: Low",
      "More Options…",
    )
    MaterialAlertDialogBuilder(requireContext(), com.michaldrabik.ui_base.R.style.AlertDialog)
      .setBackground(ContextCompat.getDrawable(requireContext(), com.michaldrabik.ui_base.R.drawable.bg_dialog))
      .setTitle(show.title)
      .setItems(actions) { _, which ->
        when (which) {
          0 -> {
            val nowPinned = scrobSyncRepository.togglePinnedShow(show.ids.tmdb.id)
            Toast.makeText(
              requireContext(),
              if (nowPinned) "Pinned \"${show.title}\" to top of Watchlist" else "Unpinned \"${show.title}\"",
              Toast.LENGTH_SHORT,
            ).show()
            viewModel.loadShows()
          }
          1, 2, 3 -> {
            val newPrio = when (which) {
              1 -> MoviePriority.HIGH
              2 -> MoviePriority.MEDIUM
              else -> MoviePriority.LOW
            }
            viewLifecycleOwner.lifecycleScope.launch {
              runCatching { scrobSyncRepository.applyShowPriorityChange(show, newPrio) }
              Toast.makeText(
                requireContext(),
                "Updated \"${show.title}\" -> ${newPrio.label}",
                Toast.LENGTH_SHORT,
              ).show()
              viewModel.loadShows()
              refreshUnprioritizedBanner()
            }
          }
          4 -> openShowMenu(show)
        }
      }
      .setNegativeButton(com.michaldrabik.ui_base.R.string.textCancel, null)
      .show()
  }

  private fun openAddShowDialog() {
    val addView = ShowboxdSearchAddView(requireContext())
    var dialog: AlertDialog? = null
    addView.configure(
      repository = scrobSyncRepository,
      coroutineScope = viewLifecycleOwner.lifecycleScope,
      defaultMediaType = "series",
      showsOnly = true,
      onShowAdded = {
        viewModel.loadShows()
        refreshUnprioritizedBanner()
      },
      onOpenExistingShow = { show ->
        dialog?.dismiss()
        openShowDetails(show)
      },
    )
    dialog = MaterialAlertDialogBuilder(requireContext(), com.michaldrabik.ui_base.R.style.AlertDialog)
      .setBackground(ContextCompat.getDrawable(requireContext(), com.michaldrabik.ui_base.R.drawable.bg_dialog))
      .setView(addView)
      .setNegativeButton(com.michaldrabik.ui_base.R.string.textClose, null)
      .create()
    dialog.show()
  }

  private fun openSortOrderDialog(
    order: SortOrder,
    type: SortType,
  ) {
    val options = listOf(PRIORITY, NAME, RATING, USER_RATING, NEWEST, DATE_ADDED, RANDOM)
    val args = SortOrderBottomSheet.createBundle(options, order, type)

    requireParentFragment().setFragmentResultListener(REQUEST_SORT_ORDER) { _, bundle ->
      val sortOrder = bundle.getSerializable(ARG_SELECTED_SORT_ORDER) as SortOrder
      val sortType = bundle.getSerializable(ARG_SELECTED_SORT_TYPE) as SortType
      viewModel.setSortOrder(sortOrder, sortType)
    }

    showsHost?.openSortOrderDialog(args)
  }

  private fun openNetworksDialog() {
    requireParentFragment().setFragmentResultListener(REQUEST_COLLECTION_FILTERS_NETWORK) { _, _ ->
      viewModel.loadShows(resetScroll = true)
    }

    val bundle = CollectionFiltersNetworkBottomSheet.createBundle(WATCHLIST_SHOWS)
    showsHost?.openNetworksDialog(bundle)
  }

  private fun openGenresDialog() {
    requireParentFragment().setFragmentResultListener(REQUEST_COLLECTION_FILTERS_GENRE) { _, _ ->
      viewModel.loadShows(resetScroll = true)
    }

    val bundle = CollectionFiltersGenreBottomSheet.createBundle(WATCHLIST_SHOWS)
    showsHost?.openGenresDialog(bundle)
  }

  override fun onEnterSearch() {
    isSearching = true
    with(binding) {
      if (parentFragment is FollowedShowsFragment) {
        watchlistRecycler.translationY = dimenToPx(R.dimen.myShowsSearchLocalOffset).toFloat()
      }
      watchlistRecycler.smoothScrollToPosition(0)
    }
  }

  override fun onExitSearch() {
    isSearching = false
    with(binding.watchlistRecycler) {
      translationY = 0F
      postDelayed(200) { layoutManager?.scrollToPosition(0) }
    }
  }

  override fun onScrollReset() = binding.watchlistRecycler.scrollToPosition(0)

  override fun setupBackPressed() = Unit

  override fun onDestroyView() {
    adapter = null
    layoutManager = null
    super.onDestroyView()
  }
}
