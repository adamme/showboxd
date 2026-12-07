package com.michaldrabik.ui_show

import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
import android.content.res.Configuration.ORIENTATION_PORTRAIT
import android.os.Bundle
import android.view.View
import android.view.ViewGroup.MarginLayoutParams
import android.view.animation.DecelerateInterpolator
import androidx.activity.addCallback
import androidx.constraintlayout.widget.ConstraintSet
import androidx.core.content.ContextCompat
import androidx.core.os.bundleOf
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateMargins
import androidx.core.view.updatePadding
import androidx.fragment.app.setFragmentResultListener
import androidx.fragment.app.viewModels
import androidx.transition.AutoTransition
import androidx.transition.TransitionManager
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.bitmap.CenterCrop
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions.withCrossFade
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.michaldrabik.common.Config.IMAGE_FADE_DURATION_MS
import com.michaldrabik.common.Config.SPOILERS_HIDE_SYMBOL
import com.michaldrabik.common.Config.SPOILERS_REGEX
import com.michaldrabik.common.Mode
import com.michaldrabik.ui_base.BaseFragment
import com.michaldrabik.ui_base.common.sheets.links.LinksBottomSheet
import com.michaldrabik.ui_base.common.sheets.ratings.RatingsBottomSheet
import com.michaldrabik.ui_base.common.sheets.ratings.RatingsBottomSheet.Options.Operation.REMOVE
import com.michaldrabik.ui_base.common.sheets.ratings.RatingsBottomSheet.Options.Operation.SAVE
import com.michaldrabik.ui_base.common.sheets.ratings.RatingsBottomSheet.Options.Type
import com.michaldrabik.ui_base.common.sheets.remove_trakt.RemoveTraktBottomSheet
import com.michaldrabik.ui_base.utilities.SnackbarHost
import com.michaldrabik.ui_base.utilities.events.Event
import com.michaldrabik.ui_base.utilities.events.MessageEvent
import com.michaldrabik.ui_base.utilities.extensions.copyToClipboard
import com.michaldrabik.ui_base.utilities.extensions.dimenToPx
import com.michaldrabik.ui_base.utilities.extensions.doOnApplyWindowInsets
import com.michaldrabik.ui_base.utilities.extensions.fadeIf
import com.michaldrabik.ui_base.utilities.extensions.gone
import com.michaldrabik.ui_base.utilities.extensions.launchAndRepeatStarted
import com.michaldrabik.ui_base.utilities.extensions.navigateToSafe
import com.michaldrabik.ui_base.utilities.extensions.onClick
import com.michaldrabik.ui_base.utilities.extensions.onLongClick
import com.michaldrabik.ui_base.utilities.extensions.openWebUrl
import com.michaldrabik.ui_base.utilities.extensions.requireLong
import com.michaldrabik.ui_base.utilities.extensions.screenHeight
import com.michaldrabik.ui_base.utilities.extensions.screenWidth
import com.michaldrabik.ui_base.utilities.extensions.showInfoSnackbar
import com.michaldrabik.ui_base.utilities.extensions.visible
import com.michaldrabik.ui_base.utilities.extensions.visibleIf
import com.michaldrabik.ui_base.utilities.extensions.withFailListener
import com.michaldrabik.ui_base.utilities.extensions.withSuccessListener
import com.michaldrabik.ui_base.utilities.viewBinding
import com.michaldrabik.ui_comments.fragment.CommentsFragment
import com.michaldrabik.ui_model.Genre
import com.michaldrabik.ui_model.IdTrakt
import com.michaldrabik.ui_model.Image
import com.michaldrabik.ui_model.ImageFamily.SHOW
import com.michaldrabik.ui_model.ImageStatus.UNAVAILABLE
import com.michaldrabik.ui_model.ImageType.FANART
import com.michaldrabik.ui_model.RatingState
import com.michaldrabik.ui_model.Show
import com.michaldrabik.ui_model.SpoilersSettings
import com.michaldrabik.ui_model.Tip.SHOW_DETAILS_GALLERY
import com.michaldrabik.ui_model.Translation
import com.michaldrabik.ui_navigation.java.NavigationArgs
import com.michaldrabik.ui_navigation.java.NavigationArgs.ARG_FAMILY
import com.michaldrabik.ui_navigation.java.NavigationArgs.ARG_ID
import com.michaldrabik.ui_navigation.java.NavigationArgs.ARG_SHOW_ID
import com.michaldrabik.ui_navigation.java.NavigationArgs.ARG_TYPE
import com.michaldrabik.ui_navigation.java.NavigationArgs.REQUEST_MANAGE_LISTS
import com.michaldrabik.ui_navigation.java.NavigationArgs.REQUEST_REMOVE_TRAKT
import com.michaldrabik.ui_show.ShowDetailsEvent.Finish
import com.michaldrabik.ui_show.ShowDetailsEvent.RemoveFromTrakt
import com.michaldrabik.ui_show.databinding.FragmentShowDetailsBinding
import com.michaldrabik.ui_show.views.AddToShowsButton
import dagger.hilt.android.AndroidEntryPoint
import timber.log.Timber
import java.util.Locale.ENGLISH

