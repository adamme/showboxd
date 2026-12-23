package com.michaldrabik.ui_base.common.sheets.ratings

import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.os.Parcelable
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.os.bundleOf
import androidx.core.widget.ImageViewCompat
import androidx.fragment.app.setFragmentResult
import androidx.fragment.app.viewModels
import com.google.android.material.datepicker.MaterialDatePicker
import com.michaldrabik.ui_base.BaseBottomSheetFragment
import com.michaldrabik.ui_base.R
import com.michaldrabik.ui_base.common.views.RateValueView.Direction
import com.michaldrabik.ui_base.databinding.ViewRateSheetBinding
import com.michaldrabik.ui_base.utilities.events.Event
import com.michaldrabik.ui_base.utilities.events.MessageEvent
import com.michaldrabik.ui_base.utilities.extensions.launchAndRepeatStarted
import com.michaldrabik.ui_base.utilities.extensions.onClick
import com.michaldrabik.ui_base.utilities.extensions.requireParcelable
import com.michaldrabik.ui_base.utilities.extensions.showErrorSnackbar
import com.michaldrabik.ui_base.utilities.extensions.showInfoSnackbar
import com.michaldrabik.ui_base.utilities.extensions.visible
import com.michaldrabik.ui_base.utilities.extensions.visibleIf
import com.michaldrabik.ui_base.utilities.viewBinding
import com.michaldrabik.ui_model.IdTrakt
import com.michaldrabik.ui_model.TraktRating
import com.michaldrabik.ui_navigation.java.NavigationArgs
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.parcelize.Parcelize
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

@AndroidEntryPoint
class RatingsBottomSheet : BaseBottomSheetFragment(R.layout.view_rate_sheet) {

  companion object {
    fun createBundle(
      id: IdTrakt,
      type: Options.Type,
      seasonNumber: Int? = null,
      episodeNumber: Int? = null,
      isNewWatchLog: Boolean = false,
    ): Bundle {
      val options = Options(id, type, seasonNumber, episodeNumber, isNewWatchLog)
      return bundleOf(NavigationArgs.ARG_OPTIONS to options)
    }

    private const val INITIAL_RATING = 6 // 3.0 stars
    private val DATE_FMT = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US)

