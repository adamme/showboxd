package com.michaldrabik.ui_base.common.views

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.GridLayout
import androidx.core.content.ContextCompat
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.michaldrabik.data_remote.scrob.model.MoviePriority
import com.michaldrabik.repository.scrob.DiaryEntry
import com.michaldrabik.repository.scrob.DiaryEntryType
import com.michaldrabik.repository.scrob.DiaryFilter
import com.michaldrabik.repository.scrob.ScrobSyncRepository
import com.michaldrabik.ui_base.R
import com.michaldrabik.ui_base.databinding.DialogDiaryRatingFilterBinding
import com.michaldrabik.ui_base.databinding.ItemShowboxdDiaryMonthHeaderBinding
import com.michaldrabik.ui_base.databinding.ItemShowboxdMasterDiaryBinding
import com.michaldrabik.ui_base.databinding.ViewShowboxdMasterDiaryBinding
import com.michaldrabik.ui_base.utilities.InstantPosterCache
import com.michaldrabik.ui_model.Movie
import com.michaldrabik.ui_model.Show
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

class ShowboxdMasterDiaryView @JvmOverloads constructor(
  context: Context,
  attrs: AttributeSet? = null,
  defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {

  enum class RatingFilterMode { ANY, EXACT, AT_LEAST, UNRATED }

  companion object {
    private val sharedMonthFmt: DateTimeFormatter = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.US)

    private class PrebuiltDiaryState(
      val sourceEntries: List<DiaryEntry>,
      val moviesCount: Int,
      val seasonsCount: Int,
      val groupedRows: List<DiaryRow>,
    )

    @Volatile
    private var prebuiltDefault: PrebuiltDiaryState? = null

    fun prewarmDefaultRows(entries: List<DiaryEntry>) {
      if (entries.isEmpty()) return
      var mCount = 0
      var sCount = 0
      for (e in entries) {
        if (e.type == DiaryEntryType.MOVIE) mCount++ else sCount++
      }
      val rows = buildGroupedRowsStatic(entries)
      prebuiltDefault = PrebuiltDiaryState(
        sourceEntries = entries,
        moviesCount = mCount,
        seasonsCount = sCount,
        groupedRows = rows,
      )
    }

    private fun buildGroupedRowsStatic(entries: List<DiaryEntry>): List<DiaryRow> {
      if (entries.isEmpty()) return emptyList()
      val out = ArrayList<DiaryRow>(entries.size + 24)
      var lastYear = Int.MIN_VALUE
      var lastMonth = Int.MIN_VALUE
      for (i in entries.indices) {
        val entry = entries[i]
        val zdt = entry.watchedAt
        val y = zdt.year
        val m = zdt.monthValue
        if (y != lastYear || m != lastMonth) {
          lastYear = y
          lastMonth = m
          val monthKey = "$y-$m"
          val label = runCatching { sharedMonthFmt.format(zdt).uppercase(Locale.US) }
            .getOrDefault("${zdt.month.name} $y")
          out.add(DiaryRow.MonthHeader(monthKey = monthKey, label = label))
        }
        val next = entries.getOrNull(i + 1)
        val nextSameMonth = next != null &&
          next.watchedAt.year == y &&
          next.watchedAt.monthValue == m
        out.add(DiaryRow.EntryItem(entry = entry, showBottomDivider = nextSameMonth))
      }
      return out
    }
  }

  private val binding = ViewShowboxdMasterDiaryBinding.inflate(LayoutInflater.from(context), this, true)

  private var allEntries: List<DiaryEntry> = emptyList()
  private var currentFilter: DiaryFilter = DiaryFilter.ALL
  private var searchQuery: String = ""
  private var ratingFilterMode: RatingFilterMode = RatingFilterMode.ANY
  private var ratingFilterHalfSteps: Int = 0
  private var heartedOnly: Boolean = false

  private var onFilterChanged: ((DiaryFilter) -> Unit)? = null
  private var onEntryRateClick: ((DiaryEntry) -> Unit)? = null
  private var onEntryDetailsClick: ((DiaryEntry) -> Unit)? = null
  private var onHeartToggle: ((DiaryEntry) -> Unit)? = null
  private var onLogWatchClick: (() -> Unit)? = null
  var onRatingFilterUiChanged: ((label: String, isActive: Boolean) -> Unit)? = null

  private val posterWidthPx = (34f * resources.displayMetrics.density).roundToInt().coerceAtLeast(1)
  private val posterHeightPx = (50f * resources.displayMetrics.density).roundToInt().coerceAtLeast(1)

  private val adapter = DiaryAdapter(
    posterWidthPx = posterWidthPx,
    posterHeightPx = posterHeightPx,
    onRateClick = { entry -> onEntryRateClick?.invoke(entry) },
    onDetailsClick = { entry -> onEntryDetailsClick?.invoke(entry) },
  )

  init {
    binding.diaryRecycler.layoutManager = LinearLayoutManager(context)
    binding.diaryRecycler.adapter = adapter
    binding.diaryRecycler.setHasFixedSize(true)
    binding.diaryRecycler.setItemViewCacheSize(24)
    binding.diaryRecycler.itemAnimator = null
    binding.diaryRecycler.isNestedScrollingEnabled = false
    binding.diaryYearFastScroller.attachToRecyclerView(binding.diaryRecycler)

    binding.diaryFilterChips.setOnCheckedStateChangeListener { _, checkedIds ->
      val next = when (checkedIds.firstOrNull()) {
        R.id.chipDiaryMovies -> DiaryFilter.MOVIES
        R.id.chipDiaryShows -> DiaryFilter.SHOWS
        else -> DiaryFilter.ALL
      }
      if (next != currentFilter) {
        currentFilter = next
        onFilterChanged?.invoke(next)
        applyDisplay()
      }
    }

    binding.diaryLogWatchButton.setOnClickListener {
      onLogWatchClick?.invoke()
    }
    binding.chipDiaryRatingFilter.setOnClickListener {
      showRatingFilterDialog()
    }
    binding.chipDiaryResetFilter.setOnClickListener {
      resetRatingAndHeartFilters()
    }
  }

  fun openRatingFilterDialog() = showRatingFilterDialog()

  fun resetRatingAndHeartFilters() {
    heartedOnly = false
    ratingFilterMode = RatingFilterMode.ANY
    ratingFilterHalfSteps = 0
    applyDisplay()
  }

  fun setExternalFilterBarEnabled(enabled: Boolean) {
    binding.diaryFilterBarRow.visibility = if (enabled) View.GONE else View.VISIBLE
  }

  fun configure(
    onFilterChanged: (DiaryFilter) -> Unit,
    onEntryRateClick: (DiaryEntry) -> Unit,
    onEntryDetailsClick: (DiaryEntry) -> Unit,
    onHeartToggle: (DiaryEntry) -> Unit,
    onLogWatchClick: () -> Unit,
  ) {
    this.onFilterChanged = onFilterChanged
    this.onEntryRateClick = onEntryRateClick
    this.onEntryDetailsClick = onEntryDetailsClick
    this.onHeartToggle = onHeartToggle
    this.onLogWatchClick = onLogWatchClick
  }

  fun setHeaderTopPadding(topPx: Int) {
    binding.diaryRootContainer.updatePadding(top = topPx)
  }

  fun getRecycler(): RecyclerView = binding.diaryRecycler

  fun render(
    entries: List<DiaryEntry>,
    filter: DiaryFilter,
    isLoading: Boolean = false,
  ) {
    allEntries = entries
    currentFilter = filter
    when (filter) {
      DiaryFilter.ALL -> if (!binding.chipDiaryAll.isChecked) binding.chipDiaryAll.isChecked = true
      DiaryFilter.MOVIES -> if (!binding.chipDiaryMovies.isChecked) binding.chipDiaryMovies.isChecked = true
      DiaryFilter.SHOWS -> if (!binding.chipDiaryShows.isChecked) binding.chipDiaryShows.isChecked = true
    }
    binding.diaryProgress.visibility = if (isLoading && entries.isEmpty()) View.VISIBLE else View.GONE
    applyDisplay()
  }

  fun setSearchQuery(query: String) {
    searchQuery = query.trim()
    applyDisplay()
  }

  fun showQuickLogDialog(
    repository: ScrobSyncRepository,
    scope: CoroutineScope,
    onRateMovie: (Movie) -> Unit,
    onOpenShow: (Show) -> Unit,
  ) {
    val searchView = ShowboxdSearchAddView(context).apply {
      layoutParams = ViewGroup.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        (460 * resources.displayMetrics.density).toInt(),
      )
    }
    val dialog = MaterialAlertDialogBuilder(context, R.style.AlertDialog)
      .setBackground(ContextCompat.getDrawable(context, R.drawable.bg_dialog))
      .setTitle("Log a Watch")
      .setView(searchView)
      .setNegativeButton(R.string.textCancel, null)
      .create()

    searchView.configure(
      repository = repository,
      coroutineScope = scope,
      defaultMediaType = "all",
      moviesOnly = false,
      onMovieAdded = { movie ->
        scope.launch {
          runCatching { repository.applyPriorityChange(movie, MoviePriority.COMPLETED) }
          dialog.dismiss()
          onRateMovie(movie)
        }
      },
      onShowAdded = { show ->
        dialog.dismiss()
        onOpenShow(show)
      },
      onOpenExistingMovie = { movie ->
        scope.launch {
          runCatching { repository.applyPriorityChange(movie, MoviePriority.COMPLETED) }
          dialog.dismiss()
          onRateMovie(movie)
        }
      },
      onOpenExistingShow = { show ->
        dialog.dismiss()
        onOpenShow(show)
      },
      onQuickLogMovie = { candidate ->
        scope.launch {
          runCatching {
            val movie = repository.prepareMovieForQuickLog(candidate)
            dialog.dismiss()
            onRateMovie(movie)
          }
        }
      },
    )
    dialog.show()
    searchView.focusSearch()
  }

  private fun showRatingFilterDialog() {
    val db = DialogDiaryRatingFilterBinding.inflate(LayoutInflater.from(context))
    var chosenMode = if (ratingFilterMode == RatingFilterMode.AT_LEAST) {
      RatingFilterMode.AT_LEAST
    } else {
      RatingFilterMode.EXACT
    }
    if (chosenMode == RatingFilterMode.AT_LEAST) {
      db.chipRatingModeAtLeast.isChecked = true
    } else {
      db.chipRatingModeExact.isChecked = true
    }
    db.ratingFilterModeChips.setOnCheckedStateChangeListener { _, checkedIds ->
      chosenMode = if (checkedIds.firstOrNull() == R.id.chipRatingModeAtLeast) {
        RatingFilterMode.AT_LEAST
      } else {
        RatingFilterMode.EXACT
      }
    }

    var chosenHearted = heartedOnly
    db.chipRatingFilterHeart.isChecked = chosenHearted
    db.chipRatingFilterHeart.setOnCheckedChangeListener { _, isChecked ->
      chosenHearted = isChecked
    }

    val dialog = MaterialAlertDialogBuilder(context, R.style.AlertDialog)
      .setBackground(ContextCompat.getDrawable(context, R.drawable.bg_dialog))
      .setView(db.root)
      .setPositiveButton("Done") { _, _ ->
        heartedOnly = chosenHearted
        if (ratingFilterHalfSteps > 0 &&
          (ratingFilterMode == RatingFilterMode.EXACT || ratingFilterMode == RatingFilterMode.AT_LEAST)
        ) {
          ratingFilterMode = chosenMode
        }
        applyDisplay()
      }
      .setNegativeButton(R.string.textCancel, null)
      .create()

    val density = resources.displayMetrics.density
    val gapPx = (4 * density).toInt()
    val btnHeightPx = (38 * density).toInt()
    val greenColor = ContextCompat.getColor(context, R.color.showboxd_stars_green)
    val selectedBg = ContextCompat.getColor(context, R.color.showboxd_chip_checked_bg)
    val selectedStroke = ContextCompat.getColor(context, R.color.showboxd_chip_checked_stroke)
    val unselectedBg = ContextCompat.getColor(context, R.color.showboxd_chip_unchecked_bg)
    val unselectedStroke = ContextCompat.getColor(context, R.color.showboxd_chip_unchecked_stroke)
    val secondaryText = ContextCompat.getColor(context, R.color.showboxd_diary_year)

    for (step in 10 downTo 1) {
      val starsFloat = step / 2f
      val starsGlyph = DiaryAdapter.formatCompactStars(starsFloat)
      val numLabel = String.format(Locale.US, " %.1f", starsFloat)
      val isSelected = (ratingFilterMode == RatingFilterMode.EXACT || ratingFilterMode == RatingFilterMode.AT_LEAST) &&
        ratingFilterHalfSteps == step

      val label = SpannableStringBuilder(starsGlyph + numLabel).apply {
        setSpan(ForegroundColorSpan(greenColor), 0, starsGlyph.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        setSpan(
          ForegroundColorSpan(if (isSelected) Color.WHITE else secondaryText),
          starsGlyph.length,
          length,
          Spannable.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
        setSpan(RelativeSizeSpan(0.86f), starsGlyph.length, length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
      }

      val btn = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
        text = label
        isAllCaps = false
        textSize = 13f
        insetTop = 0
        insetBottom = 0
        cornerRadius = (10 * density).toInt()
        strokeWidth = (1 * density).toInt()
        backgroundTintList = ColorStateList.valueOf(if (isSelected) selectedBg else unselectedBg)
        strokeColor = ColorStateList.valueOf(if (isSelected) selectedStroke else unselectedStroke)
        layoutParams = GridLayout.LayoutParams().apply {
          width = 0
          height = btnHeightPx
          columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
          setMargins(gapPx, gapPx, gapPx, gapPx)
        }
        setOnClickListener {
          heartedOnly = chosenHearted
          ratingFilterMode = chosenMode
          ratingFilterHalfSteps = step
          dialog.dismiss()
          applyDisplay()
        }
      }
      db.ratingStarsGrid.addView(btn)
    }

    if (ratingFilterMode == RatingFilterMode.UNRATED) {
      db.ratingFilterUnratedBtn.backgroundTintList = ColorStateList.valueOf(selectedBg)
      db.ratingFilterUnratedBtn.strokeColor = ColorStateList.valueOf(selectedStroke)
      db.ratingFilterUnratedBtn.setTextColor(Color.WHITE)
    }
    if (ratingFilterMode == RatingFilterMode.ANY) {
      db.ratingFilterAnyBtn.backgroundTintList = ColorStateList.valueOf(selectedBg)
      db.ratingFilterAnyBtn.strokeColor = ColorStateList.valueOf(selectedStroke)
      db.ratingFilterAnyBtn.setTextColor(Color.WHITE)
    }

    db.ratingFilterUnratedBtn.setOnClickListener {
      ratingFilterMode = RatingFilterMode.UNRATED
      ratingFilterHalfSteps = 0
      dialog.dismiss()
      applyDisplay()
    }
    db.ratingFilterAnyBtn.setOnClickListener {
      ratingFilterMode = RatingFilterMode.ANY
      ratingFilterHalfSteps = 0
      heartedOnly = false
      dialog.dismiss()
      applyDisplay()
    }

    dialog.show()
  }

  private fun syncRatingFilterChips() {
    val active = heartedOnly || ratingFilterMode != RatingFilterMode.ANY
    val starsText = DiaryAdapter.formatCompactStars(ratingFilterHalfSteps / 2f)
    val ratingPart = when (ratingFilterMode) {
      RatingFilterMode.ANY -> null
      RatingFilterMode.EXACT -> starsText
      RatingFilterMode.AT_LEAST -> "≥ $starsText"
      RatingFilterMode.UNRATED -> "Unrated"
    }
    val label = when {
      heartedOnly && ratingPart != null -> "♥ $ratingPart ▾"
      heartedOnly -> "♥ ▾"
      ratingPart != null -> "$ratingPart ▾"
      else -> "★ Rating ▾"
    }
    binding.chipDiaryRatingFilter.text = label
    binding.chipDiaryRatingFilter.setChipBackgroundColorResource(
      if (active) R.color.showboxd_chip_checked_bg else R.color.showboxd_chip_unchecked_bg,
    )
    binding.chipDiaryRatingFilter.setChipStrokeColorResource(
      if (active) R.color.showboxd_chip_checked_stroke else R.color.showboxd_chip_unchecked_stroke,
    )
    binding.chipDiaryRatingFilter.setTextColor(
      ContextCompat.getColor(
        context,
        if (active) R.color.showboxd_chip_checked_text else R.color.showboxd_chip_unchecked_text,
      ),
    )

    binding.chipDiaryResetFilter.visibility = if (active) View.VISIBLE else View.GONE
    onRatingFilterUiChanged?.invoke(label, active)
  }

  private fun applyDisplay() {
    syncRatingFilterChips()

    val isDefaultUnfiltered = currentFilter == DiaryFilter.ALL &&
      !heartedOnly &&
      ratingFilterMode == RatingFilterMode.ANY &&
      searchQuery.isEmpty()

    if (isDefaultUnfiltered && allEntries.isNotEmpty()) {
      val cached = prebuiltDefault?.takeIf { it.sourceEntries === allEntries }
        ?: run {
          prewarmDefaultRows(allEntries)
          prebuiltDefault
        }
      if (cached != null) {
        binding.diarySummaryText.text =
          "${allEntries.size} entries · ${cached.moviesCount} films · ${cached.seasonsCount} TV seasons"
        adapter.submitList(cached.groupedRows)
        binding.diaryYearFastScroller.setYearAnchors(buildYearAnchors(cached.groupedRows))
        binding.diaryEmptyView.visibility = View.GONE
        return
      }
    }

    val byType = when (currentFilter) {
      DiaryFilter.ALL -> allEntries
      DiaryFilter.MOVIES -> allEntries.filter { it.type == DiaryEntryType.MOVIE }
      DiaryFilter.SHOWS -> allEntries.filter { it.type == DiaryEntryType.SEASON }
    }
    val byHeart = if (heartedOnly) byType.filter { it.isHearted } else byType
    val byRating = when (ratingFilterMode) {
      RatingFilterMode.ANY -> byHeart
      RatingFilterMode.UNRATED -> byHeart.filter { (it.ratingStars ?: 0f) <= 0f }
      RatingFilterMode.EXACT -> byHeart.filter { entry ->
        val steps = entry.ratingStars?.takeIf { it > 0f }?.let { (it * 2f).roundToInt() }
        steps != null && steps == ratingFilterHalfSteps
      }
      RatingFilterMode.AT_LEAST -> byHeart.filter { entry ->
        val steps = entry.ratingStars?.takeIf { it > 0f }?.let { (it * 2f).roundToInt() }
        steps != null && steps >= ratingFilterHalfSteps
      }
    }

    val q = searchQuery.lowercase(Locale.US)
    val filtered = if (q.isEmpty()) {
      byRating
    } else {
      byRating.filter {
        it.title.lowercase(Locale.US).contains(q) ||
          it.subtitle.lowercase(Locale.US).contains(q) ||
          (it.year > 0 && it.year.toString().contains(q))
      }
    }

    val moviesCount = filtered.count { it.type == DiaryEntryType.MOVIE }
    val seasonsCount = filtered.count { it.type == DiaryEntryType.SEASON }
    binding.diarySummaryText.text =
      "${filtered.size} entries · $moviesCount films · $seasonsCount TV seasons"

    val groupedRows = buildMonthGroupedRows(filtered)
    adapter.submitList(groupedRows)
    binding.diaryYearFastScroller.setYearAnchors(buildYearAnchors(groupedRows))
    val isEmpty = filtered.isEmpty() && binding.diaryProgress.visibility != View.VISIBLE
    binding.diaryEmptyView.visibility = if (isEmpty) View.VISIBLE else View.GONE
    if (isEmpty && allEntries.isNotEmpty()) {
      binding.diaryEmptyTitle.text = "No matching diary entries"
      binding.diaryEmptySubtitle.text = "Try clearing or changing your rating & heart filters."
    } else {
      binding.diaryEmptyTitle.text = "Your Diary is empty"
      binding.diaryEmptySubtitle.text =
        "Movies you watch or complete on Scrob and finished TV seasons appear here chronologically."
    }
  }

  private fun buildMonthGroupedRows(entries: List<DiaryEntry>): List<DiaryRow> =
    buildGroupedRowsStatic(entries)

  private fun buildYearAnchors(rows: List<DiaryRow>): List<DiaryYearFastScroller.YearAnchor> {
    if (rows.isEmpty()) return emptyList()
    val out = ArrayList<DiaryYearFastScroller.YearAnchor>()
    var lastYear = Int.MIN_VALUE
    for (i in rows.indices) {
      val year = when (val row = rows[i]) {
        is DiaryRow.MonthHeader -> row.monthKey.substringBefore('-').toIntOrNull()
        is DiaryRow.EntryItem -> row.entry.watchedAt.year
      } ?: continue
      if (year != lastYear) {
        lastYear = year
        out.add(DiaryYearFastScroller.YearAnchor(year = year, adapterPosition = i))
      }
    }
    return out
  }

  private sealed class DiaryRow {
    abstract val rowId: String

    data class MonthHeader(
      val monthKey: String,
      val label: String,
    ) : DiaryRow() {
      override val rowId: String = "header:$monthKey"
    }

    data class EntryItem(
      val entry: DiaryEntry,
      val showBottomDivider: Boolean,
    ) : DiaryRow() {
      override val rowId: String = entry.id
    }
  }

  private class DiaryAdapter(
    private val posterWidthPx: Int,
    private val posterHeightPx: Int,
    private val onRateClick: (DiaryEntry) -> Unit,
    private val onDetailsClick: (DiaryEntry) -> Unit,
  ) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    companion object {
      private const val VIEW_TYPE_MONTH_HEADER = 0
      private const val VIEW_TYPE_ENTRY = 1

      fun formatCompactStars(stars: Float): String {
        val clamped = stars.coerceIn(0f, 5f)
        val full = clamped.toInt()
        val hasHalf = (clamped - full) >= 0.25f
        return buildString {
          repeat(full) { append('★') }
          if (hasHalf) append('½')
        }
      }
    }

    private var items: List<DiaryRow> = emptyList()

    fun submitList(newItems: List<DiaryRow>) {
      val oldItems = items
      if (oldItems === newItems) return
      if (oldItems.isEmpty()) {
        items = newItems
        if (newItems.isNotEmpty()) {
          notifyDataSetChanged()
        }
        return
      }
      if (newItems.isEmpty()) {
        items = emptyList()
        notifyDataSetChanged()
        return
      }
      if (oldItems.size == newItems.size && rowsHaveSameUi(oldItems, newItems)) {
        items = newItems
        return
      }
      val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
        override fun getOldListSize(): Int = oldItems.size
        override fun getNewListSize(): Int = newItems.size
        override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
          oldItems[oldItemPosition].rowId == newItems[newItemPosition].rowId
        override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
          rowSameUi(oldItems[oldItemPosition], newItems[newItemPosition])
      })
      items = newItems
      diff.dispatchUpdatesTo(this)
    }

    private fun rowsHaveSameUi(a: List<DiaryRow>, b: List<DiaryRow>): Boolean {
      if (a.size != b.size) return false
      for (i in a.indices) {
        if (!rowSameUi(a[i], b[i])) return false
      }
      return true
    }

    private fun rowSameUi(a: DiaryRow, b: DiaryRow): Boolean =
      when {
        a is DiaryRow.MonthHeader && b is DiaryRow.MonthHeader -> a == b
        a is DiaryRow.EntryItem && b is DiaryRow.EntryItem ->
          a.showBottomDivider == b.showBottomDivider && a.entry.hasSameUiContent(b.entry)
        else -> false
      }

    override fun getItemCount(): Int = items.size

    override fun getItemViewType(position: Int): Int =
      when (items[position]) {
        is DiaryRow.MonthHeader -> VIEW_TYPE_MONTH_HEADER
        is DiaryRow.EntryItem -> VIEW_TYPE_ENTRY
      }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
      val inflater = LayoutInflater.from(parent.context)
      return when (viewType) {
        VIEW_TYPE_MONTH_HEADER -> HeaderVH(ItemShowboxdDiaryMonthHeaderBinding.inflate(inflater, parent, false))
        else -> EntryVH(ItemShowboxdMasterDiaryBinding.inflate(inflater, parent, false))
      }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
      when (val row = items[position]) {
        is DiaryRow.MonthHeader -> (holder as HeaderVH).bind(row)
        is DiaryRow.EntryItem -> (holder as EntryVH).bind(row)
      }
    }

    private class HeaderVH(
      private val b: ItemShowboxdDiaryMonthHeaderBinding,
    ) : RecyclerView.ViewHolder(b.root) {
      fun bind(row: DiaryRow.MonthHeader) {
        b.diaryMonthHeaderText.text = row.label
      }
    }

    private inner class EntryVH(
      private val b: ItemShowboxdMasterDiaryBinding,
    ) : RecyclerView.ViewHolder(b.root) {
      private val colorYear = ContextCompat.getColor(b.root.context, R.color.showboxd_diary_year)
      private val colorStarsRated = ContextCompat.getColor(b.root.context, R.color.showboxd_stars_green)
      private val colorUnratedHint = ContextCompat.getColor(b.root.context, R.color.showboxd_diary_unrated)
      private var boundPosterUrl: String? = null

      fun bind(row: DiaryRow.EntryItem) {
        val entry = row.entry
        b.diaryItemDayBox.text = entry.watchedAt.dayOfMonth.toString()

        val cleanTitle = entry.title.trim()
        val ssb = SpannableStringBuilder()
        ssb.append(cleanTitle)
        ssb.setSpan(StyleSpan(Typeface.BOLD), 0, cleanTitle.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        if (entry.year > 0 && !cleanTitle.contains("(${entry.year})")) {
          val yrStart = ssb.length
          ssb.append("  ${entry.year}")
          ssb.setSpan(ForegroundColorSpan(colorYear), yrStart, ssb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
          ssb.setSpan(RelativeSizeSpan(0.83f), yrStart, ssb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        b.diaryItemTitle.text = ssb

        val stars = entry.ratingStars
        if (stars != null && stars > 0f) {
          b.diaryItemRating.visibility = View.VISIBLE
          b.diaryItemRating.text = formatCompactStars(stars)
          b.diaryItemRating.setTextColor(colorStarsRated)
          b.diaryItemRating.textSize = 13f
        } else {
          b.diaryItemRating.visibility = View.VISIBLE
          b.diaryItemRating.text = "Rate"
          b.diaryItemRating.setTextColor(colorUnratedHint)
          b.diaryItemRating.textSize = 11.5f
        }

        // Heart is ONLY shown when hearted, right next to the star rating
        b.diaryItemHeartIcon.visibility = if (entry.isHearted) View.VISIBLE else View.GONE

        val seriesAvg = entry.seriesAverageStars
        if (seriesAvg != null) {
          b.diaryItemSeriesAvg.visibility = View.VISIBLE
          b.diaryItemSeriesAvg.text = String.format(Locale.US, "Series ★%.1f", seriesAvg)
        } else {
          b.diaryItemSeriesAvg.visibility = View.GONE
        }

        val showAudience = (entry.ratingStars ?: 0f) > 0f && !entry.audienceScore.isNullOrBlank()
        b.diaryItemAudienceRow.visibility = if (showAudience) View.VISIBLE else View.GONE
        if (showAudience) {
          b.diaryItemAudienceScore.text = entry.audienceScore
        }

        val nextPoster = entry.posterUrl
        if (nextPoster.isNotBlank()) {
          if (boundPosterUrl != nextPoster) {
            boundPosterUrl = nextPoster
            val instantBmp = InstantPosterCache.get(InstantPosterCache.SLOT_DIARY, nextPoster)
            if (instantBmp != null) {
              Glide.with(b.diaryItemPoster).clear(b.diaryItemPoster)
              b.diaryItemPoster.setImageBitmap(instantBmp)
            } else {
              val captureTop = bindingAdapterPosition in 0..28
              val appFilesDir = b.root.context.applicationContext.filesDir
              Glide.with(b.diaryItemPoster)
                .load(nextPoster)
                .diskCacheStrategy(DiskCacheStrategy.ALL)
                .override(posterWidthPx, posterHeightPx)
                .centerCrop()
                .dontAnimate()
                .addListener(object : RequestListener<Drawable?> {
                  override fun onLoadFailed(
                    e: GlideException?,
                    model: Any?,
                    target: Target<Drawable?>,
                    isFirstResource: Boolean,
                  ): Boolean = false

                  override fun onResourceReady(
                    resource: Drawable?,
                    model: Any,
                    target: Target<Drawable?>?,
                    dataSource: DataSource,
                    isFirstResource: Boolean,
                  ): Boolean {
                    if (captureTop) {
                      InstantPosterCache.capture(appFilesDir, InstantPosterCache.SLOT_DIARY, nextPoster, resource)
                    }
                    return false
                  }
                })
                .into(b.diaryItemPoster)
            }
          }
        } else {
          boundPosterUrl = null
          Glide.with(b.diaryItemPoster).clear(b.diaryItemPoster)
          b.diaryItemPoster.setImageResource(R.drawable.bg_media_view_placeholder)
        }

        b.diaryItemDivider.visibility = if (row.showBottomDivider) View.VISIBLE else View.GONE

        b.diaryItemPosterCard.setOnClickListener { onDetailsClick(entry) }
        b.root.setOnClickListener { onRateClick(entry) }
        b.root.setOnLongClickListener {
          onDetailsClick(entry)
          true
        }
      }
    }
  }
}
