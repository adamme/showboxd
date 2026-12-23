package com.michaldrabik.ui_progress.progress.cases

import android.content.Context
import com.michaldrabik.common.Config
import com.michaldrabik.common.dispatchers.CoroutineDispatchers
import com.michaldrabik.common.extensions.nowUtc
import com.michaldrabik.common.extensions.toMillis
import com.michaldrabik.data_local.LocalDataSource
import com.michaldrabik.data_local.database.model.Episode
import com.michaldrabik.data_local.database.model.Season as SeasonDb
import com.michaldrabik.repository.OnHoldItemsRepository
import com.michaldrabik.repository.PinnedItemsRepository
import com.michaldrabik.repository.RatingsRepository
import com.michaldrabik.repository.TranslationsRepository
import com.michaldrabik.repository.images.ShowImagesProvider
import com.michaldrabik.repository.mappers.Mappers
import com.michaldrabik.repository.scrob.ScrobSyncRepository
import com.michaldrabik.repository.settings.SettingsRepository
import com.michaldrabik.repository.shows.ShowsRepository
import com.michaldrabik.ui_base.dates.DateFormatProvider
import com.michaldrabik.ui_base.utilities.extensions.removeDiacritics
import com.michaldrabik.ui_model.Image
import com.michaldrabik.ui_model.ImageFamily
import com.michaldrabik.ui_model.ImageType
import com.michaldrabik.ui_model.ProgressNextEpisodeType
import com.michaldrabik.ui_model.ProgressType
import com.michaldrabik.ui_model.ShowStatus
import com.michaldrabik.ui_progress.R
import com.michaldrabik.ui_progress.helpers.ProgressItemsSorter
import com.michaldrabik.ui_progress.helpers.TranslationsBundle
import com.michaldrabik.ui_progress.progress.recycler.ProgressListItem
import com.michaldrabik.ui_progress.progress.recycler.ProgressListItem.Header.Type
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt
import com.michaldrabik.ui_model.Episode.Companion as EpisodeUi