    fun formatStars(rating10: Int): String {
      val stars = rating10 / 2.0
      return if (stars % 1.0 == 0.0) {
        "${stars.toInt()} ★"
      } else {
        "$stars ★"
      }
    }
  }

  private val viewModel by viewModels<RatingsSheetViewModel>()
  private val binding by viewBinding(ViewRateSheetBinding::bind)

  private val options by lazy { requireParcelable<Options>(NavigationArgs.ARG_OPTIONS) }
  private val id by lazy { options.id }
  private val type by lazy { options.type }

  private val starsViews by lazy {
    with(binding) { listOf(star1, star2, star3, star4, star5) }
  }
  private var selectedRating = INITIAL_RATING
  private var hasAppliedInitialRating = false
  private var isBeforeSunrise = LocalTime.now().hour < 4
  private var currentSelectedDate: LocalDate =
    if (LocalTime.now().hour < 4) LocalDate.now().minusDays(1) else LocalDate.now()
  private var sunrisePromptAnswered = false

  override fun getTheme(): Int = R.style.CustomBottomSheetDialog

  override fun onViewCreated(
    view: View,
    savedInstanceState: Bundle?,
  ) {
    super.onViewCreated(view, savedInstanceState)
    setupView()

    launchAndRepeatStarted(
      { viewModel.uiState.collect { render(it) } },
      { viewModel.messageFlow.collect { renderSnackbar(it) } },
      { viewModel.eventFlow.collect { handleEvent(it) } },
      doAfterLaunch = { viewModel.loadRating(id, type, isNewWatchLog = options.isNewWatchLog) },
    )
  }

  private fun setupView() {
    renderRating(INITIAL_RATING, animate = false, syncSlider = true)
    binding.viewRateSheetStarsLayout.visible()

    // Tapping a star selects that whole star (or steps down 0.5 if already selected at that star)
    starsViews.forEachIndexed { idx, star ->
      star.onClick {
        val fullRating = (idx + 1) * 2
        val next = if (selectedRating == fullRating) fullRating - 1 else fullRating
        renderRating(next, animate = true, syncSlider = true)
      }
    }

    binding.viewRateSheetSlider.addOnChangeListener { _, value, fromUser ->
      if (fromUser) {
        val ratingInt = (value * 2f).roundToInt().coerceIn(1, 10)
        renderRating(ratingInt, animate = false, syncSlider = false)
      }
    }

    binding.viewRateSheetHeartButton.onClick {
      binding.viewRateSheetHeartButton.animate()
        .scaleX(0.84f)
        .scaleY(0.84f)
        .setDuration(75L)
        .withEndAction {
          binding.viewRateSheetHeartButton.animate()
            .scaleX(1.0f)
            .scaleY(1.0f)
            .setDuration(110L)
            .start()
        }
        .start()
      viewModel.toggleHeart()
    }

    binding.viewRateSheetChangeDateButton.onClick {
      openDatePicker()
    }
    binding.viewRateSheetDateText.onClick {
      openDatePicker()
    }

    binding.viewRateSheetUseYesterdayButton.onClick {
      sunrisePromptAnswered = true
      viewModel.setWatchDate(LocalDate.now())
    }

    binding.viewRateSheetSaveButton.onClick { commitSave() }

    binding.viewRateSheetRemoveButton.onClick { viewModel.removeRating(id, type) }
  }

  private fun commitSave() {
    viewModel.saveRating(
      rating = selectedRating,
      id = id,
      type = type,
      seasonNumber = options.seasonNumber,
      episodeNumber = options.episodeNumber,
      isNewWatchLog = options.isNewWatchLog,
    )
  }

  private fun openDatePicker() {
    sunrisePromptAnswered = true
    val initialMillis = currentSelectedDate
      .atStartOfDay(ZoneOffset.UTC)
      .toInstant()
      .toEpochMilli()
    val picker = MaterialDatePicker.Builder
      .datePicker()
      .setTheme(R.style.ShowlyDatePicker)
      .setTitleText("Select watch date")
      .setSelection(initialMillis)
      .build()
    picker.addOnPositiveButtonClickListener { selection ->
      val pickedDate = Instant.ofEpochMilli(selection)
        .atZone(ZoneOffset.UTC)
        .toLocalDate()
      viewModel.setWatchDate(pickedDate)
    }
    picker.show(childFragmentManager, "RatingWatchDatePicker")
  }

  private fun render(uiState: RatingsUiState) {
    with(uiState) {
      this@RatingsBottomSheet.isBeforeSunrise = uiState.isBeforeSunrise
      this@RatingsBottomSheet.currentSelectedDate = uiState.selectedDate
      with(binding) {
        isLoading?.let {
          viewRateSheetProgress.visibleIf(it)
          viewRateSheetSaveButton.visibleIf(!it, gone = false)
          viewRateSheetRemoveButton.visibleIf(!it, gone = false)
          viewRateSheetSlider.isEnabled = !it
          starsViews.forEach { view -> view.isEnabled = !it }
        }
        rating?.let {
          viewRateSheetSaveButton.isEnabled = true
          if (isLoading != true) {
            viewRateSheetRemoveButton.visibleIf(it != TraktRating.EMPTY)
          }
          viewRateSheetStarsLayout.visible()
          if (it != TraktRating.EMPTY && isLoading != true && !hasAppliedInitialRating) {
            hasAppliedInitialRating = true
            renderRating(it.rating, animate = false, syncSlider = true)
          }
        }

        // Borderless Heart icon state (filled Letterboxd orange vs unfilled muted slate)
        val heartColor = ContextCompat.getColor(
          requireContext(),
          if (isHearted) R.color.showboxd_heart_filled else R.color.showboxd_heart_empty,
        )
        viewRateSheetHeartButton.setImageResource(
          if (isHearted) R.drawable.ic_heart else R.drawable.ic_heart_outline,
        )
        viewRateSheetHeartButton.imageTintList = ColorStateList.valueOf(heartColor)
        viewRateSheetHeartButton.contentDescription = if (isHearted) "Favorited" else "Favorite"

        // Date row is always available on Movie & Season ratings (both initial & edit);
        // the 12am–4am "today vs yesterday" prompt only shows during initial rating.
        val showDateSection = type == Options.Type.MOVIE || type == Options.Type.SEASON
        viewRateSheetDateRow.visibleIf(showDateSection)
        val today = LocalDate.now()
        val label = when (selectedDate) {
          today -> "Today · ${selectedDate.format(DATE_FMT)}"
          today.minusDays(1) -> "Yesterday · ${selectedDate.format(DATE_FMT)}"
          else -> selectedDate.format(DATE_FMT)
        }
        viewRateSheetDateText.text = "Watch date: $label"
        viewRateSheetSunriseBanner.visibleIf(
          showDateSection && isInitialRating && isBeforeSunrise && selectedDate == today.minusDays(1) && !sunrisePromptAnswered,
        )
      }
    }
  }

  private fun renderRating(
    rate: Int,
    animate: Boolean = false,
    syncSlider: Boolean = false,
  ) {
    val currentRating = selectedRating
    selectedRating = rate.coerceIn(1, 10)
    if (syncSlider) {
      val sliderVal = (selectedRating / 2f).coerceIn(0.5f, 5.0f)
      if (binding.viewRateSheetSlider.value != sliderVal) {
        binding.viewRateSheetSlider.value = sliderVal
      }
    }

    val starsFloat = selectedRating / 2f
    val activeGreen = ColorStateList.valueOf(ContextCompat.getColor(requireContext(), R.color.showboxd_stars_green))
    val inactiveSlate = ColorStateList.valueOf(ContextCompat.getColor(requireContext(), R.color.showboxd_stars_inactive))
    starsViews.forEachIndexed { idx, img ->
      val starPos = idx + 1f
      when {
        starsFloat >= starPos -> {
          img.setImageResource(R.drawable.ic_star)
          ImageViewCompat.setImageTintList(img, activeGreen)
        }
        starsFloat >= starPos - 0.5f -> {
          img.setImageResource(R.drawable.ic_star_half_letterboxd)
          ImageViewCompat.setImageTintList(img, null)
        }
        else -> {
          img.setImageResource(R.drawable.ic_star)
          ImageViewCompat.setImageTintList(img, inactiveSlate)
        }
      }
    }

    val textVal = formatStars(selectedRating)
    if (animate && currentRating != selectedRating) {
      val direction = if (currentRating > selectedRating) Direction.RIGHT else Direction.LEFT
      binding.viewRateSheetRating.setValueAnimated(textVal, direction)
    } else {
      binding.viewRateSheetRating.setValue(textVal)
    }
  }

  private fun renderSnackbar(message: MessageEvent) {
    when (message) {
      is MessageEvent.Info -> binding.viewRateSheetSnackHost.showInfoSnackbar(getString(message.textRestId))
      is MessageEvent.Error -> binding.viewRateSheetSnackHost.showErrorSnackbar(getString(message.textRestId))
    }
  }

  private fun handleEvent(event: Event<*>) {
    when (event) {
      is FinishUiEvent -> closeWithSuccess(event.operation)
    }
  }

  private fun closeWithSuccess(operation: Options.Operation) {
    val result = bundleOf(NavigationArgs.RESULT to operation)
    setFragmentResult(NavigationArgs.REQUEST_RATING, result)
    closeSheet()
  }

  @Parcelize
  data class Options(
    val id: IdTrakt,
    val type: Type,
    val seasonNumber: Int?,
    val episodeNumber: Int?,
    val isNewWatchLog: Boolean = false,
  ) : Parcelable {

    enum class Type {
      SHOW,
      MOVIE,
      EPISODE,
      SEASON,
    }

    @Parcelize
    enum class Operation : Parcelable {
      SAVE,
      REMOVE,
    }
  }
}
