package com.michaldrabik.ui_progress_movies.main

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.GridLayout
import android.widget.ImageView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import com.google.android.material.card.MaterialCardView
import com.michaldrabik.data_remote.scrob.model.AudienceRatingService
import com.michaldrabik.data_remote.scrob.model.MoviePriority
import com.michaldrabik.repository.scrob.RewindItem
import com.michaldrabik.repository.scrob.RewindYearCard
import com.michaldrabik.repository.scrob.WatchlistMovieEntry
import com.michaldrabik.ui_base.utilities.InstantPosterCache
import com.michaldrabik.ui_progress_movies.databinding.ItemBrowseMovieBinding
import com.michaldrabik.ui_progress_movies.databinding.ItemRewindCardBinding
import com.michaldrabik.ui_progress_movies.databinding.ItemTonightPosterBinding
import kotlin.math.roundToInt
import com.michaldrabik.ui_base.R as BaseR

class TonightCarouselAdapter(
  private val onPosterClick: (Int) -> Unit,
) : RecyclerView.Adapter<TonightCarouselAdapter.VH>() {

  private var items: List<WatchlistMovieEntry> = emptyList()

  fun submitList(newItems: List<WatchlistMovieEntry>) {
    val sameCarousel = items.size == newItems.size &&
      items.indices.all { idx ->
        items[idx].movie.traktId == newItems[idx].movie.traktId &&
          items[idx].enriched.posterUrl == newItems[idx].enriched.posterUrl &&
          items[idx].isPinnedTop5 == newItems[idx].isPinnedTop5
      }
    items = newItems
    if (!sameCarousel) {
      notifyDataSetChanged()
    }
  }

  fun realCount(): Int = items.size

  fun itemAtVirtualPosition(position: Int): WatchlistMovieEntry? {
    if (items.isEmpty()) return null
    val idx = ((position % items.size) + items.size) % items.size
    return items[idx]
  }

  override fun getItemCount(): Int = if (items.isEmpty()) 0 else Int.MAX_VALUE

  override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
    val b = ItemTonightPosterBinding.inflate(LayoutInflater.from(parent.context), parent, false)
    return VH(b)
  }

  override fun onBindViewHolder(holder: VH, position: Int) {
    val idx = ((position % items.size) + items.size) % items.size
    holder.bind(items[idx], idx)
  }

  inner class VH(private val b: ItemTonightPosterBinding) : RecyclerView.ViewHolder(b.root) {
    private var boundPoster: String? = null

    fun bind(entry: WatchlistMovieEntry, realIndex: Int) {
      val poster = ShowboxdMoviesHelper.resolvePosterUrl(entry.enriched.posterUrl)
      if (poster.isNotBlank()) {
        if (boundPoster != poster) {
          boundPoster = poster
          Glide.with(b.tonightPosterImage)
            .load(poster)
            .diskCacheStrategy(DiskCacheStrategy.ALL)
            .centerCrop()
            .dontAnimate()
            .into(b.tonightPosterImage)
        }
      } else {
        boundPoster = null
        Glide.with(b.tonightPosterImage).clear(b.tonightPosterImage)
        b.tonightPosterImage.setImageResource(BaseR.drawable.bg_media_view_placeholder)
      }
      b.tonightPosterPinBadge.visibility = View.GONE
      b.tonightPosterCard.setOnClickListener { onPosterClick(realIndex) }
    }
  }
}

