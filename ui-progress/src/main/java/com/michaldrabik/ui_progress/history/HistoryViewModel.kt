package com.michaldrabik.ui_progress.history

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.michaldrabik.repository.scrob.DiaryEntry
import com.michaldrabik.repository.scrob.DiaryEntryType
import com.michaldrabik.repository.scrob.DiaryFilter
import com.michaldrabik.repository.scrob.ScrobSyncRepository
import com.michaldrabik.ui_base.events.EventsManager
import com.michaldrabik.ui_base.events.ReloadData
import com.michaldrabik.ui_base.events.ScrobSyncComplete
import com.michaldrabik.ui_base.events.TraktSyncSuccess
import com.michaldrabik.ui_base.utilities.events.Event
import com.michaldrabik.ui_base.utilities.extensions.SUBSCRIBE_STOP_TIMEOUT
import com.michaldrabik.ui_base.utilities.extensions.rethrowCancellation
import com.michaldrabik.ui_base.viewmodel.ChannelsDelegate
import com.michaldrabik.ui_base.viewmodel.DefaultChannelsDelegate
import com.michaldrabik.ui_progress.main.ProgressMainUiState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

@HiltViewModel
internal class HistoryViewModel @Inject constructor(
  val scrobSyncRepository: ScrobSyncRepository,
  private val eventsManager: EventsManager,
) : ViewModel(),
  ChannelsDelegate by DefaultChannelsDelegate() {

  private val entriesState = MutableStateFlow<List<DiaryEntry>>(emptyList())
  private val filterState = MutableStateFlow(DiaryFilter.ALL)
  private val loadingState = MutableStateFlow(false)
  private val resetScrollEvent = MutableStateFlow<Event<Boolean>?>(null)

  private var loadJob: Job? = null
  private var lastTimestamp = 0L

  init {
    viewModelScope.launch {
      eventsManager.events.collect { event ->
        if (event is TraktSyncSuccess || event is ReloadData || event is ScrobSyncComplete) {
          loadEntries()
        }
      }
    }
    viewModelScope.launch {
      scrobSyncRepository.syncVersion.drop(1).collect {
        loadEntries()
      }
    }
    loadEntries()
  }

  fun handleParentAction(state: ProgressMainUiState) {
    when {
      this.lastTimestamp != state.timestamp && state.timestamp != 0L -> {
        this.lastTimestamp = state.timestamp ?: 0L
        loadEntries()
      }
      state.resetScroll?.consume() == true -> {
        viewModelScope.launch {
          resetScrollEvent.value = Event(true)
        }
      }
    }
  }

  fun loadEntries() {
    loadJob?.cancel()
    loadJob = viewModelScope.launch {
      loadingState.value = true
      try {
        entriesState.value = scrobSyncRepository.loadMasterDiaryEntries(DiaryFilter.ALL)
      } catch (error: Throwable) {
        Timber.e(error)
        rethrowCancellation(error)
      } finally {
        loadingState.value = false
      }
    }
  }

  fun setFilter(filter: DiaryFilter) {
    filterState.value = filter
  }

  fun toggleHeart(entry: DiaryEntry) {
    viewModelScope.launch {
      try {
        val (tmdbId, mediaType) = when (entry.type) {
          DiaryEntryType.MOVIE -> (entry.movie?.ids?.tmdb?.id ?: 0L) to "movie"
          DiaryEntryType.SEASON -> (entry.show?.ids?.tmdb?.id ?: 0L) to "series"
        }
        if (tmdbId > 0L) {
          scrobSyncRepository.toggleHeart(tmdbId, mediaType)
          loadEntries()
        }
      } catch (error: Throwable) {
        Timber.e(error)
        rethrowCancellation(error)
      }
    }
  }

  val uiState = combine(
    entriesState,
    filterState,
    loadingState,
    resetScrollEvent,
  ) { s1, s2, s3, s4 ->
    HistoryUiState(
      entries = s1,
      filter = s2,
      isLoading = s3,
      resetScrollEvent = s4,
    )
  }.stateIn(
    scope = viewModelScope,
    started = SharingStarted.WhileSubscribed(SUBSCRIBE_STOP_TIMEOUT),
    initialValue = HistoryUiState(),
  )
}