@SuppressLint("SetTextI18n", "DefaultLocale", "SourceLockedOrientationActivity")
@AndroidEntryPoint
class ShowDetailsFragment : BaseFragment<ShowDetailsViewModel>(R.layout.fragment_show_details) {

  override val navigationId = R.id.showDetailsFragment
  val binding by viewBinding(FragmentShowDetailsBinding::bind)

  override val viewModel by viewModels<ShowDetailsViewModel>()

  private val showId by lazy { IdTrakt(requireLong(ARG_SHOW_ID)) }

  private val imageHeight by lazy {
    if (resources.configuration.orientation == ORIENTATION_PORTRAIT) {
      screenHeight()
    } else {
      screenWidth()
    }
  }
  private val imageRatio by lazy { resources.getString(R.string.detailsImageRatio).toFloat() }
  private val imagePadded by lazy { resources.getBoolean(R.bool.detailsImagePadded) }

  override fun onViewCreated(
    view: View,
    savedInstanceState: Bundle?,
  ) {
    super.onViewCreated(view, savedInstanceState)
    requireActivity().requestedOrientation = SCREEN_ORIENTATION_PORTRAIT
    setupView()
    setupInsets()

    launchAndRepeatStarted(
      { viewModel.uiState.collect { render(it) } },
      { viewModel.eventFlow.collect { handleEvent(it) } },
      { viewModel.messageFlow.collect { renderSnack(it) } },
      doAfterLaunch = {
        if (!isInitialized) {
          viewModel.loadDetails(showId)
          isInitialized = true
        }
      },
    )
  }

  private fun setupView() {
    with(binding) {
      hideNavigation()
      showDetailsImageGuideline.setGuidelineBegin((imageHeight * imageRatio).toInt())
      showDetailsBackArrow.onClick { requireActivity().onBackPressed() }
      showDetailsImage.onClick {
        val bundle = bundleOf(
          ARG_SHOW_ID to showId.id,
          ARG_FAMILY to SHOW,
          ARG_TYPE to FANART,
        )
        navigateToSafe(R.id.actionShowDetailsFragmentToArtGallery, bundle)
      }
      showDetailsTipGallery.onClick {
        it.gone()
        showTip(SHOW_DETAILS_GALLERY)
      }
      showDetailsAddButton.run {
        isEnabled = false
        onAddMyShowsClickListener = { viewModel.addFollowedShow() }
        onAddWatchlistClickListener = { viewModel.addWatchlistShow() }
        onRemoveClickListener = { openStatusSwitcherDialog() }
      }
      showDetailsHideLabel.onClick { viewModel.addHiddenShow() }
      showDetailsTitle.onClick {
        requireContext().copyToClipboard(showDetailsTitle.text.toString())
        showSnack(MessageEvent.Info(R.string.textCopiedToClipboard))
      }
      showDetailsDescription.onLongClick {
        val text = showDetailsDescription.text.toString()
        if (text.count { it.toString() == SPOILERS_HIDE_SYMBOL } == 0) {
          requireContext().copyToClipboard(text)
          showSnack(MessageEvent.Info(R.string.textCopiedToClipboard))
        }
      }
    }
  }

  private fun setupInsets() {
    with(binding) {
      root.doOnApplyWindowInsets { _, insets, _, _ ->
        val inset = insets.getInsets(WindowInsetsCompat.Type.systemBars())
        if (imagePadded) {
          showDetailsMainLayout
            .updatePadding(top = inset.top)
        }
        showDetailsMainContent.updatePadding(bottom = inset.bottom + dimenToPx(R.dimen.spaceNormal))
        (showDetailsBackArrow.layoutParams as MarginLayoutParams).updateMargins(top = inset.top)
      }
    }
  }

