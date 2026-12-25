package com.michaldrabik.repository.scrob

import com.michaldrabik.common.extensions.nowUtc
import com.michaldrabik.common.extensions.nowUtcMillis
import com.michaldrabik.data_local.LocalDataSource
import com.michaldrabik.data_local.database.model.ArchiveShow
import com.michaldrabik.data_local.database.model.CustomListItem
import com.michaldrabik.data_local.database.model.Episode as EpisodeDb
import com.michaldrabik.data_local.database.model.Movie as MovieDb
import com.michaldrabik.data_local.database.model.MovieImage
import com.michaldrabik.data_local.database.model.MovieRatings
import com.michaldrabik.data_local.database.model.MyMovie
import com.michaldrabik.data_local.database.model.MyShow
import com.michaldrabik.data_local.database.model.Rating
import com.michaldrabik.data_local.database.model.Show as ShowDb
import com.michaldrabik.data_local.database.model.ShowImage
import com.michaldrabik.data_local.database.model.ShowRatings
import com.michaldrabik.data_local.database.model.WatchlistMovie
import com.michaldrabik.data_local.database.model.WatchlistShow
import com.michaldrabik.data_local.utilities.TransactionsProvider
import com.michaldrabik.data_remote.RemoteDataSource
import com.michaldrabik.data_remote.scrob.MovieMetadataEnricher
import com.michaldrabik.data_remote.scrob.ScrobApiClient
import com.michaldrabik.data_remote.scrob.model.AudienceRatingService
import com.michaldrabik.data_remote.scrob.model.EnrichedMovieMetadata
import com.michaldrabik.data_remote.scrob.model.LifecycleStage
import com.michaldrabik.data_remote.scrob.model.MoviePriority
import com.michaldrabik.data_remote.scrob.model.ScrobEpisodeItem
import com.michaldrabik.data_remote.scrob.model.ScrobHistoryEvent
import com.michaldrabik.data_remote.scrob.model.ScrobList
import com.michaldrabik.data_remote.scrob.model.ScrobMediaItem
import com.michaldrabik.data_remote.scrob.model.ScrobNextUpItem
import com.michaldrabik.data_remote.scrob.model.ScrobSeasonState
import com.michaldrabik.data_remote.scrob.model.SearchCandidate
import com.michaldrabik.repository.mappers.Mappers
import com.michaldrabik.ui_model.CustomList
import com.michaldrabik.ui_model.IdImdb
import com.michaldrabik.ui_model.IdSlug
import com.michaldrabik.ui_model.IdTmdb
import com.michaldrabik.ui_model.IdTrakt
import com.michaldrabik.ui_model.IdTvRage
import com.michaldrabik.ui_model.IdTvdb
import com.michaldrabik.ui_model.Ids
import com.michaldrabik.ui_model.ImageFamily
import com.michaldrabik.ui_model.ImageSource
import com.michaldrabik.ui_model.ImageType
import com.michaldrabik.ui_model.Movie
import com.michaldrabik.ui_model.MovieStatus
import com.michaldrabik.ui_model.Season
import com.michaldrabik.ui_model.Show
import com.michaldrabik.ui_model.ShowStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.Month
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.roundToInt
import com.michaldrabik.data_local.database.model.Season as SeasonDb

data class WatchlistMovieEntry(
  val movie: Movie,
  val priority: MoviePriority,
  val isHearted: Boolean,
  val userRatingStars: Float?,
  val enriched: EnrichedMovieMetadata,
  val isPinnedTop5: Boolean = false,
) {
  val isWatchNow: Boolean
    get() = enriched.stage != LifecycleStage.IN_THEATERS && enriched.stage != LifecycleStage.COMING_SOON

  val rtScoreInt: Int
    get() = enriched.rtAudienceScore.replace("%", "").toIntOrNull() ?: -1
}

enum class DiaryEntryType {
  MOVIE,
  SEASON,
}

enum class DiaryFilter {
  ALL,
  MOVIES,
  SHOWS,
}

data class DiaryEntry(
  val id: String,
  val type: DiaryEntryType,
  val title: String,
  val subtitle: String,
  val year: Int,
  val watchedAt: ZonedDateTime,
  val ratingStars: Float?,
  val isHearted: Boolean,
  val posterUrl: String,
  val movie: Movie? = null,
  val show: Show? = null,
  val seasonNumber: Int? = null,
  val season: Season? = null,
  val seriesAverageStars: Float? = null,
  val audienceScore: String? = null,
) {
  fun hasSameUiContent(other: DiaryEntry): Boolean =
    id == other.id &&
      type == other.type &&
      title == other.title &&
      year == other.year &&
      watchedAt.year == other.watchedAt.year &&
      watchedAt.monthValue == other.watchedAt.monthValue &&
      watchedAt.dayOfMonth == other.watchedAt.dayOfMonth &&
      ratingStars == other.ratingStars &&
      isHearted == other.isHearted &&
      posterUrl == other.posterUrl &&
      seriesAverageStars == other.seriesAverageStars &&
      audienceScore == other.audienceScore
}

data class RewindItem(
  val id: String,
  val isSeries: Boolean,
  val title: String,
  val year: Int,
  val watchDateText: String,
  val posterUrl: String,
  val imdbId: String,
  val movie: Movie? = null,
  val show: Show? = null,
)

data class RewindYearCard(
  val year: Int,
  val totalWatched: Int,
  val items: List<RewindItem>,
)

data class PendingRatePrompt(
  val mediaType: String, // "movie" | "season"
  val title: String,
  val promptKey: String = "",
  val watchedAtMillis: Long = 0L,
  val movie: Movie? = null,
  val show: Show? = null,
  val season: Season? = null,
)

data class UnprioritizedShowEntry(
  val show: Show,
  val posterUrl: String,
  val audienceScore: String? = null,
)

data class ScrobSyncSummary(
  val unratedNewWatches: List<PendingRatePrompt> = emptyList(),
  val newlyReleasedMovies: List<EnrichedMovieMetadata> = emptyList(),
  val newlyReleasedMovieTraktIds: Map<Long, Long> = emptyMap(),
  val newRewindYears: List<Int> = emptyList(),
  val shouldNotifyDec31: Boolean = false,
  val unprioritizedWatchlistShowsCount: Int = 0,
  val firstUnprioritizedShow: Show? = null,
)

data class ShowSeasonRatingSummary(
  val showTraktId: Long,
  val seasonRatings: Map<Int, Float>, // seasonNumber -> 0.5..5.0
  val isSeriesComplete: Boolean,
  val seriesAverageStars: Float?,
) {
  val seasonRatingsSummary: String?
    get() = if (seasonRatings.isEmpty()) {
      null
    } else {
      val parts = seasonRatings.entries
        .sortedBy { it.key }
        .joinToString(" · ") { (s, stars) ->
          val starText = if (stars % 1f == 0f) stars.toInt().toString() else stars.toString()
          "S$s ★$starText"
        }
      val avgPart = seriesAverageStars?.let {
        " · Series ★${String.format(java.util.Locale.US, "%.1f", it)}"
      }.orEmpty()
      "$parts$avgPart"
    }
}

