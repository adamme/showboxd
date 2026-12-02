package com.michaldrabik.ui_statistics

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.michaldrabik.common.Config
import com.michaldrabik.data_local.LocalDataSource
import com.michaldrabik.data_local.database.model.Episode
import com.michaldrabik.repository.TranslationsRepository
import com.michaldrabik.repository.images.ShowImagesProvider
import com.michaldrabik.repository.mappers.Mappers
import com.michaldrabik.repository.shows.ShowsRepository
import com.michaldrabik.ui_base.utilities.extensions.SUBSCRIBE_STOP_TIMEOUT
import com.michaldrabik.ui_base.utilities.extensions.combine
import com.michaldrabik.ui_model.Genre
import com.michaldrabik.ui_model.Image
import com.michaldrabik.ui_model.ImageType.POSTER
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
import java.time.ZoneId
import java.time.ZonedDateTime
import javax.inject.Inject

@HiltViewModel
class StatisticsViewModel @Inject constructor(
  private val ratingsCase: StatisticsLoadRatingsCase,
  private val showsRepository: ShowsRepository,
  private val translationsRepository: TranslationsRepository,
  private val imagesProvider: ShowImagesProvider,
  private val localSource: LocalDataSource,
  private val mappers: Mappers,
) : ViewModel() {

  private val mostWatchedShowsState = MutableStateFlow<List<StatisticsMostWatchedItem>?>(null)
  private val mostWatchedTotalCountState = MutableStateFlow<Int?>(null)
  private val totalTimeSpentMinutesState = MutableStateFlow<Int?>(null)
  private val totalWatchedEpisodesState = MutableStateFlow<Int?>(null)
  private val totalWatchedEpisodesShowsState = MutableStateFlow<Int?>(null)
  private val topGenresState = MutableStateFlow<List<Genre>?>(null)
  private val ratingsState = MutableStateFlow<List<StatisticsRatingItem>?>(null)

  private var takeLimit = 5

  fun loadData(
    limit: Int = 0,
    initialDelay: Long = 150L,
  ) {
    takeLimit += limit
    viewModelScope.launch {
      val localZone = ZoneId.systemDefault()
      val currentYear = ZonedDateTime.now(localZone).year
      val language = translationsRepository.getLanguage()

      val myShows = showsRepository.myShows.loadAll()
      val watchlistShows = showsRepository.watchlistShows.loadAll()
      val hiddenShows = showsRepository.hiddenShows.loadAll()

      val shows = (myShows + watchlistShows + hiddenShows).distinctBy { it.traktId }
      val showsIds = shows.map { it.traktId }

      val episodesThisYear = batchEpisodes(showsIds).filter { ep ->
        ep.lastWatchedAt?.withZoneSameInstant(localZone)?.year == currentYear
      }
      val watchedShowIdsThisYear = episodesThisYear.map { it.idShowTrakt }.toSet()
      val showsThisYear = shows.filter { it.traktId in watchedShowIdsThisYear }

      val genres = extractTopGenres(showsThisYear)
      val mostWatchedShows = showsThisYear
        .map { show ->
          val showEpisodes = episodesThisYear.filter { it.idShowTrakt == show.traktId }
          val translation = loadTranslation(language, show)
          StatisticsMostWatchedItem(
            show = show,
            seasonsCount = showEpisodes.map { it.seasonNumber }.distinct().count().toLong(),
            episodes = showEpisodes.map { mappers.episode.fromDatabase(it) },
            image = Image.createUnknown(POSTER),
            translation = translation,
          )
        }.sortedByDescending { item -> item.episodes.sumOf { it.runtime.coerceAtLeast(0) } }
        .take(takeLimit)
        .map {
          it.copy(image = imagesProvider.findCachedImage(it.show, POSTER))
        }

      delay(initialDelay)

      mostWatchedShowsState.value = mostWatchedShows
      mostWatchedTotalCountState.value = showsThisYear.size
      totalTimeSpentMinutesState.value = episodesThisYear.sumOf { it.runtime.coerceAtLeast(0) }
      totalWatchedEpisodesState.value = episodesThisYear.count()
      totalWatchedEpisodesShowsState.value = showsThisYear.size
      topGenresState.value = genres
    }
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

  private fun extractTopGenres(shows: List<Show>) =
    shows
      .flatMap { it.genres }
      .asSequence()
      .filter { it.isNotBlank() }
      .distinct()
      .map { genre -> Pair(Genre.fromSlug(genre), shows.count { genre in it.genres }) }
      .sortedByDescending { it.second }
      .map { it.first }
      .toList()
      .filterNotNull()

  private suspend fun loadTranslation(
    language: String,
    show: Show,
  ) = if (language == Config.DEFAULT_LANGUAGE) {
    null
  } else {
    translationsRepository.loadTranslation(show, language, true)
  }

  val uiState = combine(
    mostWatchedShowsState,
    mostWatchedTotalCountState,
    totalTimeSpentMinutesState,
    totalWatchedEpisodesState,
    totalWatchedEpisodesShowsState,
    topGenresState,
    ratingsState,
  ) { s1, s2, s3, s4, s5, s6, s7 ->
    StatisticsUiState(
      mostWatchedShows = s1,
      mostWatchedTotalCount = s2,
      totalTimeSpentMinutes = s3,
      totalWatchedEpisodes = s4,
      totalWatchedEpisodesShows = s5,
      topGenres = s6,
      ratings = s7,
    )
  }.stateIn(
    scope = viewModelScope,
    started = SharingStarted.WhileSubscribed(SUBSCRIBE_STOP_TIMEOUT),
    initialValue = StatisticsUiState(),
  )
}
