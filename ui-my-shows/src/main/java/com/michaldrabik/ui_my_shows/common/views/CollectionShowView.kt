package com.michaldrabik.ui_my_shows.common.views

import android.annotation.SuppressLint
import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageView
import androidx.core.content.ContextCompat
import com.bumptech.glide.Glide
import com.michaldrabik.common.Config
import com.michaldrabik.common.Config.SPOILERS_HIDE_SYMBOL
import com.michaldrabik.common.Config.SPOILERS_REGEX
import com.michaldrabik.common.extensions.nowUtc
import com.michaldrabik.data_remote.scrob.model.MoviePriority
import com.michaldrabik.ui_base.common.views.ShowView
import com.michaldrabik.ui_base.utilities.extensions.capitalizeWords
import com.michaldrabik.ui_base.utilities.extensions.dimenToPx
import com.michaldrabik.ui_base.utilities.extensions.gone
import com.michaldrabik.ui_base.utilities.extensions.onClick
import com.michaldrabik.ui_base.utilities.extensions.onLongClick
import com.michaldrabik.ui_base.utilities.extensions.setOutboundRipple
import com.michaldrabik.ui_base.utilities.extensions.visible
import com.michaldrabik.ui_base.utilities.extensions.visibleIf
import com.michaldrabik.ui_model.ShowStatus
import com.michaldrabik.ui_my_shows.R
import com.michaldrabik.ui_my_shows.common.recycler.CollectionListItem
import com.michaldrabik.ui_my_shows.databinding.ViewCollectionShowBinding
import java.time.LocalDate
import java.util.Locale.ENGLISH
import com.michaldrabik.ui_base.R as BaseR

@SuppressLint("SetTextI18n")
class CollectionShowView : ShowView<CollectionListItem.ShowItem> {

  constructor(context: Context) : super(context)
  constructor(context: Context, attrs: AttributeSet?) : super(context, attrs)
  constructor(context: Context, attrs: AttributeSet?, defStyleAttr: Int) : super(context, attrs, defStyleAttr)

  private val binding = ViewCollectionShowBinding.inflate(LayoutInflater.from(context), this)

  init {
    layoutParams = LayoutParams(MATCH_PARENT, WRAP_CONTENT)

    clipChildren = false
    clipToPadding = false

    with(binding.collectionShowRoot) {
      onClick { itemClickListener?.invoke(item) }
      onLongClick { itemLongClickListener?.invoke(item) }
      setOutboundRipple(
        size = (context.dimenToPx(R.dimen.collectionItemRippleSpace)).toFloat(),
        corner = context.dimenToPx(R.dimen.mediaTileCorner).toFloat(),
      )
    }

    imageLoadCompleteListener = { loadTranslation() }
  }

  override val imageView: ImageView = binding.collectionShowImage
  override val placeholderView: ImageView = binding.collectionShowPlaceholder

  private var nowUtc = nowUtc()

  private lateinit var item: CollectionListItem.ShowItem

