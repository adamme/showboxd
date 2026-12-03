package com.michaldrabik.ui_base.common.views

import android.content.Context
import android.content.res.ColorStateList
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.AttributeSet
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.michaldrabik.data_remote.scrob.model.MoviePriority
import com.michaldrabik.data_remote.scrob.model.SearchCandidate
import com.michaldrabik.repository.scrob.ScrobSyncRepository
import com.michaldrabik.ui_base.R
import com.michaldrabik.ui_base.databinding.ItemShowboxdSearchCandidateBinding
import com.michaldrabik.ui_base.databinding.ViewShowboxdSearchAddBinding
import com.michaldrabik.ui_model.Movie
import com.michaldrabik.ui_model.Show
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

data class CandidateRowState(
  val candidate: SearchCandidate,
  val isDuplicate: Boolean,
  val existingMovie: Movie? = null,
  val existingShow: Show? = null,
)

class ShowboxdSearchAddView @JvmOverloads constructor(
  context: Context,
  attrs: AttributeSet? = null,
  defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {

  private val binding = ViewShowboxdSearchAddBinding.inflate(LayoutInflater.from(context), this, true)

  private var repo: ScrobSyncRepository? = null
  private var scope: CoroutineScope? = null
  private var onMovieAdded: ((Movie) -> Unit)? = null
  private var onShowAdded: ((Show) -> Unit)? = null
  private var onOpenExistingMovie: ((Movie) -> Unit)? = null
  private var onOpenExistingShow: ((Show) -> Unit)? = null
  private var onQuickLogMovie: ((SearchCandidate) -> Unit)? = null

  private var selectedType: String = "all" // "all" | "movie" | "series"
  private var lockMoviesOnly: Boolean = false
  private var lockShowsOnly: Boolean = false
  private var searchJob: Job? = null
  private var fixMatchCurrentMovie: Movie? = null
  private var onFixMatchSelected: ((SearchCandidate) -> Unit)? = null

  private val adapter = CandidatesAdapter(
    onPrimaryAdd = { row -> handlePrimaryAdd(row) },
    onSecondaryAdd = { row -> handleSecondaryAdd(row) },
    onOpenExisting = { row ->
      row.existingMovie?.let { onOpenExistingMovie?.invoke(it) }
      row.existingShow?.let { onOpenExistingShow?.invoke(it) }
    },
  )

  init {
    binding.searchAddRecycler.layoutManager = LinearLayoutManager(context)
    binding.searchAddRecycler.adapter = adapter

    binding.searchAddInput.addTextChangedListener(object : TextWatcher {
      override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
      override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
      override fun afterTextChanged(s: Editable?) {
        val text = s?.toString().orEmpty()
        binding.searchAddClearButton.visibility = if (text.isNotEmpty()) View.VISIBLE else View.GONE
        searchJob?.cancel()
        if (text.trim().length >= 2) {
          searchJob = scope?.launch {
            delay(450)
            executeSearch()
          }
        }
      }
    })

    binding.searchAddInput.setOnEditorActionListener { _, actionId, _ ->
      if (actionId == EditorInfo.IME_ACTION_SEARCH) {
        executeSearch()
        true
      } else {
        false
      }
    }

    binding.searchAddClearButton.setOnClickListener {
      binding.searchAddInput.setText("")
      adapter.submitList(emptyList())
      binding.searchAddEmptyState.visibility = View.VISIBLE
    }

    binding.searchAddGoButton.setOnClickListener { executeSearch() }

    binding.searchAddTypeChips.setOnCheckedStateChangeListener { _, checkedIds ->
      val prev = selectedType
      selectedType = when (checkedIds.firstOrNull()) {
        R.id.chipTypeMovies -> "movie"
        R.id.chipTypeShows -> "series"
        else -> "all"
      }
      if (prev != selectedType && binding.searchAddInput.text?.toString()?.trim()?.length ?: 0 >= 2) {
        executeSearch()
      }
    }

    binding.searchAddManualButton.setOnClickListener { showManualAddDialog() }
  }

  fun configure(
    repository: ScrobSyncRepository,
    coroutineScope: CoroutineScope,
    defaultMediaType: String = "all",
    moviesOnly: Boolean = false,
    showsOnly: Boolean = false,
    onMovieAdded: ((Movie) -> Unit)? = null,
    onShowAdded: ((Show) -> Unit)? = null,
    onOpenExistingMovie: ((Movie) -> Unit)? = null,
    onOpenExistingShow: ((Show) -> Unit)? = null,
    onQuickLogMovie: ((SearchCandidate) -> Unit)? = null,
  ) {
    this.repo = repository
    this.scope = coroutineScope
    this.selectedType = defaultMediaType
    this.lockMoviesOnly = moviesOnly
    this.lockShowsOnly = showsOnly
    this.onMovieAdded = onMovieAdded
    this.onShowAdded = onShowAdded
    this.onOpenExistingMovie = onOpenExistingMovie
    this.onOpenExistingShow = onOpenExistingShow
    this.onQuickLogMovie = onQuickLogMovie

    if (moviesOnly) {
      binding.chipTypeAll.visibility = View.GONE
      binding.chipTypeShows.visibility = View.GONE
      binding.chipTypeMovies.visibility = View.VISIBLE
      binding.chipTypeMovies.isChecked = true
      selectedType = "movie"
    } else if (showsOnly) {
      binding.chipTypeAll.visibility = View.GONE
      binding.chipTypeMovies.visibility = View.GONE
      binding.chipTypeShows.visibility = View.VISIBLE
      binding.chipTypeShows.isChecked = true
      selectedType = "series"
    } else {
      when (defaultMediaType) {
        "movie" -> binding.chipTypeMovies.isChecked = true
        "series" -> binding.chipTypeShows.isChecked = true
        else -> binding.chipTypeAll.isChecked = true
      }
    }
  }

  fun focusSearch() {
    binding.searchAddInput.requestFocus()
  }

  fun configureForFixMatch(
    repository: ScrobSyncRepository,
    coroutineScope: CoroutineScope,
    initialQuery: String,
    currentMovie: Movie,
    onCandidateSelected: (SearchCandidate) -> Unit,
  ) {
    this.repo = repository
    this.scope = coroutineScope
    this.selectedType = "movie"
    this.lockMoviesOnly = true
    this.fixMatchCurrentMovie = currentMovie
    this.onFixMatchSelected = onCandidateSelected

    binding.searchAddTypeChips.visibility = View.GONE
    binding.searchAddManualButton.visibility = View.GONE
    binding.searchAddInput.hint = "Search for the correct movie…"
    binding.searchAddEmptySubtitle.text = "Search Scrob, OMDb/IMDb, Wikidata, or Wikipedia to pick the right movie."

    val cleanQuery = initialQuery.trim()
    if (cleanQuery.length >= 2) {
      binding.searchAddInput.setText(cleanQuery)
      binding.searchAddInput.setSelection(cleanQuery.length)
      searchJob?.cancel()
      executeSearch()
    }
  }

  fun getRecycler(): RecyclerView = binding.searchAddRecycler

  private fun executeSearch() {
    val r = repo ?: return
    val s = scope ?: return
    val query = binding.searchAddInput.text?.toString()?.trim().orEmpty()
    if (query.length < 2) {
      Toast.makeText(context, "Enter at least 2 characters", Toast.LENGTH_SHORT).show()
      return
    }
    searchJob?.cancel()
    searchJob = s.launch {
      binding.searchAddProgress.visibility = View.VISIBLE
      try {
        val candidates = r.searchMultiSourceCandidates(query, selectedType)
        val duplicateMatches = r.matchCandidateDuplicates(candidates)
        val rows = candidates.mapIndexed { idx, cand ->
          val (dupMovie, dupShow) = duplicateMatches[idx]
          if (cand.mediaType == "series") {
            CandidateRowState(cand, dupShow != null, existingShow = dupShow)
          } else {
            CandidateRowState(cand, dupMovie != null, existingMovie = dupMovie)
          }
        }
        adapter.submitList(rows)
        binding.searchAddEmptyState.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
        if (rows.isEmpty()) {
          binding.searchAddEmptySubtitle.text =
            "No results for \"$query\". Use \"+ Manual\" to add an announced or unreleased title."
        }
      } catch (t: Throwable) {
        Toast.makeText(context, t.message ?: "Search failed", Toast.LENGTH_SHORT).show()
      } finally {
        binding.searchAddProgress.visibility = View.GONE
      }
    }
  }

  private fun handlePrimaryAdd(row: CandidateRowState) {
    val cand = row.candidate
    if (cand.mediaType == "movie") {
      val quick = onQuickLogMovie
      if (quick != null) {
        quick(cand)
      } else {
        showMoviePriorityPicker(cand)
      }
    } else {
      val r = repo ?: return
      val s = scope ?: return
      s.launch {
        val show = r.addSeriesCandidate(cand, toWatchlist = true)
        adapter.markAdded(cand, addedShow = show)
        Toast.makeText(context, "Added \"${show.title}\" to Watchlist", Toast.LENGTH_SHORT).show()
        onShowAdded?.invoke(show)
      }
    }
  }

  private fun handleSecondaryAdd(row: CandidateRowState) {
    val cand = row.candidate
    val r = repo ?: return
    val s = scope ?: return
    s.launch {
      val show = r.addSeriesCandidate(cand, toWatchlist = false)
      adapter.markAdded(cand, addedShow = show)
      Toast.makeText(context, "Added \"${show.title}\" to My Shows", Toast.LENGTH_SHORT).show()
      onShowAdded?.invoke(show)
    }
  }

  private fun Int.dp(): Int = (this * resources.displayMetrics.density).toInt()

  private fun styledDialogInput(
    hintText: String,
    inputTypeFlags: Int = InputType.TYPE_CLASS_TEXT,
  ): EditText =
    EditText(context).apply {
      hint = hintText
      inputType = inputTypeFlags
      background = ContextCompat.getDrawable(context, R.drawable.bg_showboxd_dialog_input)
      setTextColor(0xFFFFFFFF.toInt())
      setHintTextColor(0xFF9CA3AF.toInt())
      textSize = 14f
      setPadding(12.dp(), 10.dp(), 12.dp(), 10.dp())
      layoutParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
      ).apply {
        bottomMargin = 8.dp()
      }
    }

  private fun createChoiceChip(
    label: String,
    bgSelectorRes: Int,
    strokeSelectorRes: Int,
    textSelectorRes: Int,
  ): Chip =
    Chip(ContextThemeWrapper(context, R.style.Widget_Showboxd_Chip_Choice), null, 0).apply {
      id = View.generateViewId()
      text = label
      isCheckable = true
      isClickable = true
      chipBackgroundColor = ContextCompat.getColorStateList(context, bgSelectorRes)
      chipStrokeColor = ContextCompat.getColorStateList(context, strokeSelectorRes)
      chipStrokeWidth = 1.dp().toFloat()
      setTextColor(ContextCompat.getColorStateList(context, textSelectorRes))
    }

  private fun showMoviePriorityPicker(candidate: SearchCandidate) {
    val container = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(20.dp(), 12.dp(), 20.dp(), 4.dp())
    }

    val dialog = MaterialAlertDialogBuilder(context, R.style.AlertDialog)
      .setBackground(ContextCompat.getDrawable(context, R.drawable.bg_dialog))
      .setTitle("Add \"${candidate.title}\"")
      .setView(container)
      .setNegativeButton(R.string.textCancel, null)
      .create()

    data class PrioSpec(
      val priority: MoviePriority,
      val bgColor: Int,
      val strokeColor: Int,
      val textColor: Int,
    )

    val specs = listOf(
      PrioSpec(MoviePriority.HIGH, 0x26A78BFA, 0x8CC4B5FD.toInt(), 0xFFDDD6FE.toInt()),
      PrioSpec(MoviePriority.MEDIUM, 0x26FBBF24, 0x8CFDE047.toInt(), 0xFFFDE68A.toInt()),
      PrioSpec(MoviePriority.LOW, 0x249CA3AF, 0x73D1D5DB.toInt(), 0xFFD1D5DB.toInt()),
    )

    specs.forEach { spec ->
      val btn = MaterialButton(
        context,
        null,
        com.google.android.material.R.attr.materialButtonOutlinedStyle,
      ).apply {
        text = "${spec.priority.label} Priority"
        isAllCaps = false
        textSize = 13f
        setTextColor(spec.textColor)
        backgroundTintList = ColorStateList.valueOf(spec.bgColor)
        strokeColor = ColorStateList.valueOf(spec.strokeColor)
        strokeWidth = 1.dp()
        cornerRadius = 8.dp()
        insetTop = 0
        insetBottom = 0
        layoutParams = LinearLayout.LayoutParams(
          ViewGroup.LayoutParams.MATCH_PARENT,
          42.dp(),
        ).apply {
          bottomMargin = 8.dp()
        }
        setOnClickListener {
          dialog.dismiss()
          val r = repo ?: return@setOnClickListener
          val s = scope ?: return@setOnClickListener
          s.launch {
            val movie = r.addSearchCandidateToWatchlist(candidate, spec.priority)
            adapter.markAdded(candidate, addedMovie = movie)
            Toast.makeText(context, "Added \"${movie.title}\" (${spec.priority.label})", Toast.LENGTH_SHORT).show()
            onMovieAdded?.invoke(movie)
          }
        }
      }
      container.addView(btn)
    }

    dialog.show()
  }

  private fun showManualAddDialog() {
    val container = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(20.dp(), 12.dp(), 20.dp(), 4.dp())
    }
    val titleInput = styledDialogInput("Title (required)", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
    val yearInput = styledDialogInput("Year (e.g. 2027)", InputType.TYPE_CLASS_NUMBER)
    val dateInput = styledDialogInput("Release date YYYY-MM-DD (optional)", InputType.TYPE_CLASS_TEXT)
    listOf(titleInput, yearInput, dateInput).forEach { container.addView(it) }

    val chipMovie = createChoiceChip(
      "Movie",
      R.color.selector_showboxd_pewter_chip_bg,
      R.color.selector_showboxd_pewter_chip_stroke,
      R.color.selector_showboxd_pewter_chip_text,
    )
    val chipShow = createChoiceChip(
      "TV Show",
      R.color.selector_showboxd_pewter_chip_bg,
      R.color.selector_showboxd_pewter_chip_stroke,
      R.color.selector_showboxd_pewter_chip_text,
    )
    val typeGroup = ChipGroup(context).apply {
      isSingleSelection = true
      isSelectionRequired = true
      addView(chipMovie)
      if (!lockMoviesOnly) addView(chipShow)
      check(if (!lockMoviesOnly && selectedType == "series") chipShow.id else chipMovie.id)
    }

    val prioLabel = TextView(context).apply {
      text = "Priority"
      setTextColor(0xFF9CA3AF.toInt())
      textSize = 12f
      setPadding(0, 6.dp(), 0, 2.dp())
    }
    val chipHigh = createChoiceChip(
      "High",
      R.color.selector_prio_high_bg,
      R.color.selector_prio_high_stroke,
      R.color.selector_prio_high_text,
    )
    val chipMed = createChoiceChip(
      "Medium",
      R.color.selector_prio_medium_bg,
      R.color.selector_prio_medium_stroke,
      R.color.selector_prio_medium_text,
    )
    val chipLow = createChoiceChip(
      "Low",
      R.color.selector_prio_low_bg,
      R.color.selector_prio_low_stroke,
      R.color.selector_prio_low_text,
    )
    val prioGroup = ChipGroup(context).apply {
      isSingleSelection = true
      isSelectionRequired = true
      addView(chipHigh)
      addView(chipMed)
      addView(chipLow)
      check(chipHigh.id)
    }

    fun syncPrioVisibility() {
      val showMoviePrio = lockMoviesOnly || typeGroup.checkedChipId != chipShow.id
      prioLabel.visibility = if (showMoviePrio) View.VISIBLE else View.GONE
      prioGroup.visibility = if (showMoviePrio) View.VISIBLE else View.GONE
    }

    if (!lockMoviesOnly) {
      val typeLabel = TextView(context).apply {
        text = "Type"
        setTextColor(0xFF9CA3AF.toInt())
        textSize = 12f
        setPadding(0, 4.dp(), 0, 2.dp())
      }
      container.addView(typeLabel)
      container.addView(typeGroup)
      typeGroup.setOnCheckedStateChangeListener { _, _ -> syncPrioVisibility() }
    }
    container.addView(prioLabel)
    container.addView(prioGroup)
    syncPrioVisibility()

    MaterialAlertDialogBuilder(context, R.style.AlertDialog)
      .setBackground(ContextCompat.getDrawable(context, R.drawable.bg_dialog))
      .setTitle("Manual Entry")
      .setView(container)
      .setPositiveButton("Add") { _, _ ->
        val title = titleInput.text.toString().trim()
        if (title.isEmpty()) return@setPositiveButton
        val year = yearInput.text.toString().trim().toIntOrNull() ?: 0
        val releaseDate = dateInput.text.toString().trim()
        val isShow = !lockMoviesOnly && typeGroup.checkedChipId == chipShow.id
        val prio = when (prioGroup.checkedChipId) {
          chipMed.id -> MoviePriority.MEDIUM
          chipLow.id -> MoviePriority.LOW
          else -> MoviePriority.HIGH
        }
        val r = repo ?: return@setPositiveButton
        scope?.launch {
          if (isShow) {
            val show = r.addManualShow(title, year, releaseDate, toWatchlist = true)
            Toast.makeText(context, "Added \"${show.title}\"", Toast.LENGTH_SHORT).show()
            onShowAdded?.invoke(show)
          } else {
            val movie = r.addManualMovie(title, year, releaseDate, prio)
            Toast.makeText(context, "Added \"${movie.title}\"", Toast.LENGTH_SHORT).show()
            onMovieAdded?.invoke(movie)
          }
        }
      }
      .setNegativeButton(R.string.textCancel, null)
      .show()
  }

  private inner class CandidatesAdapter(
    private val onPrimaryAdd: (CandidateRowState) -> Unit,
    private val onSecondaryAdd: (CandidateRowState) -> Unit,
    private val onOpenExisting: (CandidateRowState) -> Unit,
  ) : RecyclerView.Adapter<CandidatesAdapter.VH>() {

    private var items: List<CandidateRowState> = emptyList()

    fun markAdded(
      candidate: SearchCandidate,
      addedMovie: Movie? = null,
      addedShow: Show? = null,
    ) {
      val updated = items.map { row ->
        val a = row.candidate
        if (a.mediaType == candidate.mediaType &&
          a.tmdbId == candidate.tmdbId &&
          a.imdbId == candidate.imdbId &&
          a.title == candidate.title &&
          a.year == candidate.year
        ) {
          row.copy(
            isDuplicate = true,
            existingMovie = addedMovie ?: row.existingMovie,
            existingShow = addedShow ?: row.existingShow,
          )
        } else {
          row
        }
      }
      submitList(updated)
    }

    fun submitList(newItems: List<CandidateRowState>) {
      val oldItems = items
      val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
        override fun getOldListSize(): Int = oldItems.size
        override fun getNewListSize(): Int = newItems.size
        override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
          val a = oldItems[oldItemPosition].candidate
          val b = newItems[newItemPosition].candidate
          return a.mediaType == b.mediaType && a.tmdbId == b.tmdbId && a.imdbId == b.imdbId && a.title == b.title && a.year == b.year
        }
        override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
          oldItems[oldItemPosition] == newItems[newItemPosition]
      })
      items = newItems
      diff.dispatchUpdatesTo(this)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
      val binding = ItemShowboxdSearchCandidateBinding.inflate(
        LayoutInflater.from(parent.context),
        parent,
        false,
      )
      return VH(binding)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
      holder.bind(items[position])
    }

    inner class VH(private val b: ItemShowboxdSearchCandidateBinding) : RecyclerView.ViewHolder(b.root) {
      fun bind(row: CandidateRowState) {
        val c = row.candidate
        b.candidateTitle.text = if (c.year.isNotBlank()) "${c.title} (${c.year})" else c.title
        val typeLabel = if (c.mediaType == "series") "TV Show" else "Movie"
        b.candidateMeta.text = listOfNotNull(
          typeLabel,
          c.releaseDate.takeIf { it.isNotBlank() },
          c.source.takeIf { it.isNotBlank() },
        ).joinToString(" · ")
        b.candidateDescription.text = c.description.ifBlank { "Tap to add" }

        if (c.posterUrl.isNotBlank()) {
          Glide.with(b.candidatePoster).load(c.posterUrl).centerCrop().into(b.candidatePoster)
        } else {
          Glide.with(b.candidatePoster).clear(b.candidatePoster)
        }

        val isFixMatch = onFixMatchSelected != null
        val curMovie = fixMatchCurrentMovie
        val isCurrentMatch = if (isFixMatch && curMovie != null) {
          val sameTmdb = c.tmdbId > 0L && curMovie.ids.tmdb.id == c.tmdbId
          val sameImdb = c.imdbId.isNotBlank() && curMovie.ids.imdb.id.equals(c.imdbId, ignoreCase = true)
          val sameTitleYear = c.title.trim().equals(curMovie.title.trim(), ignoreCase = true) &&
            (c.year.toIntOrNull()?.let { it == curMovie.year } ?: (curMovie.year <= 0))
          sameTmdb || sameImdb || sameTitleYear
        } else {
          false
        }

        if (isFixMatch) {
          if (isCurrentMatch) {
            b.candidateDuplicateBadge.text = "Current match"
            b.candidateDuplicateBadge.visibility = View.VISIBLE
            b.candidatePrimaryAddButton.visibility = View.GONE
            b.candidateSecondaryAddButton.visibility = View.GONE
            b.root.setOnClickListener(null)
          } else {
            b.candidateDuplicateBadge.visibility = View.GONE
            b.candidatePrimaryAddButton.visibility = View.VISIBLE
            b.candidatePrimaryAddButton.text = "Select"
            b.candidateSecondaryAddButton.visibility = View.GONE
            b.candidatePrimaryAddButton.setOnClickListener { onFixMatchSelected?.invoke(c) }
            b.root.setOnClickListener { onFixMatchSelected?.invoke(c) }
          }
        } else if (row.isDuplicate) {
          b.candidateDuplicateBadge.text = "✓ Already in your library"
          b.candidateDuplicateBadge.visibility = View.VISIBLE
          b.candidatePrimaryAddButton.visibility = View.GONE
          b.candidateSecondaryAddButton.visibility = View.GONE
          b.root.setOnClickListener { onOpenExisting(row) }
        } else {
          b.candidateDuplicateBadge.visibility = View.GONE
          b.candidatePrimaryAddButton.visibility = View.VISIBLE
          b.candidatePrimaryAddButton.text = if (onQuickLogMovie != null && c.mediaType == "movie") "+ Log Watch" else "+ Watchlist"
          b.candidatePrimaryAddButton.setOnClickListener { onPrimaryAdd(row) }
          if (c.mediaType == "series") {
            b.candidateSecondaryAddButton.visibility = View.VISIBLE
            b.candidateSecondaryAddButton.setOnClickListener { onSecondaryAdd(row) }
          } else {
            b.candidateSecondaryAddButton.visibility = View.GONE
          }
          b.root.setOnClickListener { onPrimaryAdd(row) }
        }
      }
    }
  }
}
