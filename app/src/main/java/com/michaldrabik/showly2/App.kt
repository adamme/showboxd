package com.michaldrabik.showly2

import android.app.Application
import android.app.NotificationChannel
import android.os.Build
import androidx.appcompat.app.AppCompatDelegate
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.resource.bitmap.CenterCrop
import com.bumptech.glide.load.resource.bitmap.RoundedCorners
import com.jakewharton.processphoenix.ProcessPhoenix
import com.michaldrabik.repository.scrob.ScrobSyncRepository
import com.michaldrabik.repository.scrob.ShowboxdSnapshotStore
import com.michaldrabik.repository.settings.SettingsRepository
import com.michaldrabik.ui_base.common.AppScopeProvider
import com.michaldrabik.ui_base.common.WidgetsProvider
import com.michaldrabik.ui_base.common.views.ShowboxdMasterDiaryView
import com.michaldrabik.ui_base.scrob.ShowboxdNotificationHelper
import com.michaldrabik.ui_base.utilities.InstantPosterCache
import com.michaldrabik.ui_base.utilities.extensions.notificationManager
import com.michaldrabik.ui_model.Settings
import com.michaldrabik.ui_progress.progress.cases.ProgressItemsCase
import com.michaldrabik.ui_progress.progress.cases.ProgressSnapshotStore
import com.michaldrabik.ui_progress.progress.recycler.ProgressListItem
import com.michaldrabik.ui_widgets.calendar.CalendarWidgetProvider
import com.michaldrabik.ui_widgets.calendar_movies.CalendarMoviesWidgetProvider
import com.michaldrabik.ui_widgets.progress.ProgressWidgetProvider
import com.michaldrabik.ui_widgets.progress_movies.ProgressMoviesWidgetProvider
import dagger.Lazy
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject
import kotlin.math.roundToInt
import com.michaldrabik.ui_base.R as BaseR
import com.michaldrabik.ui_progress.R as ProgressR
import com.michaldrabik.ui_base.fcm.NotificationChannel as AppNotificationChannel

