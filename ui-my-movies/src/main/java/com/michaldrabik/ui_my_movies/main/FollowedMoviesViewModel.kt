package com.michaldrabik.ui_my_movies.main

import androidx.lifecycle.Observer
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.michaldrabik.repository.scrob.ScrobSyncRepository
import com.michaldrabik.ui_base.events.EventsManager
import com.michaldrabik.ui_base.events.ReloadData
import com.michaldrabik.ui_base.scrob.ScrobSyncWorker
import com.michaldrabik.ui_base.trakt.TraktSyncWorker
import com.michaldrabik.ui_base.utilities.extensions.SUBSCRIBE_STOP_TIMEOUT
import dagger.Lazy
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class FollowedMoviesViewModel @Inject constructor(
  private val eventsManager: EventsManager,
  private val workManager: Lazy<WorkManager>,
  private val scrobSyncRepository: ScrobSyncRepository,
) : ViewModel() {

  private val searchQueryState = MutableStateFlow<String?>(null)
  private val syncingState = MutableStateFlow(false)
  private val syncLabelState = MutableStateFlow<String?>(null)

  private var isTraktSyncRunning = false
  private var isScrobSyncRunning = false
  private var workObserversAttached = false
  private var backfillJob: Job? = null

  private val traktWorkObserver = Observer<List<WorkInfo>> { work ->
    isTraktSyncRunning = work.any { it.state == WorkInfo.State.RUNNING }
    updateSyncState()
  }

  private val scrobWorkObserver = Observer<List<WorkInfo>> { work ->
    isScrobSyncRunning = work.any { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED }
    updateSyncState()
  }

  init {
    viewModelScope.launch {
      scrobSyncRepository.syncVersion.drop(1).collect {
        eventsManager.sendEvent(ReloadData)
      }
    }
    viewModelScope.launch {
      delay(2_000)
      val wm = workManager.get()
      wm.getWorkInfosByTagLiveData(TraktSyncWorker.TAG_ID).observeForever(traktWorkObserver)
      wm.getWorkInfosByTagLiveData(ScrobSyncWorker.TAG_MANUAL).observeForever(scrobWorkObserver)
      workObserversAttached = true
    }
  }

  fun ensureAudienceScoresBackfilled() {
    backfillJob?.cancel()
    backfillJob = viewModelScope.launch {
      delay(5_000)
      scrobSyncRepository.triggerAudienceScoreBackfill()
    }
  }

  private fun updateSyncState() {
    syncingState.value = isTraktSyncRunning || isScrobSyncRunning
    syncLabelState.value = when {
      isScrobSyncRunning && isTraktSyncRunning -> "Scrob & Trakt Sync"
      isScrobSyncRunning -> "Scrob Sync"
      isTraktSyncRunning -> "Trakt.tv Sync"
      else -> null
    }
  }

  override fun onCleared() {
    backfillJob?.cancel()
    if (workObserversAttached) {
      val wm = workManager.get()
      wm.getWorkInfosByTagLiveData(TraktSyncWorker.TAG_ID).removeObserver(traktWorkObserver)
      wm.getWorkInfosByTagLiveData(ScrobSyncWorker.TAG_MANUAL).removeObserver(scrobWorkObserver)
    }
    super.onCleared()
  }

  fun onSearchQuery(searchQuery: String?) {
    searchQueryState.value = searchQuery
  }

  fun refreshData() {
    viewModelScope.launch {
      eventsManager.sendEvent(ReloadData)
    }
  }

  val uiState = combine(
    searchQueryState,
    syncingState,
    syncLabelState,
  ) { s1, s2, s3 ->
    FollowedMoviesUiState(
      searchQuery = s1,
      isSyncing = s2,
      syncLabel = s3,
    )
  }.stateIn(
    scope = viewModelScope,
    started = SharingStarted.WhileSubscribed(SUBSCRIBE_STOP_TIMEOUT),
    initialValue = FollowedMoviesUiState(),
  )
}
