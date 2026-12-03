package com.michaldrabik.ui_statistics.views

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import com.google.android.material.card.MaterialCardView
import com.michaldrabik.ui_base.utilities.extensions.colorFromAttr
import com.michaldrabik.ui_base.utilities.extensions.dimenToPx
import com.michaldrabik.ui_statistics.R
import com.michaldrabik.ui_statistics.databinding.ViewStatisticsCardTotalTimeBinding
import java.text.NumberFormat
import java.util.Locale.ENGLISH
import kotlin.math.roundToLong

@SuppressLint("SetTextI18n")
class StatisticsTotalTimeSpentView : MaterialCardView {

  constructor(context: Context) : super(context)
  constructor(context: Context, attrs: AttributeSet?) : super(context, attrs)
  constructor(context: Context, attrs: AttributeSet?, defStyleAttr: Int) : super(context, attrs, defStyleAttr)

  private val binding = ViewStatisticsCardTotalTimeBinding.inflate(LayoutInflater.from(context), this)

  init {
    layoutParams = LayoutParams(MATCH_PARENT, MATCH_PARENT)
    setCardBackgroundColor(context.colorFromAttr(R.attr.colorCardBackground))
    cardElevation = context.dimenToPx(R.dimen.elevationSmall).toFloat()
    strokeWidth = 0
  }

  fun bind(
    timeMinutes: Int,
    yoyText: String? = null,
    yoyDeltaMinutes: Int? = null,
  ) {
    val formatter = NumberFormat.getNumberInstance(ENGLISH)

    val hours = (timeMinutes.coerceAtLeast(0) / 60.0).roundToLong()
    val days = (hours / 24.0).roundToLong()
    val daysUnit = if (days == 1L) "day" else "days"

    with(binding) {
      viewTotalTimeSpentHoursValue.text =
        context.getString(R.string.textStatisticsTotalTimeSpentHours, formatter.format(hours))
      viewTotalTimeSpentSubValue.text = "(~${formatter.format(days)} $daysUnit)"

      if (!yoyText.isNullOrBlank()) {
        viewTotalTimeSpentYoY.visibility = View.VISIBLE
        viewTotalTimeSpentYoY.text = yoyText
        val delta = yoyDeltaMinutes ?: 0
        viewTotalTimeSpentYoY.setTextColor(
          when {
            delta > 0 -> Color.parseColor("#66BB6A")
            delta < 0 -> Color.parseColor("#EF5350")
            else -> context.colorFromAttr(android.R.attr.textColorSecondary)
          },
        )
      } else {
        viewTotalTimeSpentYoY.visibility = View.GONE
      }
    }
  }
}