  private fun openStatusSwitcherDialog() {
    val currentState = binding.showDetailsAddButton.getState()
    val choices = when (currentState) {
      AddToShowsButton.State.IN_WATCHLIST -> listOf(
        "Move to My Shows" to { viewModel.addFollowedShow() },
        "Remove from Watchlist" to { viewModel.removeFromFollowed() },
      )
      AddToShowsButton.State.IN_MY_SHOWS -> listOf(
        "Move to Watchlist" to { viewModel.addWatchlistShow() },
        "Remove from My Shows" to { viewModel.removeFromFollowed() },
      )
      AddToShowsButton.State.IN_HIDDEN -> listOf(
        "Move to My Shows" to { viewModel.addFollowedShow() },
        "Move to Watchlist" to { viewModel.addWatchlistShow() },
        "Remove from Dropped" to { viewModel.removeFromFollowed() },
      )
      AddToShowsButton.State.ADD -> return
    }
    MaterialAlertDialogBuilder(requireContext(), com.michaldrabik.ui_base.R.style.AlertDialog)
      .setBackground(ContextCompat.getDrawable(requireContext(), com.michaldrabik.ui_base.R.drawable.bg_dialog))
      .setTitle("Change Show Status")
      .setItems(choices.map { it.first }.toTypedArray()) { _, index ->
        choices.getOrNull(index)?.second?.invoke()
      }
      .setNegativeButton(com.michaldrabik.ui_base.R.string.textCancel, null)
      .show()
  }

  private fun handleEvent(event: Event<*>) {
    when (event) {
      is Finish -> requireActivity().onBackPressed()
      is RemoveFromTrakt -> openRemoveTraktSheet(event)
    }
  }

  private var isSyncingPriorityChips = false

  private fun render(uiState: ShowDetailsUiState) {
    uiState.run {
      with(binding) {
        show?.let { show ->
          showDetailsStatus.text = getString(show.status.displayName)
          renderTitleDescription(show, translation, followedState, spoilers)
          renderExtraInfo(show)
          showDetailsActions.trailerChip.run {
            isEnabled = show.trailer.isNotBlank()
            alpha = if (isEnabled) 1.0F else 0.35F
            onClick {
              openWebUrl(show.trailer) ?: showSnack(MessageEvent.Info(R.string.errorCouldNotFindApp))
            }
          }
          showDetailsActions.linksChip.onClick {
            val args = LinksBottomSheet.createBundle(show)
            navigateToSafe(R.id.actionShowDetailsFragmentToLinks, args)
          }
          showDetailsActions.shareChip.run {
            isEnabled = show.ids.imdb.id
              .isNotBlank()
            alpha = if (isEnabled) 1.0F else 0.35F
            onClick { openShareSheet(show) }
          }
          showDetailsAddButton.isEnabled = true
        }
        showLoading?.let {
          showDetailsMainLayout.fadeIf(!it, hardware = true)
          showDetailsMainProgress.visibleIf(it)
        }
        followedState?.let {
          when {
            it.isMyShows -> showDetailsAddButton.setState(AddToShowsButton.State.IN_MY_SHOWS, it.withAnimation)
            it.isWatchlist -> showDetailsAddButton.setState(AddToShowsButton.State.IN_WATCHLIST, it.withAnimation)
            it.isHidden -> showDetailsAddButton.setState(AddToShowsButton.State.IN_HIDDEN, it.withAnimation)
            else -> showDetailsAddButton.setState(AddToShowsButton.State.ADD, it.withAnimation)
          }
          showDetailsHideLabel.visibleIf(!it.isHidden)
        }
        image?.let { renderImage(it) }
        ratingState?.let { renderRating(it, seriesAverageStars, isHearted) }
        watchPriority?.let { renderWatchPriority(it) }
      }
    }
  }