@HiltAndroidApp
class App :
  Application(),
  AppScopeProvider,
  Configuration.Provider,
  WidgetsProvider {

  override val appScope = MainScope()

  @Inject lateinit var workerFactory: Lazy<HiltWorkerFactory>
  @Inject lateinit var settingsRepository: Lazy<SettingsRepository>
  @Inject lateinit var progressItemsCase: Lazy<ProgressItemsCase>
  @Inject lateinit var scrobSyncRepository: Lazy<ScrobSyncRepository>
  @Inject lateinit var notificationHelper: Lazy<ShowboxdNotificationHelper>

  override val workManagerConfiguration: Configuration
    get() = Configuration
      .Builder()
      .setWorkerFactory(workerFactory.get())
      .build()

  override fun onCreate() {
    fun setupNotificationChannels() {
      if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return

      fun createChannel(channel: AppNotificationChannel) =
        NotificationChannel(
          channel.name,
          channel.displayName,
          channel.importance,
        ).apply {
          description = channel.description
        }

      notificationManager().run {
        createNotificationChannel(createChannel(AppNotificationChannel.GENERAL_INFO))
        createNotificationChannel(createChannel(AppNotificationChannel.SHOWS_INFO))
        createNotificationChannel(createChannel(AppNotificationChannel.EPISODES_ANNOUNCEMENTS))
        createNotificationChannel(createChannel(AppNotificationChannel.MOVIES_ANNOUNCEMENTS))
      }
      notificationHelper.get().ensureChannels()
    }

    // Kick off zero-dependency binary snapshot & poster bitmap decoding before Hilt even runs
    InstantPosterCache.preloadAllAsync(filesDir)
    ProgressSnapshotStore.preloadAsync(filesDir)
    ShowboxdSnapshotStore.preloadAsync(filesDir) { diaryEntries ->
      ShowboxdMasterDiaryView.prewarmDefaultRows(diaryEntries)
    }

    super.onCreate()

    if (ProcessPhoenix.isPhoenixProcess(this)) return

    if (BuildConfig.DEBUG) {
      Timber.plant(Timber.DebugTree())
    }

    val themePref = getSharedPreferences("PREFERENCES_MISC", MODE_PRIVATE).getInt("KEY_THEME", 2)
    AppCompatDelegate.setDefaultNightMode(themePref)

    appScope.launch(Dispatchers.IO) {
      delay(600)
      val pCase = progressItemsCase.get()
      pCase.prewarm(appScope)
      val repo = scrobSyncRepository.get()
      runCatching { repo.prewarmMoviesAndDiary() }
      runCatching {
        val settings = settingsRepository.get()
        if (!settings.isInitialized()) {
          settings.update(Settings.createInitial())
        }
      }
      runCatching { setupNotificationChannels() }
      runCatching { warmMissingInstantPostersOffThread(pCase, repo) }
    }
  }

  private fun warmMissingInstantPostersOffThread(
    pCase: ProgressItemsCase,
    repo: ScrobSyncRepository,
  ) {
    val res = resources
    val density = res.displayMetrics.density
    val progW = res.getDimensionPixelSize(ProgressR.dimen.progressImageWidth)
    val progH = res.getDimensionPixelSize(ProgressR.dimen.progressImageHeight)
    val corner = res.getDimensionPixelSize(BaseR.dimen.mediaTileCorner)
    val diaryW = (34f * density).roundToInt().coerceAtLeast(1)
    val diaryH = (50f * density).roundToInt().coerceAtLeast(1)
    val movieW = (80f * density).roundToInt().coerceAtLeast(1)
    val movieH = (120f * density).roundToInt().coerceAtLeast(1)

    val rm = Glide.with(applicationContext)
    val centerCrop = CenterCrop()
    val rounded = RoundedCorners(corner)

    val progressUrls = pCase.peekCachedItems()
      .orEmpty()
      .asSequence()
      .filterIsInstance<ProgressListItem.Episode>()
      .map { it.image.fullFileUrl }
      .filter { it.isNotBlank() && !InstantPosterCache.has(InstantPosterCache.SLOT_PROGRESS, it) }
      .distinct()
      .take(14)
      .toList()

    for (url in progressUrls) {
      val future = rm.asBitmap()
        .load(url)
        .diskCacheStrategy(DiskCacheStrategy.ALL)
        .override(progW, progH)
        .transform(centerCrop, rounded)
        .submit(progW, progH)
      runCatching {
        InstantPosterCache.captureBitmap(filesDir, InstantPosterCache.SLOT_PROGRESS, url, future.get())
      }
      rm.clear(future)
    }

    val diaryUrls = repo.peekCachedDiaryEntries()
      .orEmpty()
      .asSequence()
      .map { it.posterUrl }
      .filter { it.isNotBlank() && !InstantPosterCache.has(InstantPosterCache.SLOT_DIARY, it) }
      .distinct()
      .take(26)
      .toList()

    for (url in diaryUrls) {
      val future = rm.asBitmap()
        .load(url)
        .diskCacheStrategy(DiskCacheStrategy.ALL)
        .override(diaryW, diaryH)
        .centerCrop()
        .submit(diaryW, diaryH)
      runCatching {
        InstantPosterCache.captureBitmap(filesDir, InstantPosterCache.SLOT_DIARY, url, future.get())
      }
      rm.clear(future)
    }

    val movieUrls = repo.peekCachedWatchlistMovieEntries()
      .orEmpty()
      .asSequence()
      .map { it.enriched.posterUrl }
      .filter { it.isNotBlank() && !InstantPosterCache.has(InstantPosterCache.SLOT_MOVIES, it) }
      .distinct()
      .take(14)
      .toList()

    for (url in movieUrls) {
      val future = rm.asBitmap()
        .load(url)
        .diskCacheStrategy(DiskCacheStrategy.ALL)
        .override(movieW, movieH)
        .centerCrop()
        .submit(movieW, movieH)
      runCatching {
        InstantPosterCache.captureBitmap(filesDir, InstantPosterCache.SLOT_MOVIES, url, future.get())
      }
      rm.clear(future)
    }
  }

  override fun requestShowsWidgetsUpdate() {
    appScope.launch {
      ProgressWidgetProvider.requestUpdate(applicationContext)
      CalendarWidgetProvider.requestUpdate(applicationContext)
    }
  }

  override fun requestMoviesWidgetsUpdate() {
    appScope.launch {
      ProgressMoviesWidgetProvider.requestUpdate(applicationContext)
      CalendarMoviesWidgetProvider.requestUpdate(applicationContext)
    }
  }
}
