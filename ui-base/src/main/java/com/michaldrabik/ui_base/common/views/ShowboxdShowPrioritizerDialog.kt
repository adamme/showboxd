package com.michaldrabik.ui_base.common.views

import android.content.Context
import android.view.LayoutInflater
import androidx.core.content.ContextCompat
import com.bumptech.glide.Glide
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.michaldrabik.data_remote.scrob.model.MoviePriority
import com.michaldrabik.repository.scrob.ScrobSyncRepository
import com.michaldrabik.repository.scrob.UnprioritizedShowEntry
import com.michaldrabik.ui_base.R
import com.michaldrabik.ui_base.databinding.DialogShowPrioritizerBinding
import com.michaldrabik.ui_model.Show
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

object ShowboxdShowPrioritizerDialog {

  fun show(
    context: Context,
    unprioritized: List<UnprioritizedShowEntry>,
    repository: ScrobSyncRepository,
    scope: CoroutineScope,
    onOpenShow: (Show) -> Unit,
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

    val b = DialogShowPrioritizerBinding.inflate(LayoutInflater.from(context))
    val dialog = MaterialAlertDialogBuilder(context, R.style.AlertDialog)
      .setBackground(ContextCompat.getDrawable(context, R.drawable.bg_dialog))
      .setTitle("Watchlist Shows Priority")
      .setView(b.root)
      .setNegativeButton("Done") { _, _ -> notifyDoneOnce() }
      .create()
    dialog.setOnDismissListener { notifyDoneOnce() }

    fun renderCurrent() {
      if (index >= queue.size) {
        dialog.dismiss()
        notifyDoneOnce()
        return
      }
      val entry = queue[index]
      val show = entry.show
      b.showPrioritizerProgressText.text = "${index + 1} / ${queue.size} shows missing priority"
      b.showPrioritizerTitle.text = if (show.year > 0) "${show.title} (${show.year})" else show.title
      b.showPrioritizerMeta.text = listOfNotNull(
        show.network.takeIf { it.isNotBlank() },
        context.getString(show.status.displayName),
        entry.audienceScore?.takeIf { it.isNotBlank() }?.let { "🍿 $it" },
      ).joinToString(" · ")
      b.showPrioritizerPlot.text = show.overview.ifBlank { "No overview available." }
      val rawPoster = entry.posterUrl.trim()
      val poster = when {
        rawPoster.startsWith("/") -> "https://image.tmdb.org/t/p/w500$rawPoster"
        else -> rawPoster
      }
      if (poster.isNotBlank()) {
        Glide.with(b.showPrioritizerPoster).load(poster).centerCrop().into(b.showPrioritizerPoster)
      } else {
        b.showPrioritizerPoster.setImageResource(R.drawable.bg_media_view_placeholder)
      }
    }

    fun applyAndNext(priority: MoviePriority) {
      val entry = queue.getOrNull(index) ?: return
      index++
      renderCurrent()
      scope.launch {
        runCatching { repository.applyShowPriorityChange(entry.show, priority) }
      }
    }

    b.showPrioritizerHighBtn.setOnClickListener { applyAndNext(MoviePriority.HIGH) }
    b.showPrioritizerMedBtn.setOnClickListener { applyAndNext(MoviePriority.MEDIUM) }
    b.showPrioritizerLowBtn.setOnClickListener { applyAndNext(MoviePriority.LOW) }
    b.showPrioritizerWontWatchBtn.setOnClickListener { applyAndNext(MoviePriority.WONT_WATCH) }
    b.showPrioritizerOpenBtn.setOnClickListener {
      val entry = queue.getOrNull(index) ?: return@setOnClickListener
      dialog.dismiss()
      onOpenShow(entry.show)
    }
    b.showPrioritizerSkipBtn.setOnClickListener {
      index++
      renderCurrent()
    }

    renderCurrent()
    dialog.show()
  }
}
