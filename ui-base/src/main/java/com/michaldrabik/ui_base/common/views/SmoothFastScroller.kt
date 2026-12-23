package com.michaldrabik.ui_base.common.views

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.michaldrabik.ui_base.R
import com.michaldrabik.ui_base.utilities.extensions.colorFromAttr
import kotlin.math.roundToInt

/**
 * Smooth continuous right-edge fast-scroller matching [DiaryYearFastScroller]'s visual style
 * without date/year snapping or floating bubbles.
 */
class SmoothFastScroller @JvmOverloads constructor(
  context: Context,
  attrs: AttributeSet? = null,
  defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

  private val dp = resources.displayMetrics.density

  private var grabStripWidthPx = 42f * dp
  private val trackPaddingTopPx = 14f * dp
  private val trackPaddingBottomPx = 18f * dp
  private val thumbMarginEndPx = 6f * dp
  private val thumbWidthIdlePx = 5f * dp
  private val thumbWidthActivePx = 9f * dp
  private val thumbHeightPx = 46f * dp
  private val trackWidthPx = 2.5f * dp

  private val accentColor = context.colorFromAttr(R.attr.colorAccent)
  private val idleThumbColor = ContextCompat.getColor(context, R.color.showboxd_chip_unchecked_stroke)

  private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = idleThumbColor
    alpha = 70
  }
  private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = idleThumbColor
  }

  private val tempRect = RectF()

  private var recyclerView: RecyclerView? = null
  private var isDragging = false
  private var isScrollable = false
  private var thumbFraction = 0f // 0f..1f along usable track
  private var activeExpandProgress = 0f // 0f idle -> 1f dragging
  private var scrollerAlpha = 0.55f

  // Snapshot scroll metrics at drag start so minor item-height differences don't cause jitter mid-drag
  private var dragItemCount = 0
  private var dragSpanCount = 1
  private var dragRowCount = 0
  private var dragAvgRowHeight = 1f
  private var dragMaxScrollPx = 0f

  private var expandAnimator: ValueAnimator? = null
  private var fadeAnimator: ValueAnimator? = null
  private val hideRunnable = Runnable { animateAlphaTo(0.45f, duration = 350L) }
  private val refreshRunnable = Runnable { recyclerView?.let { syncFromRecyclerView(it) } }

  private val scrollListener = object : RecyclerView.OnScrollListener() {
    override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
      if (isDragging) return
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

  private val layoutChangeListener =
    OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
      if (!isDragging) {
        recyclerView?.let { syncFromRecyclerView(it) }
      }
    }

  fun setGrabStripWidthDp(widthDp: Float) {
    grabStripWidthPx = widthDp.coerceAtLeast(16f) * dp
  }

  fun attachToRecyclerView(rv: RecyclerView) {
    detachFromRecyclerView()
    recyclerView = rv
    rv.addOnScrollListener(scrollListener)
    rv.addOnLayoutChangeListener(layoutChangeListener)
    refresh()
  }

  fun detachFromRecyclerView() {
    removeCallbacks(refreshRunnable)
    recyclerView?.removeOnScrollListener(scrollListener)
    recyclerView?.removeOnLayoutChangeListener(layoutChangeListener)
    recyclerView = null
  }

  fun refresh() {
    removeCallbacks(refreshRunnable)
    post(refreshRunnable)
  }

  override fun onAttachedToWindow() {
    super.onAttachedToWindow()
    recyclerView?.let { rv ->
      rv.removeOnScrollListener(scrollListener)
      rv.removeOnLayoutChangeListener(layoutChangeListener)
      rv.addOnScrollListener(scrollListener)
      rv.addOnLayoutChangeListener(layoutChangeListener)
      refresh()
    }
  }

  override fun onDetachedFromWindow() {
    removeCallbacks(hideRunnable)
    removeCallbacks(refreshRunnable)
    expandAnimator?.cancel()
    fadeAnimator?.cancel()
    recyclerView?.removeOnScrollListener(scrollListener)
    recyclerView?.removeOnLayoutChangeListener(layoutChangeListener)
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
    val itemCount = rv.adapter?.itemCount ?: 0
    val extent = rv.computeVerticalScrollExtent()
    val range = rv.computeVerticalScrollRange()
    val scrollableRange = (range - extent).coerceAtLeast(0)

    isScrollable = itemCount >= 2 && scrollableRange > 0
    visibility = if (isScrollable) VISIBLE else GONE
    if (!isScrollable) return

    val offset = rv.computeVerticalScrollOffset()
    thumbFraction = (offset.toFloat() / scrollableRange.toFloat()).coerceIn(0f, 1f)
    invalidate()
  }

  private fun trackTopEdge(): Float = paddingTop + trackPaddingTopPx

  private fun trackBottomEdge(): Float = (height - paddingBottom - trackPaddingBottomPx).coerceAtLeast(trackTopEdge() + 1f)

  private fun usableTrackTop(): Float = trackTopEdge() + thumbHeightPx / 2f

  private fun usableTrackBottom(): Float = (trackBottomEdge() - thumbHeightPx / 2f).coerceAtLeast(usableTrackTop() + 1f)

  @SuppressLint("ClickableViewAccessibility")
  override fun onTouchEvent(event: MotionEvent): Boolean {
    val rv = recyclerView ?: return false
    if (!isScrollable || height <= 0) return false

    when (event.actionMasked) {
      MotionEvent.ACTION_DOWN -> {
        val touchFromRight = width - event.x
        if (touchFromRight > grabStripWidthPx) {
          return false
        }
        val itemCount = rv.adapter?.itemCount ?: 0
        if (itemCount < 2) return false

        rv.stopScroll()
        val range = rv.computeVerticalScrollRange().coerceAtLeast(1)
        val extent = rv.computeVerticalScrollExtent().coerceAtLeast(1)
        val spanCount = (rv.layoutManager as? GridLayoutManager)?.spanCount?.coerceAtLeast(1) ?: 1
        val rowCount = ((itemCount + spanCount - 1) / spanCount).coerceAtLeast(1)
        dragItemCount = itemCount
        dragSpanCount = spanCount
        dragRowCount = rowCount
        dragAvgRowHeight = (range.toFloat() / rowCount.toFloat()).coerceAtLeast(1f)
        dragMaxScrollPx = (range - extent).coerceAtLeast(0).toFloat()

        isDragging = true
        parent?.requestDisallowInterceptTouchEvent(true)
        removeCallbacks(hideRunnable)
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        animateAlphaTo(1f, duration = 100L)
        animateExpandTo(1f)
        handleDragY(rv, event.y)
        return true
      }

      MotionEvent.ACTION_MOVE -> {
        if (!isDragging) return false
        parent?.requestDisallowInterceptTouchEvent(true)
        handleDragY(rv, event.y)
        return true
      }

      MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
        if (!isDragging) return false
        isDragging = false
        parent?.requestDisallowInterceptTouchEvent(false)
        animateExpandTo(0f)
        scheduleDim()
        syncFromRecyclerView(rv)
        return true
      }
    }
    return false
  }

  private fun handleDragY(rv: RecyclerView, y: Float) {
    val top = usableTrackTop()
    val bottom = usableTrackBottom()
    val clampedY = y.coerceIn(top, bottom)
    val fraction = ((clampedY - top) / (bottom - top)).coerceIn(0f, 1f)
    thumbFraction = fraction

    val lm = rv.layoutManager as? LinearLayoutManager
    if (lm != null && dragItemCount >= 2 && dragMaxScrollPx > 0f) {
      when {
        fraction <= 0f -> lm.scrollToPositionWithOffset(0, 0)
        fraction >= 1f -> lm.scrollToPositionWithOffset(dragItemCount - 1, -rv.height.coerceAtLeast(1))
        else -> {
          val targetScrollPx = fraction * dragMaxScrollPx
          val targetRow = (targetScrollPx / dragAvgRowHeight).toInt().coerceIn(0, (dragRowCount - 1).coerceAtLeast(0))
          val targetPos = (targetRow * dragSpanCount).coerceIn(0, dragItemCount - 1)
          val offsetPx = -((targetScrollPx - targetRow * dragAvgRowHeight).roundToInt())
          lm.scrollToPositionWithOffset(targetPos, offsetPx)
        }
      }
    }
    invalidate()
  }

  override fun onDraw(canvas: Canvas) {
    super.onDraw(canvas)
    if (!isScrollable || width <= 0 || height <= 0) return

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
      trackTopEdge(),
      trackCenterX + trackWidthPx / 2f,
      trackBottomEdge(),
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
  }
}
