package com.michaldrabik.ui_progress.history

import com.michaldrabik.repository.scrob.DiaryEntry
import com.michaldrabik.repository.scrob.DiaryFilter
import com.michaldrabik.ui_base.utilities.events.Event

internal data class HistoryUiState(
  val entries: List<DiaryEntry> = emptyList(),
  val filter: DiaryFilter = DiaryFilter.ALL,
  val isLoading: Boolean = false,
  val resetScrollEvent: Event<Boolean>? = null,
)
