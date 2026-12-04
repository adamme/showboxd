package com.michaldrabik.ui_my_movies.main

import android.os.Bundle
import android.view.View
import androidx.activity.addCallback
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.clearFragmentResultListener
import androidx.fragment.app.setFragmentResultListener
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.viewpager.widget.ViewPager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.michaldrabik.data_remote.scrob.ScrobConfigProvider
import com.michaldrabik.data_remote.scrob.model.AudienceRatingService
import com.michaldrabik.repository.scrob.ScrobSyncRepository
import com.michaldrabik.ui_base.BaseFragment
import com.michaldrabik.ui_base.common.OnScrollResetListener
import com.michaldrabik.ui_base.common.OnTabReselectedListener
import com.michaldrabik.ui_base.common.sheets.context_menu.ContextMenuBottomSheet
import com.michaldrabik.ui_base.common.sheets.ratings.RatingsBottomSheet
import com.michaldrabik.ui_base.common.views.ShowboxdSearchAddView
import com.michaldrabik.ui_base.utilities.extensions.add
import com.michaldrabik.ui_base.utilities.extensions.dimenToPx
import com.michaldrabik.ui_base.utilities.extensions.disableUi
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
import com.michaldrabik.ui_base.utilities.extensions.showKeyboard
import com.michaldrabik.ui_base.utilities.extensions.visible
import com.michaldrabik.ui_base.utilities.extensions.visibleIf
import com.michaldrabik.ui_base.utilities.viewBinding
import com.michaldrabik.ui_model.Movie
import com.michaldrabik.ui_my_movies.R
import com.michaldrabik.ui_my_movies.databinding.FragmentFollowedMoviesBinding
import com.michaldrabik.ui_my_movies.filters.CollectionFiltersOrigin
import com.michaldrabik.ui_my_movies.filters.genre.CollectionFiltersGenreBottomSheet
import com.michaldrabik.ui_navigation.java.NavigationArgs
import com.michaldrabik.ui_navigation.java.NavigationArgs.ARG_MOVIE_ID
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class FollowedMoviesFragment :
  BaseFragment<FollowedMoviesViewModel>(R.layout.fragment_followed_movies),
  OnTabReselectedListener {

  companion object {
    private const val TRANSLATION_DURATION = 225L
    private const val ARG_TAB = "ARG_SHOWBOXD_COLLECTION_MOVIES_TAB"
  }

  override val navigationId = R.id.followedMoviesFragment

  override val viewModel by viewModels<FollowedMoviesViewModel>()
  private val binding by viewBinding(FragmentFollowedMoviesBinding::bind)

  @Inject lateinit var scrobSyncRepository: ScrobSyncRepository
  @Inject lateinit var scrobConfig: ScrobConfigProvider

  private var currentPage = 0
  private var isSearching = false
  private var lastAudienceService: AudienceRatingService? = null

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)

    val argTab = arguments?.getInt(ARG_TAB, -1)?.takeIf { it >= 0 }
    if (argTab != null) {
      arguments?.remove(ARG_TAB)
    }

    if (savedInstanceState != null) {
      currentPage = savedInstanceState.getInt("ARG_PAGE")
    } else if (argTab != null) {
      currentPage = argTab.coerceIn(0, FollowedPagesAdapter.PAGES_COUNT - 1)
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
    )
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    outState.putInt("ARG_PAGE", currentPage)
  }

  override fun onResume() {
    super.onResume()
    showNavigation()
    val currentService = scrobConfig.audienceRatingService
    if (lastAudienceService != null && lastAudienceService != currentService) {
      viewModel.refreshData()
    }
    lastAudienceService = currentService
    viewModel.ensureAudienceScoresBackfilled()
  }

  override fun onPause() {
    enableUi()
    super.onPause()
  }

  override fun onDestroyView() {
    binding.followedMoviesPager.removeOnPageChangeListener(pageChangeListener)
    super.onDestroyView()
  }

  private fun setupView() {
    with(binding) {
      followedMoviesSearchIcon.onClick {
        if (!isSearching) enterSearch() else exitSearch()
      }
      followedMoviesSettingsBtn.onClick { openSettings() }
      followedMoviesAddBtn.onClick { openAddMovieDialog() }
      followedMoviesSearchLocalView.onCloseClickListener = { exitSearch() }
      followedMoviesSearchLocalView.binding.searchViewLocalInput.doAfterTextChanged { editable ->
        viewModel.onSearchQuery(editable?.toString())
      }
    }
  }

  private fun setupPager() {
    with(binding) {
      followedMoviesPager.run {
        offscreenPageLimit = FollowedPagesAdapter.PAGES_COUNT
        adapter = FollowedPagesAdapter(childFragmentManager, requireContext())
        currentItem = currentPage
        addOnPageChangeListener(pageChangeListener)
      }
      followedMoviesTabs.setupWithViewPager(followedMoviesPager)
    }
  }

  private fun setupInsets() {
    with(binding) {
      followedMoviesRoot.doOnApplyWindowInsets { view, insets, _, _ ->
        val tabletOffset = if (isTablet) dimenToPx(R.dimen.spaceMedium) else 0
        val statusBarSize = insets.getInsets(WindowInsetsCompat.Type.systemBars()).top + tabletOffset
        view.updatePadding(top = statusBarSize)
      }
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

  fun openMovieDetails(movie: Movie) {
    disableUi()
    hideNavigation()
    exitSearch()
    binding.followedMoviesRoot
      .fadeOut(150) {
        val bundle = Bundle().apply { putLong(ARG_MOVIE_ID, movie.traktId) }
        navigateToSafe(R.id.actionFollowedMoviesFragmentToMovieDetailsFragment, bundle)
      }.add(animations)
  }

  fun openMovieMenu(movie: Movie) {
    setFragmentResultListener(NavigationArgs.REQUEST_ITEM_MENU) { requestKey, _ ->
      if (requestKey == NavigationArgs.REQUEST_ITEM_MENU) {
        viewModel.refreshData()
      }
      clearFragmentResultListener(NavigationArgs.REQUEST_ITEM_MENU)
    }
    val bundle = ContextMenuBottomSheet.createBundle(movie.ids.trakt)
    navigateToSafe(R.id.actionFollowedMoviesFragmentToItemMenu, bundle)
  }

  fun openGenresDialog() {
    val bundle = CollectionFiltersGenreBottomSheet.createBundle(CollectionFiltersOrigin.WATCHLIST_MOVIES)
    navigateToSafe(R.id.actionFollowedMoviesFragmentToGenres, bundle)
  }

  private fun openAddMovieDialog() {
    val addView = ShowboxdSearchAddView(requireContext())
    var dialog: AlertDialog? = null
    addView.configure(
      repository = scrobSyncRepository,
      coroutineScope = viewLifecycleOwner.lifecycleScope,
      defaultMediaType = "movie",
      moviesOnly = true,
      onMovieAdded = { viewModel.refreshData() },
      onOpenExistingMovie = { movie ->
        dialog?.dismiss()
        openMovieDetails(movie)
      },
    )
    dialog = MaterialAlertDialogBuilder(requireContext(), com.michaldrabik.ui_base.R.style.AlertDialog)
      .setBackground(ContextCompat.getDrawable(requireContext(), com.michaldrabik.ui_base.R.drawable.bg_dialog))
      .setView(addView)
      .setNegativeButton(com.michaldrabik.ui_base.R.string.textClose, null)
      .create()
    dialog.show()
  }

  fun openRateMovie(movie: Movie) {
    setFragmentResultListener(NavigationArgs.REQUEST_RATING) { _, _ ->
      clearFragmentResultListener(NavigationArgs.REQUEST_RATING)
      viewModel.refreshData()
    }
    val bundle = RatingsBottomSheet.createBundle(
      id = movie.ids.trakt,
      type = RatingsBottomSheet.Options.Type.MOVIE,
      isNewWatchLog = true,
    )
    navigateToSafe(R.id.actionFollowedMoviesFragmentToRating, bundle)
  }

  private fun enterSearch() {
    if (isSearching || view == null) return
    isSearching = true
    with(binding) {
      followedMoviesSearchLocalView.fadeIn(150)
      with(followedMoviesSearchLocalView.binding.searchViewLocalInput) {
        setText("")
        visible()
        showKeyboard()
        requestFocus()
      }
    }
  }

  private fun exitSearch() {
    if (!isSearching || view == null) return
    isSearching = false
    with(binding) {
      followedMoviesSearchLocalView.gone()
      with(followedMoviesSearchLocalView.binding.searchViewLocalInput) {
        setText("")
        viewModel.onSearchQuery(null)
        gone()
        hideKeyboard()
        clearFocus()
      }
    }
  }

  private fun openSettings() {
    hideNavigation()
    exitSearch()
    navigateToSafe(R.id.actionFollowedMoviesFragmentToSettingsFragment)
  }

  override fun onTabReselected() {
    if (view == null) return
    binding.followedMoviesPager.nextPage()
    childFragmentManager.fragments.forEach {
      (it as? OnScrollResetListener)?.onScrollReset()
    }
  }

  fun resetTranslations(duration: Long = TRANSLATION_DURATION) = Unit

  private fun render(uiState: FollowedMoviesUiState) {
    uiState.isSyncing?.let {
      binding.followedMoviesSyncProgress.visibleIf(it)
    }
  }

  private val pageChangeListener = object : ViewPager.OnPageChangeListener {
    override fun onPageSelected(position: Int) {
      if (currentPage == position) return
      currentPage = position
    }

    override fun onPageScrolled(
      position: Int,
      positionOffset: Float,
      positionOffsetPixels: Int,
    ) = Unit

    override fun onPageScrollStateChanged(state: Int) = Unit
  }
}
