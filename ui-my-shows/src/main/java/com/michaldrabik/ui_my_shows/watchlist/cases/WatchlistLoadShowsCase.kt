package com.michaldrabik.ui_my_shows.watchlist.cases

import com.michaldrabik.common.Config
import com.michaldrabik.common.dispatchers.CoroutineDispatchers
import com.michaldrabik.data_remote.scrob.model.MoviePriority
import com.michaldrabik.repository.TranslationsRepository
import com.michaldrabik.repository.images.ShowImagesProvider
import com.michaldrabik.repository.scrob.ScrobSyncRepository
import com.michaldrabik.repository.settings.SettingsRepository
import com.michaldrabik.repository.shows.ShowsRepository
import com.michaldrabik.ui_base.dates.DateFormatProvider
import com.michaldrabik.ui_model.Image
import com.michaldrabik.ui_model.ImageType
import com.michaldrabik.ui_model.Show
import com.michaldrabik.ui_model.SortOrder
import com.michaldrabik.ui_model.SpoilersSettings
import com.michaldrabik.ui_model.TraktRating
import com.michaldrabik.ui_model.Translation
import com.michaldrabik.ui_my_shows.common.helpers.ShowAudienceRatingResolver
import com.michaldrabik.ui_my_shows.common.recycler.CollectionListItem
import com.michaldrabik.ui_my_shows.watchlist.helpers.WatchlistItemFilter
import com.michaldrabik.ui_my_shows.watchlist.helpers.WatchlistItemSorter
import dagger.hilt.android.scopes.ViewModelScoped
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import java.time.format.DateTimeFormatter
import javax.inject.Inject

@ViewModelScoped
class WatchlistLoadShowsCase @Inject constructor(
  private val dispatchers: CoroutineDispatchers,
  private val ratingsCase: WatchlistRatingsCase,
  private val sorter: WatchlistItemSorter,
  private val filters: WatchlistItemFilter,
  private val showsRepository: ShowsRepository,
  private val translationsRepository: TranslationsRepository,
  private val settingsRepository: SettingsRepository,
  private val imagesProvider: ShowImagesProvider,
  private val dateFormatProvider: DateFormatProvider,
  private val scrobSyncRepository: ScrobSyncRepository,
  private val audienceRatingResolver: ShowAudienceRatingResolver,
) {

  suspend fun loadShows(
    searchQuery: String,
    highPriorityOnly: Boolean = false,
  ): List<CollectionListItem> =
    withContext(dispatchers.IO) {
      val language = translationsRepository.getLanguage()
      val ratings = ratingsCase.loadRatings()
      val audienceCtx = audienceRatingResolver.loadContext()
      val dateFormat = dateFormatProvider.loadFullDayFormat()
      val pinnedIds = scrobSyncRepository.getPinnedShowIds()
      val translations =
        if (language == Config.DEFAULT_LANGUAGE) {
          emptyMap()
        } else {
          translationsRepository.loadAllShowsLocal(language)
        }
      val spoilers = settingsRepository.spoilers.getAll()

      var filtersItem = loadFiltersItem()
      val filtersNetworks = filtersItem.networks
        .flatMap { network -> network.channels.map { it } }
      val filtersGenres = filtersItem.genres.map { it.slug.lowercase() }

      val shows = showsRepository.watchlistShows.loadAll()
      if (shows.any { it.ids.tmdb.id > 0L && (it.overview.isBlank() || it.genres.isEmpty()) }) {
        scrobSyncRepository.triggerWatchlistShowsDetailHydrationIfNeeded()
      }
      val postersByTmdb = imagesProvider.loadCachedImagesByTmdb(ImageType.POSTER)
      val showsItems = shows
        .map { show ->
          val image = imagesProvider.resolveFromCachedMap(show, ImageType.POSTER, postersByTmdb)
          CollectionListItem.ShowItem(
            isLoading = false,
            show = show,
            image = image,
            dateFormat = dateFormat,
            translation = translations[show.traktId],
            userRating = ratings[show.ids.trakt]?.rating,
            sortOrder = filtersItem.sortOrder,
            spoilers = CollectionListItem.ShowItem.Spoilers(
              isSpoilerHidden = spoilers.isWatchlistShowsHidden,
              isSpoilerRatingsHidden = spoilers.isWatchlistShowsRatingsHidden,
              isSpoilerTapToReveal = spoilers.isTapToReveal,
            ),
            priority = scrobSyncRepository.getShowPriorityForTmdb(show.ids.tmdb.id),
            isPinned = pinnedIds.contains(show.ids.tmdb.id),
            audienceRating = audienceRatingResolver.resolve(show, audienceCtx),
          )
        }
        .filter { item ->
          (!highPriorityOnly || item.priority == MoviePriority.HIGH) &&
            filters.filterByQuery(item, searchQuery) &&
            filters.filterUpcoming(item, filtersItem.upcoming) &&
            filters.filterNetworks(item, filtersNetworks) &&
            filters.filterGenres(item, filtersGenres)
        }.sortedWith(
          compareByDescending<CollectionListItem.ShowItem> { it.isPinned }
            .then(sorter.sort(filtersItem.sortOrder, filtersItem.sortType)),
        )

      filtersItem = filtersItem.copy(count = showsItems.size)

      if (showsItems.isNotEmpty() || filtersItem.hasActiveFilters()) {
        listOf(filtersItem) + showsItems
      } else {
        showsItems
      }
    }

  private fun loadFiltersItem(): CollectionListItem.FiltersItem =
    CollectionListItem.FiltersItem(
      sortOrder = settingsRepository.sorting.watchlistShowsSortOrder,
      sortType = settingsRepository.sorting.watchlistShowsSortType,
      networks = settingsRepository.filters.watchlistShowsNetworks,
      genres = settingsRepository.filters.watchlistShowsGenres,
      upcoming = settingsRepository.filters.watchlistShowsUpcoming,
      count = 0,
    )

  private fun CoroutineScope.toListItemAsync(
    show: Show,
    translation: Translation?,
    userRating: TraktRating?,
    dateFormat: DateTimeFormatter,
    sortOrder: SortOrder,
    spoilers: SpoilersSettings,
    priority: MoviePriority,
    isPinned: Boolean,
  ) = async {
    val image = imagesProvider.findCachedImage(show, ImageType.POSTER)
    CollectionListItem.ShowItem(
      isLoading = false,
      show = show,
      image = image,
      dateFormat = dateFormat,
      translation = translation,
      userRating = userRating?.rating,
      sortOrder = sortOrder,
      spoilers = CollectionListItem.ShowItem.Spoilers(
        isSpoilerHidden = spoilers.isWatchlistShowsHidden,
        isSpoilerRatingsHidden = spoilers.isWatchlistShowsRatingsHidden,
        isSpoilerTapToReveal = spoilers.isTapToReveal,
      ),
      priority = priority,
      isPinned = isPinned,
    )
  }
}
