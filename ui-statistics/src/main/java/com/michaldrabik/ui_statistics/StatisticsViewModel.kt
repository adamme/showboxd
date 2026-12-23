package com.michaldrabik.ui_statistics

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.michaldrabik.common.Config
import com.michaldrabik.data_local.LocalDataSource
import com.michaldrabik.data_local.database.model.Episode
import com.michaldrabik.repository.TranslationsRepository
import com.michaldrabik.repository.images.ShowImagesProvider
import com.michaldrabik.repository.mappers.Mappers
import com.michaldrabik.repository.movies.MoviesRepository
import com.michaldrabik.repository.shows.ShowsRepository
import com.michaldrabik.ui_base.utilities.extensions.SUBSCRIBE_STOP_TIMEOUT
import com.michaldrabik.ui_base.utilities.extensions.combine
import com.michaldrabik.ui_model.Genre
import com.michaldrabik.ui_model.Image
import com.michaldrabik.ui_model.ImageType.POSTER
import com.michaldrabik.ui_model.Movie
import com.michaldrabik.ui_model.Show
import com.michaldrabik.ui_statistics.cases.StatisticsLoadRatingsCase
import com.michaldrabik.ui_statistics.views.mostWatched.StatisticsMostWatchedItem
import com.michaldrabik.ui_statistics.views.ratings.recycler.StatisticsRatingItem
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.combine as stdCombine