class BrowseMoviesAdapter(
  private val ratingServiceProvider: () -> AudienceRatingService = { AudienceRatingService.ROTTEN_TOMATOES },
  private val onItemClick: (WatchlistMovieEntry) -> Unit,
  private val onItemLongClick: ((WatchlistMovieEntry) -> Unit)? = null,
) : RecyclerView.Adapter<BrowseMoviesAdapter.VH>() {

  private var items: List<WatchlistMovieEntry> = emptyList()
  private var lastRenderedService: AudienceRatingService? = null

  fun submitList(newItems: List<WatchlistMovieEntry>) {
    val currentService = ratingServiceProvider()
    val serviceChanged = lastRenderedService != null && lastRenderedService != currentService
    lastRenderedService = currentService
    val oldItems = items
    if (serviceChanged) {
      items = newItems
      notifyDataSetChanged()
      return
    }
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
    if (oldItems.size == newItems.size && oldItems == newItems) {
      items = newItems
      return
    }
    val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
      override fun getOldListSize(): Int = oldItems.size
      override fun getNewListSize(): Int = newItems.size
      override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
        oldItems[oldItemPosition].movie.traktId == newItems[newItemPosition].movie.traktId
      override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
        oldItems[oldItemPosition] == newItems[newItemPosition]
    })
    items = newItems
    diff.dispatchUpdatesTo(this)
  }

  override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
    val b = ItemBrowseMovieBinding.inflate(LayoutInflater.from(parent.context), parent, false)
    return VH(b)
  }

  override fun getItemCount(): Int = items.size

  override fun onBindViewHolder(holder: VH, position: Int) = holder.bind(items[position])

  inner class VH(private val b: ItemBrowseMovieBinding) : RecyclerView.ViewHolder(b.root) {
    private val posterW = (80f * b.root.resources.displayMetrics.density).roundToInt().coerceAtLeast(1)
    private val posterH = (120f * b.root.resources.displayMetrics.density).roundToInt().coerceAtLeast(1)
    private var boundPoster: String? = null

    fun bind(entry: WatchlistMovieEntry) {
      b.browseItemTitle.text = entry.movie.title

      val dateText = ShowboxdMoviesHelper.browseDateText(entry)
      b.browseItemDate.visibility = if (!dateText.isNullOrBlank()) View.VISIBLE else View.GONE
      b.browseItemDate.text = dateText.orEmpty()

      val overview = entry.enriched.plot.ifBlank { entry.movie.overview }.trim()
      b.browseItemDescription.visibility = if (overview.isNotEmpty()) View.VISIBLE else View.GONE
      b.browseItemDescription.text = overview

      val ctx = b.root.context
      val pillStyle = ShowboxdMoviesHelper.stagePillStyle(ctx, entry.enriched.stage)
      if (pillStyle != null) {
        b.browseItemStatusPill.visibility = View.VISIBLE
        b.browseItemStatusPill.setBackgroundResource(pillStyle.first)
        b.browseItemStatusPill.setTextColor(pillStyle.second)
        b.browseItemStatusPill.text = entry.enriched.stage.label
      } else {
        b.browseItemStatusPill.visibility = View.GONE
      }

      val prioStyle = ShowboxdMoviesHelper.priorityPillStyle(ctx, entry.priority)
      if (prioStyle != null) {
        b.browseItemPriorityPill.visibility = View.VISIBLE
        b.browseItemPriorityPill.setBackgroundResource(prioStyle.first)
        b.browseItemPriorityPill.setTextColor(prioStyle.second)
        b.browseItemPriorityPill.text = entry.priority.label
      } else {
        b.browseItemPriorityPill.visibility = View.GONE
      }

      val score = ShowboxdMoviesHelper.resolveAudienceScore(ratingServiceProvider(), entry)
      b.browseItemPopcorn.visibility = if (score.isNotEmpty()) View.VISIBLE else View.GONE
      b.browseItemScore.visibility = if (score.isNotEmpty()) View.VISIBLE else View.GONE
      b.browseItemScore.text = score

      b.browseItemNetflix.visibility = if (entry.enriched.isNetflix) View.VISIBLE else View.GONE

      val poster = ShowboxdMoviesHelper.resolvePosterUrl(entry.enriched.posterUrl)
      if (poster.isNotBlank()) {
        if (boundPoster != poster) {
          boundPoster = poster
          val instantBmp = InstantPosterCache.get(InstantPosterCache.SLOT_MOVIES, poster)
          if (instantBmp != null) {
            Glide.with(b.browseItemPoster).clear(b.browseItemPoster)
            b.browseItemPoster.setImageBitmap(instantBmp)
          } else {
            val captureTop = bindingAdapterPosition in 0..16
            val appFilesDir = b.root.context.applicationContext.filesDir
            Glide.with(b.browseItemPoster)
              .load(poster)
              .diskCacheStrategy(DiskCacheStrategy.ALL)
              .override(posterW, posterH)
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
                    InstantPosterCache.capture(appFilesDir, InstantPosterCache.SLOT_MOVIES, poster, resource)
                  }
                  return false
                }
              })
              .into(b.browseItemPoster)
          }
        }
      } else {
        boundPoster = null
        Glide.with(b.browseItemPoster).clear(b.browseItemPoster)
        b.browseItemPoster.setImageResource(BaseR.drawable.bg_media_view_placeholder)
      }

      b.browseItemPinBadge.visibility = if (entry.isPinnedTop5) View.VISIBLE else View.GONE
      b.root.setOnClickListener { onItemClick(entry) }
      b.root.setOnLongClickListener {
        onItemLongClick?.invoke(entry)
        onItemLongClick != null
      }
    }
  }
}

