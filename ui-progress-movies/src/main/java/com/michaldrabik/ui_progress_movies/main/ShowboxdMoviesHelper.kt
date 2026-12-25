package com.michaldrabik.ui_progress_movies.main

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.bumptech.glide.Glide
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.michaldrabik.data_remote.scrob.MovieMetadataEnricher
import com.michaldrabik.data_remote.scrob.model.AudienceRatingService
import com.michaldrabik.data_remote.scrob.model.BrowseSortMode
import com.michaldrabik.data_remote.scrob.model.LifecycleStage
import com.michaldrabik.data_remote.scrob.model.MoviePriority
import com.michaldrabik.repository.scrob.ScrobSyncRepository
import com.michaldrabik.repository.scrob.WatchlistMovieEntry
import com.michaldrabik.ui_base.common.views.ShowboxdSearchAddView
import com.michaldrabik.ui_model.Movie
import com.michaldrabik.ui_progress_movies.R
import com.michaldrabik.ui_progress_movies.databinding.DialogBrowseMovieDetailBinding
import com.michaldrabik.ui_progress_movies.databinding.DialogMovieEnlargedPosterBinding
import com.michaldrabik.ui_progress_movies.databinding.DialogQuickPrioritizerBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import com.michaldrabik.ui_base.R as BaseR

object ShowboxdMoviesHelper {

  fun resolveAudienceScore(
    service: AudienceRatingService,
    entry: WatchlistMovieEntry,
  ): String =
    MovieMetadataEnricher.resolveAudienceScore(
      service = service,
      enriched = entry.enriched,
      fallbackTmdbRating = entry.movie.rating,
    )

