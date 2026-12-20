package com.michaldrabik.ui_progress.main

import androidx.lifecycle.Observer
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.michaldrabik.data_remote.scrob.ScrobConfigProvider
import com.michaldrabik.repository.UserTraktManager
import com.michaldrabik.repository.scrob.ScrobSyncRepository
import com.michaldrabik.repository.scrob.UnprioritizedShowEntry
import com.michaldrabik.ui_base.events.EventsManager
import com.michaldrabik.ui_base.events.ReloadData
import com.michaldrabik.ui_base.events.ScrobSyncComplete
import com.michaldrabik.ui_base.events.TraktSyncAuthError
import com.michaldrabik.ui_base.events.TraktSyncError
import com.michaldrabik.ui_base.events.TraktSyncSuccess
import com.michaldrabik.ui_base.scrob.ScrobSyncWorker
import com.michaldrabik.ui_base.trakt.TraktSyncWorker
import com.michaldrabik.ui_base.utilities.events.Event
import com.michaldrabik.ui_base.utilities.events.MessageEvent
import com.michaldrabik.ui_base.utilities.extensions.SUBSCRIBE_STOP_TIMEOUT
import com.michaldrabik.ui_base.utilities.extensions.combine
import com.michaldrabik.ui_base.viewmodel.ChannelsDelegate
import com.michaldrabik.ui_base.viewmodel.DefaultChannelsDelegate
import com.michaldrabik.ui_model.CalendarMode
import com.michaldrabik.ui_model.Episode
import com.michaldrabik.ui_model.EpisodeBundle
import com.michaldrabik.ui_model.Show
import com.michaldrabik.ui_progress.R
import com.michaldrabik.ui_progress.main.cases.ProgressMainEpisodesCase
import dagger.Lazy
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.ZonedDateTime
import javax.inject.Inject
import com.michaldrabik.ui_base.events.Event as EventSync

