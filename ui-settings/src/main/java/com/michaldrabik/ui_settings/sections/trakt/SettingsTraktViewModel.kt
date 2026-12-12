package com.michaldrabik.ui_settings.sections.trakt

import android.content.Context
import android.net.Uri
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkManager
import com.michaldrabik.common.errors.ErrorHelper
import com.michaldrabik.common.errors.ShowlyError
import com.michaldrabik.data_remote.scrob.ScrobApiClient
import com.michaldrabik.data_remote.scrob.ScrobConfigProvider
import com.michaldrabik.repository.scrob.ScrobSyncRepository
import com.michaldrabik.ui_base.Logger
import com.michaldrabik.ui_base.scrob.ScrobSyncAlarmReceiver
import com.michaldrabik.ui_base.scrob.ScrobSyncWorker
import com.michaldrabik.ui_base.scrob.ShowboxdNotificationHelper
import com.michaldrabik.ui_base.utilities.events.MessageEvent
import com.michaldrabik.ui_base.utilities.extensions.SUBSCRIBE_STOP_TIMEOUT
import com.michaldrabik.ui_base.utilities.extensions.rethrowCancellation
import com.michaldrabik.ui_base.utilities.extensions.withApiAtLeast
import com.michaldrabik.ui_base.viewmodel.ChannelsDelegate
import com.michaldrabik.ui_base.viewmodel.DefaultChannelsDelegate
import com.michaldrabik.ui_model.Settings
import com.michaldrabik.ui_model.TraktSyncSchedule
import com.michaldrabik.ui_settings.R
import com.michaldrabik.ui_settings.sections.trakt.SettingsTraktUiEvent.RequestNotificationsPermission
import com.michaldrabik.ui_settings.sections.trakt.SettingsTraktUiEvent.RequiresScrob2fa
import com.michaldrabik.ui_settings.sections.trakt.SettingsTraktUiEvent.StartAuthorization
import com.michaldrabik.ui_settings.sections.trakt.cases.SettingsTraktCase
import com.michaldrabik.ui_settings.sections.trakt.cases.SettingsTraktMainCase
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SettingsTraktViewModel @Inject constructor(
  @ApplicationContext private val appContext: Context,
  private val mainCase: SettingsTraktMainCase,
  private val traktCase: SettingsTraktCase,
  private val scrobConfig: ScrobConfigProvider,
  private val scrobClient: ScrobApiClient,
  private val scrobSyncRepository: ScrobSyncRepository,
  private val notificationHelper: ShowboxdNotificationHelper,
  private val workManager: WorkManager,
) : ViewModel(),
  ChannelsDelegate by DefaultChannelsDelegate() {

  private val settingsState = MutableStateFlow<Settings?>(null)
  private val signedInTraktState = MutableStateFlow(false)
  private val signingInState = MutableStateFlow(false)
  private val traktNameState = MutableStateFlow("")
  private val scrobSigningInState = MutableStateFlow(false)
  private val scrobSyncingState = MutableStateFlow(false)
  private val scrobTickState = MutableStateFlow(0L)

  init {
    viewModelScope.launch {
      scrobSyncRepository.syncVersion.collect {
        scrobTickState.value = scrobTickState.value + 1L
      }
    }
  }

  fun loadSettings() {
    viewModelScope.launch {
      refreshSettings()
    }
  }

  private suspend fun refreshSettings() {
    settingsState.value = mainCase.getSettings()
    signedInTraktState.value = traktCase.isTraktAuthorized()
    traktNameState.value = traktCase.getTraktUsername()
    scrobTickState.value = scrobTickState.value + 1L
  }

  private suspend fun initializeScrobAfterLogin() {
    runCatching { scrobClient.ensureShowboxdLists(useCachedIfAvailable = false) }
    ScrobSyncWorker.schedulePeriodic(workManager, scrobConfig.scrobSyncScheduleName, context = appContext)
    ScrobSyncWorker.scheduleOneOff(
      workManager = workManager,
      forceReplace = true,
      isSilent = false,
      quickMode = false,
      enrichWatchlist = true,
    )
  }

  fun signInScrobWithPassword(
    serverUrl: String,
    username: String,
    password: String,
    cfId: String,
    cfSecret: String,
  ) {
    viewModelScope.launch {
      try {
        scrobSigningInState.value = true
        val res = scrobClient.login(serverUrl, username, password, cfId, cfSecret)
        if (res.requires2fa && !res.tempToken.isNullOrBlank()) {
          eventChannel.send(RequiresScrob2fa(res.tempToken!!))
        } else {
          messageChannel.send(MessageEvent.Info(R.string.textSettingsScrobLoginSuccess))
          initializeScrobAfterLogin()
          refreshSettings()
        }
      } catch (t: Throwable) {
        rethrowCancellation(t)
        messageChannel.send(MessageEvent.Error(R.string.errorAuthorization))
      } finally {
        scrobSigningInState.value = false
      }
    }
  }

  fun verifyScrob2fa(tempToken: String, code: String) {
    viewModelScope.launch {
      try {
        scrobSigningInState.value = true
        scrobClient.verify2fa(tempToken, code)
        messageChannel.send(MessageEvent.Info(R.string.textSettingsScrobLoginSuccess))
        initializeScrobAfterLogin()
        refreshSettings()
      } catch (t: Throwable) {
        rethrowCancellation(t)
        messageChannel.send(MessageEvent.Error(R.string.errorAuthorization))
      } finally {
        scrobSigningInState.value = false
      }
    }
  }

  fun signInScrobWithApiKey(
    serverUrl: String,
    apiKey: String,
    cfId: String,
    cfSecret: String,
  ) {
    viewModelScope.launch {
      try {
        scrobSigningInState.value = true
        scrobClient.loginWithApiKey(serverUrl, apiKey, cfId, cfSecret)
        messageChannel.send(MessageEvent.Info(R.string.textSettingsScrobLoginSuccess))
        initializeScrobAfterLogin()
        refreshSettings()
      } catch (t: Throwable) {
        rethrowCancellation(t)
        messageChannel.send(MessageEvent.Error(R.string.errorAuthorization))
      } finally {
        scrobSigningInState.value = false
      }
    }
  }

  fun logoutScrob() {
    viewModelScope.launch {
      scrobConfig.clearScrobSession()
      workManager.cancelUniqueWork(ScrobSyncWorker.TAG_PERIODIC)
      ScrobSyncAlarmReceiver.cancel(appContext)
      messageChannel.send(MessageEvent.Info(R.string.textSettingsScrobLogoutSuccess))
      refreshSettings()
    }
  }

  fun syncScrobNow() {
    if (scrobSyncingState.value) return
    viewModelScope.launch {
      try {
        scrobSyncingState.value = true
        val summary = scrobSyncRepository.syncAll(enrichWatchlist = true)
        notificationHelper.notifyFromSyncSummary(summary)
        messageChannel.send(MessageEvent.Info(R.string.textSettingsScrobSyncSuccess))
        refreshSettings()
      } catch (t: Throwable) {
        rethrowCancellation(t)
        messageChannel.send(MessageEvent.Error(R.string.errorGeneral))
      } finally {
        scrobSyncingState.value = false
      }
    }
  }

  fun setScrobSyncSchedule(scheduleKey: String) {
    viewModelScope.launch {
      scrobConfig.scrobSyncScheduleName = scheduleKey
      ScrobSyncWorker.schedulePeriodic(workManager, scheduleKey, context = appContext)
      refreshSettings()
    }
  }

  fun saveApiKeys(
    omdbKey: String,
    tmdbKey: String,
    traktClientId: String,
    plexServerUrl: String,
    plexToken: String,
  ) {
    viewModelScope.launch {
      scrobConfig.omdbApiKey = omdbKey
      scrobConfig.tmdbApiKey = tmdbKey
      scrobConfig.traktClientId = traktClientId
      scrobConfig.plexServerUrl = plexServerUrl
      scrobConfig.plexToken = plexToken
      messageChannel.send(MessageEvent.Info(R.string.textSettingsApiKeysSaved))
      refreshSettings()
    }
  }

  fun startAuthorization(context: Context) {
    viewModelScope.launch {
      withApiAtLeast(33) {
        val areNotificationsEnabled = NotificationManagerCompat
          .from(context.applicationContext)
          .areNotificationsEnabled()

        if (!areNotificationsEnabled) {
          eventChannel.send(RequestNotificationsPermission)
          return@launch
        }
      }
      eventChannel.send(StartAuthorization)
    }
  }

  fun authorizeTrakt(authData: Uri?) {
    if (authData == null) {
      Logger.record(Error("authData is null"), "SettingsViewModel::authorizeTrakt()")
      return
    }
    viewModelScope.launch {
      try {
        signingInState.value = true
        traktCase.authorizeTrakt(authData)
        traktCase.enableTraktQuickRemove(true)
        refreshSettings()
        messageChannel.send(MessageEvent.Info(R.string.textTraktLoginSuccess))
      } catch (error: Throwable) {
        Logger.record(error, "SettingsViewModel::authorizeTrakt()")
        when (ErrorHelper.parse(error)) {
          is ShowlyError.CoroutineCancellation -> rethrowCancellation(error)
          is ShowlyError.AccountLockedError -> messageChannel.send(MessageEvent.Error(R.string.errorTraktLocked))
          else -> messageChannel.send(MessageEvent.Error(R.string.errorAuthorization))
        }
      } finally {
        signingInState.value = false
      }
    }
  }

  fun logoutTrakt() {
    viewModelScope.launch {
      traktCase.logoutTrakt()
      messageChannel.send(MessageEvent.Info(R.string.textTraktLogoutSuccess))
      refreshSettings()
    }
  }

  fun enableQuickRemove(enable: Boolean) {
    viewModelScope.launch {
      traktCase.enableTraktQuickRemove(enable)
      refreshSettings()
    }
  }

  fun enableQuickSync(enable: Boolean) {
    viewModelScope.launch {
      traktCase.enableTraktQuickSync(enable)
      refreshSettings()
    }
  }

  fun enableQuickRate(enable: Boolean) {
    viewModelScope.launch {
      traktCase.enableTraktQuickRate(enable)
      refreshSettings()
    }
  }

  fun setTraktSyncSchedule(schedule: TraktSyncSchedule) {
    viewModelScope.launch {
      traktCase.setTraktSyncSchedule(schedule)
      refreshSettings()
    }
  }

  val uiState = combine(
    settingsState,
    signingInState,
    signedInTraktState,
    traktNameState,
    scrobSigningInState,
    scrobSyncingState,
    scrobTickState,
  ) { values ->
    SettingsTraktUiState(
      settings = values[0] as Settings?,
      isSigningIn = values[1] as Boolean,
      isSignedInTrakt = values[2] as Boolean,
      traktUsername = values[3] as String,
      isPremium = true,
      isSignedInScrob = scrobConfig.isScrobConfigured,
      isSigningInScrob = values[4] as Boolean,
      isSyncingScrob = values[5] as Boolean,
      scrobServerUrl = scrobConfig.scrobServerUrl,
      scrobDisplayName = scrobConfig.scrobDisplayName,
      scrobCfId = scrobConfig.cfAccessClientId,
      scrobCfSecret = scrobConfig.cfAccessClientSecret,
      scrobLastSyncAt = scrobConfig.lastScrobSyncAt,
      scrobSyncSchedule = scrobConfig.scrobSyncScheduleName,
      omdbApiKey = scrobConfig.omdbApiKey,
      tmdbApiKey = scrobConfig.tmdbApiKey,
      traktClientId = scrobConfig.traktClientId,
      plexServerUrl = scrobConfig.plexServerUrl,
      plexToken = scrobConfig.plexToken,
    )
  }.stateIn(
    scope = viewModelScope,
    started = SharingStarted.WhileSubscribed(SUBSCRIBE_STOP_TIMEOUT),
    initialValue = SettingsTraktUiState(),
  )
}
