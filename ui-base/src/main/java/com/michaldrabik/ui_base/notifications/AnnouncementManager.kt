package com.michaldrabik.ui_base.notifications

import android.content.Context
import androidx.work.WorkManager
import com.michaldrabik.common.extensions.nowUtc
import com.michaldrabik.common.extensions.toMillis
import com.michaldrabik.common.extensions.toZonedDateTime
import com.michaldrabik.data_local.LocalDataSource
import com.michaldrabik.data_remote.scrob.MovieMetadataEnricher
import com.michaldrabik.data_remote.scrob.ScrobConfigProvider
import com.michaldrabik.data_remote.tvmaze.TvMazeAirTimeClient
import com.michaldrabik.repository.OnHoldItemsRepository
import com.michaldrabik.repository.TranslationsRepository
import com.michaldrabik.repository.mappers.Mappers
import com.michaldrabik.repository.settings.SettingsRepository
import com.michaldrabik.ui_base.notifications.schedulers.MovieAnnouncementScheduler
import com.michaldrabik.ui_base.notifications.schedulers.MovieAnnouncementScheduler.Companion.ANNOUNCEMENT_MOVIE_WORK_TAG
import com.michaldrabik.ui_base.notifications.schedulers.MovieReleaseCategory
import com.michaldrabik.ui_base.notifications.schedulers.ShowAnnouncementScheduler
import com.michaldrabik.ui_base.notifications.schedulers.ShowAnnouncementScheduler.Companion.ANNOUNCEMENT_WORK_TAG
import dagger.hilt.android.qualifiers.ApplicationContext
import timber.log.Timber
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AnnouncementManager @Inject constructor(
  @ApplicationContext private val context: Context,
  private val mappers: Mappers,
  private val localSource: LocalDataSource,
  private val settingsRepository: SettingsRepository,
  private val translationsRepository: TranslationsRepository,
  private val onHoldItemsRepository: OnHoldItemsRepository,
  private val showAnnouncementScheduler: ShowAnnouncementScheduler,
  private val movieAnnouncementScheduler: MovieAnnouncementScheduler,
  private val scrobConfig: ScrobConfigProvider,
  private val metadataEnricher: MovieMetadataEnricher,
  private val tvMazeAirTimeClient: TvMazeAirTimeClient,
) {

  companion object {
    private const val MOVIE_MIN_THRESHOLD_DAYS = 30L

    internal data class ScheduledMovieAlert(
      val category: MovieReleaseCategory,
      val releaseDate: LocalDate,
      val delayMillis: Long,
      val dedupKey: String,
    )

    internal fun computeMovieAnnouncementAlerts(
      movieTmdbId: Long,
      movieTraktId: Long,
      movieReleased: LocalDate?,
      enrichedReleaseDate: String,
      enrichedVodDate: String,
      isStreamingFirst: Boolean,
      notifyTheaters: Boolean,
      notifyVod: Boolean,
      notifyHour: Int,
      notifyMinute: Int,
      notifiedSet: Set<String>,
      nowLocal: ZonedDateTime,
      horizonDays: Long = MOVIE_MIN_THRESHOLD_DAYS,
    ): List<ScheduledMovieAlert> {
      val zone = nowLocal.zone
      val today = nowLocal.toLocalDate()
      val horizon = today.plusDays(horizonDays)

      val vodDate = MovieMetadataEnricher.parseLocalDate(enrichedVodDate)
        ?: if (isStreamingFirst) {
          MovieMetadataEnricher.parseLocalDate(enrichedReleaseDate) ?: movieReleased
        } else {
          null
        }
      val theatricalDate = if (!isStreamingFirst) {
        (MovieMetadataEnricher.parseLocalDate(enrichedReleaseDate) ?: movieReleased)
          ?.takeIf { vodDate == null || it != vodDate }
      } else {
        null
      }

      val candidates = buildList {
        if (notifyTheaters && theatricalDate != null) {
          add(theatricalDate to MovieReleaseCategory.THEATERS)
        }
        if (notifyVod && vodDate != null) {
          add(vodDate to MovieReleaseCategory.VOD_STREAMING)
        }
      }

      val alerts = mutableListOf<ScheduledMovieAlert>()
      val tmdbOrTrakt = movieTmdbId.takeIf { it > 0L } ?: movieTraktId
      for ((releaseDate, category) in candidates) {
        if (releaseDate.isBefore(today) || releaseDate.isAfter(horizon)) continue
        val dedupKey = "$tmdbOrTrakt:${category.name}"
        if (notifiedSet.any { it == dedupKey || it.startsWith("$dedupKey:") }) continue

        val targetZdt = releaseDate.atTime(notifyHour, notifyMinute).atZone(zone)
        val delayMs = Duration.between(nowLocal, targetZdt).toMillis()
        if (delayMs < 0L) continue

        alerts.add(
          ScheduledMovieAlert(
            category = category,
            releaseDate = releaseDate,
            delayMillis = delayMs,
            dedupKey = dedupKey,
          ),
        )
      }
      return alerts
    }
  }

  private val logFormatter by lazy { DateTimeFormatter.ofPattern("EEEE, dd MMM yyyy, HH:mm") }

  suspend fun refreshShowsAnnouncements() {
    Timber.d("Refreshing shows announcements")

    val now = nowUtc()
    val nowMillis = now.toMillis()
    val limit = now.plusMonths(3)

    WorkManager
      .getInstance(context)
      .cancelAllWorkByTag(ANNOUNCEMENT_WORK_TAG)
    showAnnouncementScheduler.cancelAllAlarms()

    Timber.d("Current time: ${logFormatter.format(now)} UTC")

    val settings = settingsRepository.load()
    if (!settings.episodesNotificationsEnabled) {
      Timber.d("Episodes announcements are disabled. Exiting...")
      return
    }

    val myShows = localSource.myShows
      .getAll()
      .distinctBy { it.idTrakt }

    val watchlistShows = localSource.watchlistShows
      .getAll()
      .distinctBy { it.idTrakt }

    if (myShows.isEmpty() && watchlistShows.isEmpty()) {
      Timber.d("Nothing to process. Exiting...")
      return
    }

    val language = translationsRepository.getLanguage()
    val delay = settings.episodesNotificationsDelay
    val onHoldIds = onHoldItemsRepository.getAll().map { it.id }

    val lookbackMs = 24L * 3600L * 1000L

    myShows
      .forEach { show ->
        Timber.d("Processing ${show.title} (${show.idTrakt})")

        if (onHoldIds.contains(show.idTrakt)) {
          Timber.d("${show.title} (${show.idTrakt}) is on hold. Skipping...")
          return@forEach
        }

        val fromTime = if (delay.isBefore()) nowMillis else nowMillis - delay.delayMs
        val candidates = localSource.episodes.getAllUnwatched(show.idTrakt, fromTime - lookbackMs, limit.toMillis())
        for (episode in candidates) {
          val storedAirDate = episode.firstAired ?: continue
          val resolvedAirDate = runCatching {
            tvMazeAirTimeClient.resolveEpisodeAirTime(
              tvdbId = show.idTvdb,
              imdbId = show.idImdb,
              title = show.title,
              seasonNumber = episode.seasonNumber,
              episodeNumber = episode.episodeNumber,
            )
          }.getOrNull()

          val airDate = if (resolvedAirDate != null) {
            if (resolvedAirDate.toMillis() != storedAirDate.toMillis()) {
              runCatching {
                localSource.episodes.upsert(listOf(episode.copy(firstAired = resolvedAirDate)))
              }
            }
            resolvedAirDate
          } else {
            storedAirDate
          }

          val triggerAtMs = airDate.toMillis() + delay.delayMs
          if (triggerAtMs >= nowMillis && airDate.toMillis() <= limit.toMillis()) {
            showAnnouncementScheduler.scheduleAnnouncement(
              showDb = show,
              episodeNumber = episode.episodeNumber,
              episodeSeasonNumber = episode.seasonNumber,
              episodeDate = airDate,
              delay = delay,
              language = language,
            )
            break
          } else {
            Timber.d("Episode air time with delay has already passed or is outside horizon.")
          }
        }
      }

    for (show in watchlistShows) {
      Timber.d("Processing Watchlist ${show.title} (${show.idTrakt})")

      val fromTime = if (delay.isBefore()) nowMillis else nowMillis - delay.delayMs
      val storedAirDate = show.firstAired.toZonedDateTime() ?: ZonedDateTime.now().minusYears(1)

      if (storedAirDate.toMillis() <= fromTime - lookbackMs || storedAirDate.toMillis() > limit.toMillis()) {
        continue
      }

      val resolvedPremiere = runCatching {
        tvMazeAirTimeClient.resolveEpisodeAirTime(
          tvdbId = show.idTvdb,
          imdbId = show.idImdb,
          title = show.title,
          seasonNumber = 1,
          episodeNumber = 1,
        )
      }.getOrNull()

      val airDate = resolvedPremiere ?: storedAirDate
      val triggerAtMs = airDate.toMillis() + delay.delayMs
      if (triggerAtMs >= nowMillis) {
        showAnnouncementScheduler.scheduleAnnouncement(
          showDb = show,
          episodeNumber = 1,
          episodeSeasonNumber = 1,
          episodeDate = airDate,
          delay = delay,
          language = language,
        )
      } else {
        Timber.d("Watchlist show premiere time with delay has already passed.")
      }
    }
  }

  suspend fun refreshMoviesAnnouncements() {
    Timber.d("Refreshing movies announcements")

    val now = nowUtc()
    Timber.d("Current time: ${logFormatter.format(now)} UTC")

    WorkManager.getInstance(context).cancelAllWorkByTag(ANNOUNCEMENT_MOVIE_WORK_TAG)

    if (!settingsRepository.isMoviesEnabled) {
      Timber.d("Movies disabled. Skipping...")
      return
    }

    val settings = settingsRepository.load()
    if (!settings.episodesNotificationsEnabled) {
      Timber.d("Notifications are disabled. Skipping movies announcements...")
      return
    }

    val notifyTheaters = scrobConfig.notifyMovieTheaters
    val notifyVod = scrobConfig.notifyMovieVodStreaming
    if (!notifyTheaters && !notifyVod) {
      Timber.d("Both movie release categories disabled. Skipping...")
      return
    }

    val movies = localSource.watchlistMovies
      .getAll()
      .distinctBy { it.idTrakt }
      .map { mappers.movie.fromDatabase(it) }

    if (movies.isEmpty()) {
      Timber.d("Nothing to process. Exiting...")
      return
    }

    val language = translationsRepository.getLanguage()
    val notifyHour = scrobConfig.movieReleaseNotifyHour
    val notifyMinute = scrobConfig.movieReleaseNotifyMinute
    val cacheMap = scrobConfig.getMetadataCacheMap()
    val notifiedSet = scrobConfig.getNotifiedSet("new_releases")
    val zone = ZoneId.systemDefault()
    val nowLocal = ZonedDateTime.now(zone)
    val today = LocalDate.now(zone)
    val horizon = today.plusDays(MOVIE_MIN_THRESHOLD_DAYS)

    for (movie in movies) {
      val enriched = metadataEnricher.getCachedOrFallback(
        cacheMap = cacheMap,
        tmdbId = movie.ids.tmdb.id.takeIf { it > 0L } ?: 0L,
        imdbId = movie.ids.imdb.id,
        title = movie.title,
        year = movie.year,
        releaseDateHint = movie.released?.toString().orEmpty(),
        genresHint = movie.genres,
        plotHint = movie.overview,
      )

      val alerts = computeMovieAnnouncementAlerts(
        movieTmdbId = movie.ids.tmdb.id,
        movieTraktId = movie.traktId,
        movieReleased = movie.released,
        enrichedReleaseDate = enriched.releaseDate,
        enrichedVodDate = enriched.vodDate,
        isStreamingFirst = enriched.isStreamingFirst,
        notifyTheaters = notifyTheaters,
        notifyVod = notifyVod,
        notifyHour = notifyHour,
        notifyMinute = notifyMinute,
        notifiedSet = notifiedSet,
        nowLocal = nowLocal,
      )
      for (alert in alerts) {
        movieAnnouncementScheduler.scheduleAnnouncement(
          context = context,
          movie = movie,
          language = language,
          category = alert.category,
          isNetflix = enriched.isNetflix,
          delayMillis = alert.delayMillis,
          dedupKey = alert.dedupKey,
        )
      }
    }
  }
}