  override fun bind(item: CollectionListItem.ShowItem) {
    clear()
    this.item = item
    with(binding) {
      collectionShowProgress.visibleIf(item.isLoading)
      collectionShowTitle.text =
        if (item.translation?.title.isNullOrBlank()) {
          item.show.title
        } else {
          item.translation?.title
        }

      bindDescription(item)
      bindRating(item)

      collectionShowNetwork.text =
        if (item.show.year > 0) {
          context.getString(R.string.textNetwork, item.show.network, item.show.year.toString())
        } else {
          String.format("%s", item.show.network)
        }

      collectionShowNetwork.visibleIf(item.show.network.isNotBlank())
      collectionShowPinBadge.visibleIf(item.isPinned)

      val releaseDate = item.getReleaseDate()
      val isComingSoon = (releaseDate != null && releaseDate.isAfter(nowUtc)) ||
        item.show.status == ShowStatus.UPCOMING ||
        item.show.status == ShowStatus.PLANNED ||
        item.show.status == ShowStatus.IN_PRODUCTION ||
        item.show.year > LocalDate.now().year
      if (isComingSoon) {
        collectionShowStatusPill.visible()
        collectionShowStatusPill.setBackgroundResource(BaseR.drawable.bg_pill_gray)
        collectionShowStatusPill.setTextColor(
          ContextCompat.getColor(context, BaseR.color.showboxd_stage_coming_soon_text),
        )
      } else {
        collectionShowStatusPill.gone()
      }

      val prioStyle = when (item.priority) {
        MoviePriority.HIGH ->
          BaseR.drawable.bg_prio_high to ContextCompat.getColor(context, BaseR.color.showboxd_prio_high_text_checked)
        MoviePriority.MEDIUM ->
          BaseR.drawable.bg_prio_medium to ContextCompat.getColor(context, BaseR.color.showboxd_prio_med_text_checked)
        MoviePriority.LOW ->
          BaseR.drawable.bg_prio_low to ContextCompat.getColor(context, BaseR.color.showboxd_prio_low_text_checked)
        else -> null
      }
      if (prioStyle != null) {
        collectionShowPriorityPill.visible()
        collectionShowPriorityPill.text = item.priority.label
        collectionShowPriorityPill.setBackgroundResource(prioStyle.first)
        collectionShowPriorityPill.setTextColor(prioStyle.second)
      } else {
        collectionShowPriorityPill.gone()
      }
      collectionShowPillsRow.visibleIf(isComingSoon || prioStyle != null)

      with(collectionShowReleaseDate) {
        if (releaseDate != null && releaseDate.isAfter(nowUtc)) {
          visible()
          text = item.dateFormat.format(releaseDate).capitalizeWords()
        } else {
          gone()
        }
      }

      item.userRating?.let {
        collectionShowUserStarIcon.visible()
        collectionShowUserRating.visible()
        collectionShowUserRating.text = String.format(ENGLISH, "%d", it)
      }
    }

    loadImage(item)
  }

  private fun bindDescription(item: CollectionListItem.ShowItem) {
    with(binding) {
      collectionShowDescription.text =
        if (item.translation?.overview.isNullOrBlank()) {
          item.show.overview
        } else {
          item.translation?.overview
        }

      if (item.spoilers.isSpoilerHidden) {
        collectionShowDescription.tag = collectionShowDescription.text
        collectionShowDescription.text =
          SPOILERS_REGEX.replace(collectionShowDescription.text, SPOILERS_HIDE_SYMBOL)

        if (item.spoilers.isSpoilerTapToReveal) {
          collectionShowDescription.onClick { view ->
            view.tag?.let { collectionShowDescription.text = it.toString() }
            view.isClickable = false
          }
        }
      }

      collectionShowDescription.visibleIf(item.show.overview.isNotBlank())
    }
  }

  private fun bindRating(item: CollectionListItem.ShowItem) {
    with(binding) {
      var rating = item.audienceRating?.takeIf { it.isNotBlank() }
      if (rating == null) {
        collectionShowStarIcon.gone()
        collectionShowRating.gone()
        return
      }
      collectionShowStarIcon.visible()
      collectionShowRating.visible()

      if (item.spoilers.isSpoilerRatingsHidden) {
        collectionShowRating.tag = rating
        rating = Config.SPOILERS_RATINGS_HIDE_SYMBOL

        if (item.spoilers.isSpoilerTapToReveal) {
          collectionShowRating.onClick { view ->
            view.tag?.let { collectionShowRating.text = it.toString() }
            view.isClickable = false
          }
        }
      }

      collectionShowRating.text = rating
    }
  }

  private fun loadTranslation() {
    if (item.translation == null) {
      missingTranslationListener?.invoke(item)
    }
  }

  private fun clear() {
    with(binding) {
      collectionShowTitle.text = ""
      collectionShowDescription.text = ""
      collectionShowNetwork.text = ""
      collectionShowRating.text = ""
      collectionShowPlaceholder.gone()
      collectionShowPinBadge.gone()
      collectionShowPillsRow.gone()
      collectionShowStatusPill.gone()
      collectionShowPriorityPill.gone()
      collectionShowUserRating.gone()
      collectionShowUserStarIcon.gone()
      Glide.with(this@CollectionShowView).clear(collectionShowImage)
    }
  }
}