  private fun renderTitleDescription(
    show: Show,
    translation: Translation?,
    followedState: ShowDetailsUiState.FollowedState?,
    spoilersSettings: SpoilersSettings?,
  ) {
    with(binding) {
      var title = show.title
      var description = show.overview

      if (translation?.title?.isNotBlank() == true) {
        title = translation.title
      }
      if (translation?.overview?.isNotBlank() == true) {
        description = translation.overview
      }

      if (followedState == null || spoilersSettings == null) {
        showDetailsTitle.text = title
        showDetailsDescription.text = description
        return
      }

      val isMyShowHidden = spoilersSettings.isMyShowsHidden && followedState.isMyShows
      val isWatchlistHidden = spoilersSettings.isWatchlistShowsHidden && followedState.isWatchlist
      val isHiddenShowHidden = spoilersSettings.isHiddenShowsHidden && followedState.isHidden
      val isNotCollectedHidden = spoilersSettings.isNotCollectedShowsHidden && (!followedState.isInCollection())

      if (isMyShowHidden || isWatchlistHidden || isHiddenShowHidden || isNotCollectedHidden) {
        showDetailsDescription.tag = description
        description = SPOILERS_REGEX.replace(description, SPOILERS_HIDE_SYMBOL)

        if (spoilersSettings.isTapToReveal) {
          with(showDetailsDescription) {
            onClick {
              tag?.let { text = it.toString() }
              enableFoldOnClick()
            }
          }
        }
      }

      showDetailsTitle.text = title
      showDetailsDescription.text = description
    }
  }

  private fun renderExtraInfo(show: Show) {
    val year = if (show.year > 0) String.format(ENGLISH, "%d", show.year) else ""
    val country = if (show.country.isNotBlank()) String.format(ENGLISH, "(%s)", show.country) else ""
    val genres = show.genres
      .take(5)
      .mapNotNull { Genre.fromSlug(it) }
      .joinToString(", ") { getString(it.displayName) }

    val networkYearCountry = listOf(show.network, year, country.uppercase())
      .filter { it.isNotBlank() }
      .joinToString(" ")
    val runtimePart = if (show.runtime > 0) {
      "⏲ ~${show.runtime} ${getString(R.string.textMinutesShort)}"
    } else {
      ""
    }

    binding.showDetailsExtraInfo.text = listOf(networkYearCountry, runtimePart, genres)
      .filter { it.isNotBlank() }
      .joinToString(" | ")
  }

  private fun renderRating(
    rating: RatingState,
    seriesAverageStars: Float? = null,
    isHearted: Boolean = false,
  ) {
    with(binding.showDetailsActions.rateChip) {
      isEnabled = rating.rateLoading == false
      alpha = if (isEnabled) 1.0F else 0.35F

      val heartSuffix = if (isHearted) "  ♥" else ""
      val avgSuffix = seriesAverageStars?.let {
        "Series ★${String.format(java.util.Locale.US, "%.1f", it)}"
      }
      text = when {
        rating.hasRating() && avgSuffix != null -> {
          val userStr = com.michaldrabik.ui_base.common.sheets.ratings.RatingsBottomSheet
            .formatStars(rating.userRating?.rating ?: 0)
          "Rated $userStr · $avgSuffix$heartSuffix"
        }
        rating.hasRating() -> {
          val userStr = com.michaldrabik.ui_base.common.sheets.ratings.RatingsBottomSheet
            .formatStars(rating.userRating?.rating ?: 0)
          "Rated $userStr$heartSuffix"
        }
        avgSuffix != null -> "${getString(R.string.textRate)} · $avgSuffix$heartSuffix"
        else -> "${getString(R.string.textRate)}$heartSuffix"
      }

      onClick {
        openRateDialog()
      }
    }
  }

  private fun renderWatchPriority(priority: com.michaldrabik.data_remote.scrob.model.MoviePriority) {
    val prioHigh = com.michaldrabik.data_remote.scrob.model.MoviePriority.HIGH
    val prioMedium = com.michaldrabik.data_remote.scrob.model.MoviePriority.MEDIUM
    val prioLow = com.michaldrabik.data_remote.scrob.model.MoviePriority.LOW
    val prioNone = com.michaldrabik.data_remote.scrob.model.MoviePriority.UNPRIORITIZED

    with(binding) {
      chipDetailsPrioHigh.isChecked = priority == prioHigh
      chipDetailsPrioMedium.isChecked = priority == prioMedium
      chipDetailsPrioLow.isChecked = priority == prioLow

      chipDetailsPrioHigh.setOnClickListener {
        val next = if (priority == prioHigh) prioNone else prioHigh
        viewModel.setWatchPriority(next)
      }
      chipDetailsPrioMedium.setOnClickListener {
        val next = if (priority == prioMedium) prioNone else prioMedium
        viewModel.setWatchPriority(next)
      }
      chipDetailsPrioLow.setOnClickListener {
        val next = if (priority == prioLow) prioNone else prioLow
        viewModel.setWatchPriority(next)
      }
    }
  }

