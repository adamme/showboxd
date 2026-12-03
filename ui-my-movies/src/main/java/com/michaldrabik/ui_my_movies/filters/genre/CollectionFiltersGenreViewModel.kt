package com.michaldrabik.ui_my_movies.filters.genre

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.michaldrabik.repository.settings.SettingsRepository
import com.michaldrabik.ui_base.utilities.extensions.SUBSCRIBE_STOP_TIMEOUT
import com.michaldrabik.ui_base.viewmodel.ChannelsDelegate
import com.michaldrabik.ui_base.viewmodel.DefaultChannelsDelegate
import com.michaldrabik.ui_model.Genre
import com.michaldrabik.ui_my_movies.filters.CollectionFiltersOrigin
import com.michaldrabik.ui_my_movies.filters.CollectionFiltersOrigin.HIDDEN_MOVIES
import com.michaldrabik.ui_my_movies.filters.CollectionFiltersOrigin.MY_MOVIES
import com.michaldrabik.ui_my_movies.filters.CollectionFiltersOrigin.WATCHLIST_MOVIES
import com.michaldrabik.ui_my_movies.filters.CollectionFiltersUiEvent.ApplyFilters
import com.michaldrabik.ui_my_movies.filters.CollectionFiltersUiEvent.CloseFilters
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
internal class CollectionFiltersGenreViewModel @Inject constructor(
  private val settingsRepository: SettingsRepository,
) : ViewModel(),
  ChannelsDelegate by DefaultChannelsDelegate() {

  private val genresState = MutableStateFlow<List<Genre>?>(null)
  private val pinnedGenresState = MutableStateFlow<Set<Genre>>(emptySet())
  private val loadingState = MutableStateFlow(false)

  private lateinit var origin: CollectionFiltersOrigin
  private var initialGenres: List<Genre> = emptyList()

  fun loadData(origin: CollectionFiltersOrigin) {
    this.origin = origin
    val current = when (origin) {
      MY_MOVIES -> settingsRepository.filters.myMoviesGenres
      WATCHLIST_MOVIES -> settingsRepository.filters.watchlistMoviesGenres
      HIDDEN_MOVIES -> settingsRepository.filters.hiddenMoviesGenres
    }.toList()
    initialGenres = current
    genresState.value = current
    pinnedGenresState.value = settingsRepository.filters.pinnedMovieGenres
  }

  fun togglePinGenre(
    genre: Genre,
    currentSelected: List<Genre>,
  ) {
    genresState.value = currentSelected
    val updated = pinnedGenresState.value.toMutableSet().apply {
      if (!add(genre)) remove(genre)
    }
    pinnedGenresState.value = updated
    settingsRepository.filters.pinnedMovieGenres = updated
  }

  fun saveGenres(genres: List<Genre>) {
    viewModelScope.launch {
      if (genres == initialGenres) {
        eventChannel.send(CloseFilters)
        return@launch
      }
      when (origin) {
        MY_MOVIES -> settingsRepository.filters.myMoviesGenres = genres
        WATCHLIST_MOVIES -> settingsRepository.filters.watchlistMoviesGenres = genres
        HIDDEN_MOVIES -> settingsRepository.filters.hiddenMoviesGenres = genres
      }
      eventChannel.send(ApplyFilters)
    }
  }

  val uiState = combine(
    genresState,
    pinnedGenresState,
    loadingState,
  ) { s1, s2, s3 ->
    CollectionFiltersGenreUiState(
      genres = s1,
      pinnedGenres = s2,
      isLoading = s3,
    )
  }.stateIn(
    scope = viewModelScope,
    started = SharingStarted.WhileSubscribed(SUBSCRIBE_STOP_TIMEOUT),
    initialValue = CollectionFiltersGenreUiState(),
  )
}
