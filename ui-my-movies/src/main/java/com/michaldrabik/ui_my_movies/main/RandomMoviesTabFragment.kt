package com.michaldrabik.ui_my_movies.main

import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.PagerSnapHelper
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.michaldrabik.data_remote.scrob.ScrobConfigProvider
import com.michaldrabik.data_remote.scrob.model.MoviePriority
import com.michaldrabik.repository.scrob.ScrobSyncRepository
import com.michaldrabik.repository.scrob.WatchlistMovieEntry
import com.michaldrabik.ui_base.common.OnScrollResetListener
import com.michaldrabik.ui_base.events.EventsManager
import com.michaldrabik.ui_base.events.ReloadData
import com.michaldrabik.ui_base.events.ScrobSyncComplete
import com.michaldrabik.ui_base.utilities.extensions.dimenToPx
import com.michaldrabik.ui_base.utilities.extensions.doOnApplyWindowInsets
import com.michaldrabik.ui_base.utilities.extensions.onClick
import com.michaldrabik.ui_base.utilities.extensions.visibleIf
import com.michaldrabik.ui_my_movies.R
import com.michaldrabik.ui_progress_movies.databinding.ViewMoviesTonightPageBinding
import com.michaldrabik.ui_progress_movies.main.ShowboxdMoviesHelper
import com.michaldrabik.ui_progress_movies.main.TonightCarouselAdapter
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
class RandomMoviesTabFragment :
  Fragment(ProgressMoviesR.layout.view_movies_tonight_page),
  OnScrollResetListener {

  private val parentViewModel by viewModels<FollowedMoviesViewModel>({ requireParentFragment() })

  @Inject lateinit var scrobSyncRepository: ScrobSyncRepository
  @Inject lateinit var scrobConfig: ScrobConfigProvider
  @Inject lateinit var eventsManager: EventsManager

  private var _binding: ViewMoviesTonightPageBinding? = null
  private val binding get() = _binding!!

  private var allWatchlistEntries: List<WatchlistMovieEntry> = emptyList()
  private var top5: List<WatchlistMovieEntry> = emptyList()
  private var currentRealIndex = 0
  private var lastRandomPickId: Long? = null
  private var randomRollCount = 0
  private var loadJob: Job? = null

  private var carouselAdapter: TonightCarouselAdapter? = null
  private var layoutManager: LinearLayoutManager? = null
  private var renderedThumbStates: List<Long> = emptyList()
  private var lastRenderedService: com.michaldrabik.data_remote.scrob.model.AudienceRatingService? = null

  override fun onViewCreated(
    view: View,
    savedInstanceState: Bundle?,
  ) {
    super.onViewCreated(view, savedInstanceState)
    _binding = ViewMoviesTonightPageBinding.bind(view)
    setupInsets()
    setupRandomPage()
    scrobSyncRepository.peekCachedWatchlistMovieEntries()?.let { cached ->
      allWatchlistEntries = cached
      rebuildCarousel()
      binding.tonightProgress.visibility = View.GONE
    }

    viewLifecycleOwner.lifecycleScope.launch {
      viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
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
    reloadData(force = false)
  }

  override fun onResume() {
    super.onResume()
    reloadData(force = false)
  }

  override fun onDestroyView() {
    loadJob?.cancel()
    _binding = null
    carouselAdapter = null
    layoutManager = null
    super.onDestroyView()
  }

  private fun setupInsets() {
    binding.root.doOnApplyWindowInsets { _, insets, _, _ ->
      val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars())
      val bottomPad = requireContext().dimenToPx(R.dimen.myMoviesBottomPadding) + sys.bottom
      binding.root.updatePadding(
        top = requireContext().dimenToPx(R.dimen.spaceSmall),
        bottom = bottomPad,
      )
    }
  }

  private fun setupRandomPage() {
    val lm = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
    layoutManager = lm
    val snapHelper = PagerSnapHelper()
    carouselAdapter = TonightCarouselAdapter(
      onPosterClick = { clickedRealIdx -> showEnlargedModal(clickedRealIdx) },
    )

    with(binding) {
      tonightCarouselRecycler.layoutManager = lm
      tonightCarouselRecycler.adapter = carouselAdapter
      snapHelper.attachToRecyclerView(tonightCarouselRecycler)

      tonightCarouselRecycler.addOnItemTouchListener(object : RecyclerView.SimpleOnItemTouchListener() {
        override fun onInterceptTouchEvent(rv: RecyclerView, e: android.view.MotionEvent): Boolean {
          when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN,
            android.view.MotionEvent.ACTION_MOVE,
            -> rv.parent?.requestDisallowInterceptTouchEvent(true)
            android.view.MotionEvent.ACTION_UP,
            android.view.MotionEvent.ACTION_CANCEL,
            -> rv.parent?.requestDisallowInterceptTouchEvent(false)
          }
          return false
        }
      })

      tonightCarouselRecycler.addOnScrollListener(object : RecyclerView.OnScrollListener() {
        override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
          if (newState == RecyclerView.SCROLL_STATE_IDLE) {
            val snapped = snapHelper.findSnapView(lm) ?: return
            val pos = lm.getPosition(snapped)
            val count = carouselAdapter?.realCount() ?: 0
            if (count > 0) {
              currentRealIndex = ((pos % count) + count) % count
              renderFocusedMeta()
            }
          }
        }
      })

      tonightPrevBtn.onClick { stepCarousel(-1) }
      tonightNextBtn.onClick { stepCarousel(1) }

      tonightNewTop5Btn.onClick {
        top5 = scrobSyncRepository.shuffleTonightTop5(allWatchlistEntries)
        currentRealIndex = 0
        rebuildCarousel()
      }

      tonightRandomTop5Btn.onClick { showRandomPick(fromTop5Only = true) }
      tonightRandomHighBtn.onClick { showRandomPick(fromTop5Only = false) }
    }
  }

  private fun reloadData(force: Boolean = true) {
    if (view == null || !isAdded) return
    if (!force && allWatchlistEntries.isNotEmpty() && scrobSyncRepository.isWatchlistMoviesCacheFresh()) {
      if (lastRenderedService != scrobConfig.audienceRatingService) {
        lastRenderedService = scrobConfig.audienceRatingService
        rebuildCarousel()
      }
      return
    }
    loadJob?.cancel()
    loadJob = viewLifecycleOwner.lifecycleScope.launch {
      if (allWatchlistEntries.isEmpty() && _binding != null) {
        binding.tonightProgress.visibility = View.VISIBLE
      }
      try {
        val loaded = scrobSyncRepository.loadWatchlistMovieEntries(forceRefreshMetadata = false)
        val currentService = scrobConfig.audienceRatingService
        val changed = allWatchlistEntries.size != loaded.size || allWatchlistEntries != loaded
        allWatchlistEntries = loaded
        if (_binding != null && isAdded) {
          if (changed || top5.isEmpty() || lastRenderedService != currentService) {
            lastRenderedService = currentService
            rebuildCarousel()
          }
          binding.tonightProgress.visibility = View.GONE
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Throwable) {
        Timber.e(e, "Failed to load Random movies")
        _binding?.tonightProgress?.visibility = View.GONE
      }
    }
  }

  private fun stepCarousel(delta: Int) {
    val count = top5.size
    if (count <= 1) return
    val lm = layoutManager ?: return
    val currentVirtual = lm.findFirstCompletelyVisibleItemPosition()
      .takeIf { it != RecyclerView.NO_POSITION }
      ?: lm.findFirstVisibleItemPosition()
        .takeIf { it != RecyclerView.NO_POSITION }
      ?: return
    val targetVirtual = (currentVirtual + delta).coerceAtLeast(0)
    binding.tonightCarouselRecycler.smoothScrollToPosition(targetVirtual)
    currentRealIndex = ((targetVirtual % count) + count) % count
    renderFocusedMeta()
  }

  private fun jumpToRealIndex(realIndex: Int) {
    val count = top5.size
    if (count == 0) return
    val lm = layoutManager ?: return
    val currentVirtual = lm.findFirstVisibleItemPosition()
      .takeIf { it >= 0 }
      ?: ((Int.MAX_VALUE / 2) - ((Int.MAX_VALUE / 2) % count))
    val base = currentVirtual - (((currentVirtual % count) + count) % count)
    val targetVirtual = base + realIndex
    binding.tonightCarouselRecycler.smoothScrollToPosition(targetVirtual)
    currentRealIndex = realIndex
    renderFocusedMeta()
  }

  private fun showEnlargedModal(initialIndex: Int) {
    if (top5.isEmpty()) return
    val parent = parentFragment as? FollowedMoviesFragment
    val modalPool = top5.toMutableList()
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
        parentViewModel.refreshData()
        refreshModal()
      },
      onOpenDetails = { entry -> parent?.openMovieDetails(entry.movie) },
    )
  }

  private fun showRandomPick(fromTop5Only: Boolean) {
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
    val parent = parentFragment as? FollowedMoviesFragment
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
      onOpenDetails = { entry -> parent?.openMovieDetails(entry.movie) },
    )
  }

  private fun rebuildCarousel() {
    top5 = scrobSyncRepository.buildTonightTop5(allWatchlistEntries)
    val count = top5.size
    with(binding) {
      tonightEmptyContainer.visibleIf(count == 0)
      tonightCarouselFrame.visibleIf(count > 0)
      tonightInfoContainer.visibleIf(count > 0)
      tonightPrevBtn.visibleIf(count > 1)
      tonightNextBtn.visibleIf(count > 1)

      carouselAdapter?.submitList(top5)
      if (count > 0) {
        currentRealIndex = currentRealIndex.coerceIn(0, count - 1)
        val centerStart = ((Int.MAX_VALUE / 2) - ((Int.MAX_VALUE / 2) % count)) + currentRealIndex
        tonightCarouselRecycler.scrollToPosition(centerStart)
        renderFocusedMeta()
      }

      val highWatchNowCount = allWatchlistEntries.count {
        it.priority == MoviePriority.HIGH && it.isWatchNow
      }
      tonightRandomHighBtn.text = "🎲 All High ($highWatchNowCount)"
    }
  }

  private fun renderFocusedMeta() {
    val count = top5.size
    if (count == 0) return
    val idx = currentRealIndex.coerceIn(0, count - 1)
    val entry = top5[idx]

    with(binding) {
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
            setBackgroundResource(ProgressMoviesR.drawable.bg_pill_gray)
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

      val currentThumbStates = top5.map { it.movie.traktId }
      if (renderedThumbStates != currentThumbStates || tonightThumbsRow.childCount != count) {
        renderedThumbStates = currentThumbStates
        tonightThumbsRow.removeAllViews()
        val thumbW = (40 * density).toInt()
        val thumbH = (58 * density).toInt()
        val thumbMargin = (4 * density).toInt()
        top5.forEachIndexed { i, item ->
          val wrapper = android.widget.FrameLayout(requireContext()).apply {
            layoutParams = LinearLayout.LayoutParams(thumbW, thumbH).apply {
              setMargins(thumbMargin, 0, thumbMargin, 0)
            }
            setOnClickListener { jumpToRealIndex(i) }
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

  override fun onScrollReset() {
    val count = top5.size
    if (count == 0) return
    val center = (Int.MAX_VALUE / 2) - ((Int.MAX_VALUE / 2) % count)
    _binding?.tonightCarouselRecycler?.scrollToPosition(center)
    currentRealIndex = 0
    renderFocusedMeta()
  }
}
