package com.michaldrabik.ui_statistics.views

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.card.MaterialCardView
import com.michaldrabik.ui_base.utilities.extensions.colorFromAttr
import com.michaldrabik.ui_base.utilities.extensions.dimenToPx
import com.michaldrabik.ui_statistics.R
import com.michaldrabik.ui_statistics.RatingBreakdownData
import com.michaldrabik.ui_statistics.databinding.ViewStatisticsCardRatingsBreakdownBinding
import java.text.NumberFormat
import java.util.Locale

@SuppressLint("SetTextI18n")
class StatisticsRatingsBreakdownView : MaterialCardView {

  constructor(context: Context) : super(context)
  constructor(context: Context, attrs: AttributeSet?) : super(context, attrs)
  constructor(context: Context, attrs: AttributeSet?, defStyleAttr: Int) : super(context, attrs, defStyleAttr)

  private val binding = ViewStatisticsCardRatingsBreakdownBinding.inflate(LayoutInflater.from(context), this)

  init {
    layoutParams = LayoutParams(MATCH_PARENT, WRAP_CONTENT)
    setCardBackgroundColor(context.colorFromAttr(R.attr.colorCardBackground))
    cardElevation = context.dimenToPx(R.dimen.elevationSmall).toFloat()
    strokeWidth = 0
  }

  fun bind(data: RatingBreakdownData) {
    val formatter = NumberFormat.getNumberInstance(Locale.ENGLISH)
    val ratedText = "${formatter.format(data.totalRated)} rated"
    val avgText = data.averageStars?.let {
      " · ${String.format(Locale.US, "%.2f", it)} ★ avg"
    }.orEmpty()
    binding.viewRatingsBreakdownSubtitle.text = "$ratedText$avgText"

    val rows = binding.viewRatingsBreakdownRows
    rows.removeAllViews()

    val dp = resources.displayMetrics.density
    fun Int.dpPx() = (this * dp).toInt()

    val maxCount = (data.countsByRating.values.maxOrNull() ?: 0).coerceAtLeast(1)
    val accentColor = context.colorFromAttr(R.attr.colorAccent)
    val trackColor = context.colorFromAttr(android.R.attr.colorControlHighlight)
    val primaryText = context.colorFromAttr(android.R.attr.textColorPrimary)
    val secondaryText = context.colorFromAttr(android.R.attr.textColorSecondary)

    for (ratingInt in 10 downTo 1) {
      val count = data.countsByRating[ratingInt] ?: 0
      val starsLabel = String.format(Locale.US, "%.1f ★", ratingInt / 2f)

      val row = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
          topMargin = 3.dpPx()
          bottomMargin = 3.dpPx()
        }
      }

      val labelView = TextView(context).apply {
        text = starsLabel
        textSize = 13f
        setTextColor(if (count > 0) primaryText else secondaryText)
        layoutParams = LinearLayout.LayoutParams(48.dpPx(), WRAP_CONTENT)
      }
      row.addView(labelView)

      val barContainer = FrameLayout(context).apply {
        layoutParams = LinearLayout.LayoutParams(0, 10.dpPx(), 1f).apply {
          marginStart = 8.dpPx()
          marginEnd = 10.dpPx()
        }
        background = GradientDrawable().apply {
          cornerRadius = 5f * dp
          setColor(trackColor)
        }
      }

      if (count > 0) {
        val fraction = (count.toFloat() / maxCount.toFloat()).coerceIn(0.04f, 1f)
        val fillRow = LinearLayout(context).apply {
          orientation = LinearLayout.HORIZONTAL
          layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
          weightSum = 1f
        }
        val fillView = View(context).apply {
          layoutParams = LinearLayout.LayoutParams(0, MATCH_PARENT, fraction)
          background = GradientDrawable().apply {
            cornerRadius = 5f * dp
            setColor(accentColor)
          }
        }
        fillRow.addView(fillView)
        barContainer.addView(fillRow)
      }
      row.addView(barContainer)

      val countView = TextView(context).apply {
        text = formatter.format(count)
        textSize = 13f
        gravity = Gravity.END
        setTextColor(if (count > 0) primaryText else secondaryText)
        layoutParams = LinearLayout.LayoutParams(36.dpPx(), WRAP_CONTENT)
      }
      row.addView(countView)

      rows.addView(row)
    }
  }
}
