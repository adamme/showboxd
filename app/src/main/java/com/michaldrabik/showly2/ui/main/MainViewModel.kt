package com.michaldrabik.showly2.ui.main

import android.annotation.SuppressLint
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.michaldrabik.common.Mode
import com.michaldrabik.repository.settings.SettingsRepository
import com.michaldrabik.showly2.ui.main.cases.MainAnnouncementsCase
import com.michaldrabik.showly2.ui.main.cases.MainBackupCase
import com.michaldrabik.showly2.ui.main.cases.MainClearingCase
import com.michaldrabik.showly2.ui.main.cases.MainInitialsCase
import com.michaldrabik.showly2.ui.main.cases.MainModesCase
import com.michaldrabik.showly2.ui.main.cases.MainTipsCase
import com.michaldrabik.showly2.ui.main.cases.MainTraktCase
import com.michaldrabik.showly2.ui.main.cases.deeplink.MainDeepLinksCase
import com.michaldrabik.showly2.utilities.deeplink.DeepLinkBundle
import com.michaldrabik.showly2.utilities.deeplink.DeepLinkSource
import com.michaldrabik.ui_base.Logger
import com.michaldrabik.ui_base.utilities.events.Event
import com.michaldrabik.ui_base.utilities.extensions.SUBSCRIBE_STOP_TIMEOUT
import com.michaldrabik.ui_base.utilities.extensions.combine
import com.michaldrabik.ui_base.utilities.extensions.launchDelayed
import com.michaldrabik.ui_base.utilities.extensions.rethrowCancellation
import com.michaldrabik.ui_model.Tip
import com.michaldrabik.ui_settings.helpers.AppLanguage
import dagger.Lazy
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@SuppressLint("StaticFieldLeak")
@HiltViewModel
class MainViewModel @Inject constructor(
  private val initCase: Lazy<MainInitialsCase>,
  private val tipsCase: MainTipsCase,
  private val traktCase: Lazy<MainTraktCase>,
  private val backupCase: Lazy<MainBackupCase>,
  private val clearingCase: Lazy<MainClearingCase>,
  private val announcementsCase: Lazy<MainAnnouncementsCase>,
  private val modesCase: MainModesCase,
  private val linksCase: Lazy<MainDeepLinksCase>,
  private val settingsRepository: SettingsRepository,
) : ViewModel() {

  private val loadingState = MutableStateFlow(false)
  private val maskState = MutableStateFlow(false)
  private val initialRunEvent = MutableStateFlow<Event<Boolean>?>(null)
  private val initialLanguageEvent = MutableStateFlow<Event<AppLanguage>?>(null)
  private val whatsNewEvent = MutableStateFlow<Event<Boolean>?>(null)
  private val openLinkEvent = MutableStateFlow<Event<DeepLinkBundle>?>(null)

  fun initialize() {
    viewModelScope.launch(Dispatchers.IO) {
      delay(1_200)
      val ic = initCase.get()
      val isInitialRun = checkInitialRun(ic)
      ic.saveInstallTimestamp()
      withContext(Dispatchers.Main) {
        checkApi13Locale(isInitialRun)
      }
    }
  }

  private suspend fun checkInitialRun(ic: MainInitialsCase): Boolean {
    val isInitialRun = ic.isInitialRun()
    if (isInitialRun) {
      ic.setInitialRun(false)
      ic.setInitialNotifications()
      ic.setInitialCountry()
    }

    val showWhatsNew = ic.showWhatsNew(isInitialRun)

    initialRunEvent.value = Event(isInitialRun)
    whatsNewEvent.value = Event(showWhatsNew)

    return isInitialRun
  }

  fun setLanguage(appLanguage: AppLanguage) = initCase.get().setLanguage(appLanguage)

  fun checkInitialLanguage() {
    viewModelScope.launch {
      val initialLanguage = initCase.get().checkInitialLanguage()
      initialLanguageEvent.value = Event(initialLanguage)
      maskState.value = true
    }
  }

  private fun checkApi13Locale(isInitialRun: Boolean) {
    if (!isInitialRun && !settingsRepository.isLocaleInitialised) {
      settingsRepository.isLocaleInitialised = true
      val locale = LocaleListCompat.forLanguageTags(settingsRepository.language)
      AppCompatDelegate.setApplicationLocales(locale)
    }
  }

  fun refreshAnnouncements() {
    viewModelScope.launch {
      announcementsCase.get().refreshAnnouncements()
    }
  }

  fun refreshTraktSyncSchedule() {
    viewModelScope.launch {
      traktCase.get().run {
        refreshTraktSyncSchedule()
        refreshTraktQuickSync()
      }
    }
  }

  fun refreshBackupExportSchedule() {
    backupCase.get().run {
      refreshBackupExportSchedule()
    }
  }

  fun setMode(mode: Mode) = modesCase.setMode(mode)

  fun getMode(): Mode = modesCase.getMode()

  fun isTipShown(tip: Tip) = tipsCase.isTipShown(tip)

  fun setTipShown(tip: Tip) = tipsCase.setTipShown(tip)

  fun hasMoviesEnabled(): Boolean = settingsRepository.isMoviesEnabled

  fun clearMask() {
    maskState.value = false
  }

  fun openDeepLink(source: DeepLinkSource) {
    viewModelScope.launch {
      val progressJob = launchDelayed(750) {
        loadingState.value = true
        maskState.value = true
      }
      try {
        val links = linksCase.get()
        val result = when (source) {
          is DeepLinkSource.ImdbSource -> links.findById(source.id)
          is DeepLinkSource.TmdbSource -> links.findById(source.id, source.type)
          is DeepLinkSource.TraktSource -> links.findById(source.id, source.type)
        }
        loadingState.value = false
        maskState.value = false
        openLinkEvent.value = Event(result)
      } catch (error: Throwable) {
        Logger.record(error, "MainViewModel::openDeepLink:$source")
        rethrowCancellation(error)
      } finally {
        progressJob.cancelAndJoin()
      }
    }
  }

  override fun onCleared() {
    clearingCase.get().clear()
    super.onCleared()
  }

  val uiState = combine(
    initialRunEvent,
    initialLanguageEvent,
    whatsNewEvent,
    openLinkEvent,
    loadingState,
    maskState,
  ) { s1, s2, s3, s4, s5, s6 ->
    MainUiState(
      isInitialRun = s1,
      initialLanguage = s2,
      showWhatsNew = s3,
      openLink = s4,
      isLoading = s5,
      showMask = s6,
    )
  }.stateIn(
    scope = viewModelScope,
    started = SharingStarted.WhileSubscribed(SUBSCRIBE_STOP_TIMEOUT),
    initialValue = MainUiState(),
  )
}