  fun resolvePosterUrl(rawUrl: String): String {
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty()) return ""
    return if (trimmed.startsWith("/")) {
      "https://image.tmdb.org/t/p/w500$trimmed"
    } else {
      trimmed
    }
  }

  fun titleWithYear(entry: WatchlistMovieEntry): String =
    if (entry.movie.year > 0) "${entry.movie.title} (${entry.movie.year})" else entry.movie.title

  fun browseDateText(entry: WatchlistMovieEntry): String? {
    val stage = entry.enriched.stage
    return when (stage) {
      LifecycleStage.IN_THEATERS -> {
        val vod = entry.enriched.vodDate.trim()
        val notes = entry.enriched.notes.trim()
        when {
          vod.isNotEmpty() -> "VOD: $vod"
          notes.isNotEmpty() -> notes
          else -> "In theaters only"
        }
      }
      LifecycleStage.COMING_SOON -> {
        val parsed = MovieMetadataEnricher.parseLocalDate(entry.enriched.releaseDate)
          ?: entry.movie.released
        when {
          parsed != null -> MovieMetadataEnricher.formatHumanDate(parsed)
          effectiveYear(entry) > 0 -> effectiveYear(entry).toString()
          else -> "TBA"
        }
      }
      LifecycleStage.NEW_RELEASE, LifecycleStage.AVAILABLE -> {
        val yr = effectiveYear(entry)
        if (yr > 0) yr.toString() else null
      }
    }
  }

  fun vodNoteText(entry: WatchlistMovieEntry): String? {
    val stage = entry.enriched.stage
    if (stage != LifecycleStage.IN_THEATERS && stage != LifecycleStage.COMING_SOON) return null
    val vod = entry.enriched.vodDate.trim()
    val notes = entry.enriched.notes.trim()
    return when {
      vod.isNotEmpty() -> "VOD: $vod"
      notes.isNotEmpty() -> notes
      stage == LifecycleStage.IN_THEATERS -> "In theaters only"
      else -> null
    }
  }

  fun stagePillStyle(
    context: Context,
    stage: LifecycleStage,
  ): Pair<Int, Int>? =
    when (stage) {
      LifecycleStage.COMING_SOON ->
        R.drawable.bg_pill_gray to ContextCompat.getColor(context, BaseR.color.showboxd_stage_coming_soon_text)
      LifecycleStage.IN_THEATERS ->
        R.drawable.bg_pill_blue to ContextCompat.getColor(context, BaseR.color.showboxd_stage_theaters_text)
      LifecycleStage.NEW_RELEASE ->
        R.drawable.bg_pill_green to ContextCompat.getColor(context, BaseR.color.showboxd_stage_new_release_text)
      LifecycleStage.AVAILABLE -> null
    }

  fun priorityPillStyle(
    context: Context,
    priority: MoviePriority,
  ): Pair<Int, Int>? =
    when (priority) {
      MoviePriority.HIGH ->
        BaseR.drawable.bg_prio_high to ContextCompat.getColor(context, BaseR.color.showboxd_prio_high_text_checked)
      MoviePriority.MEDIUM ->
        BaseR.drawable.bg_prio_medium to ContextCompat.getColor(context, BaseR.color.showboxd_prio_med_text_checked)
      MoviePriority.LOW ->
        BaseR.drawable.bg_prio_low to ContextCompat.getColor(context, BaseR.color.showboxd_prio_low_text_checked)
      MoviePriority.UNPRIORITIZED -> null
      MoviePriority.COMPLETED, MoviePriority.WONT_WATCH ->
        BaseR.drawable.bg_prio_low to ContextCompat.getColor(context, BaseR.color.showboxd_prio_low_text_checked)
    }

  fun resolveAudienceScorePercent(
    service: AudienceRatingService,
    entry: WatchlistMovieEntry,
  ): Int? {
    val raw = resolveAudienceScore(service, entry).trim()
    if (raw.isEmpty()) return null
    val numStr = Regex("""\d+(?:\.\d+)?""").find(raw)?.value ?: return null
    val num = numStr.toDoubleOrNull() ?: return null
    return when (service) {
      AudienceRatingService.ROTTEN_TOMATOES,
      AudienceRatingService.METASCORE,
      -> kotlin.math.round(num).toInt().coerceIn(0, 100)
      AudienceRatingService.IMDB,
      AudienceRatingService.TMDB,
      -> if (raw.contains("%") || raw.contains("/100") || num > 10.0) {
        kotlin.math.round(num).toInt().coerceIn(0, 100)
      } else {
        kotlin.math.round(num * 10.0).toInt().coerceIn(0, 100)
      }
    }
  }

  fun formatRatingThreshold(
    minRating: Int,
    service: AudienceRatingService,
  ): String {
    if (minRating <= 0) return "Any"
    return when (service) {
      AudienceRatingService.ROTTEN_TOMATOES -> "$minRating%+"
      AudienceRatingService.METASCORE -> "$minRating+"
      AudienceRatingService.IMDB, AudienceRatingService.TMDB -> {
        val tenScale = minRating / 10.0
        if (minRating % 10 == 0) "${tenScale.toInt()}.0+" else String.format(java.util.Locale.US, "%.1f+", tenScale)
      }
    }
  }

  fun formatPriorityRatingChipLabel(
    priority: MoviePriority?,
    minRating: Int,
    service: AudienceRatingService,
  ): String {
    val parts = mutableListOf<String>()
    priority?.let { parts.add(it.label) }
    if (minRating > 0) parts.add(formatRatingThreshold(minRating, service))
    return if (parts.isEmpty()) "Priority ▾" else "${parts.joinToString(" · ")} ▾"
  }

  fun showPriorityAndRatingFilterDialog(
    context: Context,
    currentPriority: MoviePriority?,
    currentMinRating: Int,
    ratingService: AudienceRatingService,
    onApply: (MoviePriority?, Int) -> Unit,
  ) {
    val dp = context.resources.displayMetrics.density
    fun Int.dpPx() = (this * dp).toInt()

    var pickedPriority: MoviePriority? = currentPriority
    var pickedMinRating: Int = currentMinRating

    val container = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(20.dpPx(), 12.dpPx(), 20.dpPx(), 4.dpPx())
    }

    val prioHeader = TextView(context).apply {
      text = "Priority"
      textSize = 13f
      setTextColor(ContextCompat.getColor(context, BaseR.color.showboxd_chip_unchecked_text))
      setPadding(0, 0, 0, 6.dpPx())
    }
    container.addView(prioHeader)

    val prioGroup = ChipGroup(context).apply {
      isSingleSelection = true
      isSelectionRequired = true
      chipSpacingHorizontal = 6.dpPx()
    }
    val prioOptions: List<Pair<String, MoviePriority?>> = listOf(
      "Any" to null,
      "High" to MoviePriority.HIGH,
      "Medium" to MoviePriority.MEDIUM,
      "Low" to MoviePriority.LOW,
    )
    prioOptions.forEach { (label, prio) ->
      val chip = Chip(context, null, com.google.android.material.R.attr.chipStyle).apply {
        id = View.generateViewId()
        text = label
        isCheckable = true
        isCheckedIconVisible = false
        setEnsureMinTouchTargetSize(false)
        setChipBackgroundColorResource(BaseR.color.selector_showboxd_pewter_chip_bg)
        setChipStrokeColorResource(BaseR.color.selector_showboxd_pewter_chip_stroke)
        chipStrokeWidth = 1f * dp
        setTextColor(ContextCompat.getColorStateList(context, BaseR.color.selector_showboxd_pewter_chip_text))
        isChecked = prio == currentPriority
        setOnClickListener { pickedPriority = prio }
      }
      prioGroup.addView(chip)
    }
    container.addView(prioGroup)

    val ratingHeader = TextView(context).apply {
      text = "Audience Rating (${ratingService.label})"
      textSize = 13f
      setTextColor(ContextCompat.getColor(context, BaseR.color.showboxd_chip_unchecked_text))
      setPadding(0, 14.dpPx(), 0, 6.dpPx())
    }
    container.addView(ratingHeader)

    val ratingGroup = ChipGroup(context).apply {
      isSingleSelection = true
      isSelectionRequired = true
      chipSpacingHorizontal = 6.dpPx()
      chipSpacingVertical = 4.dpPx()
    }
    val ratingSteps = listOf(0, 60, 70, 75, 80, 85, 90)
    ratingSteps.forEach { step ->
      val chip = Chip(context, null, com.google.android.material.R.attr.chipStyle).apply {
        id = View.generateViewId()
        text = formatRatingThreshold(step, ratingService)
        isCheckable = true
        isCheckedIconVisible = false
        setEnsureMinTouchTargetSize(false)
        setChipBackgroundColorResource(BaseR.color.selector_showboxd_pewter_chip_bg)
        setChipStrokeColorResource(BaseR.color.selector_showboxd_pewter_chip_stroke)
        chipStrokeWidth = 1f * dp
        setTextColor(ContextCompat.getColorStateList(context, BaseR.color.selector_showboxd_pewter_chip_text))
        isChecked = step == currentMinRating
        setOnClickListener { pickedMinRating = step }
      }
      ratingGroup.addView(chip)
    }
    container.addView(ratingGroup)

    MaterialAlertDialogBuilder(context, BaseR.style.AlertDialog)
      .setBackground(ContextCompat.getDrawable(context, BaseR.drawable.bg_dialog))
      .setTitle("Priority & Audience Rating")
      .setView(container)
      .setPositiveButton("Apply") { _, _ ->
        onApply(pickedPriority, pickedMinRating)
      }
      .setNeutralButton("Clear") { _, _ ->
        onApply(null, 0)
      }
      .setNegativeButton(BaseR.string.textCancel, null)
      .show()
  }

  fun filterAndSortBrowse(
    allEntries: List<WatchlistMovieEntry>,
    query: String,
    filterMode: BrowseFilterMode,
    selectedGenreSlugs: Set<String> = emptySet(),
    priorityFilter: MoviePriority? = null,
    minAudienceRating: Int = 0,
    ratingService: AudienceRatingService = AudienceRatingService.ROTTEN_TOMATOES,
    sortMode: BrowseSortMode = BrowseSortMode.NEW_RELEASE,
  ): List<WatchlistMovieEntry> {
    val q = query.trim().lowercase()
    return allEntries
      .asSequence()
      .filter { entry ->
        if (q.isEmpty()) {
          true
        } else {
          entry.movie.title.lowercase().contains(q) || entry.movie.year.toString().contains(q)
        }
      }
      .filter { entry ->
        when (filterMode) {
          BrowseFilterMode.ALL -> true
          BrowseFilterMode.HIGH -> entry.priority == MoviePriority.HIGH
          BrowseFilterMode.WATCH_NOW -> entry.isWatchNow
          BrowseFilterMode.HIDE_UNRELEASED -> entry.enriched.stage != LifecycleStage.COMING_SOON
        }
      }
      .filter { entry ->
        priorityFilter == null || entry.priority == priorityFilter
      }
      .filter { entry ->
        if (minAudienceRating <= 0) {
          true
        } else {
          val score = resolveAudienceScorePercent(ratingService, entry)
          score != null && score >= minAudienceRating
        }
      }
      .filter { entry ->
        if (selectedGenreSlugs.isEmpty()) {
          true
        } else {
          val movieSlugs = entry.movie.genres.map { it.lowercase() }
          val enrichedGenre = entry.enriched.genre.trim().lowercase()
          val matchesTimeTravel = "time-travel" in selectedGenreSlugs && (
            entry.enriched.isTimeTravel ||
              MovieMetadataEnricher.isTimeTravelText(
                entry.movie.title,
                entry.enriched.plot.ifBlank { entry.movie.overview },
                entry.movie.genres,
              )
            )
          val matchesChristmas = "christmas" in selectedGenreSlugs && (
            if (entry.enriched.christmasVetted) {
              entry.enriched.isChristmas
            } else {
              entry.enriched.isChristmas ||
                MovieMetadataEnricher.isChristmasText(
                  entry.movie.title,
                  entry.enriched.plot.ifBlank { entry.movie.overview },
                  entry.movie.genres,
                )
            }
            )
          matchesTimeTravel ||
            matchesChristmas ||
            movieSlugs.any { it in selectedGenreSlugs } ||
            (enrichedGenre.isNotBlank() && selectedGenreSlugs.any { slug ->
              enrichedGenre == slug ||
                enrichedGenre.replace(" ", "-") == slug ||
                enrichedGenre.contains(slug.replace("-", " "))
            })
        }
      }
      .sortedWith(
        compareBy<WatchlistMovieEntry> { browseSectionRank(it.enriched.stage) }
          .thenBy { entry ->
            if (entry.enriched.stage == LifecycleStage.COMING_SOON) comingSoonSortKey(entry) else 0L
          }
          .thenBy { entry ->
            if (browseSectionRank(entry.enriched.stage) != 2) {
              0
            } else {
              when (sortMode) {
                BrowseSortMode.NEW_RELEASE -> if (entry.enriched.stage == LifecycleStage.NEW_RELEASE) 0 else 1
                BrowseSortMode.PINNED -> if (entry.isPinnedTop5) 0 else 1
              }
            }
          }
          .thenBy { entry ->
            if (browseSectionRank(entry.enriched.stage) != 2) {
              0
            } else {
              when (sortMode) {
                BrowseSortMode.NEW_RELEASE -> if (entry.isPinnedTop5) 0 else 1
                BrowseSortMode.PINNED -> if (entry.enriched.stage == LifecycleStage.NEW_RELEASE) 0 else 1
              }
            }
          }
          .thenBy { priorityRank(it.priority) }
          .thenByDescending { effectiveYear(it) }
          .thenByDescending { releaseDateEpochDay(it) }
          .thenBy { it.movie.title.lowercase() },
      )
      .toList()
  }

  private fun releaseDateEpochDay(entry: WatchlistMovieEntry): Long {
    val parsed = MovieMetadataEnricher.parseLocalDate(entry.enriched.releaseDate)
      ?: entry.movie.released
    return parsed?.toEpochDay() ?: Long.MIN_VALUE
  }

  private fun comingSoonSortKey(entry: WatchlistMovieEntry): Long {
    val parsed = MovieMetadataEnricher.parseLocalDate(entry.enriched.releaseDate)
      ?: entry.movie.released
    if (parsed != null) return parsed.toEpochDay()
    val yr = effectiveYear(entry)
    if (yr > 0) return java.time.LocalDate.of(yr, 12, 31).toEpochDay()
    return Long.MAX_VALUE
  }

  private fun browseSectionRank(stage: LifecycleStage): Int =
    when (stage) {
      LifecycleStage.COMING_SOON -> 0
      LifecycleStage.IN_THEATERS -> 1
      LifecycleStage.NEW_RELEASE, LifecycleStage.AVAILABLE -> 2
    }

  private fun effectiveYear(entry: WatchlistMovieEntry): Int =
    entry.movie.year.takeIf { it > 0 }
      ?: entry.enriched.releaseDate.take(4).toIntOrNull()
      ?: 0

  private fun priorityRank(p: MoviePriority): Int =
    when (p) {
      MoviePriority.HIGH -> 0
      MoviePriority.MEDIUM -> 1
      MoviePriority.LOW -> 2
      MoviePriority.UNPRIORITIZED -> 3
      MoviePriority.COMPLETED -> 4
      MoviePriority.WONT_WATCH -> 5
    }

  fun showEnlargedPosterModal(
    context: Context,
    pool: List<WatchlistMovieEntry>,
    initialIndex: Int,
    ratingService: AudienceRatingService = AudienceRatingService.ROTTEN_TOMATOES,
    secondaryButtonText: (WatchlistMovieEntry) -> String,
    onSecondaryClick: (WatchlistMovieEntry, () -> Unit) -> Unit,
    onOpenDetails: (WatchlistMovieEntry) -> Unit,
  ) {
    if (pool.isEmpty()) return
    var currentIndex = initialIndex.coerceIn(0, pool.lastIndex)
    val b = DialogMovieEnlargedPosterBinding.inflate(LayoutInflater.from(context))

    val dialog = MaterialAlertDialogBuilder(context, BaseR.style.AlertDialog)
      .setBackground(ContextCompat.getDrawable(context, BaseR.drawable.bg_dialog))
      .setView(b.root)
      .setNegativeButton(BaseR.string.textCancel, null)
      .create()

    fun bindCurrent() {
      val entry = pool[currentIndex]
      val poster = resolvePosterUrl(entry.enriched.posterUrl)
      if (poster.isNotBlank()) {
        Glide.with(b.enlargedPosterImage).load(poster).centerCrop().into(b.enlargedPosterImage)
      } else {
        b.enlargedPosterImage.setImageResource(BaseR.drawable.bg_media_view_placeholder)
      }
      b.enlargedTitle.text = titleWithYear(entry)

      val score = resolveAudienceScore(ratingService, entry)
      b.enlargedPopcorn.visibility = if (score.isNotEmpty()) View.VISIBLE else View.GONE
      val parts = mutableListOf<String>()
      if (score.isNotEmpty()) parts.add(score)
      if (entry.enriched.isNetflix) parts.add("Netflix")
      b.enlargedMeta.text = parts.joinToString(" · ")

      b.enlargedPlot.text = entry.enriched.plot.ifBlank { entry.movie.overview.ifBlank { "No plot description available." } }
      b.enlargedSecondaryBtn.text = secondaryButtonText(entry)

      val hasMultiple = pool.size > 1
      b.enlargedPrevBtn.visibility = if (hasMultiple) View.VISIBLE else View.GONE
      b.enlargedNextBtn.visibility = if (hasMultiple) View.VISIBLE else View.GONE
    }

    b.enlargedPrevBtn.setOnClickListener {
      currentIndex = if (currentIndex == 0) pool.lastIndex else currentIndex - 1
      bindCurrent()
    }
    b.enlargedNextBtn.setOnClickListener {
      currentIndex = (currentIndex + 1) % pool.size
      bindCurrent()
    }
    b.enlargedSecondaryBtn.setOnClickListener {
      onSecondaryClick(pool[currentIndex]) {
        bindCurrent()
      }
    }
    b.enlargedDetailsBtn.setOnClickListener {
      dialog.dismiss()
      onOpenDetails(pool[currentIndex])
    }

    bindCurrent()
    dialog.show()
  }

  fun showBrowseMovieDetailDialog(
    context: Context,
    entry: WatchlistMovieEntry,
    repository: ScrobSyncRepository,
    scope: CoroutineScope,
    ratingService: AudienceRatingService = AudienceRatingService.ROTTEN_TOMATOES,
    onPriorityApplied: (MoviePriority, Movie) -> Unit,
    onPinToggled: () -> Unit,
    onOpenFullMoviePage: (Movie) -> Unit,
    onMatchFixed: (Movie) -> Unit = {},
  ) {
    val b = DialogBrowseMovieDetailBinding.inflate(LayoutInflater.from(context))
    val poster = resolvePosterUrl(entry.enriched.posterUrl)
    if (poster.isNotBlank()) {
      Glide.with(b.detailPoster).load(poster).centerCrop().into(b.detailPoster)
    } else {
      b.detailPoster.setImageResource(BaseR.drawable.bg_media_view_placeholder)
    }

    b.detailTitle.text = titleWithYear(entry)
    val style = stagePillStyle(context, entry.enriched.stage)
    if (style != null) {
      b.detailStage.visibility = View.VISIBLE
      b.detailStage.setBackgroundResource(style.first)
      b.detailStage.setTextColor(style.second)
      b.detailStage.text = entry.enriched.stage.label
    } else {
      b.detailStage.visibility = View.GONE
    }

    val vodNote = vodNoteText(entry)
    b.detailVodNote.visibility = if (vodNote != null) View.VISIBLE else View.GONE
    b.detailVodNote.text = vodNote.orEmpty()

    val score = resolveAudienceScore(ratingService, entry)
    b.detailPopcorn.visibility = if (score.isNotEmpty()) View.VISIBLE else View.GONE
    b.detailScore.text = score
    b.detailNetflix.visibility = if (entry.enriched.isNetflix) View.VISIBLE else View.GONE
    b.detailPlot.text = entry.enriched.plot.ifBlank { entry.movie.overview.ifBlank { "No overview available." } }

    val chipEntries = listOf(
      b.chipPrioHigh to MoviePriority.HIGH,
      b.chipPrioMedium to MoviePriority.MEDIUM,
      b.chipPrioLow to MoviePriority.LOW,
      b.chipPrioCompleted to MoviePriority.COMPLETED,
      b.chipPrioWontWatch to MoviePriority.WONT_WATCH,
    )
    var isSyncingChips = false
    fun syncChipsTo(prio: MoviePriority) {
      isSyncingChips = true
      chipEntries.forEach { (chip, p) -> chip.isChecked = (p == prio) }
      isSyncingChips = false
    }
    syncChipsTo(entry.priority)

    var pendingPriority: MoviePriority? = null

    val dialog = MaterialAlertDialogBuilder(context, BaseR.style.AlertDialog)
      .setBackground(ContextCompat.getDrawable(context, BaseR.drawable.bg_dialog))
      .setView(b.root)
      .setNegativeButton(BaseR.string.textCancel, null)
      .create()

    chipEntries.forEach { (chip, chosen) ->
      chip.setOnCheckedChangeListener { _, isChecked ->
        if (isSyncingChips) return@setOnCheckedChangeListener
        if (isChecked) {
          isSyncingChips = true
          chipEntries.forEach { (otherChip, _) ->
            if (otherChip !== chip) otherChip.isChecked = false
          }
          isSyncingChips = false
          if (chosen == entry.priority) {
            pendingPriority = null
            b.detailConfirmBar.visibility = View.GONE
          } else {
            pendingPriority = chosen
            b.detailConfirmBar.visibility = View.VISIBLE
            b.detailConfirmMessage.text = when (chosen) {
              MoviePriority.WONT_WATCH -> "Remove \"${entry.movie.title}\" from Watchlist (Won't Watch)?"
              MoviePriority.COMPLETED -> "Mark \"${entry.movie.title}\" Completed and rate?"
              else -> "Save priority change to ${chosen.label}?"
            }
          }
        } else {
          if (chipEntries.none { it.first.isChecked }) {
            pendingPriority = null
            b.detailConfirmBar.visibility = View.GONE
          }
        }
      }
    }

    b.detailConfirmCancelBtn.setOnClickListener {
      pendingPriority = null
      b.detailConfirmBar.visibility = View.GONE
      syncChipsTo(entry.priority)
    }

    b.detailConfirmSaveBtn.setOnClickListener {
      val chosen = pendingPriority ?: return@setOnClickListener
      b.detailConfirmSaveBtn.isEnabled = false
      scope.launch {
        runCatching {
          repository.applyPriorityChange(entry.movie, chosen)
        }.onSuccess {
          dialog.dismiss()
          onPriorityApplied(chosen, entry.movie)
        }.onFailure { err ->
          b.detailConfirmSaveBtn.isEnabled = true
          Toast.makeText(context, err.message ?: "Update failed", Toast.LENGTH_SHORT).show()
        }
      }
    }

    var isPinned = entry.isPinnedTop5
    fun syncDetailPinButton() {
      b.detailPinBtn.text = if (isPinned) "Pinned · Unpin" else "Pin to Top"
      val fg = if (isPinned) {
        android.graphics.Color.WHITE
      } else {
        ContextCompat.getColor(context, BaseR.color.showboxd_pin_unchecked_fg)
      }
      b.detailPinBtn.setTextColor(fg)
      b.detailPinBtn.iconTint = android.content.res.ColorStateList.valueOf(fg)
      b.detailPinBtn.strokeColor = android.content.res.ColorStateList.valueOf(
        ContextCompat.getColor(
          context,
          if (isPinned) BaseR.color.showboxd_chip_checked_stroke else BaseR.color.showboxd_pin_unchecked_stroke,
        ),
      )
      b.detailPinBtn.backgroundTintList = android.content.res.ColorStateList.valueOf(
        ContextCompat.getColor(
          context,
          if (isPinned) BaseR.color.showboxd_chip_checked_bg else BaseR.color.showboxd_pin_unchecked_bg,
        ),
      )
    }
    syncDetailPinButton()
    b.detailPinBtn.setOnClickListener {
      isPinned = repository.toggleTop5Pin(entry.movie.ids.tmdb.id)
      syncDetailPinButton()
      onPinToggled()
    }

    b.detailOpenFullBtn.setOnClickListener {
      dialog.dismiss()
      onOpenFullMoviePage(entry.movie)
    }

    b.detailFixMatchBtn.setOnClickListener {
      showFixMatchDialog(
        context = context,
        entry = entry,
        repository = repository,
        scope = scope,
        onFixed = { fixedMovie ->
          dialog.dismiss()
          onMatchFixed(fixedMovie)
        },
      )
    }

    dialog.show()
  }

  private fun showFixMatchDialog(
    context: Context,
    entry: WatchlistMovieEntry,
    repository: ScrobSyncRepository,
    scope: CoroutineScope,
    onFixed: (Movie) -> Unit,
  ) {
    val searchView = ShowboxdSearchAddView(context)
    val density = context.resources.displayMetrics.density
    val dialogHeight = (context.resources.displayMetrics.heightPixels * 0.65f).toInt()
      .coerceAtLeast((360 * density).toInt())
    searchView.layoutParams = android.view.ViewGroup.LayoutParams(
      android.view.ViewGroup.LayoutParams.MATCH_PARENT,
      dialogHeight,
    )
    searchView.setPadding(0, (10 * density).toInt(), 0, 0)

    val searchDialog = MaterialAlertDialogBuilder(context, BaseR.style.AlertDialog)
      .setBackground(ContextCompat.getDrawable(context, BaseR.drawable.bg_dialog))
      .setTitle("Fix Match: ${entry.movie.title}")
      .setView(searchView)
      .setNegativeButton(BaseR.string.textCancel, null)
      .create()

    var isApplying = false
    searchView.configureForFixMatch(
      repository = repository,
      coroutineScope = scope,
      initialQuery = entry.movie.title,
      currentMovie = entry.movie,
      onCandidateSelected = { candidate ->
        if (isApplying) return@configureForFixMatch
        isApplying = true
        Toast.makeText(context, "Updating match to \"${candidate.title}\"…", Toast.LENGTH_SHORT).show()
        scope.launch {
          runCatching {
            repository.fixMovieMatch(entry, candidate)
          }.onSuccess { fixed ->
            searchDialog.dismiss()
            Toast.makeText(context, "Matched to \"${fixed.title}\"", Toast.LENGTH_SHORT).show()
            onFixed(fixed)
          }.onFailure { err ->
            isApplying = false
            Toast.makeText(context, err.message ?: "Fix match failed", Toast.LENGTH_SHORT).show()
          }
        }
      },
    )

    searchDialog.show()
    searchDialog.window?.setLayout(
      android.view.ViewGroup.LayoutParams.MATCH_PARENT,
      android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
    )
  }

  fun showQuickPrioritizerDialog(
    context: Context,
    unprioritized: List<WatchlistMovieEntry>,
    repository: ScrobSyncRepository,
    scope: CoroutineScope,
    ratingService: AudienceRatingService = AudienceRatingService.ROTTEN_TOMATOES,
    onDone: () -> Unit,
  ) {
    if (unprioritized.isEmpty()) return
    val queue = unprioritized.toMutableList()
    var index = 0
    var doneDispatched = false
    fun notifyDoneOnce() {
      if (!doneDispatched) {
        doneDispatched = true
        onDone()
      }
    }
    val b = DialogQuickPrioritizerBinding.inflate(LayoutInflater.from(context))

    val pendingJobs = mutableListOf<kotlinx.coroutines.Job>()
    fun notifyDoneAfterSaves() {
      val jobsSnapshot = pendingJobs.toList()
      if (jobsSnapshot.all { !it.isActive }) {
        notifyDoneOnce()
      } else {
        scope.launch {
          jobsSnapshot.forEach { it.join() }
          notifyDoneOnce()
        }
      }
    }
    val dialog = MaterialAlertDialogBuilder(context, BaseR.style.AlertDialog)
      .setBackground(ContextCompat.getDrawable(context, BaseR.drawable.bg_dialog))
      .setTitle("Quick Prioritizer")
      .setView(b.root)
      .setNegativeButton("Done") { _, _ -> notifyDoneAfterSaves() }
      .create()
    dialog.setOnDismissListener { notifyDoneAfterSaves() }

    fun renderCurrent() {
      if (index >= queue.size) {
        dialog.dismiss()
        notifyDoneAfterSaves()
        return
      }
      val entry = queue[index]
      b.prioritizerProgressText.text = "${index + 1} / ${queue.size} unprioritized"
      b.prioritizerTitle.text = titleWithYear(entry)
      val score = resolveAudienceScore(ratingService, entry).takeIf { it.isNotBlank() }
      b.prioritizerMeta.text = listOfNotNull(entry.enriched.stage.label, score).joinToString(" · ")
      b.prioritizerPlot.text = entry.enriched.plot.ifBlank { entry.movie.overview }
      val poster = resolvePosterUrl(entry.enriched.posterUrl)
      if (poster.isNotBlank()) {
        Glide.with(b.prioritizerPoster).load(poster).centerCrop().into(b.prioritizerPoster)
      } else {
        b.prioritizerPoster.setImageResource(BaseR.drawable.bg_media_view_placeholder)
      }
    }

    fun applyAndNext(priority: MoviePriority) {
      val entry = queue.getOrNull(index) ?: return
      val job = scope.launch {
        runCatching { repository.applyPriorityChange(entry.movie, priority) }
      }
      pendingJobs.add(job)
      index++
      renderCurrent()
    }

    b.prioritizerHighBtn.setOnClickListener { applyAndNext(MoviePriority.HIGH) }
    b.prioritizerMedBtn.setOnClickListener { applyAndNext(MoviePriority.MEDIUM) }
    b.prioritizerLowBtn.setOnClickListener { applyAndNext(MoviePriority.LOW) }
    b.prioritizerWontWatchBtn.setOnClickListener { applyAndNext(MoviePriority.WONT_WATCH) }
    b.prioritizerSkipBtn.setOnClickListener {
      index++
      renderCurrent()
    }

    renderCurrent()
    dialog.show()
  }
}

enum class BrowseFilterMode {
  ALL,
  HIGH,
  WATCH_NOW,
  HIDE_UNRELEASED,
}