@HiltViewModel
class ProgressMainViewModel @Inject constructor(
  private val episodesCase: ProgressMainEpisodesCase,
  private val eventsManager: EventsManager,
  private val workManager: Lazy<WorkManager>,
  private val scrobConfig: ScrobConfigProvider,
  private val scrobSyncRepository: ScrobSyncRepository,
  private val userTraktManager: UserTraktManager,
) : ViewModel(),
  ChannelsDelegate by DefaultChannelsDelegate() {

  private val timestampState = MutableStateFlow<Long?>(null)
  private val searchQueryState = MutableStateFlow<String?>(null)
  private val calendarModeState = MutableStateFlow<CalendarMode?>(null)
  private val scrollState = MutableStateFlow<Event<Boolean>?>(null)
  private val syncingState = MutableStateFlow(false)
  private val syncLabelState = MutableStateFlow<String?>(null)
  private val unprioritizedShowsState = MutableStateFlow<List<UnprioritizedShowEntry>>(emptyList())

  private val _preloadTabs = MutableStateFlow(false)
  val preloadTabs: StateFlow<Boolean> = _preloadTabs.asStateFlow()

  private var calendarMode = CalendarMode.PRESENT_FUTURE
  private var isTraktSyncRunning = false
  private var isScrobSyncRunning = false
  private var workObserversAttached = false
  private var unprioJob: Job? = null

  private val traktWorkObserver = Observer<List<WorkInfo>> { work ->
    isTraktSyncRunning = work.any { it.state == WorkInfo.State.RUNNING }
    updateSyncState()
  }

  private val scrobWorkObserver = Observer<List<WorkInfo>> { work ->
    isScrobSyncRunning = work.any { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED }
    updateSyncState()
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

  init {
    viewModelScope.launch {
      eventsManager.events.collect { onEvent(it) }
    }
    viewModelScope.launch {
      scrobSyncRepository.syncVersion.drop(1).collect {
        loadProgress()
      }
    }
    viewModelScope.launch {
      delay(2_500)
      val wm = workManager.get()
      wm.getWorkInfosByTagLiveData(TraktSyncWorker.TAG_ID).observeForever(traktWorkObserver)
      wm.getWorkInfosByTagLiveData(ScrobSyncWorker.TAG_MANUAL).observeForever(scrobWorkObserver)
      workObserversAttached = true
      if (scrobConfig.isScrobConfigured && !scrobConfig.hasSyncedWatchlistShows) {
        ScrobSyncWorker.scheduleOneOff(
          workManager = wm,
          forceReplace = false,
          isSilent = true,
          quickMode = true,
          enrichWatchlist = false,
        )
      }
    }
  }

  override fun onCleared() {
    if (workObserversAttached) {
      val wm = workManager.get()
      wm.getWorkInfosByTagLiveData(TraktSyncWorker.TAG_ID).removeObserver(traktWorkObserver)
      wm.getWorkInfosByTagLiveData(ScrobSyncWorker.TAG_MANUAL).removeObserver(scrobWorkObserver)
    }
    super.onCleared()
  }

  fun isScrobConfigured(): Boolean = scrobConfig.isScrobConfigured

  fun isTraktAuthorized(): Boolean = userTraktManager.isAuthorized()

  fun notifyProgressReady() {
    if (!_preloadTabs.value) {
      _preloadTabs.value = true
    }
  }

  fun triggerSync(): Boolean {
    var started = false
    val wm = workManager.get()
    if (!workObserversAttached) {
      wm.getWorkInfosByTagLiveData(TraktSyncWorker.TAG_ID).observeForever(traktWorkObserver)
      wm.getWorkInfosByTagLiveData(ScrobSyncWorker.TAG_MANUAL).observeForever(scrobWorkObserver)
      workObserversAttached = true
    }
    if (scrobConfig.isScrobConfigured) {
      ScrobSyncWorker.scheduleOneOff(
        workManager = wm,
        isSilent = false,
        quickMode = false,
        enrichWatchlist = true,
      )
      started = true
    }
    if (userTraktManager.isAuthorized()) {
      TraktSyncWorker.scheduleOneOff(
        workManager = wm,
        isImport = true,
        isExport = true,
        isSilent = false,
      )
      started = true
    }
    return started
  }

  fun loadProgress() {
    timestampState.value = System.currentTimeMillis()
    calendarModeState.value = calendarMode
    unprioJob?.cancel()
    unprioJob = viewModelScope.launch {
      delay(600)
      unprioritizedShowsState.value = runCatching {
        scrobSyncRepository.loadUnprioritizedWatchlistShows()
      }.getOrDefault(emptyList())
    }
  }

  fun onSearchQuery(searchQuery: String?) {
    searchQueryState.value = searchQuery ?: ""
  }

  fun onEpisodeDetails(
    show: Show,
    episode: Episode,
  ) {
    viewModelScope.launch {
      val isWatched = episodesCase.isWatched(show, episode)
      eventChannel.send(
        OpenEpisodeDetails(
          show = show,
          episode = episode,
          isWatched = isWatched,
        ),
      )
    }
  }

  fun toggleCalendarMode() {
    calendarMode = when (calendarMode) {
      CalendarMode.PRESENT_FUTURE -> CalendarMode.RECENTS
      CalendarMode.RECENTS -> CalendarMode.PRESENT_FUTURE
    }
    calendarModeState.value = calendarMode
  }

  fun setWatchedEpisode(
    bundle: EpisodeBundle,
    customDate: ZonedDateTime? = null,
  ) {
    viewModelScope.launch {
      if (!bundle.episode.hasAired(bundle.season)) {
        messageChannel.send(MessageEvent.Info(R.string.errorEpisodeNotAired))
        return@launch
      }
      val seasonCompleted = episodesCase.setEpisodeWatched(bundle, customDate)
      timestampState.value = System.currentTimeMillis()
      scrollState.value = Event(false)
      if (seasonCompleted) {
        eventChannel.send(OpenRateSeason(bundle.season))
      }
    }
  }

  private fun onEvent(event: EventSync) {
    if (event in arrayOf(TraktSyncError, TraktSyncAuthError, TraktSyncSuccess, ScrobSyncComplete, ReloadData)) {
      loadProgress()
    }
  }

  val uiState = combine(
    timestampState,
    searchQueryState,
    calendarModeState,
    scrollState,
    syncingState,
    syncLabelState,
    unprioritizedShowsState,
  ) { s1, s2, s3, s4, s5, s6, s7 ->
    ProgressMainUiState(
      timestamp = s1,
      searchQuery = s2,
      calendarMode = s3,
      resetScroll = s4,
      isSyncing = s5,
      syncLabel = s6,
      unprioritizedShows = s7,
    )
  }.stateIn(
    scope = viewModelScope,
    started = SharingStarted.WhileSubscribed(SUBSCRIBE_STOP_TIMEOUT),
    initialValue = ProgressMainUiState(),
  )
}