@HiltViewModel
class StatisticsViewModel @Inject constructor(
  private val ratingsCase: StatisticsLoadRatingsCase,
  private val showsRepository: ShowsRepository,
  private val moviesRepository: MoviesRepository,
  private val translationsRepository: TranslationsRepository,
  private val imagesProvider: ShowImagesProvider,
  private val localSource: LocalDataSource,
  private val mappers: Mappers,
) : ViewModel() {

  private val selectedTabState = MutableStateFlow(StatisticsTab.TOTAL)
  private val selectedYearState = MutableStateFlow<Int?>(null)
  private val availableYearsState = MutableStateFlow<List<Int>>(emptyList())
  private val isLoadedState = MutableStateFlow(false)
  private val isEmptyState = MutableStateFlow(false)
  private val mostWatchedShowsState = MutableStateFlow<List<StatisticsMostWatchedItem>?>(null)
  private val mostWatchedTotalCountState = MutableStateFlow<Int?>(null)
  private val totalTimeSpentMinutesState = MutableStateFlow<Int?>(null)
  private val yoyTextState = MutableStateFlow<String?>(null)
  private val yoyDeltaMinutesState = MutableStateFlow<Int?>(null)
  private val totalWatchedMoviesState = MutableStateFlow(0)
  private val totalWatchedEpisodesState = MutableStateFlow<Int?>(null)
  private val totalWatchedEpisodesShowsState = MutableStateFlow<Int?>(null)
  private val totalCompletedSeasonsState = MutableStateFlow(0)
  private val totalCompletedSeriesState = MutableStateFlow(0)
  private val topGenresState = MutableStateFlow<List<Genre>?>(null)
  private val ratingsState = MutableStateFlow<List<StatisticsRatingItem>?>(null)
  private val ratingBreakdownState = MutableStateFlow(RatingBreakdownData())

  private var takeLimit = 5
  private var userSelectedYear = false
  private var cachedShows: List<Show> = emptyList()
  private var cachedAllEpisodes: List<Episode> = emptyList()
  private var cachedEpisodes: List<Episode> = emptyList()
  private var cachedMovies: List<Movie> = emptyList()
  private var cachedMovieRatings: Map<Long, Int> = emptyMap()
  private var cachedSeasonRatings: Map<Long, Int> = emptyMap()
  private var cachedShowRatings: Map<Long, Int> = emptyMap()
  private var cachedLanguage: String = Config.DEFAULT_LANGUAGE

  fun loadData(
    limit: Int = 0,
    initialDelay: Long = 150L,
  ) {
    takeLimit += limit
    viewModelScope.launch {
      val localZone = ZoneId.systemDefault()
      val currentYear = ZonedDateTime.now(localZone).year
      cachedLanguage = translationsRepository.getLanguage()

      val myShows = showsRepository.myShows.loadAll()
      val watchlistShows = showsRepository.watchlistShows.loadAll()
      val hiddenShows = showsRepository.hiddenShows.loadAll()
      cachedShows = (myShows + watchlistShows + hiddenShows).distinctBy { it.traktId }
      val showsIds = cachedShows.map { it.traktId }

      val loadedAll = if (showsIds.isNotEmpty()) {
        localSource.episodes.getAllByShowsIds(showsIds)
      } else {
        emptyList()
      }
      if (loadedAll.isNotEmpty()) {
        cachedAllEpisodes = loadedAll
        cachedEpisodes = loadedAll.filter { it.isWatched }
      } else {
        val watchedOnly = batchEpisodes(showsIds)
        cachedAllEpisodes = watchedOnly
        cachedEpisodes = watchedOnly
      }
      cachedMovies = moviesRepository.myMovies
        .loadAll()
        .groupBy { it.traktId }
        .values
        .mapNotNull { rows -> rows.maxByOrNull { maxOf(it.createdAt, it.updatedAt) } }
      cachedMovieRatings = runCatching {
        localSource.ratings.getAllByType("movie").associate { it.idTrakt to it.rating }
      }.getOrDefault(emptyMap())
      cachedSeasonRatings = runCatching {
        localSource.ratings.getAllByType("season").associate { it.idTrakt to it.rating }
      }.getOrDefault(emptyMap())
      cachedShowRatings = runCatching {
        localSource.ratings.getAllByType("show").associate { it.idTrakt to it.rating }
      }.getOrDefault(emptyMap())

      val years = buildSet {
        cachedEpisodes.forEach { ep ->
          ep.lastWatchedAt?.withZoneSameInstant(localZone)?.year?.let(::add)
        }
        cachedMovies.forEach { mv ->
          movieWatchYear(mv, localZone)?.let(::add)
        }
      }.sortedDescending()

      availableYearsState.value = years
      if (!userSelectedYear) {
        selectedYearState.value = when {
          years.isEmpty() || currentYear in years -> currentYear
          else -> years.first()
        }
      }

      delay(initialDelay)
      recomputeStats()
    }
  }

  fun selectTab(tab: StatisticsTab) {
    if (selectedTabState.value == tab) return
    selectedTabState.value = tab
    viewModelScope.launch {
      if (isLoadedState.value) {
        recomputeStats()
      }
    }
  }

  fun selectYear(year: Int?) {
    userSelectedYear = true
    if (selectedYearState.value == year && isLoadedState.value) return
    selectedYearState.value = year
    viewModelScope.launch {
      if (isLoadedState.value) {
        recomputeStats()
      }
    }
  }

  private suspend fun recomputeStats() {
    val localZone = ZoneId.systemDefault()
    val tab = selectedTabState.value
    val year = selectedYearState.value
    val prevYear = year?.minus(1)
    val showsById = cachedShows.associateBy { it.traktId }

    val episodesInYear = cachedEpisodes.filter { ep ->
      year == null || ep.lastWatchedAt?.withZoneSameInstant(localZone)?.year == year
    }
    val moviesInYear = cachedMovies.filter { mv ->
      year == null || movieWatchYear(mv, localZone) == year
    }

    val prevEpisodes = if (prevYear != null) {
      cachedEpisodes.filter { it.lastWatchedAt?.withZoneSameInstant(localZone)?.year == prevYear }
    } else {
      emptyList()
    }
    val prevMovies = if (prevYear != null) {
      cachedMovies.filter { movieWatchYear(it, localZone) == prevYear }
    } else {
      emptyList()
    }

    val watchedShowIdsInYear = episodesInYear.map { it.idShowTrakt }.toSet()
    val showsInYear = cachedShows.filter { it.traktId in watchedShowIdsInYear }

    fun epRuntime(ep: Episode): Int =
      effectiveEpisodeRuntime(ep.runtime, showsById[ep.idShowTrakt]?.runtime ?: 0)

    val showMinutes = episodesInYear.sumOf(::epRuntime)
    val movieMinutes = moviesInYear.sumOf { it.runtime.coerceAtLeast(0) }
    val prevShowMinutes = prevEpisodes.sumOf(::epRuntime)
    val prevMovieMinutes = prevMovies.sumOf { it.runtime.coerceAtLeast(0) }

    val (completedSeasons, completedSeries) = computeCompletedCounts(year, localZone)

    val activeMinutes: Int
    val prevMinutes: Int
    val activeGenres: List<Genre>
    val showListItems: List<StatisticsMostWatchedItem>
    val showTotalCount: Int
    val epCount: Int
    val epShowsCount: Int
    val mvCount: Int
    val seasonDoneCount: Int
    val seriesDoneCount: Int
    val tabEmpty: Boolean

    when (tab) {
      StatisticsTab.TOTAL -> {
        activeMinutes = showMinutes + movieMinutes
        prevMinutes = prevShowMinutes + prevMovieMinutes
        activeGenres = extractCombinedTopGenres(showsInYear, moviesInYear)
        showListItems = buildMostWatchedShows(showsInYear, episodesInYear)
        showTotalCount = showsInYear.size
        epCount = episodesInYear.size
        epShowsCount = showsInYear.size
        mvCount = moviesInYear.size
        seasonDoneCount = completedSeasons
        seriesDoneCount = completedSeries
        tabEmpty = moviesInYear.isEmpty() && episodesInYear.isEmpty()
      }
      StatisticsTab.MOVIES -> {
        activeMinutes = movieMinutes
        prevMinutes = prevMovieMinutes
        activeGenres = extractCombinedTopGenres(emptyList(), moviesInYear)
        showListItems = emptyList()
        showTotalCount = 0
        epCount = 0
        epShowsCount = 0
        mvCount = moviesInYear.size
        seasonDoneCount = 0
        seriesDoneCount = 0
        tabEmpty = moviesInYear.isEmpty()
      }
      StatisticsTab.SHOWS -> {
        activeMinutes = showMinutes
        prevMinutes = prevShowMinutes
        activeGenres = extractCombinedTopGenres(showsInYear, emptyList())
        showListItems = buildMostWatchedShows(showsInYear, episodesInYear)
        showTotalCount = showsInYear.size
        epCount = episodesInYear.size
        epShowsCount = showsInYear.size
        mvCount = 0
        seasonDoneCount = completedSeasons
        seriesDoneCount = completedSeries
        tabEmpty = episodesInYear.isEmpty()
      }
    }

    val (yoyText, yoyDelta) = if (prevYear != null) {
      val formatter = NumberFormat.getNumberInstance(Locale.ENGLISH)
      val prevHours = (prevMinutes.coerceAtLeast(0) / 60.0).roundToInt()
      val prevDays = (prevHours / 24.0).roundToInt()
      val prevHourUnit = if (prevHours == 1) "hour" else "hours"
      val prevDayUnit = if (prevDays == 1) "day" else "days"
      val prevSummary =
        "$prevYear: ${formatter.format(prevHours)} $prevHourUnit (~${formatter.format(prevDays)} $prevDayUnit)"

      val delta = activeMinutes - prevMinutes
      val absMin = abs(delta)
      val formatted = when {
        delta == 0 -> "$prevSummary · Same"
        absMin >= 60 -> {
          val diffHours = (absMin / 60.0).roundToInt()
          val diffDays = (diffHours / 24.0).roundToInt()
          val diffHourUnit = if (diffHours == 1) "hour" else "hours"
          val diffDayUnit = if (diffDays == 1) "day" else "days"
          val dir = if (delta > 0) "more" else "less"
          if (diffDays >= 1) {
            "$prevSummary · ${formatter.format(diffHours)} $diffHourUnit (~${formatter.format(diffDays)} $diffDayUnit) $dir"
          } else {
            "$prevSummary · ${formatter.format(diffHours)} $diffHourUnit $dir"
          }
        }
        else -> {
          val dir = if (delta > 0) "more" else "less"
          "$prevSummary · $absMin min $dir"
        }
      }
      formatted to delta
    } else {
      null to null
    }

    val recentlyWatched = if (tab != StatisticsTab.MOVIES) {
      ratingsCase.loadRecentlyWatchedShows(showsById, episodesInYear)
    } else {
      emptyList()
    }

    val ratingBreakdown = computeRatingBreakdown(tab, moviesInYear, episodesInYear, showsInYear)

    mostWatchedShowsState.value = showListItems
    mostWatchedTotalCountState.value = showTotalCount
    totalTimeSpentMinutesState.value = activeMinutes
    yoyTextState.value = yoyText
    yoyDeltaMinutesState.value = yoyDelta
    totalWatchedMoviesState.value = mvCount
    totalWatchedEpisodesState.value = epCount
    totalWatchedEpisodesShowsState.value = epShowsCount
    totalCompletedSeasonsState.value = seasonDoneCount
    totalCompletedSeriesState.value = seriesDoneCount
    topGenresState.value = activeGenres
    ratingsState.value = recentlyWatched
    ratingBreakdownState.value = ratingBreakdown
    isEmptyState.value = tabEmpty
    isLoadedState.value = true
  }

  private fun computeRatingBreakdown(
    tab: StatisticsTab,
    moviesInYear: List<Movie>,
    episodesInYear: List<Episode>,
    showsInYear: List<Show>,
  ): RatingBreakdownData {
    val counts = mutableMapOf<Int, Int>()
    var sumTenScale = 0L
    var total = 0

    fun record(rating10: Int?) {
      if (rating10 == null || rating10 !in 1..10) return
      counts[rating10] = (counts[rating10] ?: 0) + 1
      sumTenScale += rating10
      total++
    }

    if (tab != StatisticsTab.SHOWS) {
      moviesInYear.forEach { mv ->
        record(cachedMovieRatings[mv.traktId])
      }
    }

    if (tab != StatisticsTab.MOVIES) {
      val showsWithRatedSeasons = mutableSetOf<Long>()
      val seenSeasonIds = mutableSetOf<Long>()
      episodesInYear.forEach { ep ->
        if (ep.seasonNumber > 0 && seenSeasonIds.add(ep.idSeason)) {
          val seasonRating = cachedSeasonRatings[ep.idSeason]
          if (seasonRating != null && seasonRating in 1..10) {
            record(seasonRating)
            showsWithRatedSeasons.add(ep.idShowTrakt)
          }
        }
      }
      showsInYear.forEach { show ->
        if (show.traktId !in showsWithRatedSeasons) {
          record(cachedShowRatings[show.traktId])
        }
      }
    }

    val avg = if (total > 0) (sumTenScale.toFloat() / total.toFloat()) / 2f else null
    return RatingBreakdownData(
      countsByRating = counts,
      totalRated = total,
      averageStars = avg,
    )
  }

  private fun computeCompletedCounts(
    year: Int?,
    localZone: ZoneId,
  ): Pair<Int, Int> {
    val nonSpecialByShow = cachedAllEpisodes
      .filter { it.seasonNumber > 0 }
      .groupBy { it.idShowTrakt }

    var completedSeasons = 0
    var completedSeries = 0

    for ((_, showEps) in nonSpecialByShow) {
      val bySeason = showEps.groupBy { it.seasonNumber }
      for ((_, seasonEps) in bySeason) {
        if (seasonEps.isNotEmpty() && seasonEps.all { it.isWatched }) {
          val latestYear = seasonEps
            .mapNotNull { it.lastWatchedAt?.withZoneSameInstant(localZone)?.year }
            .maxOrNull()
          if (year == null || latestYear == year) {
            completedSeasons++
          }
        }
      }

      if (showEps.isNotEmpty() && showEps.all { it.isWatched }) {
        val latestSeriesYear = showEps
          .mapNotNull { it.lastWatchedAt?.withZoneSameInstant(localZone)?.year }
          .maxOrNull()
        if (year == null || latestSeriesYear == year) {
          completedSeries++
        }
      }
    }

    return completedSeasons to completedSeries
  }

  private fun effectiveEpisodeRuntime(
    epRuntime: Int,
    showRuntime: Int,
  ): Int = epRuntime.takeIf { it > 0 } ?: showRuntime.takeIf { it > 0 } ?: 0

  private suspend fun buildMostWatchedShows(
    shows: List<Show>,
    episodes: List<Episode>,
  ): List<StatisticsMostWatchedItem> =
    shows
      .map { show ->
        val showEpisodes = episodes
          .filter { it.idShowTrakt == show.traktId }
          .map { ep ->
            val mapped = mappers.episode.fromDatabase(ep)
            mapped.copy(runtime = effectiveEpisodeRuntime(ep.runtime, show.runtime))
          }
        val translation = loadTranslation(cachedLanguage, show)
        StatisticsMostWatchedItem(
          show = show,
          seasonsCount = showEpisodes.map { it.season }.distinct().count().toLong(),
          episodes = showEpisodes,
          image = Image.createUnknown(POSTER),
          translation = translation,
        )
      }.sortedByDescending { item -> item.episodes.sumOf { it.runtime.coerceAtLeast(0) } }
      .take(takeLimit)
      .map {
        it.copy(image = imagesProvider.findCachedImage(it.show, POSTER))
      }

  private fun movieWatchYear(
    movie: Movie,
    zone: ZoneId,
  ): Int? {
    val watchMs = movie.createdAt.takeIf { it > 0L }
      ?: movie.updatedAt.takeIf { it > 0L }
      ?: return null
    return Instant.ofEpochMilli(watchMs).atZone(zone).year
  }

  fun loadRatings() {
    viewModelScope.launch {
      try {
        ratingsState.value = ratingsCase.loadRatings()
      } catch (t: Throwable) {
        ratingsState.value = emptyList()
      }
    }
  }

  private suspend fun batchEpisodes(
    showsIds: List<Long>,
    allEpisodes: MutableList<Episode> = mutableListOf(),
  ): List<Episode> {
    viewModelScope.ensureActive()

    val batch = showsIds.take(500)
    if (batch.isEmpty()) return allEpisodes

    val episodes = localSource.episodes.getAllWatchedForShows(batch)
    allEpisodes.addAll(episodes)

    return batchEpisodes(showsIds.filter { it !in batch }, allEpisodes)
  }

  private fun extractCombinedTopGenres(
    shows: List<Show>,
    movies: List<Movie>,
  ): List<Genre> {
    val counts = mutableMapOf<String, Int>()
    shows.forEach { show ->
      show.genres.filter { it.isNotBlank() }.forEach { slug ->
        counts[slug] = (counts[slug] ?: 0) + 1
      }
    }
    movies.forEach { movie ->
      movie.genres.filter { it.isNotBlank() }.forEach { slug ->
        counts[slug] = (counts[slug] ?: 0) + 1
      }
    }
    return counts.entries
      .sortedByDescending { it.value }
      .mapNotNull { Genre.fromSlug(it.key) }
  }

  private suspend fun loadTranslation(
    language: String,
    show: Show,
  ) = if (language == Config.DEFAULT_LANGUAGE) {
    null
  } else {
    translationsRepository.loadTranslation(show, language, true)
  }

  private val headerState = stdCombine(
    selectedTabState,
    selectedYearState,
    availableYearsState,
    isLoadedState,
    isEmptyState,
  ) { tab, year, years, loaded, empty ->
    HeaderData(tab, year, years, loaded, empty)
  }

  private val watchedCountsState = stdCombine(
    totalWatchedMoviesState,
    totalWatchedEpisodesState,
    totalWatchedEpisodesShowsState,
    totalCompletedSeasonsState,
    totalCompletedSeriesState,
  ) { moviesCount, episodes, episodesShows, seasonsCount, seriesCount ->
    WatchedCountsData(moviesCount, episodes, episodesShows, seasonsCount, seriesCount)
  }

  private data class HeaderData(
    val tab: StatisticsTab,
    val year: Int?,
    val years: List<Int>,
    val isLoaded: Boolean,
    val isEmpty: Boolean,
  )

  private data class WatchedCountsData(
    val moviesCount: Int,
    val episodes: Int?,
    val episodesShows: Int?,
    val completedSeasons: Int,
    val completedSeries: Int,
  )

  private val ratingsBundleState = stdCombine(
    ratingsState,
    ratingBreakdownState,
  ) { ratings, breakdown ->
    ratings to breakdown
  }

  val uiState = combine(
    headerState,
    watchedCountsState,
    mostWatchedShowsState,
    mostWatchedTotalCountState,
    totalTimeSpentMinutesState,
    yoyTextState,
    yoyDeltaMinutesState,
    topGenresState,
    ratingsBundleState,
  ) { header, counts, shows, showsTotal, minutes, yoyText, yoyDelta, genres, (ratings, ratingBreakdown) ->
    StatisticsUiState(
      selectedTab = header.tab,
      selectedYear = header.year,
      availableYears = header.years,
      isLoaded = header.isLoaded,
      isEmpty = header.isEmpty,
      mostWatchedShows = shows,
      mostWatchedTotalCount = showsTotal,
      totalTimeSpentMinutes = minutes,
      yoyComparisonText = yoyText,
      yoyDeltaMinutes = yoyDelta,
      totalWatchedMovies = counts.moviesCount,
      totalWatchedEpisodes = counts.episodes,
      totalWatchedEpisodesShows = counts.episodesShows,
      totalCompletedSeasons = counts.completedSeasons,
      totalCompletedSeries = counts.completedSeries,
      topGenres = genres,
      ratings = ratings,
      ratingBreakdown = ratingBreakdown,
    )
  }.stateIn(
    scope = viewModelScope,
    started = SharingStarted.WhileSubscribed(SUBSCRIBE_STOP_TIMEOUT),
    initialValue = StatisticsUiState(),
  )
}
