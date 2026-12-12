package com.michaldrabik.ui_base.common.views

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.michaldrabik.ui_base.R
import com.michaldrabik.ui_base.utilities.extensions.colorFromAttr
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Smooth right-edge fast-scroller that snaps cleanly by year with hysteresis so users
 * can either zip quickly through decades or step slowly year-by-year without jitter.
 */
class DiaryYearFastScroller @JvmOverloads constructor(
  context: Context,
  attrs: AttributeSet? = null,
  defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

  data class YearAnchor(
    val year: Int,
    val adapterPosition: Int,
  )

  private val dp = resources.displayMetrics.density
  private val sp = resources.displayMetrics.scaledDensity

  private val grabStripWidthPx = 42f * dp
  private val trackPaddingTopPx = 14f * dp
  private val trackPaddingBottomPx = 18f * dp
  private val thumbMarginEndPx = 6f * dp
  private val thumbWidthIdlePx = 5f * dp
  private val thumbWidthActivePx = 9f * dp
  private val thumbHeightPx = 46f * dp
  private val trackWidthPx = 2.5f * dp

  private val bubbleWidthPx = 66f * dp
  private val bubbleHeightPx = 36f * dp
  private val bubbleMarginEndPx = 12f * dp
  private val bubbleCornerPx = 18f * dp

  private val accentColor = context.colorFromAttr(R.attr.colorAccent)
  private val idleThumbColor = ContextCompat.getColor(context, R.color.showboxd_chip_unchecked_stroke)
  private val bubbleBgColor = ContextCompat.getColor(context, R.color.showboxd_chip_checked_bg)
  private val bubbleStrokeColor = ContextCompat.getColor(context, R.color.showboxd_chip_checked_stroke)

  private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = idleThumbColor
    alpha = 70
  }
  private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = idleThumbColor
  }
  private val bubbleBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = bubbleBgColor
    style = Paint.Style.FILL
  }
  private val bubbleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = bubbleStrokeColor
    style = Paint.Style.STROKE
    strokeWidth = 1.2f * dp
  }
  private val bubbleTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = Color.WHITE
    textSize = 15f * sp
    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    textAlign = Paint.Align.CENTER
  }
  private val neighborTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = context.colorFromAttr(android.R.attr.textColorSecondary)
    textSize = 11f * sp
    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    textAlign = Paint.Align.CENTER
  }

  private val tempRect = RectF()

  private var anchors: List<YearAnchor> = emptyList()
  private var recyclerView: RecyclerView? = null
  private var isDragging = false
  private var activeYearIndex = 0
  private var thumbFraction = 0f // 0f..1f along usable track
  private var activeExpandProgress = 0f // 0f idle -> 1f dragging
  private var scrollerAlpha = 0.55f

  private var expandAnimator: ValueAnimator? = null
  private var fadeAnimator: ValueAnimator? = null
  private val hideRunnable = Runnable { animateAlphaTo(0.45f, duration = 350L) }

  private val scrollListener = object : RecyclerView.OnScrollListener() {
    override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
      if (isDragging || anchors.size < 2) return
      if (dy != 0) {
        wakeScroller()
      }
      syncFromRecyclerView(rv)
    }

    override fun onScrollStateChanged(rv: RecyclerView, newState: Int) {
      if (newState == RecyclerView.SCROLL_STATE_IDLE && !isDragging) {
        scheduleDim()
      }
    }
  }

  fun attachToRecyclerView(rv: RecyclerView) {
    recyclerView?.removeOnScrollListener(scrollListener)
    recyclerView = rv
    rv.addOnScrollListener(scrollListener)
    syncFromRecyclerView(rv)
  }

  fun setYearAnchors(newAnchors: List<YearAnchor>) {
    anchors = newAnchors
    visibility = if (newAnchors.size >= 2) VISIBLE else GONE
    if (newAnchors.isNotEmpty()) {
      activeYearIndex = activeYearIndex.coerceIn(0, newAnchors.lastIndex)
      recyclerView?.let { syncFromRecyclerView(it) }
    }
    invalidate()
  }

  override fun onDetachedFromWindow() {
    removeCallbacks(hideRunnable)
    expandAnimator?.cancel()
    fadeAnimator?.cancel()
    recyclerView?.removeOnScrollListener(scrollListener)
    super.onDetachedFromWindow()
  }

  private fun wakeScroller() {
    removeCallbacks(hideRunnable)
    if (scrollerAlpha < 0.95f) {
      animateAlphaTo(1f, duration = 120L)
    }
    scheduleDim()
  }

  private fun scheduleDim() {
    removeCallbacks(hideRunnable)
    if (!isDragging) {
      postDelayed(hideRunnable, 1_400L)
    }
  }

  private fun animateAlphaTo(target: Float, duration: Long) {
    fadeAnimator?.cancel()
    fadeAnimator = ValueAnimator.ofFloat(scrollerAlpha, target).apply {
      this.duration = duration
      interpolator = DecelerateInterpolator()
      addUpdateListener {
        scrollerAlpha = it.animatedValue as Float
        invalidate()
      }
      start()
    }
  }

  private fun animateExpandTo(target: Float) {
    expandAnimator?.cancel()
    expandAnimator = ValueAnimator.ofFloat(activeExpandProgress, target).apply {
      duration = 160L
      interpolator = DecelerateInterpolator()
      addUpdateListener {
        activeExpandProgress = it.animatedValue as Float
        invalidate()
      }
      start()
    }
  }

  private fun syncFromRecyclerView(rv: RecyclerView) {
    if (anchors.size < 2) return
    val lm = rv.layoutManager as? LinearLayoutManager ?: return
    val firstPos = lm.findFirstVisibleItemPosition()
    if (firstPos == RecyclerView.NO_POSITION) return

    // Find which year band contains firstPos
    var yearIdx = 0
    for (i in anchors.indices) {
      if (anchors[i].adapterPosition <= firstPos) {
        yearIdx = i
      } else {
        break
      }
    }
    activeYearIndex = yearIdx

    val startPos = anchors[yearIdx].adapterPosition
    val nextPos = anchors.getOrNull(yearIdx + 1)?.adapterPosition ?: (rv.adapter?.itemCount ?: (startPos + 1))
    val span = (nextPos - startPos).coerceAtLeast(1)
    val withinYear = ((firstPos - startPos).toFloat() / span.toFloat()).coerceIn(0f, 0.99f)

    val maxIdx = (anchors.size - 1).coerceAtLeast(1).toFloat()
    val rawFrac = (yearIdx + withinYear) / maxIdx
    thumbFraction = rawFrac.coerceIn(0f, 1f)
    invalidate()
  }

  private fun usableTrackTop(): Float = trackPaddingTopPx + thumbHeightPx / 2f

  private fun usableTrackBottom(): Float = (height - trackPaddingBottomPx - thumbHeightPx / 2f).coerceAtLeast(usableTrackTop() + 1f)

  @SuppressLint("ClickableViewAccessibility")
  override fun onTouchEvent(event: MotionEvent): Boolean {
    if (anchors.size < 2 || height <= 0) return false

    when (event.actionMasked) {
      MotionEvent.ACTION_DOWN -> {
        val touchFromRight = width - event.x
        if (touchFromRight > grabStripWidthPx) {
          return false
        }
        isDragging = true
        parent?.requestDisallowInterceptTouchEvent(true)
        removeCallbacks(hideRunnable)
        animateAlphaTo(1f, duration = 100L)
        animateExpandTo(1f)
        handleDragY(event.y, isInitialDown = true)
        return true
      }

      MotionEvent.ACTION_MOVE -> {
        if (!isDragging) return false
        parent?.requestDisallowInterceptTouchEvent(true)
        handleDragY(event.y, isInitialDown = false)
        return true
      }

      MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
        if (!isDragging) return false
        isDragging = false
        parent?.requestDisallowInterceptTouchEvent(false)
        animateExpandTo(0f)
        scheduleDim()
        return true
      }
    }
    return false
  }

  private fun handleDragY(y: Float, isInitialDown: Boolean) {
    val top = usableTrackTop()
    val bottom = usableTrackBottom()
    val clampedY = y.coerceIn(top, bottom)
    val fraction = ((clampedY - top) / (bottom - top)).coerceIn(0f, 1f)
    thumbFraction = fraction

    val count = anchors.size
    if (count < 2) return
    val continuousIdx = fraction * (count - 1)

    val targetIdx = if (isInitialDown) {
      continuousIdx.roundToInt().coerceIn(0, count - 1)
    } else {
      // Hysteresis buffer (0.18 of a year band) prevents twitchy flickering between adjacent years
      // when dragging slowly, while still snapping cleanly when moving fast.
      val delta = continuousIdx - activeYearIndex
      if (abs(delta) >= 0.68f) {
        continuousIdx.roundToInt().coerceIn(0, count - 1)
      } else {
        activeYearIndex
      }
    }

    if (targetIdx != activeYearIndex || isInitialDown) {
      val changed = targetIdx != activeYearIndex
      activeYearIndex = targetIdx
      if (changed) {
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
      }
      val anchor = anchors[targetIdx]
      val lm = recyclerView?.layoutManager as? LinearLayoutManager
      lm?.scrollToPositionWithOffset(anchor.adapterPosition, 0)
    }
    invalidate()
  }

  override fun onDraw(canvas: Canvas) {
    super.onDraw(canvas)
    if (anchors.size < 2 || width <= 0 || height <= 0) return

    val top = usableTrackTop()
    val bottom = usableTrackBottom()
    val thumbCenterY = top + thumbFraction * (bottom - top)

    val thumbW = thumbWidthIdlePx + (thumbWidthActivePx - thumbWidthIdlePx) * activeExpandProgress
    val thumbRight = width - thumbMarginEndPx
    val thumbLeft = thumbRight - thumbW
    val trackCenterX = thumbRight - thumbWidthIdlePx / 2f

    // Subtle vertical track line (brighter while dragging)
    trackPaint.alpha = ((45 + 75 * activeExpandProgress) * scrollerAlpha).roundToInt().coerceIn(0, 255)
    tempRect.set(
      trackCenterX - trackWidthPx / 2f,
      trackPaddingTopPx,
      trackCenterX + trackWidthPx / 2f,
      height - trackPaddingBottomPx,
    )
    canvas.drawRoundRect(tempRect, trackWidthPx / 2f, trackWidthPx / 2f, trackPaint)

    // Thumb pill
    thumbPaint.color = if (activeExpandProgress > 0.15f) accentColor else idleThumbColor
    thumbPaint.alpha = (255 * scrollerAlpha).roundToInt().coerceIn(0, 255)
    tempRect.set(
      thumbLeft,
      thumbCenterY - thumbHeightPx / 2f,
      thumbRight,
      thumbCenterY + thumbHeightPx / 2f,
    )
    canvas.drawRoundRect(tempRect, thumbW / 2f, thumbW / 2f, thumbPaint)

    // Floating year bubble + subtle previous/next year hints while dragging
    if (activeExpandProgress > 0.02f) {
      val bubbleAlpha = (255 * activeExpandProgress).roundToInt().coerceIn(0, 255)
      val bubbleRight = thumbLeft - bubbleMarginEndPx
      val bubbleLeft = (bubbleRight - bubbleWidthPx).coerceAtLeast(4f * dp)
      val bubbleCenterX = (bubbleLeft + bubbleRight) / 2f
      val bubbleTop = (thumbCenterY - bubbleHeightPx / 2f).coerceIn(4f * dp, height - bubbleHeightPx - 4f * dp)
      val bubbleBottom = bubbleTop + bubbleHeightPx

      bubbleBgPaint.alpha = bubbleAlpha
      bubbleStrokePaint.alpha = bubbleAlpha
      bubbleTextPaint.alpha = bubbleAlpha

      tempRect.set(bubbleLeft, bubbleTop, bubbleRight, bubbleBottom)
      canvas.drawRoundRect(tempRect, bubbleCornerPx, bubbleCornerPx, bubbleBgPaint)
      canvas.drawRoundRect(tempRect, bubbleCornerPx, bubbleCornerPx, bubbleStrokePaint)

      val yearText = anchors[activeYearIndex].year.toString()
      val textBaseline = (bubbleTop + bubbleBottom) / 2f - (bubbleTextPaint.descent() + bubbleTextPaint.ascent()) / 2f
      canvas.drawText(yearText, bubbleCenterX, textBaseline, bubbleTextPaint)

      // Neighbor year hints (above and below the bubble) to make slow year-by-year stepping effortless
      neighborTextPaint.alpha = (165 * activeExpandProgress).roundToInt().coerceIn(0, 255)
      anchors.getOrNull(activeYearIndex - 1)?.let { prev ->
        val prevY = bubbleTop - 8f * dp
        if (prevY > 14f * dp) {
          canvas.drawText(prev.year.toString(), bubbleCenterX, prevY, neighborTextPaint)
        }
      }
      anchors.getOrNull(activeYearIndex + 1)?.let { next ->
        val nextY = bubbleBottom + 16f * dp
        if (nextY < height - 6f * dp) {
          canvas.drawText(next.year.toString(), bubbleCenterX, nextY, neighborTextPaint)
        }
      }
    }
  }
}
