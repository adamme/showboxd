package com.michaldrabik.ui_base.scrob

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.PendingIntent.FLAG_IMMUTABLE
import android.app.PendingIntent.FLAG_UPDATE_CURRENT
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.michaldrabik.common.Config
import com.michaldrabik.data_remote.scrob.ScrobConfigProvider
import com.michaldrabik.repository.scrob.PendingRatePrompt
import com.michaldrabik.repository.scrob.RatePromptNotifier
import com.michaldrabik.repository.scrob.ScrobSyncSummary
import com.michaldrabik.ui_base.R
import com.michaldrabik.ui_base.utilities.extensions.notificationManager
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ShowboxdNotificationHelper @Inject constructor(
  @ApplicationContext private val context: Context,
  private val scrobConfig: ScrobConfigProvider,
) : RatePromptNotifier {

  companion object {
    const val EXTRA_OPEN_BROWSE = "EXTRA_OPEN_BROWSE"
    const val EXTRA_OPEN_SHOW_PRIORITIZER = "EXTRA_OPEN_SHOW_PRIORITIZER"
    const val EXTRA_OPEN_REWIND = "EXTRA_OPEN_REWIND"
    const val EXTRA_OPEN_RATE_DIARY = "EXTRA_OPEN_RATE_DIARY"
    const val EXTRA_RATE_MEDIA_TYPE = "EXTRA_RATE_MEDIA_TYPE"
    const val EXTRA_RATE_TARGET_TRAKT_ID = "EXTRA_RATE_TARGET_TRAKT_ID"
    const val EXTRA_RATE_SEASON_NUMBER = "EXTRA_RATE_SEASON_NUMBER"

    private const val EXTRA_SHOW_ID = "EXTRA_SHOW_ID"
    private const val EXTRA_MOVIE_ID = "EXTRA_MOVIE_ID"

    private const val CHANNEL_ID = "Showboxd Alerts"
    private const val CHANNEL_NAME = "Showboxd Updates"
    private const val CHANNEL_RATE_ID = "Showboxd Rate Prompts"
    private const val CHANNEL_RATE_NAME = "Rating Reminders"

    private const val BASE_RELEASE_ID = 9300
    private const val BASE_REWIND_ID = 9500
    private const val UNPRIO_SHOWS_ID = 9700
    private const val DEC31_ID = 9900
    private const val MAX_RATE_PROMPTS_PER_SYNC = 10

    fun rateNotificationId(promptKey: String): Int =
      20_000 + (promptKey.hashCode() and 0x0FFF_FFFF)
  }

  fun ensureChannels() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val nm = context.notificationManager()
      val alertsChannel = NotificationChannel(
        CHANNEL_ID,
        CHANNEL_NAME,
        NotificationManager.IMPORTANCE_DEFAULT,
      )
      val rateChannel = NotificationChannel(
        CHANNEL_RATE_ID,
        CHANNEL_RATE_NAME,
        NotificationManager.IMPORTANCE_HIGH,
      ).apply {
        description = "Prompts to rate movies and TV seasons as soon as you finish watching them"
        enableVibration(true)
      }
      nm.createNotificationChannel(alertsChannel)
      nm.createNotificationChannel(rateChannel)
    }
  }

  private fun contentIntent(
    requestCode: Int,
    movieTraktId: Long? = null,
    showTraktId: Long? = null,
    openBrowse: Boolean = false,
    openShowPrioritizer: Boolean = false,
    openRewind: Boolean = false,
    openRateDiary: Boolean = false,
    rateMediaType: String? = null,
    rateTargetTraktId: Long? = null,
    rateSeasonNumber: Int? = null,
  ): PendingIntent {
    val intent = Intent().apply {
      setClassName(context, Config.HOST_ACTIVITY_NAME)
      flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
      if (openBrowse) {
        putExtra(EXTRA_OPEN_BROWSE, true)
      }
      if (openShowPrioritizer) {
        putExtra(EXTRA_OPEN_SHOW_PRIORITIZER, true)
      }
      if (openRewind) {
        putExtra(EXTRA_OPEN_REWIND, true)
      }
      if (openRateDiary && rateTargetTraktId != null && rateTargetTraktId != 0L && !rateMediaType.isNullOrBlank()) {
        putExtra(EXTRA_OPEN_RATE_DIARY, true)
        putExtra(EXTRA_RATE_MEDIA_TYPE, rateMediaType)
        putExtra(EXTRA_RATE_TARGET_TRAKT_ID, rateTargetTraktId)
        if (rateSeasonNumber != null && rateSeasonNumber > 0) {
          putExtra(EXTRA_RATE_SEASON_NUMBER, rateSeasonNumber)
        }
      } else {
        when {
          showTraktId != null && showTraktId != 0L -> putExtra(EXTRA_SHOW_ID, showTraktId.toString())
          movieTraktId != null && movieTraktId != 0L -> putExtra(EXTRA_MOVIE_ID, movieTraktId.toString())
        }
      }
    }
    return PendingIntent.getActivity(
      context,
      requestCode,
      intent,
      FLAG_IMMUTABLE or FLAG_UPDATE_CURRENT,
    )
  }

  @SuppressLint("MissingPermission")
  override fun notifyRatePrompt(prompt: PendingRatePrompt) {
    if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return
    ensureChannels()
    val nm = context.notificationManager()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val ch = nm.getNotificationChannel(CHANNEL_RATE_ID)
      if (ch != null && ch.importance == NotificationManager.IMPORTANCE_NONE) return
    }

    val resolvedKey = prompt.promptKey.ifBlank {
      if (prompt.mediaType == "season") {
        RatePromptNotifier.seasonPromptKey(
          showTmdbId = prompt.show?.ids?.tmdb?.id ?: 0L,
          showTraktId = prompt.show?.traktId ?: 0L,
          seasonNumber = prompt.season?.number ?: 0,
        )
      } else {
        RatePromptNotifier.moviePromptKey(
          tmdbId = prompt.movie?.ids?.tmdb?.id ?: 0L,
          traktId = prompt.movie?.traktId ?: 0L,
        )
      }
    }
    val notifId = rateNotificationId(resolvedKey)
    val title = "Rate ${prompt.title}"
    val body = if (prompt.mediaType == "season") {
      "Season completed! Tap to rate & heart in Showboxd."
    } else {
      "Movie completed! Tap to rate & heart in Showboxd."
    }
    val targetTraktId = if (prompt.mediaType == "season") {
      prompt.season?.ids?.trakt?.id
    } else {
      prompt.movie?.traktId
    }
    val notif = baseBuilder(
      channelId = CHANNEL_RATE_ID,
      title = title,
      body = body,
      requestCode = notifId,
      movieTraktId = prompt.movie?.traktId,
      showTraktId = prompt.show?.traktId,
      openRateDiary = targetTraktId != null && targetTraktId != 0L,
      rateMediaType = prompt.mediaType,
      rateTargetTraktId = targetTraktId,
      rateSeasonNumber = prompt.season?.number,
      priority = NotificationCompat.PRIORITY_HIGH,
    )
      .setCategory(NotificationCompat.CATEGORY_REMINDER)
      .build()

    nm.notify(notifId, notif)
    scrobConfig.addNotifiedKey("prompt_watch", resolvedKey)
  }

  override fun cancelRatePrompt(promptKey: String) {
    if (promptKey.isBlank()) return
    runCatching {
      context.notificationManager().cancel(rateNotificationId(promptKey))
    }
  }

  @SuppressLint("MissingPermission")
  fun notifyFromSyncSummary(summary: ScrobSyncSummary) {
    if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return
    ensureChannels()
    val nm = context.notificationManager()

    summary.unratedNewWatches.take(MAX_RATE_PROMPTS_PER_SYNC).forEach { prompt ->
      notifyRatePrompt(prompt)
    }

    summary.newlyReleasedMovies.take(3).forEachIndexed { idx, meta ->
      val title = "New Release: ${meta.title}"
      val body = buildString {
        append("${meta.title} is now available for streaming / VOD")
        if (meta.isNetflix) append(" on Netflix")
        append(".")
      }
      val movieTraktId = summary.newlyReleasedMovieTraktIds[meta.tmdbId]
      val reqCode = if (movieTraktId != null && movieTraktId != 0L) {
        movieTraktId.toInt()
      } else {
        BASE_RELEASE_ID + idx
      }
      val notif = baseBuilder(
        channelId = CHANNEL_ID,
        title = title,
        body = body,
        requestCode = reqCode,
        movieTraktId = movieTraktId,
        openBrowse = true,
      ).build()
      nm.notify(BASE_RELEASE_ID + idx, notif)
    }

    summary.newRewindYears.forEachIndexed { idx, year ->
      val title = "$year Rewind Ready"
      val body = "Your 5★ & ♥ picks for $year are ready in The Rewind."
      val notif = baseBuilder(
        channelId = CHANNEL_ID,
        title = title,
        body = body,
        requestCode = BASE_REWIND_ID + year + idx,
        openRewind = true,
      ).build()
      nm.notify(BASE_REWIND_ID + (year % 100) + idx, notif)
    }

    if (summary.shouldNotifyDec31) {
      val year = LocalDate.now().year
      val title = "$year Showboxd Rewind"
      val body = "Year-end recap is ready! Look back at your 5★ + ♥ favorites from $year."
      val notif = baseBuilder(
        channelId = CHANNEL_ID,
        title = title,
        body = body,
        requestCode = DEC31_ID,
        openRewind = true,
      ).build()
      nm.notify(DEC31_ID, notif)
    }

    if (summary.unprioritizedWatchlistShowsCount > 0) {
      val count = summary.unprioritizedWatchlistShowsCount
      val first = summary.firstUnprioritizedShow
      val title = if (count == 1 && first != null) {
        "Set Priority: ${first.title}"
      } else {
        "$count Watchlist Shows Need Priority"
      }
      val body = if (count == 1) {
        "Tap to set High, Medium, or Low watch priority for your watchlist show."
      } else {
        "Tap to set High, Medium, or Low watch priority for $count shows on your watchlist."
      }
      val notif = baseBuilder(
        channelId = CHANNEL_ID,
        title = title,
        body = body,
        requestCode = UNPRIO_SHOWS_ID,
        openShowPrioritizer = true,
      ).build()
      nm.notify(UNPRIO_SHOWS_ID, notif)
    }
  }

  @SuppressLint("MissingPermission")
  fun notifySimple(id: Int, title: String, body: String) {
    if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return
    ensureChannels()
    context.notificationManager().notify(
      id,
      baseBuilder(channelId = CHANNEL_ID, title = title, body = body, requestCode = id).build(),
    )
  }

  private fun baseBuilder(
    channelId: String,
    title: String,
    body: String,
    requestCode: Int,
    movieTraktId: Long? = null,
    showTraktId: Long? = null,
    openBrowse: Boolean = false,
    openShowPrioritizer: Boolean = false,
    openRewind: Boolean = false,
    openRateDiary: Boolean = false,
    rateMediaType: String? = null,
    rateTargetTraktId: Long? = null,
    rateSeasonNumber: Int? = null,
    priority: Int = NotificationCompat.PRIORITY_DEFAULT,
  ): NotificationCompat.Builder =
    NotificationCompat.Builder(context, channelId)
      .setSmallIcon(R.drawable.ic_notification)
      .setColor(ContextCompat.getColor(context, R.color.colorNotificationDark))
      .setContentTitle(title)
      .setContentText(body)
      .setStyle(NotificationCompat.BigTextStyle().bigText(body))
      .setAutoCancel(true)
      .setContentIntent(
        contentIntent(
          requestCode = requestCode,
          movieTraktId = movieTraktId,
          showTraktId = showTraktId,
          openBrowse = openBrowse,
          openShowPrioritizer = openShowPrioritizer,
          openRewind = openRewind,
          openRateDiary = openRateDiary,
          rateMediaType = rateMediaType,
          rateTargetTraktId = rateTargetTraktId,
          rateSeasonNumber = rateSeasonNumber,
        ),
      )
      .setPriority(priority)
}