  private fun renderImage(image: Image) {
    with(binding) {
      if (image.status == UNAVAILABLE) {
        showDetailsImageProgress.gone()
        showDetailsPlaceholder.visible()
        showDetailsImage.isClickable = false
        showDetailsImage.isEnabled = false
        return
      }
      Glide
        .with(this@ShowDetailsFragment)
        .load(image.fullFileUrl)
        .transform(CenterCrop())
        .transition(withCrossFade(IMAGE_FADE_DURATION_MS))
        .withFailListener {
          showDetailsImageProgress.gone()
          showDetailsPlaceholder.visible()
          showDetailsImage.isClickable = true
          showDetailsImage.isEnabled = true
        }.withSuccessListener {
          showDetailsImageProgress.gone()
          showDetailsPlaceholder.gone()
          showDetailsTipGallery.fadeIf(!isTipShown(SHOW_DETAILS_GALLERY))
        }.into(showDetailsImage)
    }
  }

  private fun renderSnack(event: MessageEvent) {
    if (event.textResId == R.string.errorMalformedShow) {
      val host = (requireActivity() as SnackbarHost).provideSnackbarLayout()
      val snack = host.showInfoSnackbar(getString(event.textResId), length = Snackbar.LENGTH_INDEFINITE) {
        viewModel.removeMalformedShow(showId)
      }
      snackbars.add(snack)
      return
    }
    showSnack(event)
  }

  private fun openRemoveTraktSheet(event: RemoveFromTrakt) {
    setFragmentResultListener(REQUEST_REMOVE_TRAKT) { _, bundle ->
      if (bundle.getBoolean(NavigationArgs.RESULT, false)) {
        val text = resources.getString(R.string.textTraktSyncRemovedFromTrakt)
        (requireActivity() as SnackbarHost).provideSnackbarLayout().showInfoSnackbar(text)

        if (event.actionId == R.id.actionShowDetailsFragmentToRemoveTraktProgress) {
          viewModel.refreshSeasons()
        }
      }
    }
    val args = RemoveTraktBottomSheet.createBundle(event.traktIds, event.mode)
    navigateToSafe(event.actionId, args)
  }

  private fun openShareSheet(show: Show) {
    val links = buildList {
      if (show.ids.imdb.id.isNotBlank()) add("https://www.imdb.com/title/${show.ids.imdb.id}")
      if (show.ids.tmdb.id > 0L) add("https://www.themoviedb.org/tv/${show.ids.tmdb.id}")
      if (show.traktId > 0L && show.ids.slug.id.isNotBlank() && !show.ids.slug.id.startsWith("scrob-")) {
        add("https://trakt.tv/shows/${show.ids.slug.id}")
      }
    }
    val intent = Intent().apply {
      val text = buildString {
        append("${show.title}:")
        links.forEach { append("\n$it") }
      }
      action = Intent.ACTION_SEND
      putExtra(Intent.EXTRA_TEXT, text)
      type = "text/plain"
    }

    val shareIntent = Intent.createChooser(intent, "Share ${show.title}")
    startActivity(shareIntent)
  }

  private fun openRateDialog() {
    setFragmentResultListener(NavigationArgs.REQUEST_RATING) { _, bundle ->
      when (bundle.getParcelable<RatingsBottomSheet.Options.Operation>(NavigationArgs.RESULT)) {
        SAVE -> renderSnack(MessageEvent.Info(R.string.textRateSaved))
        REMOVE -> renderSnack(MessageEvent.Info(R.string.textRateRemoved))
        else -> Timber.w("Unknown result")
      }
      viewModel.loadUserRating()
    }
    val bundle = RatingsBottomSheet.createBundle(showId, Type.SHOW)
    navigateToSafe(R.id.actionShowDetailsFragmentToRating, bundle)
  }

  fun showStreamingsView(animate: Boolean) = Unit

  override fun setupBackPressed() {
    val dispatcher = requireActivity().onBackPressedDispatcher
    dispatcher.addCallback(viewLifecycleOwner) {
      isEnabled = false
      findNavControl()?.popBackStack()
    }
  }
}