@Singleton
class ScrobSyncRepository @Inject constructor(
  private val remoteSource: RemoteDataSource,
  private val localSource: LocalDataSource,
  private val transactions: TransactionsProvider,
  private val mappers: Mappers,
  private val ratePromptNotifier: RatePromptNotifier,
) {

  companion object {
    private const val NEGATIVE_TMDB_OFFSET = 10_000_000L
    private const val NEGATIVE_MANUAL_OFFSET = 2_000_000_000L
    private const val RECENT_RATE_PROMPT_WINDOW_MS = 14L * 24L * 3600L * 1000L
    private const val SAFETY_NET_PROMPT_WINDOW_MS = 72L * 3600L * 1000L

    fun deterministicMovieId(tmdbId: Long, title: String, year: Int): Long =
      if (tmdbId > 0L) -(tmdbId + NEGATIVE_TMDB_OFFSET) else -(abs("$title|$year".hashCode().toLong()) + NEGATIVE_MANUAL_OFFSET)

    fun deterministicShowId(tmdbId: Long, title: String, year: Int): Long =
      if (tmdbId > 0L) -(tmdbId + NEGATIVE_TMDB_OFFSET) else -(abs("$title|$year".hashCode().toLong()) + NEGATIVE_MANUAL_OFFSET)

    fun deterministicSeasonId(showTmdbId: Long, seasonNumber: Int): Long =
      -((abs(showTmdbId) * 1000L) + seasonNumber + NEGATIVE_TMDB_OFFSET)

    fun deterministicEpisodeId(showTmdbId: Long, seasonNumber: Int, episodeNumber: Int): Long =
      -((abs(showTmdbId) * 100_000L) + (seasonNumber * 1000L) + episodeNumber + NEGATIVE_TMDB_OFFSET)

    internal fun resolveSyncedEpisodeWatchedAt(
      isWatched: Boolean,
      historyWatchedAt: ZonedDateTime?,
      remoteEpisodeWatchedAt: ZonedDateTime?,
      localWatchedAt: ZonedDateTime?,
    ): ZonedDateTime? {
      if (!isWatched) return null
      return historyWatchedAt ?: remoteEpisodeWatchedAt ?: localWatchedAt
    }

    internal fun shouldClearPhantomWatchedAt(
      localWatchedAtMs: Long,
      nowMs: Long,
      quickMode: Boolean,
      historyExhausted: Boolean,
      oldestFetchedHistoryMs: Long?,
      showHasHistoryInWindow: Boolean,
    ): Boolean {
      if ((nowMs - localWatchedAtMs) < 120_000L) return false
      if (oldestFetchedHistoryMs == null) return false
      return if (!quickMode) {
        historyExhausted || localWatchedAtMs >= oldestFetchedHistoryMs
      } else {
        showHasHistoryInWindow && localWatchedAtMs > oldestFetchedHistoryMs
      }
    }

    internal fun isSeasonCompletedAndEnded(
      seasonDb: SeasonDb,
      episodes: List<EpisodeDb>,
      today: LocalDate,
    ): Boolean {
      if (seasonDb.seasonNumber <= 0) return false
      val regularEps = episodes.filter { it.episodeNumber > 0 }
      val plannedCount = maxOf(seasonDb.episodesCount, regularEps.size)
      if (plannedCount <= 0) return false
      if (regularEps.isNotEmpty()) {
        if (regularEps.size < plannedCount) return false
        if (regularEps.count { it.isWatched } < plannedCount) return false
        val anyFutureEpisode = regularEps.any { ep ->
          val airDate = ep.firstAired?.toLocalDate()
          airDate != null && airDate.isAfter(today)
        }
        if (anyFutureEpisode) return false
        val seasonStartLocal = seasonDb.seasonFirstAired?.toLocalDate()
        val isRecentOrUpcomingSeason = seasonStartLocal == null || !seasonStartLocal.isBefore(today.minusDays(365))
        if (isRecentOrUpcomingSeason && regularEps.any { it.firstAired == null }) {
          return false
        }
        return true
      }
      if (!seasonDb.isWatched) return false
      val seasonStartLocal = seasonDb.seasonFirstAired?.toLocalDate() ?: return false
      return !seasonStartLocal.isAfter(today.minusDays(maxOf(7L, (plannedCount - 1) * 7L)))
    }

    internal fun parseIsoToMillisOrNull(iso: String?): Long? {
      val clean = iso?.trim().orEmpty()
      if (clean.isEmpty()) return null
      return runCatching { Instant.parse(clean).toEpochMilli() }
        .recoverCatching { ZonedDateTime.parse(clean).toInstant().toEpochMilli() }
        .recoverCatching { LocalDateTime.parse(clean).atZone(ZoneOffset.UTC).toInstant().toEpochMilli() }
        .recoverCatching {
          LocalDate.parse(clean.take(10)).atTime(12, 0).atZone(ZoneOffset.UTC).toInstant().toEpochMilli()
        }
        .getOrNull()
    }

    internal fun resolveVodNotificationKeyIfDue(
      meta: EnrichedMovieMetadata,
      movie: Movie,
      nowLocal: ZonedDateTime,
      notifyHour: Int,
      notifyMinute: Int,
      notifyVodEnabled: Boolean,
      episodesNotificationsEnabled: Boolean,
      existingNotifiedKeys: Set<String>,
    ): String? {
      if (!notifyVodEnabled || !episodesNotificationsEnabled) return null
      val today = nowLocal.toLocalDate()
      val vodDate = MovieMetadataEnricher.parseLocalDate(meta.vodDate)
        ?: if (meta.isStreamingFirst) {
          MovieMetadataEnricher.parseLocalDate(meta.releaseDate) ?: movie.released
        } else {
          null
        }
      if (vodDate != today) return null
      val targetZdt = today.atTime(notifyHour, notifyMinute).atZone(nowLocal.zone)
      if (nowLocal.isBefore(targetZdt)) return null
      val tmdbOrTrakt = movie.ids.tmdb.id.takeIf { it > 0L } ?: movie.traktId
      val dedupKey = "$tmdbOrTrakt:VOD_STREAMING"
      return dedupKey.takeUnless { existingNotifiedKeys.any { k -> k == it || k.startsWith("$it:") } }
    }

    internal fun mergeMovieWithExisting(
      item: ScrobMediaItem,
      existing: MovieDb?,
      today: LocalDate = LocalDate.now(),
      nowMs: Long = nowUtcMillis(),
    ): Movie {
      val traktId = existing?.idTrakt ?: deterministicMovieId(item.tmdbId, item.title, item.year)
      val effectiveTmdbId = existing?.idTmdb?.takeIf { it != 0L && it != -1L }
        ?: if (item.tmdbId > 0L) item.tmdbId else traktId

      val safeReleaseDate = MovieMetadataEnricher.parseLocalDate(item.releaseDate)?.toString().orEmpty()
      val parsedLocalRelease = safeReleaseDate.takeIf { it.isNotBlank() }?.let { LocalDate.parse(it) }
      val resolvedYear = if (item.year > 0) item.year else (existing?.year ?: -1)
      val resolvedStatus = when {
        parsedLocalRelease != null && parsedLocalRelease.isAfter(today) -> MovieStatus.PLANNED
        parsedLocalRelease == null && (resolvedYear <= 0 || resolvedYear > today.year) -> MovieStatus.PLANNED
        else -> MovieStatus.RELEASED
      }
      val existingReleased = existing?.released
        ?.takeIf { it.isNotBlank() }
        ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
      val existingGenres = existing?.genres
        ?.split(",")
        ?.filter { it.isNotBlank() }
        .orEmpty()
      return Movie(
        ids = Ids(
          trakt = IdTrakt(traktId),
          slug = IdSlug(existing?.idSlug ?: "scrob-${abs(traktId)}"),
          tvdb = IdTvdb(-1),
          imdb = IdImdb(item.imdbId.ifBlank { existing?.idImdb.orEmpty() }),
          tmdb = IdTmdb(effectiveTmdbId),
          tvrage = IdTvRage(-1),
        ),
        title = item.title.ifBlank { existing?.title.orEmpty() },
        year = resolvedYear,
        overview = item.overview.ifBlank { existing?.overview.orEmpty() },
        released = parsedLocalRelease ?: existingReleased,
        runtime = if (item.runtime > 0) item.runtime else (existing?.runtime ?: -1),
        country = existing?.country ?: "us",
        trailer = existing?.trailer.orEmpty(),
        homepage = existing?.homepage.orEmpty(),
        language = existing?.language ?: "en",
        status = resolvedStatus,
        rating = if (item.tmdbRating > 0f) item.tmdbRating else (existing?.rating ?: -1f),
        votes = existing?.votes ?: -1L,
        commentCount = existing?.commentCount ?: -1L,
        genres = if (item.genres.isNotEmpty()) item.genres else existingGenres,
        updatedAt = nowMs,
        createdAt = existing?.createdAt ?: nowMs,
      )
    }

    internal fun mergeShowWithExisting(
      item: ScrobMediaItem,
      existing: ShowDb?,
      nowMs: Long = nowUtcMillis(),
    ): Show {
      val traktId = existing?.idTrakt ?: deterministicShowId(item.tmdbId, item.title, item.year)
      val effectiveTmdbId = existing?.idTmdb?.takeIf { it != 0L && it != -1L }
        ?: if (item.tmdbId > 0L) item.tmdbId else traktId
      val effectiveTvdbId = if (item.tvdbId > 0L) item.tvdbId else (existing?.idTvdb ?: -1L)
      val existingGenres = existing?.genres
        ?.split(",")
        ?.filter { it.isNotBlank() }
        .orEmpty()

      return Show.EMPTY.copy(
        ids = Ids(
          trakt = IdTrakt(traktId),
          slug = IdSlug(existing?.idSlug ?: "scrob-show-${abs(traktId)}"),
          tvdb = IdTvdb(effectiveTvdbId),
          imdb = IdImdb(item.imdbId.ifBlank { existing?.idImdb.orEmpty() }),
          tmdb = IdTmdb(effectiveTmdbId),
          tvrage = IdTvRage(existing?.idTvrage ?: -1),
        ),
        title = item.title.ifBlank { existing?.title.orEmpty() },
        year = if (item.year > 0) item.year else (existing?.year ?: 0),
        overview = item.overview.ifBlank { existing?.overview.orEmpty() },
        firstAired = item.releaseDate.ifBlank { existing?.firstAired.orEmpty() },
        runtime = if (item.runtime > 0) item.runtime else (existing?.runtime ?: 0),
        rating = if (item.tmdbRating > 0f) item.tmdbRating else (existing?.rating ?: 0f),
        genres = if (item.genres.isNotEmpty()) item.genres else existingGenres,
        status = existing?.let { ShowStatus.fromKey(it.status) } ?: ShowStatus.RETURNING,
        createdAt = existing?.createdAt ?: nowMs,
        updatedAt = nowMs,
      )
    }

    internal fun sortWatchlistRowsForHydration(
      rows: List<MovieDb>,
      keysWithCachedPlot: Set<String>,
      prioritiesByTmdb: Map<Long, MoviePriority>,
      todayStr: String,
      keySelector: (MovieDb) -> String,
    ): List<MovieDb> =
      rows.sortedWith(
        compareBy<MovieDb> { row ->
          if (keySelector(row) in keysWithCachedPlot) 1 else 0
        }
          .thenBy { row ->
            if (row.released.isNotBlank() && row.released <= todayStr) 0 else 1
          }
          .thenBy { row ->
            when (prioritiesByTmdb[row.idTmdb]) {
              MoviePriority.HIGH -> 0
              MoviePriority.MEDIUM -> 1
              MoviePriority.LOW -> 2
              else -> 3
            }
          }
          .thenByDescending { it.released },
      )

    internal fun roundStarsToTenScale(stars: Float): Int =
      (stars * 2f).roundToInt().coerceIn(1, 10)

    internal fun isQualifyingRewindMovie(
      rating10: Int?,
      isHearted: Boolean,
    ): Boolean = rating10 == 10 && isHearted

    internal fun isQualifyingRewindSeries(
      isSeriesComplete: Boolean,
      showRating10: Int?,
      seriesAverageStars: Float?,
      isHearted: Boolean,
    ): Boolean =
      isSeriesComplete &&
        isHearted &&
        (showRating10 == 10 || (seriesAverageStars != null && seriesAverageStars >= 4.95f))

    internal fun isSeasonalEntryMatch(
      entry: WatchlistMovieEntry,
      month: Month,
    ): Boolean {
      val plot = entry.enriched.plot.ifBlank { entry.movie.overview }
      return when (month) {
        Month.OCTOBER -> MovieMetadataEnricher.isHalloweenMatch(
          entry.movie.title,
          entry.enriched.genre + " " + entry.movie.genres.joinToString(" "),
          plot,
        )
        Month.DECEMBER -> {
          if (entry.enriched.christmasVetted) {
            entry.enriched.isChristmas
          } else {
            val genres = entry.movie.genres + listOfNotNull(entry.enriched.genre.takeIf { it.isNotBlank() })
            entry.enriched.isChristmas ||
              MovieMetadataEnricher.isChristmasText(entry.movie.title, plot, genres)
          }
        }
        else -> false
      }
    }

    internal fun selectTonightTop5(
      entries: List<WatchlistMovieEntry>,
      savedIds: List<Long>,
      nowMonth: Month,
      random: kotlin.random.Random = kotlin.random.Random.Default,
    ): List<WatchlistMovieEntry> {
      val watchNow = entries.filter { it.isWatchNow }
      if (watchNow.isEmpty()) return emptyList()

      val picked = mutableListOf<WatchlistMovieEntry>()
      if (savedIds.isNotEmpty()) {
        for (savedId in savedIds) {
          if (picked.size >= 5) break
          watchNow.firstOrNull {
            it.movie.ids.tmdb.id == savedId && picked.none { p -> p.movie.traktId == it.movie.traktId }
          }?.let { picked.add(it) }
        }
      }

      if (picked.size < 5) {
        val remainingAll = watchNow.filter { c -> picked.none { it.movie.traktId == c.movie.traktId } }
        val highRemaining = remainingAll.filter { it.priority == MoviePriority.HIGH }.shuffled(random)
        val otherRemaining = remainingAll.filter { it.priority != MoviePriority.HIGH }.shuffled(random)
        for (item in (highRemaining + otherRemaining)) {
          if (picked.size >= 5) break
          picked.add(item)
        }

        if (nowMonth == Month.OCTOBER || nowMonth == Month.DECEMBER) {
          val seasonalInPicked = picked.any { isSeasonalEntryMatch(it, nowMonth) }
          if (!seasonalInPicked) {
            val seasonalHigh = watchNow
              .filter {
                it.priority == MoviePriority.HIGH &&
                  isSeasonalEntryMatch(it, nowMonth) &&
                  picked.none { p -> p.movie.traktId == it.movie.traktId }
              }
              .randomOrNull(random)
            if (seasonalHigh != null) {
              if (picked.size >= 5) {
                picked[picked.lastIndex] = seasonalHigh
              } else {
                picked.add(seasonalHigh)
              }
            }
          }
        }
      }
      return picked
    }
  }

  private val syncMutex = Mutex()
  private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val _syncVersion = MutableStateFlow(0L)
  val syncVersion: StateFlow<Long> = _syncVersion.asStateFlow()

  private val backfillLock = Any()
  private var audienceBackfillJob: Job? = null
  private var audienceBackfillService: AudienceRatingService? = null
  private var christmasBackfillJob: Job? = null
  private var watchlistPlotRepairJob: Job? = null
  private var showOverviewHydrationJob: Job? = null
  private val attemptedAudienceBackfill = ConcurrentHashMap<Long, Long>()
  private val attemptedShowAudienceBackfill = ConcurrentHashMap<Long, Long>()
  private val attemptedWatchlistPlotRepair = ConcurrentHashMap<Long, Long>()
  private val inFlightCandidatePrefetch = ConcurrentHashMap.newKeySet<String>()
  private val cachedEpisodeHistoryByKey = ConcurrentHashMap<Triple<Long, Int, Int>, ZonedDateTime>()

  private val prefsStateLock = Any()
  private val diarySnapshotLock = Any()
  private val watchlistSnapshotLock = Any()

  @Volatile private var _priorityByTmdbId: Map<Long, MoviePriority>? = null
  @Volatile private var _showPriorityByTmdbId: Map<Long, MoviePriority>? = null
  @Volatile private var _favoriteKeys: Set<Pair<Long, String>>? = null

  private val priorityByTmdbId: Map<Long, MoviePriority>
    get() = _priorityByTmdbId ?: synchronized(prefsStateLock) {
      _priorityByTmdbId ?: remoteSource.scrobConfig.getPriorityMap().also { _priorityByTmdbId = it }
    }

  private val showPriorityByTmdbId: Map<Long, MoviePriority>
    get() = _showPriorityByTmdbId ?: synchronized(prefsStateLock) {
      _showPriorityByTmdbId ?: remoteSource.scrobConfig.getShowPriorityMap().also { _showPriorityByTmdbId = it }
    }

  private val favoriteKeys: Set<Pair<Long, String>>
    get() = _favoriteKeys ?: synchronized(prefsStateLock) {
      _favoriteKeys ?: remoteSource.scrobConfig.getFavoriteKeys().also { _favoriteKeys = it }
    }

  @Volatile private var diarySnapshotChecked = false
  @Volatile private var watchlistSnapshotChecked = false
  @Volatile private var diaryCacheDirty = true
  @Volatile private var watchlistCacheDirty = true
  @Volatile private var diaryLoadedAtMs = 0L
  @Volatile private var watchlistLoadedAtMs = 0L
  @Volatile private var cachedMasterDiaryAll: List<DiaryEntry>? = null
  @Volatile private var cachedWatchlistMovieEntries: List<WatchlistMovieEntry>? = null
  @Volatile private var cachedRewinds: List<RewindYearCard>? = null
  private var warmCacheRefreshJob: Job? = null

  private fun setPrioritiesAndPersist(next: Map<Long, MoviePriority>) {
    _priorityByTmdbId = next
    remoteSource.scrobConfig.savePriorityMap(next)
  }

  private fun setShowPrioritiesAndPersist(next: Map<Long, MoviePriority>) {
    _showPriorityByTmdbId = next
    remoteSource.scrobConfig.saveShowPriorityMap(next)
  }

  private fun setFavoritesAndPersist(next: Set<Pair<Long, String>>) {
    _favoriteKeys = next
    remoteSource.scrobConfig.saveFavoriteKeys(next)
  }

  private suspend fun deduplicateLocalMoviesTables() {
    val myDuplicates = localSource.myMovies.getAll().groupBy { it.idTrakt }.filter { it.value.size > 1 }
    if (myDuplicates.isNotEmpty()) {
      transactions.withTransaction {
        myDuplicates.forEach { (traktId, rows) ->
          val bestCreatedAt = rows.maxOfOrNull { it.createdAt }?.takeIf { it > 0L } ?: nowUtcMillis()
          localSource.myMovies.deleteById(traktId)
          localSource.myMovies.insert(listOf(MyMovie.fromTraktId(traktId, bestCreatedAt)))
        }
      }
    }
    val wlDuplicates = localSource.watchlistMovies.getAll().groupBy { it.idTrakt }.filter { it.value.size > 1 }
    if (wlDuplicates.isNotEmpty()) {
      transactions.withTransaction {
        wlDuplicates.forEach { (traktId, rows) ->
          val bestCreatedAt = rows.maxOfOrNull { it.createdAt }?.takeIf { it > 0L } ?: nowUtcMillis()
          localSource.watchlistMovies.deleteById(traktId)
          localSource.watchlistMovies.insert(WatchlistMovie.fromTraktId(traktId, bestCreatedAt))
        }
      }
    }
  }

  internal fun onLocalWatchChanged() {
    bumpVersion()
  }

  internal fun removeLocalMoviePriorityAndPin(tmdbId: Long): Boolean {
    var wasPinned = false
    if (tmdbId > 0L) {
      val currentPrio = priorityByTmdbId
      if (currentPrio.containsKey(tmdbId)) {
        setPrioritiesAndPersist(currentPrio - tmdbId)
      }
      val currentPinned = remoteSource.scrobConfig.getPinnedTop5Ids()
      if (currentPinned.contains(tmdbId)) {
        remoteSource.scrobConfig.setPinnedTop5Ids(currentPinned - tmdbId)
        wasPinned = true
      }
    }
    bumpVersion()
    return wasPinned
  }

  fun dismissMovieRatePrompt(tmdbId: Long, traktId: Long) {
    val key = RatePromptNotifier.moviePromptKey(tmdbId, traktId)
    remoteSource.scrobConfig.addNotifiedKey("prompt_watch", key)
    ratePromptNotifier.cancelRatePrompt(key)
  }

  fun dismissSeasonRatePrompt(showTmdbId: Long, showTraktId: Long, seasonNumber: Int) {
    if (seasonNumber <= 0) return
    val key = RatePromptNotifier.seasonPromptKey(showTmdbId, showTraktId, seasonNumber)
    remoteSource.scrobConfig.addNotifiedKey("prompt_watch", key)
    ratePromptNotifier.cancelRatePrompt(key)
  }

  fun clearSeasonRatePrompt(show: Show, seasonNumber: Int) {
    if (seasonNumber <= 0) return
    val key = RatePromptNotifier.seasonPromptKey(show.ids.tmdb.id, show.traktId, seasonNumber)
    remoteSource.scrobConfig.removeNotifiedKey("prompt_watch", key)
    ratePromptNotifier.cancelRatePrompt(key)
  }

  suspend fun clearMovieRatePromptById(movieTraktId: Long) = withContext(Dispatchers.IO) {
    val tmdbId = localSource.movies.getById(movieTraktId)?.idTmdb ?: 0L
    val key = RatePromptNotifier.moviePromptKey(tmdbId, movieTraktId)
    remoteSource.scrobConfig.removeNotifiedKey("prompt_watch", key)
    ratePromptNotifier.cancelRatePrompt(key)
  }

  suspend fun notifyMovieCompletedByIdIfUnrated(
    movieTraktId: Long,
    watchedAtMillis: Long = nowUtcMillis(),
  ) = withContext(Dispatchers.IO) {
    val movieDb = localSource.movies.getById(movieTraktId) ?: return@withContext
    notifyMovieCompletedIfUnrated(mappers.movie.fromDatabase(movieDb), watchedAtMillis)
  }

  suspend fun notifyMovieCompletedIfUnrated(
    movie: Movie,
    watchedAtMillis: Long = nowUtcMillis(),
  ) = withContext(Dispatchers.IO) {
    val existingRating = localSource.ratings.getAllByType(listOf(movie.traktId), "movie").firstOrNull()
    if (existingRating != null && existingRating.rating > 0) return@withContext
    val promptKey = RatePromptNotifier.moviePromptKey(movie.ids.tmdb.id, movie.traktId)
    remoteSource.scrobConfig.removeNotifiedKey("prompt_watch", promptKey)
    ratePromptNotifier.notifyRatePrompt(
      PendingRatePrompt(
        mediaType = "movie",
        title = movie.title,
        promptKey = promptKey,
        watchedAtMillis = watchedAtMillis,
        movie = movie,
      ),
    )
  }

  suspend fun notifySeasonCompletedIfUnrated(
    show: Show,
    season: Season,
    watchedAtMillis: Long = nowUtcMillis(),
  ) = withContext(Dispatchers.IO) {
    if (season.number <= 0) return@withContext
    val existingRating = localSource.ratings.getAllByType(listOf(season.ids.trakt.id), "season").firstOrNull()
    if (existingRating != null && existingRating.rating > 0) return@withContext
    val promptKey = RatePromptNotifier.seasonPromptKey(show.ids.tmdb.id, show.traktId, season.number)
    remoteSource.scrobConfig.removeNotifiedKey("prompt_watch", promptKey)
    ratePromptNotifier.notifyRatePrompt(
      PendingRatePrompt(
        mediaType = "season",
        title = "${show.title} · Season ${season.number}",
        promptKey = promptKey,
        watchedAtMillis = watchedAtMillis,
        show = show,
        season = season,
      ),
    )
  }

  fun invalidateWatchlistMetadataCache() {
    cachedWatchlistMovieEntries = null
    watchlistCacheDirty = true
    _syncVersion.value = _syncVersion.value + 1L
    scheduleWarmCacheRefresh()
  }

  private fun bumpVersion() {
    diaryCacheDirty = true
    watchlistCacheDirty = true
    cachedRewinds = null
    _syncVersion.value = _syncVersion.value + 1L
    scheduleWarmCacheRefresh()
  }

  private fun scheduleWarmCacheRefresh() {
    warmCacheRefreshJob?.cancel()
    warmCacheRefreshJob = bgScope.launch {
      kotlinx.coroutines.delay(250)
      if (watchlistCacheDirty) {
        runCatching { loadWatchlistMovieEntries(forceRefreshMetadata = false) }
      }
      if (diaryCacheDirty) {
        runCatching { loadMasterDiaryEntries(DiaryFilter.ALL) }
      }
    }
  }

  fun peekCachedDiaryEntries(): List<DiaryEntry>? {
    cachedMasterDiaryAll?.let { return it }
    if (!diarySnapshotChecked) {
      synchronized(diarySnapshotLock) {
        cachedMasterDiaryAll?.let { return it }
        if (!diarySnapshotChecked) {
          diarySnapshotChecked = true
          val restored = ShowboxdSnapshotStore.readDiaryEntries(remoteSource.scrobConfig.cacheDir)
          if (restored != null) {
            cachedMasterDiaryAll = restored
            diaryCacheDirty = false
            diaryLoadedAtMs = System.currentTimeMillis()
            return restored
          }
        }
      }
    }
    return cachedMasterDiaryAll
  }

  fun peekCachedWatchlistMovieEntries(): List<WatchlistMovieEntry>? {
    cachedWatchlistMovieEntries?.let { return it }
    if (!watchlistSnapshotChecked) {
      synchronized(watchlistSnapshotLock) {
        cachedWatchlistMovieEntries?.let { return it }
        if (!watchlistSnapshotChecked) {
          watchlistSnapshotChecked = true
          val restored = ShowboxdSnapshotStore.readWatchlistMovies(remoteSource.scrobConfig.cacheDir)
          if (restored != null) {
            val livePriorities = priorityByTmdbId
            val liveFavs = favoriteKeys
            val livePinned = remoteSource.scrobConfig.getPinnedTop5Ids().toHashSet()
            val reconciled = restored.map { entry ->
              val tmdbKey = entry.movie.ids.tmdb.id
              val resolvedPrio = livePriorities[tmdbKey] ?: MoviePriority.UNPRIORITIZED
              val resolvedHeart = liveFavs.contains(tmdbKey to "movie")
              val resolvedPin = livePinned.contains(tmdbKey)
              if (entry.priority == resolvedPrio && entry.isHearted == resolvedHeart && entry.isPinnedTop5 == resolvedPin) {
                entry
              } else {
                entry.copy(priority = resolvedPrio, isHearted = resolvedHeart, isPinnedTop5 = resolvedPin)
              }
            }
            cachedWatchlistMovieEntries = reconciled
            watchlistCacheDirty = false
            watchlistLoadedAtMs = System.currentTimeMillis()
            return reconciled
          }
        }
      }
    }
    return cachedWatchlistMovieEntries
  }

  fun peekCachedRewinds(): List<RewindYearCard>? = cachedRewinds

  fun isDiaryCacheFresh(maxAgeMs: Long = 60_000L): Boolean =
    cachedMasterDiaryAll != null && !diaryCacheDirty && (System.currentTimeMillis() - diaryLoadedAtMs) in 0..maxAgeMs

  fun isWatchlistMoviesCacheFresh(maxAgeMs: Long = 60_000L): Boolean =
    cachedWatchlistMovieEntries != null && !watchlistCacheDirty && (System.currentTimeMillis() - watchlistLoadedAtMs) in 0..maxAgeMs

  suspend fun prewarmSnapshotsFromDisk() {
    withContext(Dispatchers.IO) {
      val _p = priorityByTmdbId
      val _sp = showPriorityByTmdbId
      val _f = favoriteKeys
      peekCachedDiaryEntries()
      peekCachedWatchlistMovieEntries()
    }
  }

  suspend fun prewarmMoviesAndDiary() {
    withContext(Dispatchers.IO) {
      prewarmSnapshotsFromDisk()
      if (cachedWatchlistMovieEntries == null || watchlistCacheDirty) {
        runCatching { loadWatchlistMovieEntries(forceRefreshMetadata = false) }
      }
      if (cachedMasterDiaryAll == null || diaryCacheDirty) {
        runCatching { loadMasterDiaryEntries(DiaryFilter.ALL) }
      }
      triggerWatchlistMoviesDetailHydrationIfNeeded()
      triggerAudienceScoreBackfill()
    }
  }

  fun isHearted(tmdbId: Long, mediaType: String): Boolean =
    tmdbId > 0L && favoriteKeys.contains(tmdbId to mediaType)

  fun getPriorityForTmdb(tmdbId: Long): MoviePriority =
    priorityByTmdbId[tmdbId] ?: MoviePriority.UNPRIORITIZED

  fun getShowPriorityForTmdb(tmdbId: Long): MoviePriority =
    showPriorityByTmdbId[tmdbId] ?: MoviePriority.UNPRIORITIZED

  // ---- Full Bidirectional Sync with Scrob ----

  private inner class LocalSyncContext(
    allMovies: List<MovieDb>,
    allMovieImages: List<MovieImage>,
    allShows: List<ShowDb>,
    allShowImages: List<ShowImage>,
    movieRatings: List<Rating>,
    showRatings: List<Rating>,
  ) {
    private val lock = Any()
    private val moviesByTmdb = HashMap<Long, MovieDb>(allMovies.size)
    private val moviesByImdb = HashMap<String, MovieDb>(allMovies.size)
    private val movieImagesByKey = HashMap<Pair<Long, String>, MovieImage>(allMovieImages.size)
    private val showsByTmdb = HashMap<Long, ShowDb>(allShows.size)
    private val showsByImdb = HashMap<String, ShowDb>(allShows.size)
    private val showImagesByKey = HashMap<Pair<Long, String>, ShowImage>(allShowImages.size)
    private val movieRatingsByTrakt = HashMap<Long, Rating>(movieRatings.size)
    private val showRatingsByTrakt = HashMap<Long, Rating>(showRatings.size)

    val pendingMovies = LinkedHashMap<Long, MovieDb>()
    val pendingMovieImages = LinkedHashMap<Pair<Long, String>, MovieImage>()
    val pendingShows = LinkedHashMap<Long, ShowDb>()
    val pendingShowImages = LinkedHashMap<Pair<Long, String>, ShowImage>()
    val pendingRatings = LinkedHashMap<Pair<Long, String>, Rating>()

    init {
      for (m in allMovies) {
        if (m.idTmdb > 0L) moviesByTmdb[m.idTmdb] = m
        if (m.idImdb.isNotBlank()) moviesByImdb[m.idImdb] = m
      }
      for (img in allMovieImages) {
        movieImagesByKey[img.idTmdb to img.type] = img
      }
      for (s in allShows) {
        if (s.idTmdb > 0L) showsByTmdb[s.idTmdb] = s
        if (s.idImdb.isNotBlank()) showsByImdb[s.idImdb] = s
      }
      for (img in allShowImages) {
        showImagesByKey[img.idTmdb to img.type] = img
      }
      for (r in movieRatings) movieRatingsByTrakt[r.idTrakt] = r
      for (r in showRatings) showRatingsByTrakt[r.idTrakt] = r
    }

    fun hasMovieRating(traktId: Long): Boolean = synchronized(lock) {
      movieRatingsByTrakt.containsKey(traktId)
    }

    fun resolveAndQueueMovie(item: ScrobMediaItem, today: LocalDate): Movie = synchronized(lock) {
      val existing = (if (item.tmdbId > 0L) moviesByTmdb[item.tmdbId] else null)
        ?: item.imdbId.takeIf { it.isNotBlank() }?.let { moviesByImdb[it] }
      val model = buildMovieModel(item, existing, today)
      val effectiveTmdbId = model.ids.tmdb.id
      val newDb = mappers.movie.toDatabase(model)
      if (existing == null || newDb.copy(updatedAt = existing.updatedAt) != existing) {
        pendingMovies[model.traktId] = newDb
        if (newDb.idTmdb > 0L) moviesByTmdb[newDb.idTmdb] = newDb
        if (newDb.idImdb.isNotBlank()) moviesByImdb[newDb.idImdb] = newDb
      }
      if (item.posterPath.isNotBlank()) {
        val key = effectiveTmdbId to ImageType.POSTER.key
        val existingImg = movieImagesByKey[key]
        if (isImageMissingOrStale(existingImg?.fileUrl)) {
          val img = MovieImage(
            id = existingImg?.id ?: 0L,
            idTmdb = effectiveTmdbId,
            type = ImageType.POSTER.key,
            fileUrl = item.posterPath,
            source = ImageSource.CUSTOM.key,
          )
          movieImagesByKey[key] = img
          pendingMovieImages[key] = img
        }
      }
      if (item.backdropPath.isNotBlank()) {
        val key = effectiveTmdbId to ImageType.FANART.key
        val existingImg = movieImagesByKey[key]
        if (isImageMissingOrStale(existingImg?.fileUrl)) {
          val img = MovieImage(
            id = existingImg?.id ?: 0L,
            idTmdb = effectiveTmdbId,
            type = ImageType.FANART.key,
            fileUrl = item.backdropPath,
            source = ImageSource.CUSTOM.key,
          )
          movieImagesByKey[key] = img
          pendingMovieImages[key] = img
        }
      }
      model
    }

    fun resolveAndQueueShow(item: ScrobMediaItem): Show = synchronized(lock) {
      val existing = (if (item.tmdbId > 0L) showsByTmdb[item.tmdbId] else null)
        ?: item.imdbId.takeIf { it.isNotBlank() }?.let { showsByImdb[it] }
      val model = buildShowModel(item, existing)
      val effectiveTmdbId = model.ids.tmdb.id
      val newDb = mappers.show.toDatabase(model)
      if (existing == null || newDb.copy(updatedAt = existing.updatedAt) != existing) {
        pendingShows[model.traktId] = newDb
        if (newDb.idTmdb > 0L) showsByTmdb[newDb.idTmdb] = newDb
        if (newDb.idImdb.isNotBlank()) showsByImdb[newDb.idImdb] = newDb
      }
      if (item.posterPath.isNotBlank()) {
        val key = effectiveTmdbId to ImageType.POSTER.key
        val existingImg = showImagesByKey[key]
        if (isImageMissingOrStale(existingImg?.fileUrl)) {
          val img = ShowImage(
            id = existingImg?.id ?: 0L,
            idTvdb = model.ids.tvdb.id,
            idTmdb = effectiveTmdbId,
            type = ImageType.POSTER.key,
            family = ImageFamily.SHOW.key,
            fileUrl = item.posterPath,
            thumbnailUrl = item.posterPath,
            source = ImageSource.CUSTOM.key,
          )
          showImagesByKey[key] = img
          pendingShowImages[key] = img
        }
      }
      if (item.backdropPath.isNotBlank()) {
        val key = effectiveTmdbId to ImageType.FANART.key
        val existingImg = showImagesByKey[key]
        if (isImageMissingOrStale(existingImg?.fileUrl)) {
          val img = ShowImage(
            id = existingImg?.id ?: 0L,
            idTvdb = model.ids.tvdb.id,
            idTmdb = effectiveTmdbId,
            type = ImageType.FANART.key,
            family = ImageFamily.SHOW.key,
            fileUrl = item.backdropPath,
            thumbnailUrl = item.backdropPath,
            source = ImageSource.CUSTOM.key,
          )
          showImagesByKey[key] = img
          pendingShowImages[key] = img
        }
      }
      model
    }

    fun queueMovieRatingIfChanged(movie: Movie, stars: Float) = synchronized(lock) {
      val starsInt = roundToHalfStarInt(stars)
      val prev = movieRatingsByTrakt[movie.traktId]
      if (prev == null || prev.rating != starsInt) {
        val row = mappers.userRatings.toDatabaseMovie(movie, starsInt, prev?.ratedAt ?: nowUtc())
        movieRatingsByTrakt[movie.traktId] = row
        pendingRatings[movie.traktId to "movie"] = row
      }
    }

    fun queueShowRatingIfChanged(show: Show, stars: Float) = synchronized(lock) {
      val starsInt = roundToHalfStarInt(stars)
      val prev = showRatingsByTrakt[show.traktId]
      if (prev == null || prev.rating != starsInt) {
        val row = mappers.userRatings.toDatabaseShow(show, starsInt, prev?.ratedAt ?: nowUtc())
        showRatingsByTrakt[show.traktId] = row
        pendingRatings[show.traktId to "show"] = row
      }
    }
  }

  private fun isImageMissingOrStale(fileUrl: String?): Boolean =
    fileUrl.isNullOrBlank() || fileUrl.contains("/media/image/") || fileUrl.startsWith("/")

  private suspend fun createLocalSyncContext(): LocalSyncContext = coroutineScope {
    val moviesDef = async { localSource.movies.getAll() }
    val movieImgsDef = async { localSource.movieImages.getAll() }
    val showsDef = async { localSource.shows.getAll() }
    val showImgsDef = async { localSource.showImages.getAllShowImages() }
    val movieRatingsDef = async { localSource.ratings.getAllByType("movie") }
    val showRatingsDef = async { localSource.ratings.getAllByType("show") }
    LocalSyncContext(
      allMovies = moviesDef.await(),
      allMovieImages = movieImgsDef.await(),
      allShows = showsDef.await(),
      allShowImages = showImgsDef.await(),
      movieRatings = movieRatingsDef.await(),
      showRatings = showRatingsDef.await(),
    )
  }

  private suspend fun flushLocalSyncContext(ctx: LocalSyncContext): Boolean {
    if (ctx.pendingMovies.isEmpty() &&
      ctx.pendingMovieImages.isEmpty() &&
      ctx.pendingShows.isEmpty() &&
      ctx.pendingShowImages.isEmpty() &&
      ctx.pendingRatings.isEmpty()
    ) {
      return false
    }
    val moviesToWrite = ctx.pendingMovies.values.toList().also { ctx.pendingMovies.clear() }
    val movieImgsToWrite = ctx.pendingMovieImages.values.toList().also { ctx.pendingMovieImages.clear() }
    val showsToWrite = ctx.pendingShows.values.toList().also { ctx.pendingShows.clear() }
    val showImgsToWrite = ctx.pendingShowImages.values.toList().also { ctx.pendingShowImages.clear() }
    val ratingsToWrite = ctx.pendingRatings.values.toList().also { ctx.pendingRatings.clear() }

    transactions.withTransaction {
      moviesToWrite.chunked(400).forEach { localSource.movies.upsert(it) }
      movieImgsToWrite.chunked(400).forEach { localSource.movieImages.upsertAll(it) }
      showsToWrite.chunked(400).forEach { localSource.shows.upsert(it) }
      showImgsToWrite.chunked(400).forEach { localSource.showImages.upsertAll(it) }
      ratingsToWrite.forEach { localSource.ratings.replace(it) }
    }
    return true
  }

  private data class LoadedListsDetails(
    val bundle: ScrobApiClient.ShowboxdListsBundle,
    val watchlistDetail: ScrobList?,
    val highDetail: ScrobList?,
    val medDetail: ScrobList?,
    val lowDetail: ScrobList?,
    val favDetail: ScrobList?,
    val pinnedDetail: ScrobList?,
  )

  private suspend fun fetchShowboxdListsWithDetails(
    scrob: ScrobApiClient,
    quickMode: Boolean,
  ): LoadedListsDetails {
    suspend fun loadForBundle(bundle: ScrobApiClient.ShowboxdListsBundle): LoadedListsDetails = coroutineScope {
      val wlDef = async { bundle.watchlist?.let { runCatching { scrob.fetchListDetail(it.id) }.getOrNull() } }
      val hDef = async { runCatching { scrob.fetchListDetail(bundle.high.id) }.getOrNull() }
      val mDef = async { runCatching { scrob.fetchListDetail(bundle.medium.id) }.getOrNull() }
      val lDef = async { runCatching { scrob.fetchListDetail(bundle.low.id) }.getOrNull() }
      val fDef = async { runCatching { scrob.fetchListDetail(bundle.favorites.id) }.getOrNull() }
      val pDef = async { runCatching { scrob.fetchListDetail(bundle.pinned.id) }.getOrNull() }
      LoadedListsDetails(
        bundle = bundle,
        watchlistDetail = wlDef.await(),
        highDetail = hDef.await(),
        medDetail = mDef.await(),
        lowDetail = lDef.await(),
        favDetail = fDef.await(),
        pinnedDetail = pDef.await(),
      )
    }

    val initialBundle = scrob.ensureShowboxdLists(useCachedIfAvailable = quickMode)
    val loaded = loadForBundle(initialBundle)
    if (quickMode && (loaded.highDetail == null || loaded.medDetail == null || loaded.lowDetail == null || loaded.favDetail == null || loaded.pinnedDetail == null || (initialBundle.watchlist != null && loaded.watchlistDetail == null))) {
      val freshBundle = scrob.ensureShowboxdLists(useCachedIfAvailable = false)
      return loadForBundle(freshBundle)
    }
    return loaded
  }

  private suspend fun syncWatchlistAndFavoritesStep(
    scrob: ScrobApiClient,
    lists: LoadedListsDetails,
    ctx: LocalSyncContext,
    localChanged: AtomicBoolean,
  ): List<Movie> {
    val today = LocalDate.now()
    val hasAllPriorityLists = lists.highDetail != null && lists.medDetail != null && lists.lowDetail != null
    val highItems = lists.highDetail?.items.orEmpty()
    val medItems = lists.medDetail?.items.orEmpty()
    val lowItems = lists.lowDetail?.items.orEmpty()

    val favSet = lists.favDetail?.items.orEmpty().mapTo(HashSet()) { it.media.tmdbId to it.media.type }

    val newShowPriorityMap = HashMap<Long, MoviePriority>()
    lowItems.filter { it.media.type == "series" && it.media.tmdbId > 0L }.forEach { newShowPriorityMap[it.media.tmdbId] = MoviePriority.LOW }
    medItems.filter { it.media.type == "series" && it.media.tmdbId > 0L }.forEach { newShowPriorityMap[it.media.tmdbId] = MoviePriority.MEDIUM }
    highItems.filter { it.media.type == "series" && it.media.tmdbId > 0L }.forEach { newShowPriorityMap[it.media.tmdbId] = MoviePriority.HIGH }

    val newPriorityMap = HashMap<Long, MoviePriority>()
    lowItems.filter { it.media.type == "movie" && it.media.tmdbId > 0L }.forEach { newPriorityMap[it.media.tmdbId] = MoviePriority.LOW }
    medItems.filter { it.media.type == "movie" && it.media.tmdbId > 0L }.forEach { newPriorityMap[it.media.tmdbId] = MoviePriority.MEDIUM }
    highItems.filter { it.media.type == "movie" && it.media.tmdbId > 0L }.forEach { newPriorityMap[it.media.tmdbId] = MoviePriority.HIGH }

    val watchlistMovies = ArrayList<Movie>()
    val existingLocalWl = localSource.watchlistMovies.getAll()
    val existingLocalWlIds = existingLocalWl.mapTo(HashSet()) { it.idTrakt }
    val wlToInsert = ArrayList<WatchlistMovie>()
    val wlIdsToDelete = ArrayList<Long>()

    val existingLocalWlShows = localSource.watchlistShows.getAll()
    val existingLocalWlShowIds = existingLocalWlShows.mapTo(HashSet()) { it.idTrakt }
    val existingMyShowIds = localSource.myShows.getAllTraktIds().toHashSet()
    val existingArchiveShowIds = localSource.archiveShows.getAllTraktIds().toHashSet()
    val wlShowsToInsert = ArrayList<WatchlistShow>()
    val wlShowIdsToDelete = ArrayList<Long>()

    val wlItems = lists.watchlistDetail?.items.orEmpty()
    val syncedWatchlistTraktIds = HashSet<Long>(wlItems.size)
    val syncedWatchlistShowTraktIds = HashSet<Long>(wlItems.size)
    val nowMs = nowUtcMillis()

    for (entry in wlItems) {
      val m = entry.media
      if (m.type == "series") {
        val show = ctx.resolveAndQueueShow(m)
        syncedWatchlistShowTraktIds.add(show.traktId)
        if (!existingMyShowIds.contains(show.traktId) &&
          !existingArchiveShowIds.contains(show.traktId) &&
          !existingLocalWlShowIds.contains(show.traktId)
        ) {
          wlShowsToInsert.add(WatchlistShow.fromTraktId(show.traktId, nowMs))
        }
        val rating10 = m.userRating10
        if (rating10 != null && rating10 > 0f) {
          ctx.queueShowRatingIfChanged(show, scrob.scrob10ToStars(rating10))
        }
        continue
      }
      if (m.type != "movie") continue
      val movie = ctx.resolveAndQueueMovie(m, today)
      syncedWatchlistTraktIds.add(movie.traktId)
      watchlistMovies.add(movie)

      if (m.tmdbId > 0L && !newPriorityMap.containsKey(m.tmdbId)) {
        newPriorityMap[m.tmdbId] = MoviePriority.UNPRIORITIZED
      }

      if (!existingLocalWlIds.contains(movie.traktId)) {
        wlToInsert.add(WatchlistMovie.fromTraktId(movie.traktId, nowMs))
      }
      val rating10 = m.userRating10
      if (rating10 != null && rating10 > 0f) {
        ctx.queueMovieRatingIfChanged(movie, scrob.scrob10ToStars(rating10))
      }
    }

    if (hasAllPriorityLists) {
      if (newPriorityMap != priorityByTmdbId || newShowPriorityMap != showPriorityByTmdbId) {
        localChanged.set(true)
      }
      setPrioritiesAndPersist(newPriorityMap)
      setShowPrioritiesAndPersist(newShowPriorityMap)
    }
    if (lists.favDetail != null) {
      if (favSet != favoriteKeys) {
        localChanged.set(true)
      }
      setFavoritesAndPersist(favSet)
    }

    if (lists.pinnedDetail != null) {
      val remotePinned = lists.pinnedDetail.items
        .filter { it.media.type == "movie" && it.media.tmdbId > 0L }
        .map { it.media.tmdbId }
        .distinct()
      val localPinned = remoteSource.scrobConfig.getPinnedTop5Ids()
      if (remotePinned.isEmpty() && !remoteSource.scrobConfig.hasSyncedPinnedList && localPinned.isNotEmpty()) {
        for (pinId in localPinned) {
          runCatching { scrob.setPinned(pinId, true, mediaType = "movie") }
        }
      } else if (remotePinned != localPinned) {
        remoteSource.scrobConfig.setPinnedTop5Ids(remotePinned)
        localChanged.set(true)
      }

      val remotePinnedShows = lists.pinnedDetail.items
        .filter { it.media.type == "series" && it.media.tmdbId > 0L }
        .map { it.media.tmdbId }
        .distinct()
      val localPinnedShows = remoteSource.scrobConfig.getPinnedShowIds()
      if (remotePinnedShows.isEmpty() && !remoteSource.scrobConfig.hasSyncedPinnedList && localPinnedShows.isNotEmpty()) {
        for (pinId in localPinnedShows) {
          runCatching { scrob.setPinned(pinId, true, mediaType = "series") }
        }
      } else if (remotePinnedShows != localPinnedShows) {
        remoteSource.scrobConfig.setPinnedShowIds(remotePinnedShows)
        localChanged.set(true)
      }
      remoteSource.scrobConfig.hasSyncedPinnedList = true
    }

    if (lists.watchlistDetail != null) {
      for (lm in existingLocalWl) {
        if (lm.idTmdb > 0L && !syncedWatchlistTraktIds.contains(lm.idTrakt)) {
          wlIdsToDelete.add(lm.idTrakt)
        }
      }
      for (ls in existingLocalWlShows) {
        if (ls.idTmdb > 0L && !syncedWatchlistShowTraktIds.contains(ls.idTrakt)) {
          wlShowIdsToDelete.add(ls.idTrakt)
        }
      }
      remoteSource.scrobConfig.hasSyncedWatchlistShows = true
    }

    lists.favDetail?.items.orEmpty().forEach { entry ->
      val rating10 = entry.media.userRating10
      if (entry.media.type == "movie") {
        val mv = ctx.resolveAndQueueMovie(entry.media, today)
        if (rating10 != null && rating10 > 0f) {
          ctx.queueMovieRatingIfChanged(mv, scrob.scrob10ToStars(rating10))
        }
      } else {
        val sh = ctx.resolveAndQueueShow(entry.media)
        if (rating10 != null && rating10 > 0f) {
          ctx.queueShowRatingIfChanged(sh, scrob.scrob10ToStars(rating10))
        }
      }
    }

    if (flushLocalSyncContext(ctx)) {
      localChanged.set(true)
    }
    if (wlToInsert.isNotEmpty() || wlIdsToDelete.isNotEmpty() || wlShowsToInsert.isNotEmpty() || wlShowIdsToDelete.isNotEmpty()) {
      transactions.withTransaction {
        wlToInsert.forEach { localSource.watchlistMovies.insert(it) }
        wlIdsToDelete.forEach { localSource.watchlistMovies.deleteById(it) }
        wlShowsToInsert.forEach { localSource.watchlistShows.insert(it) }
        wlShowIdsToDelete.forEach { localSource.watchlistShows.deleteById(it) }
      }
      localChanged.set(true)
    }
    return watchlistMovies
  }

  private suspend fun syncDroppedShowsStep(
    scrob: ScrobApiClient,
    ctx: LocalSyncContext,
    localChanged: AtomicBoolean,
  ): Set<Long> {
    val dropped = runCatching { scrob.fetchDroppedShows() }.getOrNull() ?: return emptySet()
    val droppedTmdbIds = dropped.mapTo(HashSet()) { it.tmdbId }

    val localArchived = localSource.archiveShows.getAll()
    for (archived in localArchived) {
      if (archived.idTmdb > 0L && !droppedTmdbIds.contains(archived.idTmdb)) {
        localSource.archiveShows.deleteById(archived.idTrakt)
        localChanged.set(true)
      }
    }
    if (dropped.isEmpty()) return droppedTmdbIds

    val newlyDroppedShows = ArrayList<Show>()
    for (dm in dropped) {
      newlyDroppedShows.add(ctx.resolveAndQueueShow(dm))
    }
    if (flushLocalSyncContext(ctx)) {
      localChanged.set(true)
    }
    for (show in newlyDroppedShows) {
      if (localSource.archiveShows.getById(show.traktId) == null) {
        transactions.withTransaction {
          localSource.archiveShows.insert(ArchiveShow.fromTraktId(show.traktId, nowUtcMillis()))
          localSource.myShows.deleteById(show.traktId)
          localSource.watchlistShows.deleteById(show.traktId)
        }
        localChanged.set(true)
      }
    }
    return droppedTmdbIds
  }

  private suspend fun syncProgressShowsStep(
    scrob: ScrobApiClient,
    quickMode: Boolean,
    droppedTmdbIds: Set<Long>,
    ctx: LocalSyncContext,
    unratedPrompts: MutableList<PendingRatePrompt>,
    localChanged: AtomicBoolean,
  ) {
    val (nextUpItems, progressShows, episodeHistoryFetch) = coroutineScope {
      val nextUpDef = async { runCatching { scrob.fetchNextUpShows(limit = 100) }.getOrDefault(emptyList()) }
      val progressDef = async { runCatching { scrob.fetchProgressShows() }.getOrDefault(emptyList()) }
      val epHistDef = async {
        if (quickMode) {
          val pageResult = runCatching { scrob.fetchHistory(page = 1, pageSize = 50, type = "episode") }
          val pageItems = pageResult.getOrNull().orEmpty()
          pageItems to (pageResult.isSuccess && pageItems.size < 50)
        } else {
          var exhausted = false
          var fetchFailed = false
          val items = buildList {
            for (p in 1..30) {
              val pageResult = runCatching { scrob.fetchHistory(page = p, pageSize = 100, type = "episode") }
              if (pageResult.isFailure) {
                fetchFailed = true
                break
              }
              val pageItems = pageResult.getOrNull().orEmpty()
              if (pageItems.isEmpty()) {
                exhausted = true
                break
              }
              addAll(pageItems)
              if (pageItems.size < 100) {
                exhausted = true
                break
              }
            }
          }
          items to (exhausted && !fetchFailed)
        }
      }
      Triple(nextUpDef.await(), progressDef.await(), epHistDef.await())
    }
    val (episodeHistoryEvents, historyExhausted) = episodeHistoryFetch

    val episodeHistoryByKey = HashMap<Triple<Long, Int, Int>, ZonedDateTime>()
    val seasonHistoryByKey = HashMap<Pair<Long, Int>, ZonedDateTime>()
    var oldestFetchedHistoryMs: Long? = null
    for (ev in episodeHistoryEvents) {
      val zdt = parseIsoToZonedDateTime(ev.watchedAt) ?: continue
      val evMs = zdt.toInstant().toEpochMilli()
      val curOldest = oldestFetchedHistoryMs
      if (curOldest == null || evMs < curOldest) {
        oldestFetchedHistoryMs = evMs
      }
      val showTmdb = ev.showTmdbId ?: ev.media.tmdbId
      val sNum = ev.seasonNumber ?: continue
      val eNum = ev.episodeNumber
      if (showTmdb > 0L) {
        if (eNum != null) {
          val epKey = Triple(showTmdb, sNum, eNum)
          val prev = episodeHistoryByKey[epKey]
          if (prev == null || zdt.isAfter(prev)) episodeHistoryByKey[epKey] = zdt
        }
        val sKey = showTmdb to sNum
        val prevS = seasonHistoryByKey[sKey]
        if (prevS == null || zdt.isAfter(prevS)) seasonHistoryByKey[sKey] = zdt
      }
    }
    if (episodeHistoryByKey.isNotEmpty()) {
      for ((k, v) in episodeHistoryByKey) {
        val prev = cachedEpisodeHistoryByKey[k]
        if (prev == null || v.isAfter(prev)) {
          cachedEpisodeHistoryByKey[k] = v
        }
      }
    }

    val nextUpByTmdb = nextUpItems.associateBy { it.showTmdbId }
    val progressByTmdb = progressShows.associateBy { it.tmdbId }
    val showItemsToSync = buildList {
      addAll(progressShows.filter { !droppedTmdbIds.contains(it.tmdbId) })
      nextUpItems.forEach { nu ->
        if (!droppedTmdbIds.contains(nu.showTmdbId) && !progressByTmdb.containsKey(nu.showTmdbId)) {
          add(
            ScrobMediaItem(
              tmdbId = nu.showTmdbId,
              type = "series",
              title = nu.showTitle,
              year = nu.showYear,
              posterPath = nu.showPosterPath,
              episodesWatched = nu.episodesWatched,
              episodesTotal = nu.episodesTotal,
            ),
          )
        }
      }
    }
    if (showItemsToSync.isEmpty()) return

    val resolvedShows = showItemsToSync.map { pm -> pm to ctx.resolveAndQueueShow(pm) }
    if (flushLocalSyncContext(ctx)) {
      localChanged.set(true)
    }

    val targetShowIds = resolvedShows.map { it.second.traktId }
    val existingMyShows = localSource.myShows.getAll()
    val existingMyShowWatchedAtByTrakt = existingMyShows.associateTo(HashMap()) { it.idTrakt to it.updatedAt }
    val episodesByShowId = localSource.episodes.getAllByShowsIdsChunk(targetShowIds).groupBy { it.idShowTrakt }
    val seasonsByShowId = localSource.seasons.getAllByShowsIdsChunk(targetShowIds).groupBy { it.idShowTrakt }
    val episodeHistoryMaxByShowTmdb = HashMap<Long, Long>()
    for ((tripleKey, zdt) in episodeHistoryByKey) {
      val ms = zdt.toInstant().toEpochMilli()
      val prev = episodeHistoryMaxByShowTmdb[tripleKey.first] ?: 0L
      if (ms > prev) episodeHistoryMaxByShowTmdb[tripleKey.first] = ms
    }

    val myShowsToInsert = ArrayList<MyShow>()
    val watchlistShowsToDelete = ArrayList<Long>()
    val myShowsWatchedUpdates = HashMap<Long, Long>()
    val episodesToHeal = ArrayList<EpisodeDb>()
    val showsNeedingDetail = ArrayList<Triple<ScrobMediaItem, Show, Boolean>>()
    val nowMs = nowUtcMillis()

    for ((pm, show) in resolvedShows) {
      val localEps = episodesByShowId[show.traktId].orEmpty()
      val localMaxEpMs = localEps.asSequence()
        .filter { it.isWatched }
        .mapNotNull { it.lastWatchedAt?.toInstant()?.toEpochMilli() }
        .maxOrNull() ?: 0L
      val latestHistMs = maxOf(
        episodeHistoryMaxByShowTmdb[pm.tmdbId] ?: 0L,
        seasonHistoryByKey.entries
          .filter { it.key.first == pm.tmdbId }
          .maxOfOrNull { it.value.toInstant().toEpochMilli() } ?: 0L,
      )
      val pmWatchedMs = parseIsoToMillisOrNull(pm.lastWatchedAt) ?: 0L
      val bestWatchedTs = maxOf(latestHistMs, pmWatchedMs, localMaxEpMs)

      if (!existingMyShowWatchedAtByTrakt.containsKey(show.traktId)) {
        if (localSource.archiveShows.getById(show.traktId) == null) {
          val initialWatchedTs = if (bestWatchedTs > 0L) bestWatchedTs else nowMs
          myShowsToInsert.add(MyShow.fromTraktId(show.traktId, nowMs, initialWatchedTs, initialWatchedTs))
          watchlistShowsToDelete.add(show.traktId)
          existingMyShowWatchedAtByTrakt[show.traktId] = initialWatchedTs
        }
      } else {
        val currentWatchedAt = existingMyShowWatchedAtByTrakt[show.traktId] ?: 0L
        if (bestWatchedTs > currentWatchedAt) {
          myShowsWatchedUpdates[show.traktId] = bestWatchedTs
          existingMyShowWatchedAtByTrakt[show.traktId] = bestWatchedTs
        }
      }
      pm.userRating10?.takeIf { it > 0f }?.let { r10 ->
        ctx.queueShowRatingIfChanged(show, scrob.scrob10ToStars(r10))
      }

      if (pm.tmdbId > 0L && localEps.isNotEmpty()) {
        val showHasHistoryInWindow = episodeHistoryMaxByShowTmdb.containsKey(pm.tmdbId)
        for (ep in localEps) {
          val histZdt = episodeHistoryByKey[Triple(pm.tmdbId, ep.seasonNumber, ep.episodeNumber)]
          if (histZdt != null) {
            if (ep.lastWatchedAt?.toInstant()?.toEpochMilli() != histZdt.toInstant().toEpochMilli() || !ep.isWatched) {
              episodesToHeal.add(ep.copy(isWatched = true, lastWatchedAt = histZdt))
            }
            continue
          }
          if (!ep.isWatched || ep.seasonNumber <= 0) continue
          val watchedMs = ep.lastWatchedAt?.toInstant()?.toEpochMilli() ?: continue
          if (shouldClearPhantomWatchedAt(
              localWatchedAtMs = watchedMs,
              nowMs = nowMs,
              quickMode = quickMode,
              historyExhausted = historyExhausted,
              oldestFetchedHistoryMs = oldestFetchedHistoryMs,
              showHasHistoryInWindow = showHasHistoryInWindow,
            )
          ) {
            episodesToHeal.add(ep.copy(lastWatchedAt = null))
          }
        }
      }

      val nextUp = nextUpByTmdb[pm.tmdbId]
      val effectiveNextUp = nextUp?.takeIf { !it.watched }
      val localEpCount = localEps.size
      val localWatchedCount = localEps.count { it.isWatched }
      val localNextUnwatched = if (effectiveNextUp != null) {
        localEps.firstOrNull { it.seasonNumber == effectiveNextUp.seasonNumber && it.episodeNumber == effectiveNextUp.episodeNumber && !it.isWatched }
      } else {
        null
      }
      val hasStaleNextUp = effectiveNextUp != null && localNextUnwatched == null
      val hasBareRomanTitle = !attemptedTitleEnrichShowIds.contains(show.traktId) &&
        localEps.any { ep ->
          ep.seasonNumber in 1..4 &&
            (MovieMetadataEnricher.extractBareRomanNumeral(ep.title) != null || ep.title.equals("The Trilogy", ignoreCase = true))
        }
      val needsDetailSync = localEpCount == 0 ||
        hasStaleNextUp ||
        hasBareRomanTitle ||
        (pm.episodesWatched > 0 && localWatchedCount != pm.episodesWatched) ||
        (!quickMode && localWatchedCount == 0 && pm.watchPct > 0f)

      if (needsDetailSync && pm.tmdbId > 0L) {
        if (hasBareRomanTitle) attemptedTitleEnrichShowIds.add(show.traktId)
        showsNeedingDetail.add(Triple(pm, show, hasBareRomanTitle))
      }
    }

    if (myShowsToInsert.isNotEmpty() || watchlistShowsToDelete.isNotEmpty() || myShowsWatchedUpdates.isNotEmpty()) {
      transactions.withTransaction {
        if (myShowsToInsert.isNotEmpty()) {
          localSource.myShows.insert(myShowsToInsert)
        }
        watchlistShowsToDelete.forEach { localSource.watchlistShows.deleteById(it) }
        myShowsWatchedUpdates.forEach { (traktId, watchedAtMs) ->
          localSource.myShows.updateWatchedAt(traktId, watchedAtMs)
        }
      }
      localChanged.set(true)
    }
    if (episodesToHeal.isNotEmpty()) {
      localSource.episodes.upsertChunked(episodesToHeal)
      val healedShowIds = episodesToHeal.map { it.idShowTrakt }.distinct()
      val healedSeasons = localSource.seasons.getAllByShowsIdsChunk(healedShowIds)
      val healedEpsBySeason = localSource.episodes.getAllByShowsIdsChunk(healedShowIds).groupBy { it.idSeason }
      val today = LocalDate.now()
      val seasonsToMarkWatched = healedSeasons.mapNotNull { sDb ->
        if (!sDb.isWatched && isSeasonCompletedAndEnded(sDb, healedEpsBySeason[sDb.idTrakt].orEmpty(), today)) {
          sDb.copy(isWatched = true)
        } else {
          null
        }
      }
      if (seasonsToMarkWatched.isNotEmpty()) {
        localSource.seasons.upsert(seasonsToMarkWatched)
      }
      localChanged.set(true)
    }
    if (flushLocalSyncContext(ctx)) {
      localChanged.set(true)
    }

    if (showsNeedingDetail.isNotEmpty()) {
      localChanged.set(true)
      val showSem = Semaphore(6)
      coroutineScope {
        showsNeedingDetail.map { (pm, show, needsFullTitleRepair) ->
          async {
            showSem.withPermit {
              runCatching {
                val nextUp = nextUpByTmdb[pm.tmdbId]
                val effectiveNextUp = nextUp?.takeIf { !it.watched }
                if (needsFullTitleRepair) {
                  val repairPrompts = ArrayList<PendingRatePrompt>()
                  syncShowFullEpisodesFromScrob(show, repairPrompts, episodeHistoryByKey)
                  if (repairPrompts.isNotEmpty()) {
                    synchronized(unratedPrompts) { unratedPrompts.addAll(repairPrompts) }
                  }
                  return@runCatching
                }
                val detail = runCatching { scrob.fetchShowDetail(pm.tmdbId) }.getOrNull()
                if (detail != null) {
                  val richShow = ensureLocalShow(detail.media)
                  detail.media.userRating10?.takeIf { it > 0f }?.let { r10 ->
                    saveLocalShowRating(richShow, scrob.scrob10ToStars(r10))
                  }
                  val primarySeasonNum = effectiveNextUp?.seasonNumber
                    ?: detail.seasons.filter { it.seasonNumber > 0 }
                      .firstOrNull { !it.watched && it.watchPct > 0f }?.seasonNumber
                    ?: nextUp?.seasonNumber
                    ?: detail.seasons.filter { it.seasonNumber > 0 && (it.watched || it.watchPct > 0f) }
                      .maxByOrNull { it.seasonNumber }?.seasonNumber
                    ?: detail.seasons.filter { it.seasonNumber > 0 }.maxByOrNull { it.seasonNumber }?.seasonNumber
                  val localShowSeasons = seasonsByShowId[richShow.traktId].orEmpty()
                  val localShowEps = episodesByShowId[richShow.traktId].orEmpty()
                  val seasonsToFetch = LinkedHashSet<Int>().apply {
                    if (primarySeasonNum != null && primarySeasonNum > 0) add(primarySeasonNum)
                    for ((tmdbId, sNum) in seasonHistoryByKey.keys) {
                      if (tmdbId == pm.tmdbId && sNum > 0) add(sNum)
                    }
                    for (ss in detail.seasons) {
                      if (ss.seasonNumber <= 0) continue
                      val localS = localShowSeasons.firstOrNull { it.seasonNumber == ss.seasonNumber }
                      val localSEps = localShowEps.filter { it.seasonNumber == ss.seasonNumber }
                      val localSWatchedCount = localSEps.count { it.isWatched }
                      if (ss.watched) {
                        if (localS == null || !localS.isWatched || localSEps.size < ss.episodeCount) {
                          add(ss.seasonNumber)
                        }
                      } else if (
                        ss.episodesWatched > 0 ||
                        ss.watchPct > 0f ||
                        localSWatchedCount != ss.episodesWatched
                      ) {
                        add(ss.seasonNumber)
                      }
                    }
                  }
                  val rawFetchedBySeason = buildMap<Int, List<ScrobEpisodeItem>> {
                    for (sNum in seasonsToFetch) {
                      val eps = runCatching { scrob.fetchSeasonEpisodes(pm.tmdbId, sNum) }.getOrDefault(emptyList())
                      if (eps.isNotEmpty()) put(sNum, eps)
                    }
                  }
                  val fetchedBySeason = if (rawFetchedBySeason.isNotEmpty()) {
                    remoteSource.enricher.enrichShowEpisodeTitlesIfNeeded(
                      imdbId = richShow.ids.imdb.id,
                      tvdbId = richShow.ids.tvdb.id,
                      seasonsEpisodes = rawFetchedBySeason,
                    )
                  } else {
                    rawFetchedBySeason
                  }
                  val localPrompts = ArrayList<PendingRatePrompt>()
                  syncShowSeasonsFromScrob(
                    show = richShow,
                    scrobSeasons = detail.seasons,
                    unratedPrompts = localPrompts,
                    fetchedBySeason = fetchedBySeason,
                    nextUp = effectiveNextUp,
                    progressItem = pm,
                    episodeHistoryByKey = episodeHistoryByKey,
                    seasonHistoryByKey = seasonHistoryByKey,
                  )
                  if (localPrompts.isNotEmpty()) {
                    synchronized(unratedPrompts) { unratedPrompts.addAll(localPrompts) }
                  }
                } else if (effectiveNextUp != null) {
                  syncFallbackNextUpEpisode(show, effectiveNextUp, pm)
                }
              }.onFailure { err ->
                Timber.w(err, "Failed detail sync for show tmdb=%d", pm.tmdbId)
              }
            }
          }
        }.awaitAll()
      }

      // Reconcile shows_my_shows.last_watched_at for shows whose episodes were just synced
      val detailShowIds = showsNeedingDetail.map { it.second.traktId }
      val refreshedEpsByShow = localSource.episodes.getAllByShowsIdsChunk(detailShowIds).groupBy { it.idShowTrakt }
      transactions.withTransaction {
        for ((_, show, _) in showsNeedingDetail) {
          val maxEpMs = refreshedEpsByShow[show.traktId].orEmpty()
            .asSequence()
            .filter { it.isWatched }
            .mapNotNull { it.lastWatchedAt?.toInstant()?.toEpochMilli() }
            .maxOrNull() ?: 0L
          val prevMs = existingMyShowWatchedAtByTrakt[show.traktId] ?: 0L
          if (maxEpMs > prevMs) {
            localSource.myShows.updateWatchedAt(show.traktId, maxEpMs)
            existingMyShowWatchedAtByTrakt[show.traktId] = maxEpMs
          }
        }
      }
    }

    // Also heal any remaining myShows rows stuck at last_watched_at == 0 that have watched episodes locally
    val zeroWatchedIds = existingMyShowWatchedAtByTrakt.filterValues { it <= 0L }.keys.toList()
    if (zeroWatchedIds.isNotEmpty()) {
      val zeroEpsByShow = localSource.episodes.getAllByShowsIds(zeroWatchedIds).groupBy { it.idShowTrakt }
      val zeroFixes = zeroWatchedIds.mapNotNull { id ->
        val maxMs = zeroEpsByShow[id].orEmpty()
          .asSequence()
          .filter { it.isWatched }
          .mapNotNull { it.lastWatchedAt?.toInstant()?.toEpochMilli() }
          .maxOrNull()
        if (maxMs != null && maxMs > 0L) id to maxMs else null
      }
      if (zeroFixes.isNotEmpty()) {
        transactions.withTransaction {
          zeroFixes.forEach { (id, ms) -> localSource.myShows.updateWatchedAt(id, ms) }
        }
        localChanged.set(true)
      }
    }
  }

  private suspend fun syncWatchedMoviesStep(
    scrob: ScrobApiClient,
    quickMode: Boolean,
    watchlistMovies: List<Movie>,
    ctx: LocalSyncContext,
    unratedPrompts: MutableList<PendingRatePrompt>,
    localChanged: AtomicBoolean,
  ) {
    val today = LocalDate.now()
    val existingMyMovies = localSource.myMovies.getAll()
    val existingMyMoviesByTrakt = existingMyMovies.associateBy { it.idTrakt }
    val fetchFullWatched = !quickMode || existingMyMoviesByTrakt.isEmpty()
    val historyPageSize = if (quickMode) 50 else 100

    val (watchedMovies, movieHistory) = coroutineScope {
      val wmDef = async {
        if (fetchFullWatched) runCatching { scrob.fetchWatchedMovies(maxPages = 20) }.getOrDefault(emptyList())
        else emptyList()
      }
      val mhDef = async { runCatching { scrob.fetchHistory(page = 1, pageSize = historyPageSize, type = "movie") }.getOrDefault(emptyList()) }
      wmDef.await() to mhDef.await()
    }

    val historyWatchedAtByTmdb = HashMap<Long, Long>()
    for (ev in movieHistory) {
      val media = ev.media
      if (media.type != "movie") continue
      val watchedMs = parseIsoToMillisOrNull(ev.watchedAt) ?: continue
      if (media.tmdbId > 0L) {
        val prev = historyWatchedAtByTmdb[media.tmdbId]
        if (prev == null || watchedMs > prev) historyWatchedAtByTmdb[media.tmdbId] = watchedMs
      }
    }

    val movieHistoryIds = movieHistory.mapTo(HashSet()) { it.media.tmdbId }
    val seenMovieTmdbIds = HashSet<Long>()
    val allWatchedMovieMedia = buildList {
      watchedMovies.forEach { m ->
        if (m.tmdbId <= 0L || seenMovieTmdbIds.add(m.tmdbId)) add(m)
      }
      movieHistory.forEach { ev ->
        val m = ev.media
        if (m.type == "movie" && (m.tmdbId <= 0L || seenMovieTmdbIds.add(m.tmdbId))) add(m)
      }
    }

    val myMoviesToUpsert = ArrayList<MyMovie>()
    val nowMs = nowUtcMillis()

    for (media in allWatchedMovieMedia) {
      val movie = ctx.resolveAndQueueMovie(media, today)
      val watchedMs = historyWatchedAtByTmdb[media.tmdbId]
        ?: parseIsoToMillisOrNull(media.lastWatchedAt)
        ?: movie.createdAt.takeIf { it > 0L }
        ?: nowMs
      val existingRow = existingMyMoviesByTrakt[movie.traktId]
      val wasWatched = existingRow != null
      val hasRemoteDate = historyWatchedAtByTmdb.containsKey(media.tmdbId) || parseIsoToMillisOrNull(media.lastWatchedAt) != null
      val dateChanged = existingRow != null && hasRemoteDate && abs(existingRow.createdAt - watchedMs) > 60_000L
      if (!wasWatched || dateChanged) {
        myMoviesToUpsert.add(MyMovie.fromTraktId(movie.traktId, watchedMs))
      }
      val promptKey = RatePromptNotifier.moviePromptKey(movie.ids.tmdb.id, movie.traktId)
      val mediaRating10 = media.userRating10
      val mediaStars = mediaRating10?.let { scrob.scrob10ToStars(it) } ?: 0f
      if (mediaStars > 0f) {
        ctx.queueMovieRatingIfChanged(movie, mediaStars)
        dismissMovieRatePrompt(movie.ids.tmdb.id, movie.traktId)
      } else if (!ctx.hasMovieRating(movie.traktId)) {
        val isRecentWatch = hasRemoteDate && watchedMs >= nowMs - RECENT_RATE_PROMPT_WINDOW_MS
        if ((!wasWatched && movieHistoryIds.contains(media.tmdbId)) || isRecentWatch) {
          if (watchedMs < nowMs - RECENT_RATE_PROMPT_WINDOW_MS) {
            remoteSource.scrobConfig.addNotifiedKey("prompt_watch", promptKey)
          } else if (!remoteSource.scrobConfig.hasNotifiedKey("prompt_watch", promptKey)) {
            unratedPrompts.add(
              PendingRatePrompt(
                mediaType = "movie",
                title = movie.title,
                promptKey = promptKey,
                watchedAtMillis = watchedMs,
                movie = movie,
              ),
            )
          }
        } else if (!wasWatched) {
          remoteSource.scrobConfig.addNotifiedKey("prompt_watch", promptKey)
        }
      }
    }

    if (flushLocalSyncContext(ctx)) {
      localChanged.set(true)
    }
    if (myMoviesToUpsert.isNotEmpty()) {
      transactions.withTransaction {
        myMoviesToUpsert.forEach { row ->
          localSource.myMovies.deleteById(row.idTrakt)
          localSource.watchlistMovies.deleteById(row.idTrakt)
        }
        localSource.myMovies.insert(myMoviesToUpsert)
      }
      localChanged.set(true)
    }

    if (fetchFullWatched && watchedMovies.isNotEmpty()) {
      val watchlistTmdbIds = watchlistMovies.map { it.ids.tmdb.id }.filter { it > 0L }.toHashSet()
      val idsToPrune = existingMyMovies
        .filter { it.idTmdb > 0L && !seenMovieTmdbIds.contains(it.idTmdb) && watchlistTmdbIds.contains(it.idTmdb) }
        .map { it.idTrakt }
      if (idsToPrune.isNotEmpty()) {
        transactions.withTransaction {
          idsToPrune.forEach { localSource.myMovies.deleteById(it) }
        }
        localChanged.set(true)
      }
    }
  }

  private fun cleanPrematureNewReleaseKeys(watchlistMovies: List<Movie>) {
    val existingNotifiedNew = remoteSource.scrobConfig.getNotifiedSet("new_releases")
    if (existingNotifiedNew.isEmpty()) return
    val existingCache = remoteSource.scrobConfig.getMetadataCacheMap()
    for (movie in watchlistMovies) {
      val releaseKey = "${movie.ids.tmdb.id}:${movie.title}"
      if (existingNotifiedNew.contains(releaseKey)) {
        val preview = remoteSource.enricher.getCachedOrFallback(
          cacheMap = existingCache,
          tmdbId = movie.ids.tmdb.id,
          imdbId = movie.ids.imdb.id,
          title = movie.title,
          year = movie.year,
          releaseDateHint = movie.released?.toString().orEmpty(),
        )
        if (preview.stage == LifecycleStage.COMING_SOON || preview.stage == LifecycleStage.IN_THEATERS) {
          remoteSource.scrobConfig.removeNotifiedKey("new_releases", releaseKey)
        }
      }
    }
  }

  private suspend fun enrichWatchlistStep(
    watchlistMovies: List<Movie>,
    newReleaseAlerts: MutableList<EnrichedMovieMetadata>,
    newReleaseMovieTraktIds: MutableMap<Long, Long>,
  ) {
    val zone = ZoneId.systemDefault()
    val nowLocal = ZonedDateTime.now(zone)
    val today = nowLocal.toLocalDate()
    val notifyVodEnabled = remoteSource.scrobConfig.notifyMovieVodStreaming
    val episodesNotificationsEnabled = localSource.settings.getAll()?.episodesNotificationsEnabled != false
    val notifyHour = remoteSource.scrobConfig.movieReleaseNotifyHour
    val notifyMinute = remoteSource.scrobConfig.movieReleaseNotifyMinute
    val existingNotifiedNew = remoteSource.scrobConfig.getNotifiedSet("new_releases")
    val existingCache = remoteSource.scrobConfig.getMetadataCacheMap()
    val nowMs = System.currentTimeMillis()
    fun prioSortOrder(p: MoviePriority?): Int = when (p) {
      MoviePriority.HIGH -> 0
      MoviePriority.MEDIUM -> 1
      MoviePriority.LOW -> 2
      else -> 3
    }
    val activeService = remoteSource.scrobConfig.audienceRatingService
    val scoreField = when (activeService) {
      AudienceRatingService.ROTTEN_TOMATOES -> "rtAudienceScore"
      AudienceRatingService.IMDB -> "imdbScore"
      AudienceRatingService.TMDB -> "tmdbScore"
      AudienceRatingService.METASCORE -> "metascore"
    }
    val toEnrich = watchlistMovies
      .filter { movie ->
        val key = remoteSource.enricher.cacheKeyFor(movie.ids.tmdb.id, movie.ids.imdb.id, movie.title, movie.year)
        val cached = existingCache[key]
        cached == null || !remoteSource.enricher.isCacheFresh(cached, nowMs)
      }
      .sortedWith(
        compareBy<Movie> { movie ->
          val key = remoteSource.enricher.cacheKeyFor(movie.ids.tmdb.id, movie.ids.imdb.id, movie.title, movie.year)
          val cached = existingCache[key]
          val missingScore = cached == null || cached.optString(scoreField).isBlank()
          val isUpcoming = movie.year <= 0 || movie.year >= today.year
          if (missingScore || isUpcoming) 0 else 1
        }
          .thenBy { prioSortOrder(priorityByTmdbId[it.ids.tmdb.id]) }
          .thenByDescending { it.year },
      )
      .take(60)

    val enrichSem = Semaphore(6)
    for ((chunkIdx, chunk) in toEnrich.chunked(15).withIndex()) {
      val chunkUpdates = mutableMapOf<String, org.json.JSONObject>()
      coroutineScope {
        chunk.map { movie ->
          async {
            enrichSem.withPermit {
              val meta = runCatching {
                remoteSource.enricher.enrichMovie(
                  tmdbId = movie.ids.tmdb.id,
                  imdbId = movie.ids.imdb.id,
                  title = movie.title,
                  year = movie.year,
                  releaseDateHint = movie.released?.toString().orEmpty(),
                  genresHint = movie.genres,
                  plotHint = movie.overview,
                  persistImmediately = false,
                )
              }.getOrNull() ?: return@withPermit

              val key = remoteSource.enricher.cacheKeyFor(meta.tmdbId, meta.imdbId, meta.title, meta.year)
              val encoded = remoteSource.enricher.encodeCached(meta)
              synchronized(chunkUpdates) { chunkUpdates[key] = encoded }
              if (movie.overview.isBlank() && meta.plot.isNotBlank()) {
                localSource.movies.getById(movie.traktId)?.let { dbRow ->
                  if (dbRow.overview.isBlank()) {
                    localSource.movies.upsert(listOf(dbRow.copy(overview = meta.plot, updatedAt = nowUtcMillis())))
                  }
                }
              }
              val dedupKey = resolveVodNotificationKeyIfDue(
                meta = meta,
                movie = movie,
                nowLocal = nowLocal,
                notifyHour = notifyHour,
                notifyMinute = notifyMinute,
                notifyVodEnabled = notifyVodEnabled,
                episodesNotificationsEnabled = episodesNotificationsEnabled,
                existingNotifiedKeys = existingNotifiedNew,
              )
              if (dedupKey != null) {
                remoteSource.scrobConfig.addNotifiedKey("new_releases", dedupKey)
                synchronized(newReleaseAlerts) {
                  newReleaseAlerts.add(meta)
                  newReleaseMovieTraktIds[meta.tmdbId] = movie.traktId
                }
              }
            }
          }
        }.awaitAll()
      }
      if (chunkUpdates.isNotEmpty()) {
        remoteSource.scrobConfig.saveMetadataCacheEntries(chunkUpdates)
        if (chunkIdx == 0) {
          remoteSource.scrobConfig.lastScrobSyncAt = nowUtcMillis()
          bumpVersion()
        }
      }
    }
    triggerChristmasBackfill()
  }

  private suspend fun checkRewindNotificationsStep(
    quickMode: Boolean,
    localChanged: Boolean,
  ): Pair<List<Int>, Boolean> {
    val today = LocalDate.now()
    val isDec31Pending = today.month == Month.DECEMBER &&
      today.dayOfMonth == 31 &&
      remoteSource.scrobConfig.lastNotifiedDec31Year != today.year
    if (quickMode && !localChanged && !isDec31Pending) {
      return emptyList<Int>() to false
    }

    val rewinds = computeRewinds()
    val newRewindYears = mutableListOf<Int>()
    for (rw in rewinds) {
      if (rw.items.isNotEmpty() && remoteSource.scrobConfig.addNotifiedKey("rewind_years", rw.year.toString())) {
        newRewindYears.add(rw.year)
      }
    }
    var notifyDec31 = false
    if (isDec31Pending) {
      val thisYearRw = rewinds.firstOrNull { it.year == today.year }
      if (thisYearRw != null && thisYearRw.items.isNotEmpty()) {
        remoteSource.scrobConfig.lastNotifiedDec31Year = today.year
        notifyDec31 = true
      }
    }
    return newRewindYears to notifyDec31
  }

  suspend fun syncAll(
    enrichWatchlist: Boolean = true,
    quickMode: Boolean = false,
  ): ScrobSyncSummary = withContext(Dispatchers.IO) {
    syncMutex.withLock {
      if (!remoteSource.scrobConfig.isScrobConfigured) {
        return@withContext ScrobSyncSummary()
      }

      val scrob = remoteSource.scrob
      val unratedPrompts = mutableListOf<PendingRatePrompt>()
      val newReleaseAlerts = mutableListOf<EnrichedMovieMetadata>()
      val newReleaseMovieTraktIds = mutableMapOf<Long, Long>()
      val localChanged = AtomicBoolean(false)

      if (!quickMode) {
        deduplicateLocalMoviesTables()
      }

      val ctx = createLocalSyncContext()
      val lists = fetchShowboxdListsWithDetails(scrob, quickMode)
      val watchlistMovies = syncWatchlistAndFavoritesStep(scrob, lists, ctx, localChanged)
      cleanPrematureNewReleaseKeys(watchlistMovies)

      if (!quickMode) {
        val systemListIds = setOfNotNull(
          lists.bundle.watchlist?.id,
          lists.bundle.favorites.id,
          lists.bundle.high.id,
          lists.bundle.medium.id,
          lists.bundle.low.id,
          lists.bundle.pinned.id,
        )
        val customScrobLists = lists.bundle.allLists.filter { !systemListIds.contains(it.id) }
        syncCustomListsFromScrob(customScrobLists)
      }

      val droppedTmdbIds = syncDroppedShowsStep(scrob, ctx, localChanged)
      syncProgressShowsStep(scrob, quickMode, droppedTmdbIds, ctx, unratedPrompts, localChanged)
      syncWatchedMoviesStep(scrob, quickMode, watchlistMovies, ctx, unratedPrompts, localChanged)
      collectUnnotifiedRecentCompletionsStep(unratedPrompts)
      val dedupedPrompts = unratedPrompts
        .distinctBy { prompt ->
          prompt.promptKey.ifBlank { "${prompt.mediaType}:${prompt.title}" }
        }
        .sortedByDescending { it.watchedAtMillis }

      remoteSource.scrobConfig.lastScrobSyncAt = nowUtcMillis()
      if (localChanged.get() || !quickMode) {
        bumpVersion()
      }

      if (enrichWatchlist) {
        enrichWatchlistStep(watchlistMovies, newReleaseAlerts, newReleaseMovieTraktIds)
      }
      triggerAudienceScoreBackfill()
      triggerWatchlistShowsDetailHydrationIfNeeded()

      val (newRewindYears, notifyDec31) = checkRewindNotificationsStep(quickMode, localChanged.get())
      val (unprioShowsCount, firstUnprioShow) = checkUnprioritizedWatchlistShowsStep()

      remoteSource.scrobConfig.lastScrobSyncAt = nowUtcMillis()
      if (localChanged.get() || !quickMode) {
        bumpVersion()
      }

      ScrobSyncSummary(
        unratedNewWatches = dedupedPrompts,
        newlyReleasedMovies = newReleaseAlerts,
        newlyReleasedMovieTraktIds = newReleaseMovieTraktIds,
        newRewindYears = newRewindYears,
        shouldNotifyDec31 = notifyDec31,
        unprioritizedWatchlistShowsCount = unprioShowsCount,
        firstUnprioritizedShow = firstUnprioShow,
      )
    }
  }

  private suspend fun collectUnnotifiedRecentCompletionsStep(
    unratedPrompts: MutableList<PendingRatePrompt>,
  ) {
    val nowMs = nowUtcMillis()
    val cutoffMs = nowMs - SAFETY_NET_PROMPT_WINDOW_MS
    val today = LocalDate.now()
    val migrateUnnotified = !remoteSource.scrobConfig.hasMigratedRatePromptV2
    if (migrateUnnotified) {
      remoteSource.scrobConfig.hasMigratedRatePromptV2 = true
    }

    val movieRatings = localSource.ratings.getAllByType("movie").associateBy { it.idTrakt }
    val recentMyMovies = localSource.myMovies.getAll()
      .filter { it.createdAt >= cutoffMs || it.updatedAt >= cutoffMs }
      .groupBy { it.idTrakt }
      .values
      .mapNotNull { rows -> rows.maxByOrNull { maxOf(it.createdAt, it.updatedAt) } }

    for (myMovie in recentMyMovies) {
      val rating = movieRatings[myMovie.idTrakt]
      if (rating != null && rating.rating > 0) continue
      val movieModel = mappers.movie.fromDatabase(myMovie)
      val watchedMs = maxOf(myMovie.createdAt, myMovie.updatedAt)
      val promptKey = RatePromptNotifier.moviePromptKey(movieModel.ids.tmdb.id, movieModel.traktId)
      if (migrateUnnotified) {
        remoteSource.scrobConfig.removeNotifiedKey("prompt_watch", promptKey)
      }
      if (!remoteSource.scrobConfig.hasNotifiedKey("prompt_watch", promptKey)) {
        unratedPrompts.add(
          PendingRatePrompt(
            mediaType = "movie",
            title = movieModel.title,
            promptKey = promptKey,
            watchedAtMillis = watchedMs,
            movie = movieModel,
          ),
        )
      }
    }

    val seasonRatings = localSource.ratings.getAllByType("season").associateBy { it.idTrakt }
    val watchedSeasons = localSource.seasons.getAllWatched().filter { it.seasonNumber > 0 }
    if (watchedSeasons.isEmpty()) return

    val showIds = watchedSeasons.map { it.idShowTrakt }.distinct()
    val showsById = localSource.shows.getAll(showIds).associate { it.idTrakt to mappers.show.fromDatabase(it) }
    val epsBySeasonId = localSource.episodes.getAllByShowsIdsChunk(showIds).groupBy { it.idSeason }

    for (seasonDb in watchedSeasons) {
      val rating = seasonRatings[seasonDb.idTrakt]
      if (rating != null && rating.rating > 0) continue
      val showModel = showsById[seasonDb.idShowTrakt] ?: continue
      val eps = epsBySeasonId[seasonDb.idTrakt].orEmpty()
      if (!isSeasonCompletedAndEnded(seasonDb, eps, today)) continue
      val watchedMs = eps.asSequence()
        .filter { it.isWatched }
        .mapNotNull { it.lastWatchedAt?.toInstant()?.toEpochMilli() }
        .maxOrNull() ?: 0L
      if (watchedMs < cutoffMs) continue
      val promptKey = RatePromptNotifier.seasonPromptKey(showModel.ids.tmdb.id, showModel.traktId, seasonDb.seasonNumber)
      if (migrateUnnotified) {
        remoteSource.scrobConfig.removeNotifiedKey("prompt_watch", promptKey)
      }
      if (!remoteSource.scrobConfig.hasNotifiedKey("prompt_watch", promptKey)) {
        val seasonModel = mappers.season.fromDatabase(seasonDb)
        unratedPrompts.add(
          PendingRatePrompt(
            mediaType = "season",
            title = "${showModel.title} · Season ${seasonDb.seasonNumber}",
            promptKey = promptKey,
            watchedAtMillis = watchedMs,
            show = showModel,
            season = seasonModel,
          ),
        )
      }
    }
  }

  private suspend fun checkUnprioritizedWatchlistShowsStep(): Pair<Int, Show?> {
    val unprioritized = loadUnprioritizedWatchlistShows()
    if (unprioritized.isEmpty()) {
      remoteSource.scrobConfig.setNotifiedSet("unprio_shows", emptySet())
      return 0 to null
    }
    val activeKeys = unprioritized
      .map { entry ->
        val tmdb = entry.show.ids.tmdb.id
        if (tmdb > 0L) tmdb.toString() else "trakt:${entry.show.traktId}"
      }
      .toSet()
    val prevNotified = remoteSource.scrobConfig.getNotifiedSet("unprio_shows")
    val hasNew = activeKeys.any { it !in prevNotified }
    remoteSource.scrobConfig.setNotifiedSet("unprio_shows", activeKeys)
    return if (hasNew) {
      unprioritized.size to unprioritized.first().show
    } else {
      0 to null
    }
  }

  private fun scrobConfigAddPrompt(key: String): Boolean =
    remoteSource.scrobConfig.addNotifiedKey("prompt_watch", key)

  private val attemptedTitleEnrichShowIds: MutableSet<Long> =
    java.util.concurrent.ConcurrentHashMap.newKeySet()

  suspend fun syncShowFullEpisodesFromScrob(
    show: Show,
    unratedPrompts: MutableList<PendingRatePrompt>? = null,
    episodeHistoryByKey: Map<Triple<Long, Int, Int>, ZonedDateTime> = emptyMap(),
  ): List<Season> = withContext(Dispatchers.IO) {
    if (!remoteSource.scrobConfig.isScrobConfigured || show.ids.tmdb.id <= 0L) {
      return@withContext emptyList()
    }
    val scrob = remoteSource.scrob
    val detail = runCatching { scrob.fetchShowDetail(show.ids.tmdb.id) }.getOrNull() ?: return@withContext emptyList()
    val updatedShow = ensureLocalShow(detail.media)
    detail.media.userRating10?.takeIf { it > 0f }?.let { r10 ->
      saveLocalShowRating(updatedShow, scrob.scrob10ToStars(r10))
    }

    val sem = Semaphore(5)
    val rawFetchedBySeason = coroutineScope {
      detail.seasons.map { ss ->
        async {
          sem.withPermit {
            ss.seasonNumber to runCatching {
              scrob.fetchSeasonEpisodes(show.ids.tmdb.id, ss.seasonNumber)
            }.getOrDefault(emptyList())
          }
        }
      }.awaitAll().toMap()
    }
    val fetchedBySeason = remoteSource.enricher.enrichShowEpisodeTitlesIfNeeded(
      imdbId = updatedShow.ids.imdb.id,
      tvdbId = updatedShow.ids.tvdb.id,
      seasonsEpisodes = rawFetchedBySeason,
    )

    val mergedEpisodeHistory = if (episodeHistoryByKey.isNotEmpty()) {
      episodeHistoryByKey
    } else {
      cachedEpisodeHistoryByKey
    }
    syncShowSeasonsWithAllFetchedEpisodes(
      show = updatedShow,
      scrobSeasons = detail.seasons,
      fetchedBySeason = fetchedBySeason,
      unratedPrompts = unratedPrompts,
      episodeHistoryByKey = mergedEpisodeHistory,
    )
    saveEpisodeStills(
      showTmdbId = updatedShow.ids.tmdb.id,
      showTvdbId = updatedShow.ids.tvdb.id,
      episodes = fetchedBySeason.values.flatten(),
    )

    val localEpisodes = localSource.episodes.getAllByShowId(updatedShow.traktId)
    val maxWatchedMs = localEpisodes.asSequence()
      .filter { it.isWatched }
      .mapNotNull { it.lastWatchedAt?.toInstant()?.toEpochMilli() }
      .maxOrNull()
    if (maxWatchedMs != null && maxWatchedMs > 0L && localSource.myShows.checkExists(updatedShow.traktId)) {
      localSource.myShows.updateWatchedAt(updatedShow.traktId, maxWatchedMs)
    }
    localSource.seasons.getAllByShowId(updatedShow.traktId).map { sDb ->
      val sEps = localEpisodes.filter { it.idSeason == sDb.idTrakt }
      mappers.season.fromDatabase(sDb, sEps)
    }
  }

  private suspend fun saveEpisodeStills(
    showTmdbId: Long,
    showTvdbId: Long,
    episodes: List<ScrobEpisodeItem>,
  ) {
    if (showTmdbId <= 0L || episodes.isEmpty()) return
    val images = episodes.mapNotNull { ep ->
      val url = ep.stillPath.trim()
      if (url.isEmpty() || ep.seasonNumber < 0 || ep.episodeNumber <= 0) return@mapNotNull null
      val epKey = com.michaldrabik.repository.images.EpisodeImagesProvider.computeEpisodeImageKey(
        showTmdbId = showTmdbId,
        seasonNumber = ep.seasonNumber,
        episodeNumber = ep.episodeNumber,
      )
      ShowImage(
        idTvdb = showTvdbId,
        idTmdb = epKey,
        type = ImageType.FANART.key,
        family = ImageFamily.EPISODE.key,
        fileUrl = url,
        thumbnailUrl = url,
        source = ImageSource.CUSTOM.key,
      )
    }
    if (images.isNotEmpty()) {
      runCatching {
        images.forEach { localSource.showImages.insertEpisodeImage(it) }
      }
    }
  }

  private suspend fun syncShowSeasonsWithAllFetchedEpisodes(
    show: Show,
    scrobSeasons: List<ScrobSeasonState>,
    fetchedBySeason: Map<Int, List<ScrobEpisodeItem>>,
    unratedPrompts: MutableList<PendingRatePrompt>? = null,
    episodeHistoryByKey: Map<Triple<Long, Int, Int>, ZonedDateTime> = emptyMap(),
  ) {
    val existingSeasons = localSource.seasons.getAllByShowId(show.traktId)
    val existingEpisodes = localSource.episodes.getAllByShowId(show.traktId)
    val seasonEntities = mutableListOf<SeasonDb>()
    val episodeEntities = mutableListOf<EpisodeDb>()
    val fallbackNow = nowUtc()
    val today = LocalDate.now()

    for (ss in scrobSeasons) {
      val localMatch = existingSeasons.firstOrNull { it.seasonNumber == ss.seasonNumber }
      val seasonId = localMatch?.idTrakt ?: deterministicSeasonId(show.ids.tmdb.id, ss.seasonNumber)
      val firstAiredZdt = ss.airDate.takeIf { it.isNotBlank() }?.let { parseIsoDateToUtcNoon(it) }
      val eps = fetchedBySeason[ss.seasonNumber].orEmpty().sortedBy { it.episodeNumber }
      val epCount = if (eps.isNotEmpty()) eps.size else if (ss.episodeCount > 0) ss.episodeCount else (localMatch?.episodesCount ?: 0)
      val airedCount = if (eps.isNotEmpty()) {
        eps.count { ep ->
          val dt = parseIsoDateToUtcNoon(ep.airDate)
          dt != null && !dt.toLocalDate().isAfter(today)
        }
      } else {
        epCount
      }
      val seasonCompletedAndEnded = if (ss.seasonNumber <= 0 || epCount <= 0) {
        false
      } else if (eps.isNotEmpty()) {
        eps.size >= epCount &&
          eps.all { ep ->
            ep.watched &&
              (ep.airDate.isBlank() || parseIsoDateToUtcNoon(ep.airDate)?.toLocalDate()?.isAfter(today) != true)
          } &&
          (airedCount >= epCount || firstAiredZdt?.toLocalDate()?.isBefore(today.minusDays(365)) == true)
      } else {
        ss.watched && ss.episodesWatched >= epCount
      }

      val dbSeason = SeasonDb(
        idTrakt = seasonId,
        idShowTrakt = show.traktId,
        seasonNumber = ss.seasonNumber,
        seasonTitle = ss.name.ifBlank { if (ss.seasonNumber == 0) "Specials" else "Season ${ss.seasonNumber}" },
        seasonOverview = ss.overview,
        seasonFirstAired = localMatch?.seasonFirstAired ?: firstAiredZdt,
        episodesCount = epCount,
        episodesAiredCount = airedCount,
        rating = localMatch?.rating,
        isWatched = seasonCompletedAndEnded,
      )
      seasonEntities.add(dbSeason)

      val promptKey = RatePromptNotifier.seasonPromptKey(show.ids.tmdb.id, show.traktId, ss.seasonNumber)
      val r10 = ss.userRating10?.takeIf { it > 0f }
      if (r10 != null) {
        val existingRating = localSource.ratings.getAllByType(listOf(seasonId), "season").firstOrNull()
        val resolvedRatedAt = existingRating?.ratedAt
          ?: localEpisodesForSeasonDate(existingEpisodes.filter { it.seasonNumber == ss.seasonNumber })
          ?: ss.airDate.takeIf { it.isNotBlank() }?.let { parseIsoDateToUtcNoon(it) }
          ?: fallbackNow
        localSource.ratings.replace(
          Rating(
            idTrakt = seasonId,
            type = "season",
            rating = roundToHalfStarInt(remoteSource.scrob.scrob10ToStars(r10)),
            seasonNumber = ss.seasonNumber,
            episodeNumber = null,
            ratedAt = resolvedRatedAt,
            createdAt = existingRating?.createdAt ?: resolvedRatedAt,
            updatedAt = existingRating?.updatedAt ?: resolvedRatedAt,
          ),
        )
        dismissSeasonRatePrompt(show.ids.tmdb.id, show.traktId, ss.seasonNumber)
      } else if (unratedPrompts != null && seasonCompletedAndEnded && ss.seasonNumber > 0) {
        val localRating = localSource.ratings.getAllByType(listOf(seasonId), "season").firstOrNull()
        val wasWatchedLocally = localMatch?.isWatched == true
        val watchedMs = localEpisodesForSeasonDate(existingEpisodes.filter { it.seasonNumber == ss.seasonNumber })
          ?.toInstant()?.toEpochMilli()
          ?: firstAiredZdt?.toInstant()?.toEpochMilli()
          ?: 0L
        if (localRating == null) {
          val isRecentCompletion = watchedMs >= nowUtcMillis() - RECENT_RATE_PROMPT_WINDOW_MS ||
            (watchedMs <= 0L && !wasWatchedLocally && existingSeasons.isNotEmpty())
          if (isRecentCompletion) {
            if (!remoteSource.scrobConfig.hasNotifiedKey("prompt_watch", promptKey)) {
              unratedPrompts.add(
                PendingRatePrompt(
                  mediaType = "season",
                  title = "${show.title} · Season ${ss.seasonNumber}",
                  promptKey = promptKey,
                  watchedAtMillis = watchedMs,
                  show = show,
                  season = mappers.season.fromDatabase(dbSeason),
                ),
              )
            }
          } else {
            remoteSource.scrobConfig.addNotifiedKey("prompt_watch", promptKey)
          }
        }
      }

      for (scEp in eps) {
        val localEp = existingEpisodes.firstOrNull {
          it.seasonNumber == ss.seasonNumber && it.episodeNumber == scEp.episodeNumber
        }
        val epId = localEp?.idTrakt ?: deterministicEpisodeId(show.ids.tmdb.id, ss.seasonNumber, scEp.episodeNumber)
        val epAired = mergeEpisodeAirDate(parseIsoDateToUtcNoon(scEp.airDate), localEp?.firstAired)
          ?: dbSeason.seasonFirstAired
        val recentLocalWatch = localEp?.isWatched == true &&
          localEp.lastWatchedAt != null &&
          (System.currentTimeMillis() - localEp.lastWatchedAt!!.toInstant().toEpochMilli()) < 120_000L
        val watched = if (recentLocalWatch) true else scEp.watched
        val histZdt = episodeHistoryByKey[Triple(show.ids.tmdb.id, ss.seasonNumber, scEp.episodeNumber)]
        val remoteEpWatchedZdt = parseIsoToZonedDateTime(scEp.watchedAt)
        val watchedAt = resolveSyncedEpisodeWatchedAt(
          isWatched = watched,
          historyWatchedAt = histZdt,
          remoteEpisodeWatchedAt = remoteEpWatchedZdt,
          localWatchedAt = localEp?.lastWatchedAt,
        )
        episodeEntities.add(
          EpisodeDb(
            idTrakt = epId,
            idSeason = seasonId,
            idShowTrakt = show.traktId,
            idShowTvdb = show.ids.tvdb.id,
            idShowImdb = show.ids.imdb.id,
            idShowTmdb = show.ids.tmdb.id,
            seasonNumber = ss.seasonNumber,
            episodeNumber = scEp.episodeNumber,
            episodeNumberAbs = localEp?.episodeNumberAbs,
            episodeOverview = scEp.overview,
            title = scEp.title.ifBlank { "Episode ${scEp.episodeNumber}" },
            firstAired = epAired ?: localEp?.firstAired,
            commentsCount = localEp?.commentsCount ?: 0,
            rating = if (scEp.tmdbRating > 0f) scEp.tmdbRating else (localEp?.rating ?: 0f),
            runtime = if (scEp.runtime > 0) scEp.runtime else (localEp?.runtime ?: 0),
            votesCount = localEp?.votesCount ?: 0,
            isWatched = watched,
            lastExportedAt = localEp?.lastExportedAt,
            lastWatchedAt = watchedAt,
          ),
        )
      }
    }

    val fetchedSeasonNums = fetchedBySeason.filterValues { it.isNotEmpty() }.keys
    val validEpIds = episodeEntities.mapTo(HashSet()) { it.idTrakt }
    val staleEpisodes = existingEpisodes.filter {
      fetchedSeasonNums.contains(it.seasonNumber) && !validEpIds.contains(it.idTrakt)
    }

    transactions.withTransaction {
      if (staleEpisodes.isNotEmpty()) {
        localSource.episodes.delete(staleEpisodes)
      }
      if (seasonEntities.isNotEmpty()) {
        localSource.seasons.upsert(seasonEntities)
      }
      if (episodeEntities.isNotEmpty()) {
        localSource.episodes.upsertChunked(episodeEntities)
      }
    }
  }

  private suspend fun syncFallbackNextUpEpisode(
    show: Show,
    nextUp: ScrobNextUpItem,
    pm: ScrobMediaItem,
  ) {
    val existingSeasons = localSource.seasons.getAllByShowId(show.traktId)
    val seasonMatch = existingSeasons.firstOrNull { it.seasonNumber == nextUp.seasonNumber }
    val seasonId = seasonMatch?.idTrakt ?: deterministicSeasonId(show.ids.tmdb.id, nextUp.seasonNumber)
    val dbSeason = SeasonDb(
      idTrakt = seasonId,
      idShowTrakt = show.traktId,
      seasonNumber = nextUp.seasonNumber,
      seasonTitle = "Season ${nextUp.seasonNumber}",
      seasonOverview = "",
      seasonFirstAired = seasonMatch?.seasonFirstAired ?: nowUtc().minusDays(1),
      episodesCount = maxOf(nextUp.episodeNumber, seasonMatch?.episodesCount ?: 0),
      episodesAiredCount = maxOf(nextUp.episodeNumber, seasonMatch?.episodesAiredCount ?: 0),
      rating = seasonMatch?.rating,
      isWatched = false,
    )
    val epId = deterministicEpisodeId(show.ids.tmdb.id, nextUp.seasonNumber, nextUp.episodeNumber)
    val epAired = parseIsoDateToUtcNoon(nextUp.airDate) ?: nowUtc().minusDays(1)
    val epDb = EpisodeDb(
      idTrakt = epId,
      idSeason = seasonId,
      idShowTrakt = show.traktId,
      idShowTvdb = show.ids.tvdb.id,
      idShowImdb = show.ids.imdb.id,
      idShowTmdb = show.ids.tmdb.id,
      seasonNumber = nextUp.seasonNumber,
      episodeNumber = nextUp.episodeNumber,
      episodeNumberAbs = null,
      episodeOverview = nextUp.episodeOverview,
      title = nextUp.episodeTitle.ifBlank { "Episode ${nextUp.episodeNumber}" },
      firstAired = epAired,
      commentsCount = 0,
      rating = 0f,
      runtime = show.runtime,
      votesCount = 0,
      isWatched = false,
      lastExportedAt = null,
      lastWatchedAt = null,
    )
    transactions.withTransaction {
      localSource.seasons.upsert(listOf(dbSeason))
      localSource.episodes.upsert(listOf(epDb))
    }
  }

  private fun preserveEnrichedEpisodeTitle(
    scrobTitle: String,
    existingLocalTitle: String?,
    episodeNumber: Int,
  ): String {
    val raw = scrobTitle.trim()
    val local = existingLocalTitle?.trim().orEmpty()
    if (local.isNotBlank()) {
      val roman = MovieMetadataEnricher.extractBareRomanNumeral(raw)
      if (roman != null && local.startsWith("$roman: ", ignoreCase = true)) {
        return local
      }
      if (raw.equals("The Trilogy", ignoreCase = true) && local.startsWith("I–III:")) {
        return local
      }
    }
    return raw.ifBlank { local.ifBlank { "Episode $episodeNumber" } }
  }

  private fun localEpisodesForSeasonDate(eps: List<EpisodeDb>): ZonedDateTime? =
    eps.mapNotNull { it.lastWatchedAt }.maxByOrNull { it.toInstant().toEpochMilli() }

  private suspend fun syncShowSeasonsFromScrob(
    show: Show,
    scrobSeasons: List<ScrobSeasonState>,
    unratedPrompts: MutableList<PendingRatePrompt>,
    fetchedBySeason: Map<Int, List<ScrobEpisodeItem>> = emptyMap(),
    nextUp: ScrobNextUpItem? = null,
    progressItem: ScrobMediaItem? = null,
    episodeHistoryByKey: Map<Triple<Long, Int, Int>, ZonedDateTime> = emptyMap(),
    seasonHistoryByKey: Map<Pair<Long, Int>, ZonedDateTime> = emptyMap(),
  ) {
    val existing = localSource.seasons.getAllByShowId(show.traktId)
    val existingEpisodes = localSource.episodes.getAllByShowId(show.traktId)
    val seasonEntities = mutableListOf<SeasonDb>()
    val episodeEntities = mutableListOf<EpisodeDb>()
    val fallbackNow = nowUtc()
    val nowMs = nowUtcMillis()
    val baseWatchedZdt = parseIsoToZonedDateTime(progressItem?.lastWatchedAt) ?: fallbackNow.minusHours(1)
    val latestWatchedSeasonNum = scrobSeasons
      .filter { it.seasonNumber > 0 && (it.watched || it.episodesWatched > 0) }
      .maxOfOrNull { it.seasonNumber }
    val today = LocalDate.now()

    for (ss in scrobSeasons) {
      val localMatch = existing.firstOrNull { it.seasonNumber == ss.seasonNumber }
      val seasonId = localMatch?.idTrakt ?: deterministicSeasonId(show.ids.tmdb.id, ss.seasonNumber)
      val firstAiredZdt = ss.airDate.takeIf { it.isNotBlank() }?.let { parseIsoDateToUtcNoon(it) }
      val resolvedEpCount = if (ss.episodeCount > 0) ss.episodeCount else (localMatch?.episodesCount ?: 0)
      val localForSeason = existingEpisodes.filter { it.seasonNumber == ss.seasonNumber }
      val fetchedSeasonEpisodes = fetchedBySeason[ss.seasonNumber].orEmpty()
      val isFetchedThisPass = fetchedSeasonEpisodes.isNotEmpty()
      val seasonCompletedAndEnded = when {
        ss.seasonNumber <= 0 || resolvedEpCount <= 0 -> false
        isFetchedThisPass -> {
          fetchedSeasonEpisodes.size >= resolvedEpCount &&
            fetchedSeasonEpisodes.all { scEp ->
              scEp.watched &&
                scEp.airDate.isNotBlank() &&
                parseIsoDateToUtcNoon(scEp.airDate)?.toLocalDate()?.isAfter(today) != true
            }
        }
        localForSeason.isNotEmpty() -> {
          localForSeason.size >= resolvedEpCount &&
            localForSeason.all { ep ->
              ep.isWatched && ep.firstAired?.toLocalDate()?.isAfter(today) != true
            } &&
            (firstAiredZdt?.toLocalDate()?.isBefore(today.minusDays(365)) == true || localForSeason.all { it.firstAired != null })
        }
        else -> ss.watched && ss.episodesWatched >= resolvedEpCount
      }
      val dbSeason = SeasonDb(
        idTrakt = seasonId,
        idShowTrakt = show.traktId,
        seasonNumber = ss.seasonNumber,
        seasonTitle = ss.name.ifBlank { "Season ${ss.seasonNumber}" },
        seasonOverview = ss.overview,
        seasonFirstAired = localMatch?.seasonFirstAired ?: firstAiredZdt,
        episodesCount = resolvedEpCount,
        episodesAiredCount = resolvedEpCount,
        rating = localMatch?.rating,
        isWatched = seasonCompletedAndEnded,
      )
      seasonEntities.add(dbSeason)

      val seasonModel = Season(
        ids = Ids.EMPTY.copy(trakt = IdTrakt(seasonId), tmdb = IdTmdb(show.ids.tmdb.id)),
        number = ss.seasonNumber,
        episodeCount = resolvedEpCount,
        airedEpisodes = resolvedEpCount,
        title = dbSeason.seasonTitle,
        firstAired = dbSeason.seasonFirstAired,
        overview = dbSeason.seasonOverview,
        rating = dbSeason.rating ?: -1f,
        episodes = emptyList(),
      )

      val promptKey = RatePromptNotifier.seasonPromptKey(show.ids.tmdb.id, show.traktId, ss.seasonNumber)
      val seasonRating10 = ss.userRating10
      val seasonHistZdt = seasonHistoryByKey[show.ids.tmdb.id to ss.seasonNumber]
      if (seasonRating10 != null && seasonRating10 > 0f) {
        val halfStarInt = roundToHalfStarInt(remoteSource.scrob.scrob10ToStars(seasonRating10))
        val existingRating = localSource.ratings.getAllByType(listOf(seasonId), "season").firstOrNull()
        val resolvedRatedAt = seasonHistZdt
          ?: existingRating?.ratedAt
          ?: localEpisodesForSeasonDate(existingEpisodes.filter { it.seasonNumber == ss.seasonNumber })
          ?: baseWatchedZdt
        localSource.ratings.replace(
          Rating(
            idTrakt = seasonId,
            type = "season",
            rating = halfStarInt,
            seasonNumber = ss.seasonNumber,
            episodeNumber = null,
            ratedAt = resolvedRatedAt,
            createdAt = existingRating?.createdAt ?: resolvedRatedAt,
            updatedAt = existingRating?.updatedAt ?: resolvedRatedAt,
          ),
        )
        dismissSeasonRatePrompt(show.ids.tmdb.id, show.traktId, ss.seasonNumber)
      } else if (seasonCompletedAndEnded && ss.seasonNumber > 0) {
        val localRating = localSource.ratings.getAllByType(listOf(seasonId), "season").firstOrNull()
        if (localRating == null) {
          val wasWatchedLocally = localMatch?.isWatched == true
          val maxEpHistMs = episodeHistoryByKey.entries
            .asSequence()
            .filter { it.key.first == show.ids.tmdb.id && it.key.second == ss.seasonNumber }
            .map { it.value.toInstant().toEpochMilli() }
            .maxOrNull()
          val seasonWatchedMs = maxEpHistMs
            ?: seasonHistZdt?.toInstant()?.toEpochMilli()
            ?: localEpisodesForSeasonDate(localForSeason)?.toInstant()?.toEpochMilli()
            ?: if (ss.seasonNumber == latestWatchedSeasonNum) {
              parseIsoToMillisOrNull(progressItem?.lastWatchedAt)
            } else {
              firstAiredZdt?.toInstant()?.toEpochMilli()
            }
            ?: 0L
          val isRecentCompletion = seasonWatchedMs >= nowMs - RECENT_RATE_PROMPT_WINDOW_MS ||
            (seasonWatchedMs <= 0L && !wasWatchedLocally && existing.isNotEmpty())
          if (isRecentCompletion) {
            if (!remoteSource.scrobConfig.hasNotifiedKey("prompt_watch", promptKey)) {
              unratedPrompts.add(
                PendingRatePrompt(
                  mediaType = "season",
                  title = "${show.title} · Season ${ss.seasonNumber}",
                  promptKey = promptKey,
                  watchedAtMillis = if (seasonWatchedMs > 0L) seasonWatchedMs else nowMs,
                  show = show,
                  season = seasonModel,
                ),
              )
            }
          } else {
            remoteSource.scrobConfig.addNotifiedKey("prompt_watch", promptKey)
          }
        }
      }

      if (ss.seasonNumber > 0) {
        if (isFetchedThisPass) {
          for (scEp in fetchedSeasonEpisodes) {
            val localEp = localForSeason.firstOrNull { it.episodeNumber == scEp.episodeNumber }
            val epId = localEp?.idTrakt ?: deterministicEpisodeId(show.ids.tmdb.id, ss.seasonNumber, scEp.episodeNumber)
            val isExplicitNextUp = nextUp != null &&
              !nextUp.watched &&
              nextUp.seasonNumber == ss.seasonNumber &&
              nextUp.episodeNumber == scEp.episodeNumber
            val recentLocalWatch = localEp?.isWatched == true &&
              localEp.lastWatchedAt != null &&
              (System.currentTimeMillis() - localEp.lastWatchedAt!!.toInstant().toEpochMilli()) < 120_000L
            val isWatched = if (recentLocalWatch) {
              true
            } else {
              scEp.watched
            }
            val parsedAir = parseIsoDateToUtcNoon(scEp.airDate)
            val fallbackAir = if (isExplicitNextUp || isWatched || (nextUp != null && scEp.episodeNumber <= nextUp.episodeNumber)) {
              dbSeason.seasonFirstAired ?: fallbackNow.minusDays(1)
            } else {
              dbSeason.seasonFirstAired
            }
            val epAired = mergeEpisodeAirDate(parsedAir, localEp?.firstAired) ?: fallbackAir
            val histZdt = episodeHistoryByKey[Triple(show.ids.tmdb.id, ss.seasonNumber, scEp.episodeNumber)]
            val remoteEpWatchedZdt = parseIsoToZonedDateTime(scEp.watchedAt)
            val watchedAt = resolveSyncedEpisodeWatchedAt(
              isWatched = isWatched,
              historyWatchedAt = histZdt,
              remoteEpisodeWatchedAt = remoteEpWatchedZdt,
              localWatchedAt = localEp?.lastWatchedAt,
            )
            episodeEntities.add(
              EpisodeDb(
                idTrakt = epId,
                idSeason = seasonId,
                idShowTrakt = show.traktId,
                idShowTvdb = show.ids.tvdb.id,
                idShowImdb = show.ids.imdb.id,
                idShowTmdb = show.ids.tmdb.id,
                seasonNumber = ss.seasonNumber,
                episodeNumber = scEp.episodeNumber,
                episodeNumberAbs = localEp?.episodeNumberAbs,
                episodeOverview = scEp.overview,
                title = preserveEnrichedEpisodeTitle(scEp.title, localEp?.title, scEp.episodeNumber),
                firstAired = epAired,
                commentsCount = localEp?.commentsCount ?: 0,
                rating = if (scEp.tmdbRating > 0f) scEp.tmdbRating else (localEp?.rating ?: 0f),
                runtime = if (scEp.runtime > 0) scEp.runtime else (localEp?.runtime ?: 0),
                votesCount = localEp?.votesCount ?: 0,
                isWatched = isWatched,
                lastExportedAt = localEp?.lastExportedAt,
                lastWatchedAt = watchedAt,
              ),
            )
          }
        } else if (ss.episodeCount > 0 &&
          (localForSeason.size < ss.episodeCount || ss.watched != (localMatch?.isWatched == true) || ss.episodesWatched > 0)
        ) {
          for (epNum in 1..ss.episodeCount) {
            val localEp = localForSeason.firstOrNull { it.episodeNumber == epNum }
            val epId = localEp?.idTrakt ?: deterministicEpisodeId(show.ids.tmdb.id, ss.seasonNumber, epNum)
            val isNextUpEp = nextUp != null && !nextUp.watched && nextUp.seasonNumber == ss.seasonNumber && nextUp.episodeNumber == epNum
            val recentLocalWatch = localEp?.isWatched == true &&
              localEp.lastWatchedAt != null &&
              (System.currentTimeMillis() - localEp.lastWatchedAt!!.toInstant().toEpochMilli()) < 120_000L
            val isWatched = when {
              recentLocalWatch -> true
              isNextUpEp -> false
              ss.watched -> true
              localEp != null -> localEp.isWatched
              ss.episodesWatched > 0 && epNum <= ss.episodesWatched -> true
              else -> false
            }
            val parsedNextUpAir = if (isNextUpEp) parseIsoDateToUtcNoon(nextUp?.airDate.orEmpty()) else null
            val epAired = parsedNextUpAir ?: localEp?.firstAired ?: dbSeason.seasonFirstAired ?: fallbackNow.minusDays(1)
            val histZdt = episodeHistoryByKey[Triple(show.ids.tmdb.id, ss.seasonNumber, epNum)]
            val watchedAt = resolveSyncedEpisodeWatchedAt(
              isWatched = isWatched,
              historyWatchedAt = histZdt,
              remoteEpisodeWatchedAt = null,
              localWatchedAt = localEp?.lastWatchedAt,
            )
            episodeEntities.add(
              EpisodeDb(
                idTrakt = epId,
                idSeason = seasonId,
                idShowTrakt = show.traktId,
                idShowTvdb = show.ids.tvdb.id,
                idShowImdb = show.ids.imdb.id,
                idShowTmdb = show.ids.tmdb.id,
                seasonNumber = ss.seasonNumber,
                episodeNumber = epNum,
                episodeNumberAbs = localEp?.episodeNumberAbs,
                episodeOverview = if (isNextUpEp) nextUp?.episodeOverview.orEmpty() else (localEp?.episodeOverview ?: ""),
                title = if (isNextUpEp) {
                  nextUp?.episodeTitle.orEmpty().ifBlank { localEp?.title ?: "Episode $epNum" }
                } else {
                  localEp?.title ?: "Episode $epNum"
                },
                firstAired = epAired,
                commentsCount = localEp?.commentsCount ?: 0,
                rating = localEp?.rating ?: 0f,
                runtime = localEp?.runtime ?: show.runtime,
                votesCount = localEp?.votesCount ?: 0,
                isWatched = isWatched,
                lastExportedAt = localEp?.lastExportedAt,
                lastWatchedAt = watchedAt,
              ),
            )
          }
        }
      }
    }

    val fetchedSeasonNums = fetchedBySeason.filterValues { it.isNotEmpty() }.keys
    val validFetchedEpIds = if (fetchedSeasonNums.isNotEmpty()) {
      episodeEntities.filter { fetchedSeasonNums.contains(it.seasonNumber) }.mapTo(HashSet()) { it.idTrakt }
    } else {
      emptySet()
    }
    val staleFetchedEpisodes = if (validFetchedEpIds.isNotEmpty()) {
      existingEpisodes.filter { fetchedSeasonNums.contains(it.seasonNumber) && !validFetchedEpIds.contains(it.idTrakt) }
    } else {
      emptyList()
    }

    transactions.withTransaction {
      if (staleFetchedEpisodes.isNotEmpty()) {
        localSource.episodes.delete(staleFetchedEpisodes)
      }
      if (seasonEntities.isNotEmpty()) {
        localSource.seasons.upsert(seasonEntities)
      }
      if (episodeEntities.isNotEmpty()) {
        localSource.episodes.upsertChunked(episodeEntities)
      }
    }
  }

  private suspend fun syncCustomListsFromScrob(scrobLists: List<ScrobList>) {
    val localLists = localSource.customLists.getAll()
    for (sl in scrobLists) {
      val remoteTraktProxyId = -(sl.id.toLong() + 50_000_000L)
      val existing = localLists.firstOrNull {
        it.idTrakt == remoteTraktProxyId || it.name.equals(sl.name, ignoreCase = true)
      }
      val listId = if (existing == null) {
        val uiList = CustomList.create().copy(
          idTrakt = remoteTraktProxyId,
          idSlug = "scrob-${sl.id}",
          name = sl.name,
          description = sl.description,
          privacy = sl.privacyLevel,
          itemCount = sl.itemCount.toLong(),
        )
        localSource.customLists.insert(listOf(mappers.customList.toDatabase(uiList))).first()
      } else {
        localSource.customLists.update(
          listOf(
            existing.copy(
              idTrakt = remoteTraktProxyId,
              name = sl.name,
              description = sl.description,
              itemCount = sl.itemCount.toLong(),
              updatedAt = nowUtcMillis(),
            ),
          ),
        )
        existing.id
      }

      val detail = runCatching { remoteSource.scrob.fetchListDetail(sl.id) }.getOrNull() ?: sl
      val currentItems = localSource.customListsItems.getItemsById(listId)
      val desiredKeys = mutableSetOf<Pair<Long, String>>()
      for ((idx, entry) in detail.items.withIndex()) {
        val media = entry.media
        val itemType = if (media.type == "series") "show" else "movie"
        val itemTraktId = if (itemType == "movie") {
          ensureLocalMovie(media).traktId
        } else {
          ensureLocalShow(media).traktId
        }
        desiredKeys.add(itemTraktId to itemType)
        if (currentItems.none { it.idTrakt == itemTraktId && it.type == itemType }) {
          localSource.customListsItems.insertItem(
            CustomListItem(
              rank = idx.toLong(),
              idList = listId,
              idTrakt = itemTraktId,
              type = itemType,
              listedAt = parseIsoToMillis(entry.addedAt),
              createdAt = nowUtcMillis(),
              updatedAt = nowUtcMillis(),
            ),
          )
        }
      }
      for (old in currentItems) {
        if (!desiredKeys.contains(old.idTrakt to old.type)) {
          localSource.customListsItems.deleteItem(listId, old.idTrakt, old.type)
        }
      }
    }
  }

  // ---- Bidirectional Custom List Operations ----

  private fun extractScrobListId(list: CustomList): Int? =
    list.idSlug
      .takeIf { it.startsWith("scrob-") }
      ?.removePrefix("scrob-")
      ?.toIntOrNull()
      ?: list.idTrakt?.takeIf { it <= -50_000_000L }?.let { (-it - 50_000_000L).toInt() }

  suspend fun createScrobCustomList(
    name: String,
    description: String?,
  ): Pair<Long, String>? = withContext(Dispatchers.IO) {
    if (!remoteSource.scrobConfig.isScrobConfigured) return@withContext null
    val created = runCatching {
      remoteSource.scrob.createList(name, description, "private")
    }.getOrNull() ?: return@withContext null
    val proxyId = -(created.id.toLong() + 50_000_000L)
    proxyId to "scrob-${created.id}"
  }

  suspend fun updateScrobCustomList(
    list: CustomList,
    localItems: List<CustomListItem>,
  ): Pair<Long, String>? = withContext(Dispatchers.IO) {
    if (!remoteSource.scrobConfig.isScrobConfigured) return@withContext null
    val existingId = extractScrobListId(list)
    if (existingId != null) {
      runCatching { remoteSource.scrob.updateList(existingId, list.name, list.description) }
      return@withContext (-(existingId.toLong() + 50_000_000L)) to "scrob-$existingId"
    }
    val created = createScrobCustomList(list.name, list.description) ?: return@withContext null
    val scrobId = (-created.first - 50_000_000L).toInt()
    for (item in localItems) {
      val (tmdbId, mediaType) = resolveItemTmdbAndType(item.idTrakt, item.type) ?: continue
      runCatching { remoteSource.scrob.addListItem(scrobId, tmdbId, mediaType) }
    }
    created
  }

  suspend fun deleteScrobCustomList(list: CustomList) = withContext(Dispatchers.IO) {
    if (!remoteSource.scrobConfig.isScrobConfigured) return@withContext
    val scrobId = extractScrobListId(list) ?: return@withContext
    runCatching { remoteSource.scrob.deleteList(scrobId) }
  }

  suspend fun addItemToScrobCustomList(
    listId: Long,
    itemTraktId: Long,
    itemType: String,
  ) = withContext(Dispatchers.IO) {
    if (!remoteSource.scrobConfig.isScrobConfigured) return@withContext
    val listDb = localSource.customLists.getById(listId) ?: return@withContext
    val listModel = mappers.customList.fromDatabase(listDb)
    val scrobId = extractScrobListId(listModel) ?: return@withContext
    val (tmdbId, mediaType) = resolveItemTmdbAndType(itemTraktId, itemType) ?: return@withContext
    runCatching { remoteSource.scrob.addListItem(scrobId, tmdbId, mediaType) }
  }

  suspend fun removeItemFromScrobCustomList(
    listId: Long,
    itemTraktId: Long,
    itemType: String,
  ) = withContext(Dispatchers.IO) {
    if (!remoteSource.scrobConfig.isScrobConfigured) return@withContext
    val listDb = localSource.customLists.getById(listId) ?: return@withContext
    val listModel = mappers.customList.fromDatabase(listDb)
    val scrobId = extractScrobListId(listModel) ?: return@withContext
    val (tmdbId, mediaType) = resolveItemTmdbAndType(itemTraktId, itemType) ?: return@withContext
    runCatching { remoteSource.scrob.removeMediaFromList(scrobId, tmdbId, mediaType) }
  }

  private suspend fun resolveItemTmdbAndType(
    itemTraktId: Long,
    itemType: String,
  ): Pair<Long, String>? =
    if (itemType == "show" || itemType == "shows" || itemType == "series") {
      localSource.shows.getById(itemTraktId)?.idTmdb?.takeIf { it > 0L }?.let { it to "series" }
    } else {
      localSource.movies.getById(itemTraktId)?.idTmdb?.takeIf { it > 0L }?.let { it to "movie" }
    }

  // ---- Local Entity Helpers (Match existing by TMDB/IMDb, else deterministic negative ID) ----

  private fun buildMovieModel(
    item: ScrobMediaItem,
    existing: MovieDb?,
    today: LocalDate = LocalDate.now(),
  ): Movie = mergeMovieWithExisting(item, existing, today)

  private fun buildShowModel(
    item: ScrobMediaItem,
    existing: ShowDb?,
  ): Show = mergeShowWithExisting(item, existing)

  suspend fun ensureLocalMovie(item: ScrobMediaItem): Movie {
    val existing = when {
      item.tmdbId > 0L -> localSource.movies.getByTmdbId(item.tmdbId)
      else -> null
    } ?: item.imdbId.takeIf { it.isNotBlank() }?.let { localSource.movies.getById(it) }

    val model = buildMovieModel(item, existing)
    val effectiveTmdbId = model.ids.tmdb.id
    val newDb = mappers.movie.toDatabase(model)
    if (existing == null || newDb.copy(updatedAt = existing.updatedAt) != existing) {
      localSource.movies.upsert(listOf(newDb))
    }

    if (item.posterPath.isNotBlank()) {
      val existingImg = localSource.movieImages.getByMovieId(effectiveTmdbId, ImageType.POSTER.key)
      if (isImageMissingOrStale(existingImg?.fileUrl)) {
        localSource.movieImages.insertMovieImage(
          MovieImage(
            idTmdb = effectiveTmdbId,
            type = ImageType.POSTER.key,
            fileUrl = item.posterPath,
            source = ImageSource.CUSTOM.key,
          ),
        )
      }
    }
    if (item.backdropPath.isNotBlank()) {
      val existingFanart = localSource.movieImages.getByMovieId(effectiveTmdbId, ImageType.FANART.key)
      if (isImageMissingOrStale(existingFanart?.fileUrl)) {
        localSource.movieImages.insertMovieImage(
          MovieImage(
            idTmdb = effectiveTmdbId,
            type = ImageType.FANART.key,
            fileUrl = item.backdropPath,
            source = ImageSource.CUSTOM.key,
          ),
        )
      }
    }
    return model
  }

  suspend fun ensureLocalShow(item: ScrobMediaItem): Show {
    val existing = when {
      item.tmdbId > 0L -> localSource.shows.getByTmdbId(item.tmdbId)
      else -> null
    } ?: item.imdbId.takeIf { it.isNotBlank() }?.let { localSource.shows.getById(it) }

    val model = buildShowModel(item, existing)
    val effectiveTmdbId = model.ids.tmdb.id
    val newDb = mappers.show.toDatabase(model)
    if (existing == null || newDb.copy(updatedAt = existing.updatedAt) != existing) {
      localSource.shows.upsert(listOf(newDb))
    }

    if (item.posterPath.isNotBlank()) {
      val existingImg = localSource.showImages.getByShowId(effectiveTmdbId, ImageType.POSTER.key)
      if (isImageMissingOrStale(existingImg?.fileUrl)) {
        localSource.showImages.insertShowImage(
          ShowImage(
            idTvdb = model.ids.tvdb.id,
            idTmdb = effectiveTmdbId,
            type = ImageType.POSTER.key,
            family = ImageFamily.SHOW.key,
            fileUrl = item.posterPath,
            thumbnailUrl = item.posterPath,
            source = ImageSource.CUSTOM.key,
          ),
        )
      }
    }
    if (item.backdropPath.isNotBlank()) {
      val existingFanart = localSource.showImages.getByShowId(effectiveTmdbId, ImageType.FANART.key)
      if (isImageMissingOrStale(existingFanart?.fileUrl)) {
        localSource.showImages.insertShowImage(
          ShowImage(
            idTvdb = model.ids.tvdb.id,
            idTmdb = effectiveTmdbId,
            type = ImageType.FANART.key,
            family = ImageFamily.SHOW.key,
            fileUrl = item.backdropPath,
            thumbnailUrl = item.backdropPath,
            source = ImageSource.CUSTOM.key,
          ),
        )
      }
    }
    return model
  }

  suspend fun addSearchCandidateToWatchlist(
    candidate: SearchCandidate,
    priority: MoviePriority = MoviePriority.UNPRIORITIZED,
  ): Movie = withContext(Dispatchers.IO) {
    val existing = checkDuplicateMovie(candidate)
    if (existing != null) return@withContext existing

    val yearInt = candidate.year.take(4).toIntOrNull() ?: 0
    val stubItem = ScrobMediaItem(
      tmdbId = candidate.tmdbId,
      imdbId = candidate.imdbId,
      type = "movie",
      title = candidate.title,
      year = yearInt,
      overview = candidate.description,
      releaseDate = candidate.releaseDate,
      posterPath = candidate.posterUrl,
      genres = listOfNotNull(candidate.genre.takeIf { it.isNotBlank() }),
    )

    val movie = ensureLocalMovie(stubItem)
    localSource.watchlistMovies.insert(WatchlistMovie.fromTraktId(movie.traktId, nowUtcMillis()))
    if (movie.ids.tmdb.id != 0L) {
      setPrioritiesAndPersist(priorityByTmdbId + (movie.ids.tmdb.id to priority))
    }
    bumpVersion()

    if (candidate.tmdbId > 0L && remoteSource.scrobConfig.isScrobConfigured) {
      bgScope.launch {
        runCatching {
          remoteSource.scrob.fetchMovieDetail(candidate.tmdbId)?.let { rich ->
            val enrichedMovie = ensureLocalMovie(rich)
            prefetchSingleMovieExternalRatings(enrichedMovie)
            bumpVersion()
          }
          val wl = remoteSource.scrob.ensureShowboxdLists(useCachedIfAvailable = true).watchlist
            ?: remoteSource.scrob.ensureShowboxdLists(useCachedIfAvailable = false).watchlist
          if (wl != null) {
            remoteSource.scrob.addListItem(wl.id, candidate.tmdbId, "movie")
          }
          if (priority in listOf(MoviePriority.HIGH, MoviePriority.MEDIUM, MoviePriority.LOW)) {
            remoteSource.scrob.setMoviePriority(candidate.tmdbId, priority)
          }
        }.onFailure { Timber.w(it, "Background Scrob watchlist movie sync failed") }
      }
    } else {
      bgScope.launch {
        runCatching {
          prefetchSingleMovieExternalRatings(movie)
          bumpVersion()
        }
      }
    }
    movie
  }

  suspend fun fixMovieMatch(
    oldEntry: WatchlistMovieEntry,
    candidate: SearchCandidate,
  ): Movie = withContext(Dispatchers.IO) {
    val oldMovie = oldEntry.movie
    val oldTmdbId = oldMovie.ids.tmdb.id
    val oldPriority = oldEntry.priority
    val wasPinned = oldEntry.isPinnedTop5

    val richItem = if (candidate.tmdbId > 0L && remoteSource.scrobConfig.isScrobConfigured) {
      runCatching { remoteSource.scrob.fetchMovieDetail(candidate.tmdbId) }.getOrNull()
    } else {
      null
    }
    val yearInt = candidate.year.take(4).toIntOrNull() ?: 0
    val resolvedItem = richItem ?: ScrobMediaItem(
      tmdbId = candidate.tmdbId,
      imdbId = candidate.imdbId,
      type = "movie",
      title = candidate.title,
      year = yearInt,
      overview = candidate.description,
      releaseDate = candidate.releaseDate,
      posterPath = candidate.posterUrl,
      genres = listOfNotNull(candidate.genre.takeIf { it.isNotBlank() }),
    )

    val newMovie = ensureLocalMovie(resolvedItem)
    val newTmdbId = newMovie.ids.tmdb.id

    transactions.withTransaction {
      if (oldMovie.traktId != newMovie.traktId) {
        localSource.watchlistMovies.deleteById(oldMovie.traktId)
      }
      if (!localSource.watchlistMovies.checkExists(newMovie.traktId)) {
        localSource.watchlistMovies.insert(WatchlistMovie.fromTraktId(newMovie.traktId, nowUtcMillis()))
      }
    }

    var nextPrio = priorityByTmdbId
    if (oldTmdbId != 0L && oldTmdbId != newTmdbId) {
      nextPrio = nextPrio - oldTmdbId
    }
    if (newTmdbId != 0L) {
      nextPrio = nextPrio + (newTmdbId to oldPriority)
    }
    setPrioritiesAndPersist(nextPrio)

    if (wasPinned) {
      val currentPins = remoteSource.scrobConfig.getPinnedTop5Ids().toMutableList()
      if (oldTmdbId != 0L && oldTmdbId != newTmdbId) {
        currentPins.remove(oldTmdbId)
      }
      if (newTmdbId != 0L && !currentPins.contains(newTmdbId)) {
        currentPins.add(newTmdbId)
      }
      remoteSource.scrobConfig.setPinnedTop5Ids(currentPins)
    }

    runCatching {
      remoteSource.enricher.enrichMovie(
        tmdbId = newTmdbId.takeIf { it > 0L } ?: 0L,
        imdbId = newMovie.ids.imdb.id,
        title = newMovie.title,
        year = newMovie.year,
        releaseDateHint = newMovie.released?.toString().orEmpty(),
        genresHint = newMovie.genres,
        whereToWatchHint = resolvedItem.whereToWatch,
        releaseDatesByTypeHint = resolvedItem.releaseDatesByType,
        plotHint = newMovie.overview,
        posterHint = resolvedItem.posterPath,
        forceRefresh = true,
      )
    }

    if (remoteSource.scrobConfig.isScrobConfigured) {
      runCatching {
        if (oldTmdbId > 0L && oldTmdbId != newTmdbId) {
          remoteSource.scrob.setMoviePriority(oldTmdbId, MoviePriority.WONT_WATCH)
          if (wasPinned) {
            remoteSource.scrob.setPinned(oldTmdbId, false)
          }
        }
        if (newTmdbId > 0L) {
          remoteSource.scrob.setMoviePriority(newTmdbId, oldPriority)
          if (wasPinned) {
            remoteSource.scrob.setPinned(newTmdbId, true)
          }
        }
      }.onFailure { Timber.w(it, "Scrob fixMovieMatch sync failed") }
    }

    bumpVersion()
    newMovie
  }

  suspend fun prepareMovieForQuickLog(candidate: SearchCandidate): Movie = withContext(Dispatchers.IO) {
    val existing = checkDuplicateMovie(candidate)
    val movie = if (existing != null) {
      existing
    } else {
      val yearInt = candidate.year.take(4).toIntOrNull() ?: 0
      ensureLocalMovie(
        ScrobMediaItem(
          tmdbId = candidate.tmdbId,
          imdbId = candidate.imdbId,
          type = "movie",
          title = candidate.title,
          year = yearInt,
          overview = candidate.description,
          releaseDate = candidate.releaseDate,
          posterPath = candidate.posterUrl,
          genres = listOfNotNull(candidate.genre.takeIf { it.isNotBlank() }),
        ),
      )
    }

    val tmdbId = movie.ids.tmdb.id
    val wasInWatchlist = localSource.watchlistMovies.checkExists(movie.traktId)
    val nowMs = nowUtcMillis()
    transactions.withTransaction {
      if (!localSource.myMovies.checkExists(movie.traktId)) {
        localSource.myMovies.insert(listOf(MyMovie.fromTraktId(movie.traktId, nowMs)))
      }
      localSource.watchlistMovies.deleteById(movie.traktId)
    }
    if (tmdbId != 0L && priorityByTmdbId.containsKey(tmdbId)) {
      setPrioritiesAndPersist(priorityByTmdbId - tmdbId)
    }
    bumpVersion()
    notifyMovieCompletedIfUnrated(movie, nowMs)

    if (tmdbId > 0L && remoteSource.scrobConfig.isScrobConfigured) {
      bgScope.launch {
        runCatching {
          remoteSource.scrob.fetchMovieDetail(tmdbId)?.let { ensureLocalMovie(it) }
          if (wasInWatchlist) {
            remoteSource.scrob.setMoviePriority(tmdbId, MoviePriority.COMPLETED)
          }
        }.onFailure { Timber.w(it, "Background quick-log movie prep failed") }
      }
    }
    movie
  }

  suspend fun searchMultiSourceCandidates(
    query: String,
    mediaType: String = "all",
  ): List<SearchCandidate> = withContext(Dispatchers.IO) {
    val enriched = remoteSource.enricher.searchMultiSource(query, mediaType)
    val traktCandidates = if (remoteSource.scrobConfig.hasTraktClientId && query.trim().length >= 2) {
      runCatching { remoteSource.trakt.fetchSearch(query.trim(), withMovies = mediaType != "series") }
        .getOrDefault(emptyList())
        .mapNotNull { sr ->
          val sh = sr.show
          val mv = sr.movie
          when {
            mv != null && (mediaType == "all" || mediaType == "movie") -> SearchCandidate(
              title = mv.title.orEmpty(),
              year = mv.year?.toString().orEmpty(),
              releaseDate = mv.released.orEmpty(),
              tmdbId = mv.ids?.tmdb ?: 0L,
              imdbId = mv.ids?.imdb.orEmpty(),
              mediaType = "movie",
              genre = mv.genres?.firstOrNull().orEmpty(),
              source = "Trakt",
              description = mv.overview.orEmpty(),
            )
            sh != null && (mediaType == "all" || mediaType == "series") -> SearchCandidate(
              title = sh.title.orEmpty(),
              year = sh.year?.toString().orEmpty(),
              releaseDate = sh.first_aired.orEmpty().take(10),
              tmdbId = sh.ids?.tmdb ?: 0L,
              imdbId = sh.ids?.imdb.orEmpty(),
              mediaType = "series",
              genre = sh.genres?.firstOrNull().orEmpty(),
              source = "Trakt",
              description = sh.overview.orEmpty(),
            )
            else -> null
          }
        }
    } else {
      emptyList()
    }

    val byKey = LinkedHashMap<String, SearchCandidate>()
    (enriched + traktCandidates).forEach { c ->
      if (c.title.isBlank()) return@forEach
      val norm = MovieMetadataEnricher.normalizeTitle(c.title)
      val existingKey = when {
        c.tmdbId > 0L -> byKey.entries.firstOrNull { it.value.tmdbId == c.tmdbId && it.value.mediaType == c.mediaType }?.key
        c.imdbId.isNotBlank() -> byKey.entries.firstOrNull { it.value.imdbId == c.imdbId }?.key
        else -> null
      } ?: "${c.mediaType}|$norm|${c.year.take(4)}"

      val prev = byKey[existingKey]
      if (prev == null) {
        byKey[existingKey] = c
      } else {
        byKey[existingKey] = prev.copy(
          tmdbId = if (prev.tmdbId > 0L) prev.tmdbId else c.tmdbId,
          imdbId = prev.imdbId.ifBlank { c.imdbId },
          year = prev.year.ifBlank { c.year },
          releaseDate = prev.releaseDate.ifBlank { c.releaseDate },
          genre = prev.genre.ifBlank { c.genre },
          description = prev.description.ifBlank { c.description },
          posterUrl = prev.posterUrl.ifBlank { c.posterUrl },
          source = if (prev.source.contains(c.source)) prev.source else "${prev.source} · ${c.source}",
        )
      }
    }
    val results = byKey.values.toList()
    prefetchSearchCandidatesScoresAsync(results.take(8))
    results
  }

  private fun prefetchSearchCandidatesScoresAsync(candidates: List<SearchCandidate>) {
    if (candidates.isEmpty()) return
    bgScope.launch {
      val sem = Semaphore(4)
      candidates.forEach { cand ->
        val dedupKey = "${cand.mediaType}:${cand.tmdbId}:${cand.imdbId}:${cand.title}:${cand.year}"
        if (!inFlightCandidatePrefetch.add(dedupKey)) return@forEach
        launch {
          try {
            sem.withPermit {
              val yearInt = cand.year.take(4).toIntOrNull() ?: 0
              if (cand.mediaType == "series") {
                val traktId = when {
                  cand.tmdbId > 0L -> localSource.shows.getByTmdbId(cand.tmdbId)?.idTrakt
                    ?: deterministicShowId(cand.tmdbId, cand.title, yearInt)
                  cand.imdbId.isNotBlank() -> localSource.shows.getById(cand.imdbId)?.idTrakt
                  else -> null
                } ?: return@withPermit
                val existing = localSource.showRatings.getById(traktId)
                if (existing != null &&
                  !existing.imdb.isNullOrBlank() &&
                  !existing.metascore.isNullOrBlank() &&
                  !existing.rottenTomatoes.isNullOrBlank()
                ) {
                  return@withPermit
                }
                val scores = remoteSource.enricher.fetchExternalScores(
                  isSeries = true,
                  tmdbId = cand.tmdbId,
                  imdbId = cand.imdbId,
                  title = cand.title,
                  year = yearInt,
                )
                if (scores.hasAnyScore()) {
                  val now = nowUtcMillis()
                  localSource.showRatings.upsert(
                    ShowRatings(
                      idTrakt = traktId,
                      trakt = scores.tmdbScore?.takeIf { it.isNotBlank() } ?: existing?.trakt,
                      imdb = scores.imdbScore?.takeIf { it.isNotBlank() } ?: existing?.imdb,
                      metascore = scores.metascore?.takeIf { it.isNotBlank() } ?: existing?.metascore,
                      rottenTomatoes = scores.rottenTomatoesScore?.takeIf { it.isNotBlank() } ?: existing?.rottenTomatoes,
                      rottenTomatoesUrl = scores.rottenTomatoesUrl?.takeIf { it.isNotBlank() } ?: existing?.rottenTomatoesUrl,
                      createdAt = existing?.createdAt ?: now,
                      updatedAt = now,
                    ),
                  )
                }
              } else {
                val traktId = when {
                  cand.tmdbId > 0L -> localSource.movies.getByTmdbId(cand.tmdbId)?.idTrakt
                    ?: deterministicMovieId(cand.tmdbId, cand.title, yearInt)
                  cand.imdbId.isNotBlank() -> localSource.movies.getById(cand.imdbId)?.idTrakt
                  else -> null
                } ?: return@withPermit
                val existing = localSource.movieRatings.getById(traktId)
                if (existing != null &&
                  !existing.imdb.isNullOrBlank() &&
                  !existing.metascore.isNullOrBlank() &&
                  !existing.rottenTomatoes.isNullOrBlank()
                ) {
                  return@withPermit
                }
                val scores = remoteSource.enricher.fetchExternalScores(
                  isSeries = false,
                  tmdbId = cand.tmdbId,
                  imdbId = cand.imdbId,
                  title = cand.title,
                  year = yearInt,
                )
                if (scores.hasAnyScore()) {
                  val now = nowUtcMillis()
                  localSource.movieRatings.upsert(
                    MovieRatings(
                      idTrakt = traktId,
                      trakt = scores.tmdbScore?.takeIf { it.isNotBlank() } ?: existing?.trakt,
                      imdb = scores.imdbScore?.takeIf { it.isNotBlank() } ?: existing?.imdb,
                      metascore = scores.metascore?.takeIf { it.isNotBlank() } ?: existing?.metascore,
                      rottenTomatoes = scores.rottenTomatoesScore?.takeIf { it.isNotBlank() } ?: existing?.rottenTomatoes,
                      rottenTomatoesUrl = scores.rottenTomatoesUrl?.takeIf { it.isNotBlank() } ?: existing?.rottenTomatoesUrl,
                      createdAt = existing?.createdAt ?: now,
                      updatedAt = now,
                    ),
                  )
                }
              }
            }
          } catch (_: Throwable) {
          } finally {
            inFlightCandidatePrefetch.remove(dedupKey)
          }
        }
      }
    }
  }

  private suspend fun prefetchSingleMovieExternalRatings(movie: Movie) {
    val existing = localSource.movieRatings.getById(movie.traktId)
    if (existing != null &&
      !existing.imdb.isNullOrBlank() &&
      !existing.metascore.isNullOrBlank() &&
      !existing.rottenTomatoes.isNullOrBlank()
    ) {
      return
    }
    val scores = remoteSource.enricher.fetchExternalScores(
      isSeries = false,
      tmdbId = movie.ids.tmdb.id,
      imdbId = movie.ids.imdb.id,
      title = movie.title,
      year = movie.year,
      existingTmdbRating = movie.rating,
    )
    if (!scores.hasAnyScore()) return
    val now = nowUtcMillis()
    localSource.movieRatings.upsert(
      MovieRatings(
        idTrakt = movie.traktId,
        trakt = scores.tmdbScore?.takeIf { it.isNotBlank() } ?: existing?.trakt,
        imdb = scores.imdbScore?.takeIf { it.isNotBlank() } ?: existing?.imdb,
        metascore = scores.metascore?.takeIf { it.isNotBlank() } ?: existing?.metascore,
        rottenTomatoes = scores.rottenTomatoesScore?.takeIf { it.isNotBlank() } ?: existing?.rottenTomatoes,
        rottenTomatoesUrl = scores.rottenTomatoesUrl?.takeIf { it.isNotBlank() } ?: existing?.rottenTomatoesUrl,
        createdAt = existing?.createdAt ?: now,
        updatedAt = now,
      ),
    )
  }

  private suspend fun prefetchSingleShowExternalRatings(show: Show) {
    val existing = localSource.showRatings.getById(show.traktId)
    if (existing != null &&
      !existing.imdb.isNullOrBlank() &&
      !existing.metascore.isNullOrBlank() &&
      !existing.rottenTomatoes.isNullOrBlank()
    ) {
      return
    }
    val scores = remoteSource.enricher.fetchExternalScores(
      isSeries = true,
      tmdbId = show.ids.tmdb.id,
      imdbId = show.ids.imdb.id,
      title = show.title,
      year = show.year,
      existingTmdbRating = show.rating,
    )
    if (!scores.hasAnyScore()) return
    val now = nowUtcMillis()
    localSource.showRatings.upsert(
      ShowRatings(
        idTrakt = show.traktId,
        trakt = scores.tmdbScore?.takeIf { it.isNotBlank() } ?: existing?.trakt,
        imdb = scores.imdbScore?.takeIf { it.isNotBlank() } ?: existing?.imdb,
        metascore = scores.metascore?.takeIf { it.isNotBlank() } ?: existing?.metascore,
        rottenTomatoes = scores.rottenTomatoesScore?.takeIf { it.isNotBlank() } ?: existing?.rottenTomatoes,
        rottenTomatoesUrl = scores.rottenTomatoesUrl?.takeIf { it.isNotBlank() } ?: existing?.rottenTomatoesUrl,
        createdAt = existing?.createdAt ?: now,
        updatedAt = now,
      ),
    )
  }

  suspend fun matchCandidateDuplicates(
    candidates: List<SearchCandidate>,
  ): List<Pair<Movie?, Show?>> = withContext(Dispatchers.IO) {
    if (candidates.isEmpty()) return@withContext emptyList()
    val hasMovies = candidates.any { it.mediaType != "series" }
    val hasShows = candidates.any { it.mediaType == "series" }

    val moviesByTmdb = HashMap<Long, MovieDb>()
    val moviesByImdb = HashMap<String, MovieDb>()
    val moviesByNormTitle = HashMap<String, MutableList<MovieDb>>()
    if (hasMovies) {
      val trackedMovies = (localSource.watchlistMovies.getAll() + localSource.myMovies.getAll())
        .distinctBy { it.idTrakt }
      for (m in trackedMovies) {
        if (m.idTmdb > 0L) moviesByTmdb[m.idTmdb] = m
        if (m.idImdb.isNotBlank()) moviesByImdb[m.idImdb] = m
        moviesByNormTitle.getOrPut(MovieMetadataEnricher.normalizeTitle(m.title)) { ArrayList(2) }.add(m)
      }
    }

    val showsByTmdb = HashMap<Long, ShowDb>()
    val showsByImdb = HashMap<String, ShowDb>()
    val showsByNormTitle = HashMap<String, MutableList<ShowDb>>()
    if (hasShows) {
      val trackedShows = (localSource.watchlistShows.getAll() + localSource.myShows.getAll())
        .distinctBy { it.idTrakt }
      for (s in trackedShows) {
        if (s.idTmdb > 0L) showsByTmdb[s.idTmdb] = s
        if (s.idImdb.isNotBlank()) showsByImdb[s.idImdb] = s
        showsByNormTitle.getOrPut(MovieMetadataEnricher.normalizeTitle(s.title)) { ArrayList(2) }.add(s)
      }
    }

    candidates.map { cand ->
      val candYear = cand.year.take(4).toIntOrNull()
      if (cand.mediaType == "series") {
        val hit = (if (cand.tmdbId > 0L) showsByTmdb[cand.tmdbId] else null)
          ?: (if (cand.imdbId.isNotBlank()) showsByImdb[cand.imdbId] else null)
          ?: showsByNormTitle[MovieMetadataEnricher.normalizeTitle(cand.title)]?.firstOrNull {
            candYear == null || it.year <= 0 || abs(it.year - candYear) <= 1
          }
        null to hit?.let { mappers.show.fromDatabase(it) }
      } else {
        val hit = (if (cand.tmdbId > 0L) moviesByTmdb[cand.tmdbId] else null)
          ?: (if (cand.imdbId.isNotBlank()) moviesByImdb[cand.imdbId] else null)
          ?: moviesByNormTitle[MovieMetadataEnricher.normalizeTitle(cand.title)]?.firstOrNull {
            candYear == null || it.year <= 0 || abs(it.year - candYear) <= 1
          }
        hit?.let { mappers.movie.fromDatabase(it) } to null
      }
    }
  }

  suspend fun checkDuplicateShow(candidate: SearchCandidate): Show? {
    if (candidate.tmdbId > 0L) {
      localSource.shows.getByTmdbId(candidate.tmdbId)?.let { ls ->
        if (localSource.watchlistShows.checkExists(ls.idTrakt) || localSource.myShows.checkExists(ls.idTrakt)) {
          return mappers.show.fromDatabase(ls)
        }
      }
    }
    if (candidate.imdbId.isNotBlank()) {
      localSource.shows.getById(candidate.imdbId)?.let { ls ->
        if (localSource.watchlistShows.checkExists(ls.idTrakt) || localSource.myShows.checkExists(ls.idTrakt)) {
          return mappers.show.fromDatabase(ls)
        }
      }
    }
    val norm = MovieMetadataEnricher.normalizeTitle(candidate.title)
    val candYear = candidate.year.take(4).toIntOrNull()
    val allExisting = localSource.watchlistShows.getAll() + localSource.myShows.getAll()
    val dup = allExisting.firstOrNull {
      MovieMetadataEnricher.normalizeTitle(it.title) == norm &&
        (candYear == null || it.year <= 0 || abs(it.year - candYear) <= 1)
    }
    return dup?.let { mappers.show.fromDatabase(it) }
  }

  suspend fun addSeriesCandidate(
    candidate: SearchCandidate,
    toWatchlist: Boolean,
  ): Show = withContext(Dispatchers.IO) {
    val existing = checkDuplicateShow(candidate)
    if (existing != null) return@withContext existing

    val yearInt = candidate.year.take(4).toIntOrNull() ?: 0
    val stubItem = ScrobMediaItem(
      tmdbId = candidate.tmdbId,
      imdbId = candidate.imdbId,
      type = "series",
      title = candidate.title,
      year = yearInt,
      overview = candidate.description,
      releaseDate = candidate.releaseDate,
      posterPath = candidate.posterUrl,
      genres = listOfNotNull(candidate.genre.takeIf { it.isNotBlank() }),
    )

    val show = ensureLocalShow(stubItem)
    transactions.withTransaction {
      if (toWatchlist) {
        localSource.watchlistShows.insert(WatchlistShow.fromTraktId(show.traktId, nowUtcMillis()))
        localSource.myShows.deleteById(show.traktId)
      } else {
        localSource.myShows.insert(listOf(MyShow.fromTraktId(show.traktId, nowUtcMillis(), nowUtcMillis(), 0L)))
        localSource.watchlistShows.deleteById(show.traktId)
      }
      localSource.archiveShows.deleteById(show.traktId)
    }
    bumpVersion()

    if (candidate.tmdbId > 0L && remoteSource.scrobConfig.isScrobConfigured) {
      bgScope.launch {
        runCatching {
          val detail = remoteSource.scrob.fetchShowDetail(candidate.tmdbId)
          val targetShow = if (detail != null) {
            val richShow = ensureLocalShow(detail.media)
            if (detail.seasons.isNotEmpty()) {
              syncShowSeasonsFromScrob(richShow, detail.seasons, mutableListOf())
            }
            richShow
          } else {
            show
          }
          prefetchSingleShowExternalRatings(targetShow)
          if (toWatchlist) {
            val wl = remoteSource.scrob.ensureShowboxdLists(useCachedIfAvailable = true).watchlist
              ?: remoteSource.scrob.ensureShowboxdLists(useCachedIfAvailable = false).watchlist
            if (wl != null) {
              remoteSource.scrob.addListItem(wl.id, candidate.tmdbId, "series")
            }
          }
          bumpVersion()
        }.onFailure { Timber.w(it, "Background Scrob add series sync failed") }
      }
    } else {
      bgScope.launch {
        runCatching {
          prefetchSingleShowExternalRatings(show)
          bumpVersion()
        }
      }
    }
    show
  }

  suspend fun checkDuplicateMovie(candidate: SearchCandidate): Movie? {
    if (candidate.tmdbId > 0L) {
      localSource.movies.getByTmdbId(candidate.tmdbId)?.let { lm ->
        if (localSource.watchlistMovies.checkExists(lm.idTrakt) || localSource.myMovies.checkExists(lm.idTrakt)) {
          return mappers.movie.fromDatabase(lm)
        }
      }
    }
    if (candidate.imdbId.isNotBlank()) {
      localSource.movies.getById(candidate.imdbId)?.let { lm ->
        if (localSource.watchlistMovies.checkExists(lm.idTrakt) || localSource.myMovies.checkExists(lm.idTrakt)) {
          return mappers.movie.fromDatabase(lm)
        }
      }
    }
    val norm = MovieMetadataEnricher.normalizeTitle(candidate.title)
    val candYear = candidate.year.take(4).toIntOrNull()
    val allExisting = localSource.watchlistMovies.getAll() + localSource.myMovies.getAll()
    val dup = allExisting.firstOrNull {
      MovieMetadataEnricher.normalizeTitle(it.title) == norm &&
        (candYear == null || it.year <= 0 || abs(it.year - candYear) <= 1)
    }
    return dup?.let { mappers.movie.fromDatabase(it) }
  }

  suspend fun addManualMovie(
    title: String,
    year: Int,
    releaseDate: String,
    priority: MoviePriority,
    genre: String = "",
    overview: String = "",
  ): Movie {
    val candidate = SearchCandidate(
      title = title.trim(),
      year = if (year > 1900) year.toString() else "",
      releaseDate = releaseDate.trim(),
      mediaType = "movie",
      genre = genre.trim(),
      source = "Manual",
      description = overview.trim(),
    )
    return addSearchCandidateToWatchlist(candidate, priority)
  }

  suspend fun addManualShow(
    title: String,
    year: Int,
    releaseDate: String,
    toWatchlist: Boolean,
  ): Show {
    val candidate = SearchCandidate(
      title = title.trim(),
      year = if (year > 1900) year.toString() else "",
      releaseDate = releaseDate.trim(),
      mediaType = "series",
      source = "Manual",
    )
    return addSeriesCandidate(candidate, toWatchlist)
  }

  // ---- Movie Watchlist Prioritizer (Browse / Tonight / Priority Changes) ----

  suspend fun loadWatchlistMovieEntries(forceRefreshMetadata: Boolean = false): List<WatchlistMovieEntry> =
    withContext(Dispatchers.IO) {
      val watchlist = localSource.watchlistMovies.getAll()
        .groupBy { it.idTrakt }
        .values
        .mapNotNull { rows -> rows.maxByOrNull { it.createdAt } }
        .map { mappers.movie.fromDatabase(it) }
      val ratingsMap = localSource.ratings.getAllByType("movie").associateBy { it.idTrakt }
      val posterByTmdb = localSource.movieImages.getAllByType(ImageType.POSTER.key).associateBy { it.idTmdb }
      val pinnedIds = remoteSource.scrobConfig.getPinnedTop5Ids().toSet()
      remoteSource.scrobConfig.pruneEmptyMetadataStubs()
      val cacheMap = remoteSource.scrobConfig.getMetadataCacheMap()
      val dbRatingsMap = localSource.movieRatings.getAll().associateBy { it.idTrakt }

      watchlist.map { movie ->
        val cachedPoster = posterByTmdb[movie.ids.tmdb.id]?.fileUrl.orEmpty()
        val enrichedRaw = remoteSource.enricher.getCachedOrFallback(
          cacheMap = cacheMap,
          tmdbId = movie.ids.tmdb.id.takeIf { it > 0L } ?: 0L,
          imdbId = movie.ids.imdb.id,
          title = movie.title,
          year = movie.year,
          releaseDateHint = movie.released?.toString().orEmpty(),
          genresHint = movie.genres,
          plotHint = movie.overview,
          posterHint = cachedPoster,
        )
        val dbRating = dbRatingsMap[movie.traktId]
        val enriched = if (dbRating != null) {
          enrichedRaw.copy(
            rtAudienceScore = enrichedRaw.rtAudienceScore.ifBlank { dbRating.rottenTomatoes.orEmpty() },
            rtUrl = enrichedRaw.rtUrl.ifBlank { dbRating.rottenTomatoesUrl.orEmpty() },
            imdbScore = enrichedRaw.imdbScore.ifBlank { dbRating.imdb.orEmpty() },
            tmdbScore = enrichedRaw.tmdbScore.ifBlank { dbRating.trakt.orEmpty() },
            metascore = enrichedRaw.metascore.ifBlank { dbRating.metascore.orEmpty() },
          )
        } else {
          enrichedRaw
        }
        val tmdbKey = movie.ids.tmdb.id
        val ratingHalf = ratingsMap[movie.traktId]?.rating?.let { it / 2f }
        WatchlistMovieEntry(
          movie = movie,
          priority = priorityByTmdbId[tmdbKey] ?: MoviePriority.UNPRIORITIZED,
          isHearted = favoriteKeys.contains(tmdbKey to "movie"),
          userRatingStars = ratingHalf,
          enriched = enriched,
          isPinnedTop5 = pinnedIds.contains(tmdbKey),
        )
      }.also { result ->
        if (!forceRefreshMetadata) {
          cachedWatchlistMovieEntries = result
          watchlistCacheDirty = false
          watchlistSnapshotChecked = true
          watchlistLoadedAtMs = System.currentTimeMillis()
          bgScope.launch {
            ShowboxdSnapshotStore.writeWatchlistMovies(remoteSource.scrobConfig.cacheDir, result)
          }
        }
        if (result.any { it.movie.overview.isBlank() || it.enriched.plot.isBlank() }) {
          triggerWatchlistMoviesDetailHydrationIfNeeded()
        }
      }
    }

  fun triggerWatchlistMoviesDetailHydrationIfNeeded() {
    synchronized(backfillLock) {
      if (watchlistPlotRepairJob?.isActive == true) return
      watchlistPlotRepairJob = bgScope.launch {
        runCatching { hydrateWatchlistMoviesDetails() }
          .onFailure {
            if (it !is kotlinx.coroutines.CancellationException) {
              Timber.w(it, "Watchlist movie hydration failed")
            }
          }
      }
    }
  }

  private suspend fun hydrateWatchlistMoviesDetails() {
    val wlRows = localSource.watchlistMovies.getAll().distinctBy { it.idTrakt }
    if (wlRows.isEmpty()) return
    val now = System.currentTimeMillis()
    val retryMs = 6L * 60L * 60L * 1000L
    val todayStr = LocalDate.now().toString()
    val cacheMap = remoteSource.scrobConfig.getMetadataCacheMap()
    val keysWithCachedPlot = cacheMap.entries.asSequence()
      .filter { it.value.optString("plot").isNotBlank() }
      .mapTo(HashSet()) { it.key }
    val missingCandidates = wlRows.filter { row ->
      (row.idTmdb > 0L || row.title.isNotBlank()) &&
        row.overview.isBlank() &&
        (now - (attemptedWatchlistPlotRepair[row.idTrakt] ?: 0L)) >= retryMs
    }
    val missing = sortWatchlistRowsForHydration(
      rows = missingCandidates,
      keysWithCachedPlot = keysWithCachedPlot,
      prioritiesByTmdb = priorityByTmdbId,
      todayStr = todayStr,
    ) { row ->
      remoteSource.enricher.cacheKeyFor(row.idTmdb, row.idImdb, row.title, row.year)
    }
    if (missing.isEmpty()) return
    val sem = Semaphore(16)
    for (chunk in missing.chunked(30)) {
      val moviesToUpsert = mutableListOf<MovieDb>()
      val postersToInsert = mutableListOf<MovieImage>()
      val cacheUpdates = mutableMapOf<String, org.json.JSONObject>()
      coroutineScope {
        chunk.map { row ->
          async {
            sem.withPermit {
              attemptedWatchlistPlotRepair[row.idTrakt] = System.currentTimeMillis()
              val quick = remoteSource.enricher.fetchQuickMovieDetails(
                tmdbId = row.idTmdb,
                title = row.title,
                year = row.year,
              ) ?: return@withPermit
              val newOverview = row.overview.ifBlank { quick.overview }
              val newGenres = row.genres.ifBlank { quick.genres.joinToString(",") }
              val newImdb = row.idImdb.ifBlank { quick.imdbId }
              val newReleased = row.released.ifBlank { quick.releaseDate }
              val newRuntime = if (row.runtime > 0) row.runtime else quick.runtime
              val newRating = if (row.rating > 0f) row.rating else quick.tmdbRating
              val updatedRow = row.copy(
                overview = newOverview,
                genres = newGenres,
                idImdb = newImdb,
                released = newReleased,
                runtime = newRuntime,
                rating = newRating,
                updatedAt = nowUtcMillis(),
              )
              if (updatedRow.copy(updatedAt = row.updatedAt) != row) {
                synchronized(moviesToUpsert) { moviesToUpsert.add(updatedRow) }
              }
              if (quick.posterUrl.isNotBlank() && row.idTmdb > 0L) {
                val existingImg = localSource.movieImages.getByMovieId(row.idTmdb, ImageType.POSTER.key)
                if (isImageMissingOrStale(existingImg?.fileUrl)) {
                  val poster = MovieImage(
                    idTmdb = row.idTmdb,
                    type = ImageType.POSTER.key,
                    fileUrl = quick.posterUrl,
                    source = ImageSource.CUSTOM.key,
                  )
                  synchronized(postersToInsert) { postersToInsert.add(poster) }
                }
              }
              if (quick.overview.isNotBlank()) {
                val key = remoteSource.enricher.cacheKeyFor(row.idTmdb, newImdb, row.title, row.year)
                val cached = cacheMap[key]
                if (cached != null && cached.optString("plot").isBlank()) {
                  val patched = org.json.JSONObject(cached.toString()).put("plot", quick.overview)
                  synchronized(cacheUpdates) { cacheUpdates[key] = patched }
                }
              }
            }
          }
        }.awaitAll()
      }
      if (moviesToUpsert.isNotEmpty() || postersToInsert.isNotEmpty()) {
        transactions.withTransaction {
          if (moviesToUpsert.isNotEmpty()) {
            localSource.movies.upsert(moviesToUpsert)
          }
          postersToInsert.forEach { localSource.movieImages.insertMovieImage(it) }
        }
      }
      if (cacheUpdates.isNotEmpty()) {
        remoteSource.scrobConfig.saveMetadataCacheEntries(cacheUpdates)
      }
      if (moviesToUpsert.isNotEmpty() || cacheUpdates.isNotEmpty()) {
        invalidateWatchlistMetadataCache()
      }
    }
  }

  fun triggerChristmasBackfill() {
    synchronized(backfillLock) {
      if (christmasBackfillJob?.isActive == true) return
      christmasBackfillJob = bgScope.launch {
        runCatching {
          val allMovies = (
            localSource.watchlistMovies.getAll() +
              localSource.myMovies.getAll() +
              localSource.archiveMovies.getAll()
            )
            .distinctBy { it.idTrakt }
            .map { mappers.movie.fromDatabase(it) }
          if (allMovies.isEmpty()) return@launch

          val existingVetMap = remoteSource.scrobConfig.getChristmasVetMap()
          val toVet = allMovies.filter { movie ->
            val hasPublicLookup = movie.ids.tmdb.id > 0L || movie.ids.imdb.id.isNotBlank() || movie.title.isNotBlank()
            if (!hasPublicLookup) return@filter false
            val key = remoteSource.enricher.cacheKeyFor(movie.ids.tmdb.id, movie.ids.imdb.id, movie.title, movie.year)
            !existingVetMap.containsKey(key)
          }
          if (toVet.isEmpty()) return@launch

          val sem = Semaphore(8)
          for (chunk in toVet.chunked(24)) {
            val chunkUpdates = mutableMapOf<String, Boolean>()
            coroutineScope {
              chunk.map { movie ->
                async {
                  sem.withPermit {
                    val vettedResult = remoteSource.enricher.vetChristmasFromPublicDbs(
                      tmdbId = movie.ids.tmdb.id,
                      imdbId = movie.ids.imdb.id,
                      title = movie.title,
                      year = movie.year,
                    ) ?: return@withPermit
                    val key = remoteSource.enricher.cacheKeyFor(
                      movie.ids.tmdb.id,
                      movie.ids.imdb.id,
                      movie.title,
                      movie.year,
                    )
                    synchronized(chunkUpdates) { chunkUpdates[key] = vettedResult }
                  }
                }
              }.awaitAll()
            }
            if (chunkUpdates.isNotEmpty()) {
              remoteSource.scrobConfig.saveChristmasVetEntries(chunkUpdates)
              invalidateWatchlistMetadataCache()
            }
          }
        }.onFailure { Timber.w(it, "Christmas metadata backfill failed") }
      }
    }
  }

  fun triggerAudienceScoreBackfill(
    service: AudienceRatingService = remoteSource.scrobConfig.audienceRatingService,
  ) {
    synchronized(backfillLock) {
      if (audienceBackfillJob?.isActive == true && audienceBackfillService == service) {
        return
      }
      audienceBackfillJob?.cancel()
      audienceBackfillService = service
      audienceBackfillJob = bgScope.launch {
        runCatching { backfillAudienceScores(service) }
          .onFailure { if (it !is kotlinx.coroutines.CancellationException) Timber.w(it, "Audience score backfill failed") }
      }
    }
  }

  private suspend fun backfillAudienceScores(service: AudienceRatingService) {
    val today = LocalDate.now()
    val retryCooldownMs = 6L * 60L * 60L * 1000L

    fun prioSortOrder(p: MoviePriority?): Int = when (p) {
      MoviePriority.HIGH -> 0
      MoviePriority.MEDIUM -> 1
      MoviePriority.LOW -> 2
      else -> 3
    }

    val watchlistMovies = localSource.watchlistMovies.getAll()
      .groupBy { it.idTrakt }
      .values
      .mapNotNull { rows -> rows.maxByOrNull { it.createdAt } }
      .map { mappers.movie.fromDatabase(it) }
      .sortedWith(
        compareBy<Movie> { prioSortOrder(priorityByTmdbId[it.ids.tmdb.id]) }
          .thenByDescending { it.year },
      )

    val historyMovies = localSource.myMovies.getAll()
      .groupBy { it.idTrakt }
      .values
      .mapNotNull { rows -> rows.maxByOrNull { it.updatedAt } }
      .map { mappers.movie.fromDatabase(it) }
      .sortedByDescending { it.updatedAt }

    val seenTraktIds = HashSet<Long>(watchlistMovies.size + historyMovies.size)
    val orderedMovies = ArrayList<Movie>(watchlistMovies.size + historyMovies.size)
    for (m in watchlistMovies) {
      if (seenTraktIds.add(m.traktId)) orderedMovies.add(m)
    }
    for (m in historyMovies) {
      if (seenTraktIds.add(m.traktId)) orderedMovies.add(m)
    }

    if (orderedMovies.isNotEmpty()) {
      val cacheMap = remoteSource.scrobConfig.getMetadataCacheMap()
      val dbRatingsMap = localSource.movieRatings.getAll().associateBy { it.idTrakt }.toMutableMap()
      val nowMs = System.currentTimeMillis()

      // First copy any scores already present in metadata cache into Room movies_ratings (zero network calls)
      var copiedFromCache = 0
      for (movie in orderedMovies) {
        val key = remoteSource.enricher.cacheKeyFor(movie.ids.tmdb.id, movie.ids.imdb.id, movie.title, movie.year)
        val cached = cacheMap[key] ?: continue
        val existing = dbRatingsMap[movie.traktId]
        val cRt = cached.optString("rtAudienceScore").trim().takeIf { it.isNotBlank() }
        val cRtUrl = cached.optString("rtUrl").trim().takeIf { it.isNotBlank() }
        val cImdb = cached.optString("imdbScore").trim().takeIf { it.isNotBlank() }
        val cTmdb = cached.optString("tmdbScore").trim().takeIf { it.isNotBlank() }
        val cMeta = cached.optString("metascore").trim().takeIf { it.isNotBlank() }
        val needsCopy = (cRt != null && existing?.rottenTomatoes.isNullOrBlank()) ||
          (cImdb != null && existing?.imdb.isNullOrBlank()) ||
          (cTmdb != null && existing?.trakt.isNullOrBlank()) ||
          (cMeta != null && existing?.metascore.isNullOrBlank())
        if (needsCopy) {
          val merged = MovieRatings(
            idTrakt = movie.traktId,
            trakt = existing?.trakt?.takeIf { it.isNotBlank() } ?: cTmdb,
            imdb = existing?.imdb?.takeIf { it.isNotBlank() } ?: cImdb,
            metascore = existing?.metascore?.takeIf { it.isNotBlank() } ?: cMeta,
            rottenTomatoes = existing?.rottenTomatoes?.takeIf { it.isNotBlank() } ?: cRt,
            rottenTomatoesUrl = existing?.rottenTomatoesUrl?.takeIf { it.isNotBlank() } ?: cRtUrl,
            createdAt = existing?.createdAt ?: nowMs,
            updatedAt = nowMs,
          )
          localSource.movieRatings.upsert(merged)
          dbRatingsMap[movie.traktId] = merged
          copiedFromCache++
        }
      }
      if (copiedFromCache > 0) {
        bumpVersion()
      }

      fun hasActiveScore(movie: Movie, cached: org.json.JSONObject?, db: MovieRatings?): Boolean =
        when (service) {
          AudienceRatingService.ROTTEN_TOMATOES ->
            !db?.rottenTomatoes.isNullOrBlank() ||
              !(cached?.optString("rtAudienceScore")?.trim()).isNullOrBlank()
          AudienceRatingService.IMDB ->
            !db?.imdb.isNullOrBlank() ||
              !(cached?.optString("imdbScore")?.trim()).isNullOrBlank()
          AudienceRatingService.TMDB ->
            movie.rating > 0f ||
              !db?.trakt.isNullOrBlank() ||
              !(cached?.optString("tmdbScore")?.trim()).isNullOrBlank()
          AudienceRatingService.METASCORE ->
            !db?.metascore.isNullOrBlank() ||
              !(cached?.optString("metascore")?.trim()).isNullOrBlank()
        }

      fun hasAllScores(cached: org.json.JSONObject?, db: MovieRatings?): Boolean {
        val hasImdb = !db?.imdb.isNullOrBlank() || !(cached?.optString("imdbScore")?.trim()).isNullOrBlank()
        val hasMeta = !db?.metascore.isNullOrBlank() || !(cached?.optString("metascore")?.trim()).isNullOrBlank()
        val hasRt = !db?.rottenTomatoes.isNullOrBlank() || !(cached?.optString("rtAudienceScore")?.trim()).isNullOrBlank()
        return hasImdb && hasMeta && hasRt
      }

      val candidates = orderedMovies
        .filter { movie ->
          val key = remoteSource.enricher.cacheKeyFor(movie.ids.tmdb.id, movie.ids.imdb.id, movie.title, movie.year)
          val cached = cacheMap[key]
          val db = dbRatingsMap[movie.traktId]
          val effectiveImdb = movie.ids.imdb.id.ifBlank { cached?.optString("imdbId").orEmpty() }
          val releasedOrHasImdb = (movie.year in 1901..today.year) ||
            (movie.year <= 0 && effectiveImdb.isNotBlank())
          val prevAttempt = attemptedAudienceBackfill[movie.traktId]
          val recentlyAttempted = prevAttempt != null && (nowMs - prevAttempt) < retryCooldownMs
          releasedOrHasImdb && !hasAllScores(cached, db) && !recentlyAttempted
        }
        .sortedBy { movie ->
          val key = remoteSource.enricher.cacheKeyFor(movie.ids.tmdb.id, movie.ids.imdb.id, movie.title, movie.year)
          if (!hasActiveScore(movie, cacheMap[key], dbRatingsMap[movie.traktId])) 0 else 1
        }
      if (candidates.isNotEmpty()) {
        val chunks = buildList {
          add(candidates.take(15))
          if (candidates.size > 15) {
            addAll(candidates.drop(15).chunked(30))
          }
        }

        val sem = Semaphore(8)
        for (chunk in chunks) {
          val cacheUpdates = mutableMapOf<String, org.json.JSONObject>()
          var dbUpdatedCount = 0
          coroutineScope {
            chunk.map { movie ->
              async {
                sem.withPermit {
                  val key = remoteSource.enricher.cacheKeyFor(movie.ids.tmdb.id, movie.ids.imdb.id, movie.title, movie.year)
                  val cached = cacheMap[key]
                  val effectiveImdb = movie.ids.imdb.id.ifBlank { cached?.optString("imdbId").orEmpty() }
                  val res = runCatching {
                    remoteSource.enricher.fetchExternalScores(
                      isSeries = false,
                      tmdbId = movie.ids.tmdb.id,
                      imdbId = effectiveImdb,
                      title = movie.title,
                      year = movie.year,
                      existingTmdbRating = movie.rating,
                    )
                  }.getOrNull()
                  attemptedAudienceBackfill[movie.traktId] = System.currentTimeMillis()
                  if (res == null || !res.hasAnyScore()) return@withPermit

                  val existing = dbRatingsMap[movie.traktId]
                  val now = nowUtcMillis()
                  localSource.movieRatings.upsert(
                    MovieRatings(
                      idTrakt = movie.traktId,
                      trakt = res.tmdbScore?.takeIf { it.isNotBlank() } ?: existing?.trakt,
                      imdb = res.imdbScore?.takeIf { it.isNotBlank() } ?: existing?.imdb,
                      metascore = res.metascore?.takeIf { it.isNotBlank() } ?: existing?.metascore,
                      rottenTomatoes = res.rottenTomatoesScore?.takeIf { it.isNotBlank() } ?: existing?.rottenTomatoes,
                      rottenTomatoesUrl = res.rottenTomatoesUrl?.takeIf { it.isNotBlank() } ?: existing?.rottenTomatoesUrl,
                      createdAt = existing?.createdAt ?: now,
                      updatedAt = now,
                    ),
                  )
                  synchronized(cacheUpdates) {
                    dbUpdatedCount++
                    if (cached != null) {
                      val patched = org.json.JSONObject(cached.toString())
                      res.tmdbScore?.takeIf { it.isNotBlank() }?.let { patched.put("tmdbScore", it) }
                      res.imdbScore?.takeIf { it.isNotBlank() }?.let { patched.put("imdbScore", it) }
                      res.metascore?.takeIf { it.isNotBlank() }?.let { patched.put("metascore", it) }
                      res.rottenTomatoesScore?.takeIf { it.isNotBlank() }?.let { patched.put("rtAudienceScore", it) }
                      res.rottenTomatoesUrl?.takeIf { it.isNotBlank() }?.let { patched.put("rtUrl", it) }
                      res.resolvedImdbId?.takeIf { it.isNotBlank() }?.let {
                        if (patched.optString("imdbId").isBlank()) patched.put("imdbId", it)
                      }
                      patched.put("updatedAt", now)
                      cacheUpdates[key] = patched
                    }
                  }
                }
              }
            }.awaitAll()
          }
          if (cacheUpdates.isNotEmpty()) {
            remoteSource.scrobConfig.saveMetadataCacheEntries(cacheUpdates)
          }
          if (dbUpdatedCount > 0 || cacheUpdates.isNotEmpty()) {
            bumpVersion()
          }
        }
      }
    }

    backfillShowAudienceScores(service, retryCooldownMs)
  }

  private suspend fun backfillShowAudienceScores(
    service: AudienceRatingService,
    retryCooldownMs: Long,
  ) {
    fun prioSortOrder(p: MoviePriority?): Int = when (p) {
      MoviePriority.HIGH -> 0
      MoviePriority.MEDIUM -> 1
      MoviePriority.LOW -> 2
      else -> 3
    }

    val watchlistShows = localSource.watchlistShows.getAll()
      .groupBy { it.idTrakt }
      .values
      .mapNotNull { rows -> rows.maxByOrNull { it.createdAt } }
      .map { mappers.show.fromDatabase(it) }
      .sortedWith(
        compareBy<Show> { prioSortOrder(showPriorityByTmdbId[it.ids.tmdb.id]) }
          .thenByDescending { it.year },
      )

    val myShows = localSource.myShows.getAll()
      .groupBy { it.idTrakt }
      .values
      .mapNotNull { rows -> rows.maxByOrNull { it.updatedAt } }
      .map { mappers.show.fromDatabase(it) }
      .sortedByDescending { it.updatedAt }

    val seasonRatings = localSource.ratings.getAllByType("season")
    val ratedShows = if (seasonRatings.isNotEmpty()) {
      val ratedSeasons = localSource.seasons.getAll(seasonRatings.map { it.idTrakt }.distinct())
      val ratedShowIds = ratedSeasons.map { it.idShowTrakt }.distinct()
      if (ratedShowIds.isNotEmpty()) {
        localSource.shows.getAll(ratedShowIds).map { mappers.show.fromDatabase(it) }
      } else {
        emptyList()
      }
    } else {
      emptyList()
    }

    val archiveShows = localSource.archiveShows.getAll()
      .distinctBy { it.idTrakt }
      .map { mappers.show.fromDatabase(it) }

    val seenShowIds = HashSet<Long>(watchlistShows.size + myShows.size + ratedShows.size + archiveShows.size)
    val orderedShows = ArrayList<Show>(watchlistShows.size + myShows.size + ratedShows.size + archiveShows.size)
    for (s in watchlistShows) if (seenShowIds.add(s.traktId)) orderedShows.add(s)
    for (s in myShows) if (seenShowIds.add(s.traktId)) orderedShows.add(s)
    for (s in ratedShows) if (seenShowIds.add(s.traktId)) orderedShows.add(s)
    for (s in archiveShows) if (seenShowIds.add(s.traktId)) orderedShows.add(s)
    if (orderedShows.isEmpty()) return

    val dbRatingsMap = localSource.showRatings.getAll().associateBy { it.idTrakt }.toMutableMap()
    val nowMs = System.currentTimeMillis()

    fun hasActiveScore(show: Show, db: ShowRatings?): Boolean =
      when (service) {
        AudienceRatingService.ROTTEN_TOMATOES -> !db?.rottenTomatoes.isNullOrBlank()
        AudienceRatingService.IMDB -> !db?.imdb.isNullOrBlank()
        AudienceRatingService.TMDB -> show.rating > 0f || !db?.trakt.isNullOrBlank()
        AudienceRatingService.METASCORE -> !db?.metascore.isNullOrBlank()
      }

    fun hasAllScores(db: ShowRatings?): Boolean =
      !db?.imdb.isNullOrBlank() &&
        !db?.metascore.isNullOrBlank() &&
        !db?.rottenTomatoes.isNullOrBlank()

    val candidates = orderedShows
      .filter { show ->
        val prevAttempt = attemptedShowAudienceBackfill[show.traktId]
        val recentlyAttempted = prevAttempt != null && (nowMs - prevAttempt) < retryCooldownMs
        !hasAllScores(dbRatingsMap[show.traktId]) && !recentlyAttempted
      }
      .sortedBy { show ->
        if (!hasActiveScore(show, dbRatingsMap[show.traktId])) 0 else 1
      }
    if (candidates.isEmpty()) return

    val chunks = buildList {
      add(candidates.take(15))
      if (candidates.size > 15) {
        addAll(candidates.drop(15).chunked(25))
      }
    }

    val sem = Semaphore(6)
    for (chunk in chunks) {
      var dbUpdatedCount = 0
      coroutineScope {
        chunk.map { show ->
          async {
            sem.withPermit {
              val res = runCatching {
                remoteSource.enricher.fetchExternalScores(
                  isSeries = true,
                  tmdbId = show.ids.tmdb.id,
                  imdbId = show.ids.imdb.id,
                  title = show.title,
                  year = show.year,
                  existingTmdbRating = show.rating,
                )
              }.getOrNull()
              attemptedShowAudienceBackfill[show.traktId] = System.currentTimeMillis()
              if (res == null || !res.hasAnyScore()) return@withPermit

              val existing = dbRatingsMap[show.traktId]
              val now = nowUtcMillis()
              val updatedRow = ShowRatings(
                idTrakt = show.traktId,
                trakt = res.tmdbScore?.takeIf { it.isNotBlank() } ?: existing?.trakt,
                imdb = res.imdbScore?.takeIf { it.isNotBlank() } ?: existing?.imdb,
                metascore = res.metascore?.takeIf { it.isNotBlank() } ?: existing?.metascore,
                rottenTomatoes = res.rottenTomatoesScore?.takeIf { it.isNotBlank() } ?: existing?.rottenTomatoes,
                rottenTomatoesUrl = res.rottenTomatoesUrl?.takeIf { it.isNotBlank() } ?: existing?.rottenTomatoesUrl,
                createdAt = existing?.createdAt ?: now,
                updatedAt = now,
              )
              localSource.showRatings.upsert(updatedRow)
              synchronized(dbRatingsMap) {
                dbRatingsMap[show.traktId] = updatedRow
                dbUpdatedCount++
              }
            }
          }
        }.awaitAll()
      }
      if (dbUpdatedCount > 0) {
        bumpVersion()
      }
    }
  }

  fun toggleTop5Pin(tmdbId: Long): Boolean {
    val nowPinned = remoteSource.scrobConfig.togglePinnedTop5(tmdbId)
    val pinnedSet = remoteSource.scrobConfig.getPinnedTop5Ids().toSet()
    cachedWatchlistMovieEntries?.let { existing ->
      val updated = existing.map { entry ->
        val shouldPin = pinnedSet.contains(entry.movie.ids.tmdb.id)
        if (entry.isPinnedTop5 == shouldPin) entry else entry.copy(isPinnedTop5 = shouldPin)
      }
      cachedWatchlistMovieEntries = updated
      bgScope.launch {
        ShowboxdSnapshotStore.writeWatchlistMovies(remoteSource.scrobConfig.cacheDir, updated)
      }
    }
    if (tmdbId > 0L && remoteSource.scrobConfig.isScrobConfigured) {
      bgScope.launch {
        runCatching { remoteSource.scrob.setPinned(tmdbId, nowPinned) }
          .onFailure { Timber.w(it, "Background Scrob pin sync failed") }
      }
    }
    return nowPinned
  }

  fun getPinnedShowIds(): Set<Long> = remoteSource.scrobConfig.getPinnedShowIds().toSet()

  fun togglePinnedShow(tmdbId: Long): Boolean {
    val nowPinned = remoteSource.scrobConfig.togglePinnedShow(tmdbId)
    bumpVersion()
    if (tmdbId > 0L && remoteSource.scrobConfig.isScrobConfigured) {
      bgScope.launch {
        runCatching { remoteSource.scrob.setPinned(tmdbId, nowPinned, mediaType = "series") }
          .onFailure { Timber.w(it, "Background Scrob show pin sync failed") }
      }
    }
    return nowPinned
  }

  fun triggerWatchlistShowsDetailHydrationIfNeeded() {
    if (!remoteSource.scrobConfig.isScrobConfigured) return
    synchronized(backfillLock) {
      if (showOverviewHydrationJob?.isActive == true) return
      showOverviewHydrationJob = bgScope.launch {
        runCatching { hydrateWatchlistShowsDetails() }
          .onFailure { if (it !is kotlinx.coroutines.CancellationException) Timber.w(it, "Watchlist show hydration failed") }
      }
    }
  }

  private suspend fun hydrateWatchlistShowsDetails() {
    val wlShows = localSource.watchlistShows.getAll()
    val missing = wlShows.filter { it.idTmdb > 0L && (it.overview.isBlank() || it.genres.isBlank()) }
    if (missing.isEmpty()) return
    val sem = Semaphore(6)
    for (chunk in missing.chunked(20)) {
      var updated = 0
      coroutineScope {
        chunk.map { s ->
          async {
            sem.withPermit {
              val detail = runCatching { remoteSource.scrob.fetchShowDetail(s.idTmdb) }.getOrNull() ?: return@withPermit
              ensureLocalShow(detail.media)
              if (detail.media.overview.isNotBlank() || detail.media.genres.isNotEmpty()) {
                updated++
              }
            }
          }
        }.awaitAll()
      }
      if (updated > 0) bumpVersion()
    }
  }

  fun buildTonightTop5(entries: List<WatchlistMovieEntry>): List<WatchlistMovieEntry> {
    val savedIds = remoteSource.scrobConfig.getTonightTop5Ids()
    val picked = selectTonightTop5(entries, savedIds, LocalDate.now().month)
    val newIds = picked.map { it.movie.ids.tmdb.id }.filter { it > 0L }
    if (newIds.isNotEmpty() && newIds != savedIds) {
      remoteSource.scrobConfig.setTonightTop5Ids(newIds)
    }
    return picked
  }

  fun shuffleTonightTop5(entries: List<WatchlistMovieEntry>): List<WatchlistMovieEntry> {
    val watchNow = entries.filter { it.isWatchNow }
    if (watchNow.isEmpty()) return emptyList()

    val prevIds = remoteSource.scrobConfig.getTonightTop5Ids().toSet()
    val picked = mutableListOf<WatchlistMovieEntry>()

    val highAll = watchNow.filter { it.priority == MoviePriority.HIGH }
    val primaryPool = if (highAll.size >= 5) highAll else watchNow
    val unseenPrimary = primaryPool.filter { it.movie.ids.tmdb.id !in prevIds }
    val drawPool = (if (unseenPrimary.size >= 5) unseenPrimary else primaryPool).shuffled().toMutableList()
    while (picked.size < 5 && drawPool.isNotEmpty()) {
      picked.add(drawPool.removeAt(0))
    }
    if (picked.size < 5) {
      val extras = watchNow
        .filter { c -> picked.none { it.movie.traktId == c.movie.traktId } }
        .shuffled()
      for (extra in extras) {
        if (picked.size >= 5) break
        picked.add(extra)
      }
    }

    val nowMonth = LocalDate.now().month
    if (nowMonth == Month.OCTOBER || nowMonth == Month.DECEMBER) {
      if (picked.none { isSeasonalMatch(it, nowMonth) }) {
        val seasonalHigh = watchNow
          .filter { it.priority == MoviePriority.HIGH && isSeasonalMatch(it, nowMonth) && picked.none { p -> p.movie.traktId == it.movie.traktId } }
          .randomOrNull()
        if (seasonalHigh != null) {
          if (picked.size >= 5) {
            picked[picked.lastIndex] = seasonalHigh
          } else {
            picked.add(seasonalHigh)
          }
        }
      }
    }

    val newIds = picked.map { it.movie.ids.tmdb.id }.filter { it > 0L }
    remoteSource.scrobConfig.setTonightTop5Ids(newIds)
    return picked
  }

  fun pickRandomTonightMovie(
    entries: List<WatchlistMovieEntry>,
    fromTop5Only: Boolean,
    excludeTraktId: Long? = null,
    rollCount: Int = 0,
  ): WatchlistMovieEntry? {
    val top5 = buildTonightTop5(entries)
    val pool = if (fromTop5Only) {
      top5
    } else {
      entries.filter { it.priority == MoviePriority.HIGH && it.isWatchNow }
    }
    val candidates = pool.filter { it.movie.traktId != excludeTraktId }.ifEmpty { pool }
    if (candidates.isEmpty()) return null

    // Seasonal guarantee: in October (Halloween/Horror/Thriller) and December (Christmas),
    // feature at least one seasonal High-priority film during random selection.
    val nowMonth = LocalDate.now().month
    if (nowMonth == Month.OCTOBER || nowMonth == Month.DECEMBER) {
      val seasonalPool = candidates.filter { isSeasonalMatch(it, nowMonth) }
      if (seasonalPool.isNotEmpty() && rollCount % 2 == 0) {
        return seasonalPool.random()
      }
    }
    return candidates.random()
  }

  fun isSeasonalMatch(entry: WatchlistMovieEntry, month: Month = LocalDate.now().month): Boolean =
    isSeasonalEntryMatch(entry, month)

  suspend fun applyPriorityChange(
    movie: Movie,
    newPriority: MoviePriority,
  ) = withContext(Dispatchers.IO) {
    val tmdbId = movie.ids.tmdb.id
    var unpinnedInChange = false
    when (newPriority) {
      MoviePriority.WONT_WATCH -> {
        // Simply remove from watchlist — do NOT archive or keep any record
        localSource.watchlistMovies.deleteById(movie.traktId)
        setPrioritiesAndPersist(priorityByTmdbId - tmdbId)
        val currentPinned = remoteSource.scrobConfig.getPinnedTop5Ids()
        if (tmdbId > 0L && currentPinned.contains(tmdbId)) {
          remoteSource.scrobConfig.setPinnedTop5Ids(currentPinned - tmdbId)
          unpinnedInChange = true
        }
      }
      MoviePriority.COMPLETED -> {
        val completedAtMs = nowUtcMillis()
        transactions.withTransaction {
          localSource.myMovies.deleteById(movie.traktId)
          localSource.myMovies.insert(listOf(MyMovie.fromTraktId(movie.traktId, completedAtMs)))
          localSource.watchlistMovies.deleteById(movie.traktId)
        }
        setPrioritiesAndPersist(priorityByTmdbId - tmdbId)
        val currentPinned = remoteSource.scrobConfig.getPinnedTop5Ids()
        if (tmdbId > 0L && currentPinned.contains(tmdbId)) {
          remoteSource.scrobConfig.setPinnedTop5Ids(currentPinned - tmdbId)
          unpinnedInChange = true
        }
        notifyMovieCompletedIfUnrated(movie, completedAtMs)
      }
      MoviePriority.HIGH, MoviePriority.MEDIUM, MoviePriority.LOW -> {
        transactions.withTransaction {
          if (!localSource.watchlistMovies.checkExists(movie.traktId)) {
            localSource.watchlistMovies.insert(WatchlistMovie.fromTraktId(movie.traktId, nowUtcMillis()))
          }
          localSource.myMovies.deleteById(movie.traktId)
          localSource.archiveMovies.deleteById(movie.traktId)
        }
        setPrioritiesAndPersist(priorityByTmdbId + (tmdbId to newPriority))
      }
      MoviePriority.UNPRIORITIZED -> {
        setPrioritiesAndPersist(priorityByTmdbId + (tmdbId to newPriority))
      }
    }
    bumpVersion()

    if (tmdbId > 0L && remoteSource.scrobConfig.isScrobConfigured) {
      bgScope.launch {
        runCatching { remoteSource.scrob.setMoviePriority(tmdbId, newPriority) }
          .onFailure { Timber.w(it, "Background Scrob priority sync failed") }
        if (unpinnedInChange) {
          runCatching { remoteSource.scrob.setPinned(tmdbId, false) }
            .onFailure { Timber.w(it, "Background Scrob unpin sync failed") }
        }
      }
    }
  }

  suspend fun loadUnprioritizedWatchlistShows(): List<UnprioritizedShowEntry> =
    withContext(Dispatchers.IO) {
      val myShowIds = localSource.myShows.getAllTraktIds().toHashSet()
      val archiveIds = localSource.archiveShows.getAllTraktIds().toHashSet()
      val wlShows = localSource.watchlistShows.getAll()
        .distinctBy { it.idTrakt }
        .filter { !myShowIds.contains(it.idTrakt) && !archiveIds.contains(it.idTrakt) }
        .map { mappers.show.fromDatabase(it) }
        .filter { getShowPriorityForTmdb(it.ids.tmdb.id) == MoviePriority.UNPRIORITIZED }
        .sortedBy { it.title.lowercase() }
      if (wlShows.isEmpty()) return@withContext emptyList()
      val showPosterByTmdb = localSource.showImages.getAllByType(ImageType.POSTER.key).associateBy { it.idTmdb }
      val dbShowRatings = localSource.showRatings.getAll().associateBy { it.idTrakt }
      val audienceService = remoteSource.scrobConfig.audienceRatingService
      wlShows.map { show ->
        val posterUrl = showPosterByTmdb[show.ids.tmdb.id]?.let { mappers.image.fromDatabase(it).fullFileUrl }.orEmpty()
        val dbExt = dbShowRatings[show.traktId]
        val audienceScore = when (audienceService) {
          AudienceRatingService.ROTTEN_TOMATOES -> dbExt?.rottenTomatoes?.trim().orEmpty()
          AudienceRatingService.IMDB -> dbExt?.imdb?.trim().orEmpty()
          AudienceRatingService.TMDB -> dbExt?.trakt?.trim().orEmpty().ifBlank {
            if (show.rating > 0f) String.format(Locale.ENGLISH, "%.1f", show.rating) else ""
          }
          AudienceRatingService.METASCORE -> dbExt?.metascore?.trim().orEmpty()
        }.takeIf { it.isNotBlank() }
        UnprioritizedShowEntry(show = show, posterUrl = posterUrl, audienceScore = audienceScore)
      }
    }

  suspend fun applyShowPriorityChange(
    show: Show,
    newPriority: MoviePriority,
  ) = withContext(Dispatchers.IO) {
    val tmdbId = show.ids.tmdb.id
    val inMyShows = localSource.myShows.checkExists(show.traktId)
    val inWatchlist = localSource.watchlistShows.checkExists(show.traktId)
    var addedToWatchlist = false
    when (newPriority) {
      MoviePriority.HIGH, MoviePriority.MEDIUM, MoviePriority.LOW -> {
        if (!inMyShows && !inWatchlist) {
          localSource.watchlistShows.insert(WatchlistShow.fromTraktId(show.traktId, nowUtcMillis()))
          addedToWatchlist = true
        }
        if (tmdbId > 0L) {
          setShowPrioritiesAndPersist(showPriorityByTmdbId + (tmdbId to newPriority))
          remoteSource.scrobConfig.removeNotifiedKey("unprio_shows", tmdbId.toString())
        }
        remoteSource.scrobConfig.removeNotifiedKey("unprio_shows", "trakt:${show.traktId}")
      }
      MoviePriority.WONT_WATCH -> {
        localSource.watchlistShows.deleteById(show.traktId)
        if (tmdbId > 0L) {
          setShowPrioritiesAndPersist(showPriorityByTmdbId - tmdbId)
          remoteSource.scrobConfig.removeNotifiedKey("unprio_shows", tmdbId.toString())
        }
        remoteSource.scrobConfig.removeNotifiedKey("unprio_shows", "trakt:${show.traktId}")
      }
      MoviePriority.UNPRIORITIZED, MoviePriority.COMPLETED -> {
        if (tmdbId > 0L) {
          setShowPrioritiesAndPersist(showPriorityByTmdbId - tmdbId)
        }
      }
    }
    bumpVersion()

    if (tmdbId > 0L && remoteSource.scrobConfig.isScrobConfigured) {
      bgScope.launch {
        runCatching { remoteSource.scrob.setShowPriority(tmdbId, newPriority, addToWatchlist = addedToWatchlist) }
          .onFailure { Timber.w(it, "Background Scrob show priority sync failed") }
      }
    }
  }

  // ---- Ratings, Hearts, Sunrise Date & Series Completion ----

  fun roundToHalfStarInt(stars: Float): Int = roundStarsToTenScale(stars)

  suspend fun saveLocalMovieRating(movie: Movie, stars: Float, ratedAt: ZonedDateTime = nowUtc()) {
    localSource.ratings.replace(
      mappers.userRatings.toDatabaseMovie(movie, roundToHalfStarInt(stars), ratedAt),
    )
  }

  suspend fun saveLocalShowRating(show: Show, stars: Float, ratedAt: ZonedDateTime = nowUtc()) {
    localSource.ratings.replace(
      mappers.userRatings.toDatabaseShow(show, roundToHalfStarInt(stars), ratedAt),
    )
  }

  suspend fun rateAndHeartMovie(
    movie: Movie,
    stars: Float,
    hearted: Boolean,
    watchedAt: ZonedDateTime,
    updateWatchDate: Boolean = true,
    replaceExistingWatchDate: Boolean = false,
  ) = withContext(Dispatchers.IO) {
    val starsInt = roundToHalfStarInt(stars)
    val existingRating = localSource.ratings.getAllByType(listOf(movie.traktId), "movie").firstOrNull()
    val effectiveRatedAt = if (updateWatchDate) watchedAt else (existingRating?.ratedAt ?: watchedAt)
    if (starsInt > 0) {
      localSource.ratings.replace(mappers.userRatings.toDatabaseMovie(movie, starsInt, effectiveRatedAt))
      dismissMovieRatePrompt(movie.ids.tmdb.id, movie.traktId)
    }
    val alreadyMyMovie = localSource.myMovies.checkExists(movie.traktId)
    if (updateWatchDate || !alreadyMyMovie) {
      transactions.withTransaction {
        localSource.myMovies.deleteById(movie.traktId)
        localSource.myMovies.insert(listOf(MyMovie.fromTraktId(movie.traktId, effectiveRatedAt.toInstant().toEpochMilli())))
        localSource.watchlistMovies.deleteById(movie.traktId)
      }
    }

    val tmdbId = movie.ids.tmdb.id
    if (tmdbId > 0L) {
      setFavoritesAndPersist(if (hearted) favoriteKeys + (tmdbId to "movie") else favoriteKeys - (tmdbId to "movie"))
    }
    bumpVersion()

    if (tmdbId > 0L && remoteSource.scrobConfig.isScrobConfigured) {
      val watchedIso = effectiveRatedAt.toInstant().toString()
      val shouldPostHistory = updateWatchDate || !alreadyMyMovie
      bgScope.launch {
        syncMutex.withLock {
          if (replaceExistingWatchDate && alreadyMyMovie) {
            runCatching { remoteSource.scrob.deleteHistoryItem(tmdbId = tmdbId, mediaType = "movie") }
          }
          if (shouldPostHistory) {
            runCatching { remoteSource.scrob.postHistory(tmdbId = tmdbId, mediaType = "movie", watchedAtIso = watchedIso) }
          }
          runCatching { remoteSource.scrob.postRatingStars("movie", tmdbId, starsInt / 2f) }
          runCatching { remoteSource.scrob.setHearted(tmdbId, "movie", hearted) }
        }
      }
    }
  }

  fun deleteMovieHistoryInBackground(tmdbId: Long) {
    if (tmdbId <= 0L || !remoteSource.scrobConfig.isScrobConfigured) return
    bgScope.launch {
      syncMutex.withLock {
        runCatching {
          remoteSource.scrob.deleteHistoryItem(tmdbId = tmdbId, mediaType = "movie")
        }.onFailure { Timber.w(it, "Failed to push unwatched movie $tmdbId to Scrob") }
      }
    }
  }

  suspend fun rateAndHeartSeason(
    show: Show,
    season: Season,
    stars: Float,
    hearted: Boolean,
    ratedAt: ZonedDateTime = nowUtc(),
    updateSeasonWatchDate: Boolean = false,
  ) = withContext(Dispatchers.IO) {
    val starsInt = roundToHalfStarInt(stars)
    if (starsInt > 0) {
      localSource.ratings.replace(mappers.userRatings.toDatabaseSeason(season, starsInt, ratedAt))
      dismissSeasonRatePrompt(show.ids.tmdb.id, show.traktId, season.number)
    }
    var seasonEpsForSync: List<com.michaldrabik.data_local.database.model.Episode> = emptyList()
    var allSeasonEpsWatched = false
    if (updateSeasonWatchDate) {
      val seasonEps = localSource.episodes.getAllForSeason(season.ids.trakt.id)
      val watchedEps = seasonEps.filter { it.isWatched }
      allSeasonEpsWatched = seasonEps.isNotEmpty() && watchedEps.size == seasonEps.size
      seasonEpsForSync = watchedEps
      val updatedEps = watchedEps.map { it.copy(lastWatchedAt = ratedAt) }
      if (updatedEps.isNotEmpty()) {
        localSource.episodes.upsertChunked(updatedEps)
      }
    }
    val tmdbId = show.ids.tmdb.id
    if (tmdbId > 0L) {
      setFavoritesAndPersist(if (hearted) favoriteKeys + (tmdbId to "series") else favoriteKeys - (tmdbId to "series"))
    }
    bumpVersion()

    if (tmdbId > 0L && remoteSource.scrobConfig.isScrobConfigured) {
      val watchedIso = ratedAt.toInstant().toString()
      bgScope.launch {
        syncMutex.withLock {
          if (updateSeasonWatchDate) {
            if (allSeasonEpsWatched && seasonEpsForSync.isNotEmpty()) {
              runCatching { remoteSource.scrob.deleteSeasonWatched(tmdbId, season.number) }
              runCatching {
                remoteSource.scrob.postSeasonWatched(
                  seriesTmdbId = tmdbId,
                  seasonNumber = season.number,
                  watchedAtIso = watchedIso,
                )
              }.onFailure { Timber.w(it, "Failed to update season watch date on Scrob") }
            } else {
              for (ep in seasonEpsForSync) {
                runCatching {
                  remoteSource.scrob.deleteEpisodeWatched(tmdbId, ep.seasonNumber, ep.episodeNumber)
                }
                runCatching {
                  remoteSource.scrob.postHistory(
                    tmdbId = tmdbId,
                    mediaType = "episode",
                    watchedAtIso = watchedIso,
                    seriesTmdbId = tmdbId,
                    seasonNumber = ep.seasonNumber,
                    episodeNumber = ep.episodeNumber,
                  )
                }
              }
            }
          }
          runCatching {
            remoteSource.scrob.postRatingStars("series", tmdbId, starsInt / 2f, seasonNumber = season.number)
          }
          runCatching { remoteSource.scrob.setHearted(tmdbId, "series", hearted) }
        }
      }
    }
  }

  suspend fun toggleHeart(tmdbId: Long, mediaType: String): Boolean = withContext(Dispatchers.IO) {
    val next = !isHearted(tmdbId, mediaType)
    if (tmdbId > 0L) {
      setFavoritesAndPersist(if (next) favoriteKeys + (tmdbId to mediaType) else favoriteKeys - (tmdbId to mediaType))
    }
    bumpVersion()

    if (tmdbId > 0L && remoteSource.scrobConfig.isScrobConfigured) {
      bgScope.launch {
        runCatching { remoteSource.scrob.setHearted(tmdbId, mediaType, next) }
      }
    }
    next
  }

  suspend fun loadShowSeasonRatingsSummary(showTraktIds: List<Long>): Map<Long, ShowSeasonRatingSummary> =
    withContext(Dispatchers.IO) {
      if (showTraktIds.isEmpty()) return@withContext emptyMap()
      val showsMap = localSource.shows.getAll(showTraktIds).associateBy { it.idTrakt }
      val allSeasons = localSource.seasons.getAllByShowsIdsChunk(showTraktIds).groupBy { it.idShowTrakt }
      val seasonRatings = localSource.ratings.getAllByType("season").associateBy { it.idTrakt }

      buildMap {
        for (showId in showTraktIds) {
          val seasons = allSeasons[showId].orEmpty().filter { it.seasonNumber > 0 }
          val ratedMap = linkedMapOf<Int, Float>()
          for (s in seasons.sortedBy { it.seasonNumber }) {
            val r = seasonRatings[s.idTrakt]
            if (r != null && r.rating > 0) {
              ratedMap[s.seasonNumber] = r.rating / 2f
            }
          }
          val showDb = showsMap[showId]
          val status = ShowStatus.fromKey(showDb?.status)
          val allSeasonsWatched = seasons.isNotEmpty() && seasons.all { it.isWatched }
          val isComplete = allSeasonsWatched && (status == ShowStatus.ENDED || status == ShowStatus.CANCELED || ratedMap.size == seasons.size)
          val avg = if (isComplete && ratedMap.isNotEmpty()) {
            ((ratedMap.values.average() * 10.0).roundToInt() / 10.0).toFloat()
          } else {
            null
          }
          put(
            showId,
            ShowSeasonRatingSummary(
              showTraktId = showId,
              seasonRatings = ratedMap,
              isSeriesComplete = isComplete,
              seriesAverageStars = avg,
            ),
          )
        }
      }
    }

  // ---- Master Diary (Movies + TV Seasons, Chronological, Mixed) ----

  suspend fun loadMasterDiaryEntries(filter: DiaryFilter = DiaryFilter.ALL): List<DiaryEntry> =
    withContext(Dispatchers.IO) {
      val out = mutableListOf<DiaryEntry>()
      val localZone = ZoneId.systemDefault()
      val today = LocalDate.now()

      if (filter == DiaryFilter.ALL || filter == DiaryFilter.MOVIES) {
        val myMovies = localSource.myMovies.getAll()
          .groupBy { it.idTrakt }
          .values
          .mapNotNull { rows -> rows.maxByOrNull { it.createdAt } }
          .map { mappers.movie.fromDatabase(it) }
        val movieRatings = localSource.ratings.getAllByType("movie").associateBy { it.idTrakt }
        val dbExternalRatings = localSource.movieRatings.getAll().associateBy { it.idTrakt }
        val audienceService = remoteSource.scrobConfig.audienceRatingService
        val moviePosterByTmdb = localSource.movieImages.getAllByType(ImageType.POSTER.key).associateBy { it.idTmdb }
        val metadataCache = remoteSource.scrobConfig.getMetadataCacheMap()
        val seenMovieDateKeys = HashSet<Pair<Long, LocalDate>>(myMovies.size)
        for (movie in myMovies.sortedByDescending { it.createdAt }) {
          val r = movieRatings[movie.traktId]
          val watchedMs = movie.createdAt.takeIf { it > 0L }
            ?: movie.updatedAt.takeIf { it > 0L }
            ?: r?.ratedAt?.toInstant()?.toEpochMilli()
            ?: nowUtcMillis()
          val watchedZdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(watchedMs), localZone)
          val dedupKey = (if (movie.ids.tmdb.id > 0L) movie.ids.tmdb.id else movie.traktId) to watchedZdt.toLocalDate()
          if (!seenMovieDateKeys.add(dedupKey)) continue
          val posterUrl = resolveMoviePosterFromMaps(movie, moviePosterByTmdb, metadataCache)
          val enriched = remoteSource.enricher.getCachedOrFallback(
            cacheMap = metadataCache,
            tmdbId = movie.ids.tmdb.id,
            imdbId = movie.ids.imdb.id,
            title = movie.title,
            year = movie.year,
          )
          val dbExt = dbExternalRatings[movie.traktId]
          val audienceScore = MovieMetadataEnricher.resolveAudienceScore(
            service = audienceService,
            enriched = enriched,
            fallbackTmdbRating = movie.rating,
            fallbackImdb = dbExt?.imdb,
            fallbackMeta = dbExt?.metascore,
            fallbackRt = dbExt?.rottenTomatoes,
          ).takeIf { it.isNotBlank() }
          out.add(
            DiaryEntry(
              id = "movie:${movie.traktId}",
              type = DiaryEntryType.MOVIE,
              title = movie.title,
              subtitle = if (movie.year > 0) "${movie.year} · Film" else "Film",
              year = movie.year,
              watchedAt = watchedZdt,
              ratingStars = r?.rating?.let { it / 2f },
              isHearted = favoriteKeys.contains(movie.ids.tmdb.id to "movie"),
              posterUrl = posterUrl,
              movie = movie,
              audienceScore = audienceScore,
            ),
          )
        }
      }

      if (filter == DiaryFilter.ALL || filter == DiaryFilter.SHOWS) {
        val seasonRatings = localSource.ratings.getAllByType("season").associateBy { it.idTrakt }
        val watchedSeasons = localSource.seasons.getAllWatched()
        val ratedOrWatchedSeasons = (watchedSeasons + localSource.seasons.getAll(seasonRatings.keys.toList()))
          .distinctBy { it.idTrakt }
          .filter { it.seasonNumber > 0 }

        val showIds = ratedOrWatchedSeasons.map { it.idShowTrakt }.distinct()
        val showsMap = if (showIds.isNotEmpty()) {
          localSource.shows.getAll(showIds).map { mappers.show.fromDatabase(it) }.associateBy { it.traktId }
        } else {
          emptyMap()
        }
        val showPosterByTmdb = localSource.showImages.getAllByType(ImageType.POSTER.key).associateBy { it.idTmdb }
        val dbShowRatings = localSource.showRatings.getAll().associateBy { it.idTrakt }
        val audienceService = remoteSource.scrobConfig.audienceRatingService
        val episodesBySeasonId = if (showIds.isNotEmpty()) {
          localSource.episodes.getAllByShowsIdsChunk(showIds).groupBy { it.idSeason }
        } else {
          emptyMap()
        }
        val allShowSeasonsByShow = if (showIds.isNotEmpty()) {
          localSource.seasons.getAllByShowsIdsChunk(showIds).groupBy { it.idShowTrakt }
        } else {
          emptyMap()
        }
        val seriesSummaries = buildMap<Long, Float?> {
          for (showId in showIds) {
            val show = showsMap[showId] ?: continue
            val seasons = allShowSeasonsByShow[showId].orEmpty().filter { it.seasonNumber > 0 }
            if (seasons.isEmpty()) continue
            var sum = 0.0
            var ratedCount = 0
            for (s in seasons) {
              val r = seasonRatings[s.idTrakt]
              if (r != null && r.rating > 0) {
                sum += (r.rating / 2f)
                ratedCount++
              }
            }
            val allWatched = seasons.all { s ->
              val eps = episodesBySeasonId[s.idTrakt].orEmpty()
              isSeasonCompletedAndEnded(s, eps, today)
            }
            val isComplete = allWatched &&
              (show.status == ShowStatus.ENDED || show.status == ShowStatus.CANCELED || ratedCount == seasons.size)
            val avg = if (isComplete && ratedCount > 0) {
              (((sum / ratedCount) * 10.0).roundToInt() / 10.0).toFloat()
            } else {
              null
            }
            put(showId, avg)
          }
        }
        val seasonsToUnwatch = mutableListOf<SeasonDb>()

        for (seasonDb in ratedOrWatchedSeasons) {
          val show = showsMap[seasonDb.idShowTrakt] ?: continue
          val episodes = episodesBySeasonId[seasonDb.idTrakt].orEmpty()
          if (!isSeasonCompletedAndEnded(seasonDb, episodes, today)) {
            if (seasonDb.isWatched) {
              seasonsToUnwatch.add(seasonDb.copy(isWatched = false))
            }
            continue
          }
          val r = seasonRatings[seasonDb.idTrakt]
          val latestEpMs = episodes.mapNotNull { it.lastWatchedAt?.toInstant()?.toEpochMilli() }.maxOrNull()
          val watchedZdt = latestEpMs?.let { ZonedDateTime.ofInstant(Instant.ofEpochMilli(it), localZone) }
            ?: r?.ratedAt?.withZoneSameInstant(localZone)
            ?: seasonDb.seasonFirstAired?.withZoneSameInstant(localZone)
            ?: show.updatedAt.takeIf { it > 0L }?.let { ZonedDateTime.ofInstant(Instant.ofEpochMilli(it), localZone) }
            ?: ZonedDateTime.now(localZone)
          val posterUrl = showPosterByTmdb[show.ids.tmdb.id]?.let { mappers.image.fromDatabase(it).fullFileUrl }.orEmpty()
          val seriesAvg = seriesSummaries[show.traktId]
          val dbExt = dbShowRatings[show.traktId]
          val showAudienceScore = when (audienceService) {
            AudienceRatingService.ROTTEN_TOMATOES -> dbExt?.rottenTomatoes?.trim().orEmpty()
            AudienceRatingService.IMDB -> dbExt?.imdb?.trim().orEmpty()
            AudienceRatingService.TMDB -> dbExt?.trakt?.trim().orEmpty().ifBlank {
              if (show.rating > 0f) String.format(Locale.ENGLISH, "%.1f", show.rating) else ""
            }
            AudienceRatingService.METASCORE -> dbExt?.metascore?.trim().orEmpty()
          }.takeIf { it.isNotBlank() }
          out.add(
            DiaryEntry(
              id = "season:${seasonDb.idTrakt}",
              type = DiaryEntryType.SEASON,
              title = "${show.title} · Season ${seasonDb.seasonNumber}",
              subtitle = buildString {
                append("TV Season ${seasonDb.seasonNumber}")
                seriesAvg?.let { avg -> append(" · Series avg ★$avg") }
              },
              year = show.year,
              watchedAt = watchedZdt,
              ratingStars = r?.rating?.let { it / 2f },
              isHearted = favoriteKeys.contains(show.ids.tmdb.id to "series"),
              posterUrl = posterUrl,
              show = show,
              seasonNumber = seasonDb.seasonNumber,
              season = mappers.season.fromDatabase(seasonDb),
              seriesAverageStars = seriesAvg,
              audienceScore = showAudienceScore,
            ),
          )
        }
        if (seasonsToUnwatch.isNotEmpty()) {
          bgScope.launch {
            runCatching { localSource.seasons.upsert(seasonsToUnwatch) }
          }
        }
      }

      out.sortedByDescending { it.watchedAt.toInstant().toEpochMilli() }.also { sorted ->
        if (filter == DiaryFilter.ALL) {
          cachedMasterDiaryAll = sorted
          diaryCacheDirty = false
          diarySnapshotChecked = true
          diaryLoadedAtMs = System.currentTimeMillis()
          bgScope.launch {
            ShowboxdSnapshotStore.writeDiaryEntries(remoteSource.scrobConfig.cacheDir, sorted)
          }
        }
      }
    }

  // ---- The Rewind (Strictly 5.0★ + ❤️ Movies and Completed TV Series by Year) ----

  suspend fun computeRewinds(): List<RewindYearCard> = withContext(Dispatchers.IO) {
    val watchedByYear = mutableMapOf<Int, Int>()
    val itemsByYear = mutableMapOf<Int, MutableList<RewindItem>>()
    val localZone = ZoneId.systemDefault()

    val myMovies = localSource.myMovies.getAll()
      .groupBy { it.idTrakt }
      .values
      .mapNotNull { rows -> rows.maxByOrNull { it.createdAt } }
      .map { mappers.movie.fromDatabase(it) }
    val movieRatings = localSource.ratings.getAllByType("movie").associateBy { it.idTrakt }
    val moviePosterByTmdb = localSource.movieImages.getAllByType(ImageType.POSTER.key).associateBy { it.idTmdb }
    val metadataCache = remoteSource.scrobConfig.getMetadataCacheMap()

    for (movie in myMovies) {
      val r = movieRatings[movie.traktId]
      val watchMs = movie.createdAt.takeIf { it > 0L } ?: r?.ratedAt?.toInstant()?.toEpochMilli() ?: continue
      val zdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(watchMs), localZone)
      val year = zdt.year
      watchedByYear[year] = (watchedByYear[year] ?: 0) + 1

      val isHearted = favoriteKeys.contains(movie.ids.tmdb.id to "movie")
      if (isQualifyingRewindMovie(r?.rating, isHearted)) {
        itemsByYear.getOrPut(year) { mutableListOf() }.add(
          RewindItem(
            id = "movie:${movie.traktId}",
            isSeries = false,
            title = movie.title,
            year = movie.year,
            watchDateText = "${zdt.month.name.lowercase().replaceFirstChar { it.uppercase() }} ${zdt.dayOfMonth}, $year",
            posterUrl = resolveMoviePosterFromMaps(movie, moviePosterByTmdb, metadataCache),
            imdbId = movie.ids.imdb.id,
            movie = movie,
          ),
        )
      }
    }

    // Also include all completed TV seasons in totalWatched count, and 5.0★ + ❤️ completed series in Rewind cards
    val myShows = localSource.myShows.getAll().map { mappers.show.fromDatabase(it) }
    val showIds = myShows.map { it.traktId }
    val allEps = if (showIds.isNotEmpty()) {
      localSource.episodes.getAllByShowsIds(showIds)
    } else {
      emptyList()
    }
    val epsByShowId = allEps.groupBy { it.idShowTrakt }

    val today = LocalDate.now()
    val allSeasonsByShow = if (showIds.isNotEmpty()) {
      localSource.seasons.getAllByShowsIds(showIds).groupBy { it.idShowTrakt }
    } else {
      emptyMap()
    }
    val epsBySeasonId = allEps.groupBy { it.idSeason }

    for (show in myShows) {
      val showSeasons = allSeasonsByShow[show.traktId].orEmpty().filter { it.seasonNumber > 0 }
      for (seasonDb in showSeasons) {
        val seasonEps = epsBySeasonId[seasonDb.idTrakt].orEmpty()
        if (isSeasonCompletedAndEnded(seasonDb, seasonEps, today)) {
          val maxWatchMs = seasonEps.mapNotNull { it.lastWatchedAt?.toInstant()?.toEpochMilli() }.maxOrNull() ?: continue
          val sYear = ZonedDateTime.ofInstant(Instant.ofEpochMilli(maxWatchMs), localZone).year
          watchedByYear[sYear] = (watchedByYear[sYear] ?: 0) + 1
        }
      }
    }

    val summaries = loadShowSeasonRatingsSummary(showIds)
    val showRatings = localSource.ratings.getAllByType("show").associateBy { it.idTrakt }

    val qualifyingShows = myShows.filter { show ->
      val summary = summaries[show.traktId] ?: return@filter false
      isQualifyingRewindSeries(
        isSeriesComplete = summary.isSeriesComplete,
        showRating10 = showRatings[show.traktId]?.rating,
        seriesAverageStars = summary.seriesAverageStars,
        isHearted = favoriteKeys.contains(show.ids.tmdb.id to "series"),
      )
    }

    if (qualifyingShows.isNotEmpty()) {
      val showPosterByTmdb = localSource.showImages.getAllByType(ImageType.POSTER.key).associateBy { it.idTmdb }

      for (show in qualifyingShows) {
        val showEps = epsByShowId[show.traktId].orEmpty()
        val watchMs = showEps.mapNotNull { it.lastWatchedAt?.toInstant()?.toEpochMilli() }.maxOrNull()
          ?: show.updatedAt.takeIf { it > 0L }
          ?: nowUtcMillis()
        val zdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(watchMs), localZone)
        val year = zdt.year
        val posterUrl = showPosterByTmdb[show.ids.tmdb.id]?.let { mappers.image.fromDatabase(it).fullFileUrl }.orEmpty()
        itemsByYear.getOrPut(year) { mutableListOf() }.add(
          RewindItem(
            id = "show:${show.traktId}",
            isSeries = true,
            title = show.title,
            year = show.year,
            watchDateText = "${zdt.month.name.lowercase().replaceFirstChar { it.uppercase() }} ${zdt.dayOfMonth}, $year",
            posterUrl = posterUrl,
            imdbId = show.ids.imdb.id,
            show = show,
          ),
        )
      }
    }

    itemsByYear.entries
      .sortedByDescending { it.key }
      .map { (year, items) ->
        RewindYearCard(
          year = year,
          totalWatched = maxOf(watchedByYear[year] ?: 0, items.size),
          items = items,
        )
      }.also { computed ->
        cachedRewinds = computed
      }
  }

  private fun resolveMoviePosterFromMaps(
    movie: Movie,
    posterByTmdb: Map<Long, MovieImage>,
    metadataCache: Map<String, org.json.JSONObject>,
  ): String {
    val img = posterByTmdb[movie.ids.tmdb.id]
    if (img != null) {
      return mappers.image.fromDatabase(img).fullFileUrl
    }
    return (metadataCache["tmdb:${movie.ids.tmdb.id}"]?.optString("posterUrl")
      ?: metadataCache["imdb:${movie.ids.imdb.id}"]?.optString("posterUrl")).orEmpty()
  }

  private fun parseIsoToMillis(iso: String): Long =
    parseIsoToMillisOrNull(iso) ?: nowUtcMillis()

  private fun parseIsoToZonedDateTime(iso: String?): ZonedDateTime? {
    val clean = iso?.trim().orEmpty()
    if (clean.isEmpty()) return null
    return runCatching { Instant.parse(clean).atZone(ZoneOffset.UTC) }
      .recoverCatching { ZonedDateTime.parse(clean).withZoneSameInstant(ZoneOffset.UTC) }
      .recoverCatching { LocalDateTime.parse(clean).atZone(ZoneOffset.UTC) }
      .recoverCatching { LocalDate.parse(clean.take(10)).atTime(12, 0).atZone(ZoneOffset.UTC) }
      .getOrNull()
  }

  private fun mergeEpisodeAirDate(
    parsedFromScrob: ZonedDateTime?,
    existing: ZonedDateTime?,
  ): ZonedDateTime? {
    if (parsedFromScrob == null) return existing
    if (existing != null) {
      val parsedUtc = parsedFromScrob.withZoneSameInstant(ZoneOffset.UTC)
      val existingUtc = existing.withZoneSameInstant(ZoneOffset.UTC)
      val parsedIsSyntheticNoon = parsedUtc.hour == 12 && parsedUtc.minute == 0 && parsedUtc.second == 0
      val existingHasExactTime = !(existingUtc.hour == 12 && existingUtc.minute == 0 && existingUtc.second == 0)
      if (parsedIsSyntheticNoon && existingHasExactTime) {
        val hoursDiff = abs(java.time.Duration.between(parsedUtc, existingUtc).toHours())
        if (hoursDiff <= 24L) {
          return existing
        }
      }
    }
    return parsedFromScrob
  }

  private fun parseIsoDateToUtcNoon(rawDate: String?): ZonedDateTime? {
    val clean = rawDate?.trim().orEmpty()
    if (clean.length < 10) return null
    if (clean.length > 10 && clean.contains('T')) {
      runCatching { return ZonedDateTime.parse(clean).withZoneSameInstant(ZoneOffset.UTC) }
      runCatching { return java.time.Instant.parse(clean).atZone(ZoneOffset.UTC) }
    }
    return runCatching {
      LocalDate.parse(clean.take(10)).atTime(12, 0).atZone(ZoneOffset.UTC)
    }.getOrNull()
  }
}