@Singleton
class ProgressItemsCase @Inject constructor(
  @ApplicationContext private val appContext: Context,
  private val dispatchers: CoroutineDispatchers,
  private val localSource: LocalDataSource,
  private val mappers: Mappers,
  private val showsRepository: ShowsRepository,
  private val translationsRepository: TranslationsRepository,
  private val settingsRepository: SettingsRepository,
  private val pinnedItemsRepository: PinnedItemsRepository,
  private val onHoldItemsRepository: OnHoldItemsRepository,
  private val ratingsRepository: RatingsRepository,
  private val imagesProvider: ShowImagesProvider,
  private val dateFormatProvider: DateFormatProvider,
  private val sorter: ProgressItemsSorter,
  private val scrobSyncRepository: ScrobSyncRepository,
) {

  private val snapshotLock = Any()

  @Volatile
  private var snapshotChecked = false

  @Volatile
  private var cachedEmptyQueryItems: List<ProgressListItem>? = null

  @Volatile
  private var cachedItemsTimestampMs: Long = 0L

  @Volatile
  private var cachedNextEpisodeType: ProgressNextEpisodeType? = null

  fun peekCachedItems(): List<ProgressListItem>? {
    val currentType = settingsRepository.progressNextEpisodeType
    if (cachedNextEpisodeType != null && cachedNextEpisodeType != currentType) {
      return null
    }
    cachedEmptyQueryItems?.let { return it }
    if (!snapshotChecked) {
      synchronized(snapshotLock) {
        if (cachedNextEpisodeType != null && cachedNextEpisodeType != currentType) {
          return null
        }
        cachedEmptyQueryItems?.let { return it }
        if (!snapshotChecked) {
          snapshotChecked = true
          val restored = ProgressSnapshotStore.read(
            filesDir = appContext.filesDir,
            dateFormat = dateFormatProvider.loadFullHourFormat(),
            expectedNextEpisodeType = currentType,
          )
          if (restored != null) {
            cachedEmptyQueryItems = restored
            cachedItemsTimestampMs = System.currentTimeMillis()
            cachedNextEpisodeType = currentType
            return restored
          }
        }
      }
    }
    return cachedEmptyQueryItems
  }

  fun isFreshInMemory(maxAgeMs: Long = 30_000L): Boolean =
    cachedEmptyQueryItems != null &&
      cachedNextEpisodeType == settingsRepository.progressNextEpisodeType &&
      (System.currentTimeMillis() - cachedItemsTimestampMs) in 0..maxAgeMs

  fun updateCachedItems(items: List<ProgressListItem>?, scope: CoroutineScope) {
    if (items == null) return
    val currentType = settingsRepository.progressNextEpisodeType
    cachedEmptyQueryItems = items
    cachedItemsTimestampMs = System.currentTimeMillis()
    cachedNextEpisodeType = currentType
    scope.launch(dispatchers.IO) {
      ProgressSnapshotStore.write(appContext.filesDir, items, currentType)
    }
  }

  fun prewarm(scope: CoroutineScope) {
    scope.launch(dispatchers.IO) {
      val snapshotItems = peekCachedItems()
      if (snapshotItems == null) {
        runCatching { loadItems("") }
      }
    }
  }

  suspend fun loadItems(
    searchQuery: String,
    isWidget: Boolean = false,
  ): List<ProgressListItem> =
    withContext(dispatchers.IO) {
      val nextEpisodeType = settingsRepository.progressNextEpisodeType
      val myShows = showsRepository.myShows.loadAll()
      if (myShows.isEmpty()) {
        if (searchQuery.isEmpty() && !isWidget) {
          cachedEmptyQueryItems = emptyList()
          cachedItemsTimestampMs = System.currentTimeMillis()
          cachedNextEpisodeType = nextEpisodeType
          snapshotChecked = true
          ProgressSnapshotStore.write(appContext.filesDir, emptyList(), nextEpisodeType)
        }
        return@withContext emptyList()
      }

      val nowUtc = nowUtc()
      val nowUtcMs = nowUtc.toMillis()
      val dateFormat = dateFormatProvider.loadFullHourFormat()
      val language = translationsRepository.getLanguage()
      val progressUpcomingDays = settingsRepository.progressUpcomingDays
      val isUpcomingEnabled = progressUpcomingDays > 0
      val upcomingLimit = nowUtc.plusDays(progressUpcomingDays).toMillis()
      val filtersItem = loadFiltersItem(isUpcomingEnabled)
      val spoilers = settingsRepository.spoilers.getAll()
      val percentType = settingsRepository.progressPercentType
      val pinnedIds = pinnedItemsRepository.getAllShows().toHashSet()
      val onHoldIds = onHoldItemsRepository.getAll().mapTo(HashSet()) { it.id }

      val allShowIds = myShows.map { it.traktId }
      val allEpisodesDef = async { localSource.episodes.getAllByShowsIds(allShowIds) }
      val allSeasonsDef = async { localSource.seasons.getAllByShowsIds(allShowIds) }
      val postersDef = async { localSource.showImages.getAllByType(ImageType.POSTER.key).associateBy { it.idTmdb } }
      val ratingsDef = async { ratingsRepository.shows.loadRatings(myShows).associateBy { it.idTrakt } }
      val seasonRatingsDef = async { localSource.ratings.getAllByType("season").associateBy { it.idTrakt } }

      val episodesByShow = allEpisodesDef.await()
        .filter { it.seasonNumber != 0 }
        .groupBy { it.idShowTrakt }
      val allSeasons = allSeasonsDef.await()
      val seasonsById = allSeasons.associateBy { it.idTrakt }
      val seasonsByShow = allSeasons.groupBy { it.idShowTrakt }
      val postersByTmdb = postersDef.await()
      val ratingsByTrakt = ratingsDef.await()
      val seasonRatings = seasonRatingsDef.await()

      val items = myShows.mapNotNull { show ->
        val showEps = episodesByShow[show.traktId].orEmpty()
        val nextEpisode = findNextEpisode(showEps, upcomingLimit, nextEpisodeType)
          ?: return@mapNotNull null
        if (nextEpisode.firstAired == null) return@mapNotNull null
        val isUpcoming = nextEpisode.firstAired?.isAfter(nowUtc) == true
        if (!isUpcomingEnabled && isUpcoming) return@mapNotNull null

        val episodeUi = mappers.episode.fromDatabase(nextEpisode)
        val seasonUi = seasonsById[nextEpisode.idSeason]?.let { mappers.season.fromDatabase(it) }
        val image = postersByTmdb[show.ids.tmdb.id]
          ?.let { img -> mappers.image.fromDatabase(img).copy(type = ImageType.POSTER) }
          ?: Image.createUnknown(ImageType.POSTER, ImageFamily.SHOW)
        val userRating = ratingsByTrakt[show.ids.trakt]?.rating
        val summaryText = buildSeasonRatingsSummaryText(
          status = show.status,
          seasons = seasonsByShow[show.traktId].orEmpty(),
          seasonRatings = seasonRatings,
        )

        val total: Int
        val watched: Int
        when (percentType) {
          ProgressType.AIRED -> {
            var airedTotal = 0
            var airedWatched = 0
            for (ep in showEps) {
              val airedMs = ep.firstAired?.toMillis()
              if (airedMs != null && airedMs < nowUtcMs) {
                airedTotal++
                if (ep.isWatched) airedWatched++
              }
            }
            total = airedTotal
            watched = airedWatched
          }
          ProgressType.ALL -> {
            total = showEps.size
            watched = showEps.count { it.isWatched }
          }
        }

        var translations: TranslationsBundle? = null
        if (language != Config.DEFAULT_LANGUAGE) {
          translations = TranslationsBundle(
            show = translationsRepository.loadTranslation(show, language, onlyLocal = true),
            episode = translationsRepository.loadTranslation(
              episodeUi,
              show.ids.trakt,
              language,
              onlyLocal = true,
            ),
          )
        }

        ProgressListItem.Episode(
          show = show,
          image = image,
          episode = episodeUi,
          season = seasonUi,
          totalCount = total,
          watchedCount = watched,
          isWatched = nextEpisode.isWatched,
          isUpcoming = isUpcoming,
          isPinned = pinnedIds.contains(show.traktId),
          isOnHold = onHoldIds.contains(show.traktId),
          translations = translations,
          userRating = userRating,
          spoilers = spoilers,
          dateFormat = dateFormat,
          sortOrder = filtersItem.sortOrder,
          seasonRatingsSummary = summaryText,
        )
      }

      val filteredItems = filterByQuery(searchQuery, items)
      val groupedItems = groupItems(
        items = filteredItems,
        filters = filtersItem,
        isWidget = isWidget,
      )

      val result = if (groupedItems.isNotEmpty() || filtersItem.hasActiveFilters()) {
        listOf(filtersItem) + groupedItems
      } else {
        groupedItems
      }
      if (searchQuery.isEmpty() && !isWidget) {
        cachedEmptyQueryItems = result
        cachedItemsTimestampMs = System.currentTimeMillis()
        cachedNextEpisodeType = nextEpisodeType
        snapshotChecked = true
        ProgressSnapshotStore.write(appContext.filesDir, result, nextEpisodeType)
      }
      result
    }

  companion object {
    private val EPISODE_ORDER = compareBy<Episode> { it.seasonNumber }.thenBy { it.episodeNumber }

    private val LAST_WATCHED_ORDER =
      compareBy<Episode> { it.lastWatchedAt?.toInstant()?.toEpochMilli() ?: Long.MIN_VALUE }
        .thenBy { it.seasonNumber }
        .thenBy { it.episodeNumber }

    internal fun findNextEpisode(
      showEps: List<Episode>,
      upcomingLimit: Long,
      nextEpisodeType: ProgressNextEpisodeType = ProgressNextEpisodeType.OLDEST,
    ): Episode? {
      if (showEps.isEmpty()) return null
      val regularEps = showEps.asSequence().filter { it.seasonNumber != 0 }
      return when (nextEpisodeType) {
        ProgressNextEpisodeType.OLDEST -> {
          regularEps
            .filter { isEligibleUnwatched(it, upcomingLimit) }
            .minWithOrNull(EPISODE_ORDER)
        }
        ProgressNextEpisodeType.LATEST_RELEASED -> {
          val anchor = regularEps
            .filter { it.isWatched }
            .maxWithOrNull(EPISODE_ORDER)
          if (anchor == null) {
            regularEps
              .filter { isEligibleUnwatched(it, upcomingLimit) }
              .minWithOrNull(EPISODE_ORDER)
          } else {
            regularEps
              .filter { isEligibleUnwatched(it, upcomingLimit) && isAfter(it, anchor) }
              .minWithOrNull(EPISODE_ORDER)
          }
        }
        ProgressNextEpisodeType.LAST_WATCHED -> {
          val anchor = regularEps
            .filter { it.isWatched }
            .maxWithOrNull(LAST_WATCHED_ORDER)
          if (anchor == null) {
            regularEps
              .filter { isEligibleUnwatched(it, upcomingLimit) }
              .minWithOrNull(EPISODE_ORDER)
          } else {
            regularEps
              .filter { isEligibleUnwatched(it, upcomingLimit) && isAfter(it, anchor) }
              .minWithOrNull(EPISODE_ORDER)
          }
        }
      }
    }

    private fun isEligibleUnwatched(
      ep: Episode,
      upcomingLimit: Long,
    ): Boolean = !ep.isWatched && (ep.firstAired?.toMillis() ?: Long.MAX_VALUE) <= upcomingLimit

    private fun isAfter(
      ep: Episode,
      anchor: Episode,
    ): Boolean =
      ep.seasonNumber > anchor.seasonNumber ||
        (ep.seasonNumber == anchor.seasonNumber && ep.episodeNumber > anchor.episodeNumber)
  }

  private fun buildSeasonRatingsSummaryText(
    status: ShowStatus,
    seasons: List<SeasonDb>,
    seasonRatings: Map<Long, com.michaldrabik.data_local.database.model.Rating>,
  ): String? {
    val regularSeasons = seasons.filter { it.seasonNumber > 0 }
    if (regularSeasons.isEmpty()) return null
    val ratedMap = linkedMapOf<Int, Float>()
    for (s in regularSeasons.sortedBy { it.seasonNumber }) {
      val r = seasonRatings[s.idTrakt]
      if (r != null && r.rating > 0) {
        ratedMap[s.seasonNumber] = r.rating / 2f
      }
    }
    if (ratedMap.isEmpty()) return null
    val allSeasonsWatched = regularSeasons.all { it.isWatched }
    val isComplete = allSeasonsWatched &&
      (status == ShowStatus.ENDED || status == ShowStatus.CANCELED || ratedMap.size == regularSeasons.size)
    val avg = if (isComplete) {
      ((ratedMap.values.average() * 10.0).roundToInt() / 10.0).toFloat()
    } else {
      null
    }
    return buildString {
      append(ratedMap.entries.joinToString(" · ") { (sn, st) -> "S$sn ★$st" })
      avg?.let { append(" · Series ★$it") }
    }
  }

  suspend fun loadWidgetItems(searchQuery: String = "") = loadItems(searchQuery, isWidget = true)

  private fun filterByQuery(
    query: String,
    items: List<ProgressListItem.Episode>,
  ) = items.filter {
    it.show.title
      .removeDiacritics()
      .contains(query, true) ||
      it.episode
        ?.title
        ?.removeDiacritics()
        ?.contains(query, true) == true ||
      it.translations
        ?.show
        ?.title
        ?.removeDiacritics()
        ?.contains(query, true) == true ||
      it.translations
        ?.episode
        ?.title
        ?.removeDiacritics()
        ?.contains(query, true) == true
  }

  private suspend fun groupItems(
    items: List<ProgressListItem.Episode>,
    filters: ProgressListItem.Filters,
    isWidget: Boolean,
  ): List<ProgressListItem> =
    coroutineScope {
      val (newItems, pinnedItems, onHoldItems) = awaitAll(
        async {
          if (filters.newAtTop) {
            items
              .filter { it.isNew() && !it.isOnHold && !it.isPinned }
              .sortedWith(sorter.sort(filters.sortOrder, filters.sortType))
          } else {
            emptyList()
          }
        },
        async {
          items
            .filter { it.isPinned }
            .sortedWith(
              compareByDescending<ProgressListItem.Episode> { it.isNew() }
                then sorter.sort(filters.sortOrder, filters.sortType),
            )
        },
        async {
          items
            .filter { it.isOnHold }
            .sortedWith(
              compareByDescending<ProgressListItem.Episode> { it.isNew() }
                then sorter.sort(filters.sortOrder, filters.sortType),
            )
        },
      )

      val groupedItems = (items - newItems.toSet() - pinnedItems.toSet() - onHoldItems.toSet())
        .groupBy { !it.isUpcoming }

      val (airedItems, upcomingItems) = awaitAll(
        async {
          ((groupedItems[true] ?: emptyList()))
            .sortedWith(sorter.sort(filters.sortOrder, filters.sortType))
        },
        async {
          ((groupedItems[false] ?: emptyList()))
            .sortedBy { it.episode?.firstAired?.toMillis() }
        },
      )

      buildList {
        val hasNoFiltersActive = !filters.hasActiveFilters()
        if (pinnedItems.isNotEmpty() && (hasNoFiltersActive || isWidget)) {
          addAll(pinnedItems)
        }
        if (newItems.isNotEmpty() && (hasNoFiltersActive || isWidget)) {
          addAll(newItems)
        }
        if (airedItems.isNotEmpty() && (hasNoFiltersActive || isWidget)) {
          addAll(airedItems)
        }
        if (upcomingItems.isNotEmpty() && (filters.isUpcoming || hasNoFiltersActive || isWidget)) {
          val isCollapsed = settingsRepository.isProgressUpcomingCollapsed
          val upcomingHeader = ProgressListItem.Header.create(
            Type.UPCOMING,
            R.string.textWatchlistIncoming,
            isCollapsed,
          )
          addAll(listOf(upcomingHeader))
          if (!isCollapsed) addAll(upcomingItems)
        }
        if (onHoldItems.isNotEmpty() && (filters.isOnHold || hasNoFiltersActive || isWidget)) {
          val isCollapsed = settingsRepository.isProgressOnHoldCollapsed
          val onHoldHeader = ProgressListItem.Header.create(Type.ON_HOLD, R.string.textOnHold, isCollapsed)
          addAll(listOf(onHoldHeader))
          if (!isCollapsed) addAll(onHoldItems)
        }
      }
    }

  private fun loadFiltersItem(isUpcomingEnabled: Boolean): ProgressListItem.Filters =
    ProgressListItem.Filters(
      newAtTop = settingsRepository.sorting.progressShowsNewAtTop,
      sortOrder = settingsRepository.sorting.progressShowsSortOrder,
      sortType = settingsRepository.sorting.progressShowsSortType,
      isUpcoming = settingsRepository.filters.progressShowsUpcoming,
      isUpcomingEnabled = isUpcomingEnabled,
      isOnHold = settingsRepository.filters.progressShowsOnHold,
    )
}