internal class RewindCardsAdapter(
  private val onPosterClick: (RewindItem) -> Unit,
) : RecyclerView.Adapter<RewindCardsAdapter.VH>() {

  private data class GridMetrics(
    val cols: Int,
    val tileW: Int,
    val tileH: Int,
    val gapPx: Int,
  )

  private var cards: List<RewindYearCard> = emptyList()
  private var viewportWidthPx: Int = 0
  private var viewportHeightPx: Int = 0

  fun updateViewport(widthPx: Int, heightPx: Int) {
    if (widthPx > 0 && heightPx > 0 && (widthPx != viewportWidthPx || heightPx != viewportHeightPx)) {
      viewportWidthPx = widthPx
      viewportHeightPx = heightPx
      if (cards.isNotEmpty()) {
        notifyDataSetChanged()
      }
    }
  }

  fun submitList(newCards: List<RewindYearCard>) {
    val oldCards = cards
    val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
      override fun getOldListSize(): Int = oldCards.size
      override fun getNewListSize(): Int = newCards.size
      override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
        oldCards[oldItemPosition].year == newCards[newItemPosition].year
      override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
        oldCards[oldItemPosition] == newCards[newItemPosition]
    })
    cards = newCards
    diff.dispatchUpdatesTo(this)
  }

  override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
    val b = ItemRewindCardBinding.inflate(LayoutInflater.from(parent.context), parent, false)
    return VH(b)
  }

  override fun getItemCount(): Int = cards.size

  override fun onBindViewHolder(holder: VH, position: Int) = holder.bind(cards[position])

  inner class VH(private val b: ItemRewindCardBinding) : RecyclerView.ViewHolder(b.root) {
    private fun computeBestGrid(
      count: Int,
      availW: Int,
      availH: Int,
      density: Float,
    ): GridMetrics {
      if (count <= 0) {
        return GridMetrics(cols = 1, tileW = (80 * density).toInt(), tileH = (120 * density).toInt(), gapPx = 0)
      }
      val gapPx = if (count > 9) (2f * density).toInt() else (3f * density).toInt()
      val minW = (24f * density).toInt()
      var best: GridMetrics? = null
      var bestArea = -1L
      var bestUnused = Int.MAX_VALUE

      val maxCols = minOf(count, 6)
      for (cols in 1..maxCols) {
        val rows = (count + cols - 1) / cols
        val maxW = ((availW - cols * gapPx * 2) / cols).coerceAtLeast(minW)
        val maxH = ((availH - rows * gapPx * 2) / rows).coerceAtLeast((minW * 1.5f).toInt())
        val w = minOf(maxW, (maxH / 1.5f).toInt()).coerceAtLeast(minW)
        val h = (w * 1.5f).toInt()
        val area = w.toLong() * h.toLong()
        val unusedSlots = (cols * rows) - count
        if (area > bestArea || (area == bestArea && unusedSlots < bestUnused)) {
          bestArea = area
          bestUnused = unusedSlots
          best = GridMetrics(cols = cols, tileW = w, tileH = h, gapPx = gapPx)
        }
      }
      return best ?: GridMetrics(cols = 1, tileW = minW, tileH = (minW * 1.5f).toInt(), gapPx = gapPx)
    }

    fun bind(card: RewindYearCard) {
      b.rewindCardTitle.text = "${card.year} Rewind"
      val favCount = card.items.size
      val hasSeries = card.items.any { it.isSeries }
      val noun = when {
        hasSeries && favCount == 1 -> "title"
        hasSeries -> "titles"
        favCount == 1 -> "film"
        else -> "films"
      }
      val stars = "★★★★★"
      val rest = "  $favCount $noun earned the heart — out of ${card.totalWatched} watched in ${card.year}."
      b.rewindCardSubtitle.text = SpannableStringBuilder(stars + rest).apply {
        setSpan(ForegroundColorSpan(Color.parseColor("#F5B83D")), 0, stars.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        setSpan(StyleSpan(Typeface.BOLD), 0, stars.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
      }
      b.rewindFooterBrand.text = if (hasSeries) "YEAR IN FILM & SERIES" else "YEAR IN FILM"

      val footerTitlesText = card.items.joinToString("  ·  ") { item ->
        if (item.year > 0) "${item.title} (${item.year})" else item.title
      }
      b.rewindFooterTitles.text = footerTitlesText

      val dm = b.root.resources.displayMetrics
      val density = dm.density
      val horizontalMarginsPx = (28f * density).toInt() // 14dp * 2
      val verticalMarginsPx = (16f * density).toInt() // 8dp * 2
      val baseWidth = if (viewportWidthPx > 0) viewportWidthPx else dm.widthPixels
      val cardWidthPx = (baseWidth - horizontalMarginsPx).coerceAtLeast((260f * density).toInt())

      // Instagram optimal 4:5 portrait aspect ratio, capped to fit inside one phone screen without scrolling
      val igHeightPx = (cardWidthPx * 1.25f).toInt()
      val targetCardHeightPx = if (viewportHeightPx > 0) {
        minOf(igHeightPx, (viewportHeightPx - verticalMarginsPx - (16f * density).toInt()).coerceAtLeast((360f * density).toInt()))
      } else {
        igHeightPx
      }

      val lp = (b.root.layoutParams as? ViewGroup.MarginLayoutParams)
        ?: RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, targetCardHeightPx)
      lp.height = targetCardHeightPx
      b.root.layoutParams = lp

      val chromeReservePx = (188f * density).toInt()
      val availW = (cardWidthPx - (24f * density).toInt()).coerceAtLeast((200f * density).toInt())
      val availH = (targetCardHeightPx - chromeReservePx).coerceAtLeast((150f * density).toInt())
      val metrics = computeBestGrid(favCount, availW, availH, density)

      b.rewindPosterGrid.removeAllViews()
      b.rewindPosterGrid.columnCount = metrics.cols

      for (item in card.items) {
        val img = ImageView(b.root.context).apply {
          scaleType = ImageView.ScaleType.CENTER_CROP
          layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
          )
        }
        val poster = ShowboxdMoviesHelper.resolvePosterUrl(item.posterUrl)
        if (poster.isNotBlank()) {
          Glide.with(img).load(poster).centerCrop().into(img)
        } else {
          img.setImageResource(BaseR.drawable.bg_media_view_placeholder)
        }

        val tileCard = MaterialCardView(b.root.context).apply {
          radius = 5f * density
          cardElevation = 0f
          strokeWidth = 0
          setCardBackgroundColor(Color.parseColor("#2A2112"))
          addView(img)
          layoutParams = GridLayout.LayoutParams().apply {
            width = metrics.tileW
            height = metrics.tileH
            setMargins(metrics.gapPx, metrics.gapPx, metrics.gapPx, metrics.gapPx)
          }
          setOnClickListener { onPosterClick(item) }
        }
        b.rewindPosterGrid.addView(tileCard)
      }
    }
  }
}
