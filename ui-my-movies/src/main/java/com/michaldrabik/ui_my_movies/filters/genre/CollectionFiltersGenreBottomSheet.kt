package com.michaldrabik.ui_my_movies.filters.genre

import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.os.bundleOf
import androidx.core.view.forEach
import androidx.fragment.app.setFragmentResult
import androidx.fragment.app.viewModels
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.michaldrabik.ui_base.BaseBottomSheetFragment
import com.michaldrabik.ui_base.utilities.events.Event
import com.michaldrabik.ui_base.utilities.extensions.colorFromAttr
import com.michaldrabik.ui_base.utilities.extensions.launchAndRepeatStarted
import com.michaldrabik.ui_base.utilities.extensions.onClick
import com.michaldrabik.ui_base.utilities.extensions.requireSerializable
import com.michaldrabik.ui_base.utilities.extensions.screenHeight
import com.michaldrabik.ui_base.utilities.extensions.visibleIf
import com.michaldrabik.ui_base.utilities.viewBinding
import com.michaldrabik.ui_model.Genre
import com.michaldrabik.ui_my_movies.R
import com.michaldrabik.ui_my_movies.databinding.ViewMoviesFiltersGenresBinding
import com.michaldrabik.ui_my_movies.filters.CollectionFiltersOrigin
import com.michaldrabik.ui_my_movies.filters.CollectionFiltersUiEvent.ApplyFilters
import com.michaldrabik.ui_my_movies.filters.CollectionFiltersUiEvent.CloseFilters
import dagger.hilt.android.AndroidEntryPoint
import com.michaldrabik.ui_base.R as BaseR

@AndroidEntryPoint
internal class CollectionFiltersGenreBottomSheet : BaseBottomSheetFragment(R.layout.view_movies_filters_genres) {

  companion object {
    private const val ARG_ORIGIN = "ARG_ORIGIN"
    const val REQUEST_COLLECTION_FILTERS_GENRE = "REQUEST_COLLECTION_FILTERS_GENRE"

    fun createBundle(origin: CollectionFiltersOrigin): Bundle = bundleOf(ARG_ORIGIN to origin)
  }

  private val viewModel by viewModels<CollectionFiltersGenreViewModel>()
  private val binding by viewBinding(ViewMoviesFiltersGenresBinding::bind)

  override fun getTheme(): Int = R.style.CustomBottomSheetDialog

  override fun onViewCreated(
    view: View,
    savedInstanceState: Bundle?,
  ) {
    super.onViewCreated(view, savedInstanceState)
    setupView()

    launchAndRepeatStarted(
      { viewModel.uiState.collect { render(it) } },
      { viewModel.eventFlow.collect { handleEvent(it) } },
      doAfterLaunch = {
        val origin = requireSerializable<CollectionFiltersOrigin>(ARG_ORIGIN)
        viewModel.loadData(origin)
      },
    )
  }

  @SuppressLint("SetTextI18n")
  private fun setupView() {
    val behavior: BottomSheetBehavior<*> = (dialog as BottomSheetDialog).behavior
    behavior.skipCollapsed = true
    behavior.maxHeight = (screenHeight() * 0.9).toInt()

    with(binding) {
      applyButton.onClick { saveGenres() }
      clearButton.onClick { clearSelectedGenres() }
    }
  }

  private fun clearSelectedGenres() {
    with(binding) {
      genresPinnedChipGroup.forEach { (it as? Chip)?.isChecked = false }
      genresChipGroup.forEach { (it as? Chip)?.isChecked = false }
      clearButton.visibleIf(false)
    }
  }

  private fun collectSelectedGenres(): List<Genre> {
    val selected = mutableListOf<Genre>()
    binding.genresPinnedChipGroup.forEach { child ->
      val chip = child as? Chip ?: return@forEach
      if (chip.isChecked) selected.add(Genre.valueOf(chip.tag.toString()))
    }
    binding.genresChipGroup.forEach { child ->
      val chip = child as? Chip ?: return@forEach
      if (chip.isChecked) selected.add(Genre.valueOf(chip.tag.toString()))
    }
    return selected
  }

  private fun saveGenres() {
    viewModel.saveGenres(collectSelectedGenres())
  }

  private fun render(uiState: CollectionFiltersGenreUiState) {
    with(uiState) {
      genres?.let { renderGenres(it, pinnedGenres) }
    }
  }

  private fun renderGenres(
    genres: List<Genre>,
    pinnedGenres: Set<Genre>,
  ) {
    with(binding) {
      genresPinnedChipGroup.removeAllViews()
      genresChipGroup.removeAllViews()
      clearButton.visibleIf(genres.isNotEmpty())

      val selectedNames = genres.map { it.name }.toSet()
      val sortedAll = Genre.values().sortedBy { requireContext().getString(it.displayName) }
      val pinned = sortedAll.filter { it in pinnedGenres }
      val unpinned = if (pinned.isNotEmpty()) sortedAll.filter { it !in pinnedGenres } else sortedAll

      val hasPinned = pinned.isNotEmpty()
      genresPinnedHeader.visibleIf(hasPinned)
      genresPinnedChipGroup.visibleIf(hasPinned)
      genresAllHeader.visibleIf(hasPinned)

      pinned.forEach { genre ->
        genresPinnedChipGroup.addView(createGenreChip(genre, isChecked = genre.name in selectedNames, isPinned = true))
      }
      unpinned.forEach { genre ->
        genresChipGroup.addView(createGenreChip(genre, isChecked = genre.name in selectedNames, isPinned = false))
      }
    }
  }

  private fun createGenreChip(
    genre: Genre,
    isChecked: Boolean,
    isPinned: Boolean,
  ): Chip =
    Chip(requireContext()).apply {
      tag = genre.name
      text = requireContext().getString(genre.displayName)
      isCheckable = true
      isCheckedIconVisible = false
      isCloseIconVisible = true
      setCloseIconResource(if (isPinned) BaseR.drawable.ic_star else BaseR.drawable.ic_star_empty)
      closeIconTint = ColorStateList.valueOf(
        if (isPinned) {
          Color.parseColor("#FFB300")
        } else {
          context.colorFromAttr(android.R.attr.textColorSecondary)
        },
      )
      setEnsureMinTouchTargetSize(false)
      shapeAppearanceModel = shapeAppearanceModel
        .toBuilder()
        .setAllCornerSizes(100f)
        .build()
      chipBackgroundColor = ContextCompat.getColorStateList(context, R.color.selector_discover_chip_background)
      setChipStrokeColorResource(R.color.selector_discover_chip_stroke)
      setChipStrokeWidthResource(R.dimen.discoverFilterChipStroke)
      setTextColor(ContextCompat.getColorStateList(context, R.color.selector_discover_chip_text))
      this.isChecked = isChecked
      setOnCheckedChangeListener { _, _ ->
        binding.clearButton.visibleIf(collectSelectedGenres().isNotEmpty())
      }
      setOnCloseIconClickListener {
        viewModel.togglePinGenre(genre, collectSelectedGenres())
      }
      setOnLongClickListener {
        viewModel.togglePinGenre(genre, collectSelectedGenres())
        true
      }
    }

  private fun handleEvent(event: Event<*>) {
    when (event) {
      is ApplyFilters -> {
        setFragmentResult(REQUEST_COLLECTION_FILTERS_GENRE, Bundle.EMPTY)
        closeSheet()
      }
      is CloseFilters -> {
        closeSheet()
      }
    }
  }
}
