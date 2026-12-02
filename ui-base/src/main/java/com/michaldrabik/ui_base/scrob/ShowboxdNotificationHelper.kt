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
) {

  companion object {
    const val EXTRA_OPEN_BROWSE = "EXTRA_OPEN_BROWSE"
    const val EXTRA_OPEN_SHOW_PRIORITIZER = "EXTRA_OPEN_SHOW_PRIORITIZER"
    private const val EXTRA_SHOW_ID = "EXTRA_SHOW_ID"
    private const val EXTRA_MOVIE_ID = "EXTRA_MOVIE_ID"
    private const val CHANNEL_ID = "Showboxd Alerts"
    private const val CHANNEL_NAME = "Showboxd Updates"
    private const val BASE_RATE_ID = 9100
    private const val BASE_RELEASE_ID = 9300
    private const val BASE_REWIND_ID = 9500
    private const val UNPRIO_SHOWS_ID = 9700
    private const val DEC31_ID = 9900
  }

  private fun ensureChannel() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val channel = NotificationChannel(
        CHANNEL_ID,
        CHANNEL_NAME,
        NotificationManager.IMPORTANCE_DEFAULT,
      )
      context.notificationManager().createNotificationChannel(channel)
    }
  }

  private fun contentIntent(
    requestCode: Int,
    movieTraktId: Long? = null,
    showTraktId: Long? = null,
    openBrowse: Boolean = false,
    openShowPrioritizer: Boolean = false,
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
      when {
        showTraktId != null && showTraktId != 0L -> putExtra(EXTRA_SHOW_ID, showTraktId.toString())
        movieTraktId != null && movieTraktId != 0L -> putExtra(EXTRA_MOVIE_ID, movieTraktId.toString())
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
  fun notifyFromSyncSummary(summary: ScrobSyncSummary) {
    if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return
    ensureChannel()
    val nm = context.notificationManager()

    summary.unratedNewWatches.take(3).forEachIndexed { idx, prompt ->
      val title = "Rate ${prompt.title}"
      val body = if (prompt.mediaType == "season") {
        "Season finished on Scrob. Tap to rate & heart."
      } else {
        "Watched on Scrob. Tap to rate & heart in Showboxd."
      }
      val notif = baseBuilder(
        title = title,
        body = body,
        requestCode = BASE_RATE_ID + idx,
        movieTraktId = prompt.movie?.traktId,
        showTraktId = prompt.show?.traktId,
      ).build()
      nm.notify(BASE_RATE_ID + idx, notif)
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
      val notif = baseBuilder(title, body, BASE_REWIND_ID + year + idx).build()
      nm.notify(BASE_REWIND_ID + (year % 100) + idx, notif)
    }

    if (summary.shouldNotifyDec31) {
      val year = LocalDate.now().year
      val title = "$year Showboxd Rewind"
      val body = "Year-end recap is ready! Look back at your 5★ + ♥ favorites from $year."
      val notif = baseBuilder(title, body, DEC31_ID).build()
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
    ensureChannel()
    context.notificationManager().notify(id, baseBuilder(title, body, id).build())
  }

  private fun baseBuilder(
    title: String,
    body: String,
    requestCode: Int,
    movieTraktId: Long? = null,
    showTraktId: Long? = null,
    openBrowse: Boolean = false,
    openShowPrioritizer: Boolean = false,
  ): NotificationCompat.Builder =
    NotificationCompat.Builder(context, CHANNEL_ID)
      .setSmallIcon(R.drawable.ic_notification)
      .setColor(ContextCompat.getColor(context, R.color.colorNotificationDark))
      .setContentTitle(title)
      .setContentText(body)
      .setStyle(NotificationCompat.BigTextStyle().bigText(body))
      .setAutoCancel(true)
      .setContentIntent(contentIntent(requestCode, movieTraktId, showTraktId, openBrowse, openShowPrioritizer))
      .setPriority(NotificationCompat.PRIORITY_DEFAULT)
}
