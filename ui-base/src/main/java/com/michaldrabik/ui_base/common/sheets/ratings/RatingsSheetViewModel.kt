package com.michaldrabik.ui_base.common.sheets.ratings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.michaldrabik.common.errors.ErrorHelper
import com.michaldrabik.common.errors.ShowlyError.CoroutineCancellation
import com.michaldrabik.common.errors.ShowlyError.UnauthorizedError
import com.michaldrabik.data_local.LocalDataSource
import com.michaldrabik.repository.mappers.Mappers
import com.michaldrabik.repository.scrob.ScrobSyncRepository
import com.michaldrabik.ui_base.R
import com.michaldrabik.ui_base.common.sheets.ratings.RatingsBottomSheet.Options.Operation
import com.michaldrabik.ui_base.common.sheets.ratings.RatingsBottomSheet.Options.Type
import com.michaldrabik.ui_base.common.sheets.ratings.cases.RatingsEpisodeCase
import com.michaldrabik.ui_base.common.sheets.ratings.cases.RatingsMovieCase
import com.michaldrabik.ui_base.common.sheets.ratings.cases.RatingsSeasonCase
import com.michaldrabik.ui_base.common.sheets.ratings.cases.RatingsShowCase
import com.michaldrabik.ui_base.utilities.events.MessageEvent
import com.michaldrabik.ui_base.utilities.extensions.SUBSCRIBE_STOP_TIMEOUT
import com.michaldrabik.ui_base.viewmodel.ChannelsDelegate
import com.michaldrabik.ui_base.viewmodel.DefaultChannelsDelegate
import com.michaldrabik.ui_model.IdTrakt
import com.michaldrabik.ui_model.Season
import com.michaldrabik.ui_model.TraktRating
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import javax.inject.Inject

@HiltViewModel
class RatingsSheetViewModel @Inject constructor(
  private val showRatingsCase: RatingsShowCase,
  private val movieRatingsCase: RatingsMovieCase,
  private val episodeRatingsCase: RatingsEpisodeCase,
  private val seasonRatingsCase: RatingsSeasonCase,
  private val localSource: LocalDataSource,
  private val mappers: Mappers,
  private val scrobSyncRepository: ScrobSyncRepository,
) : ViewModel(),
  ChannelsDelegate by DefaultChannelsDelegate() {

  private fun isBeforeSunriseNow(): Boolean = LocalTime.now().hour < 4

  private val loadingState = MutableStateFlow(false)
  private val ratingState = MutableStateFlow<TraktRating?>(null)
  private val isInitialRatingState = MutableStateFlow(false)
  private val heartState = MutableStateFlow(false)
  private val sunriseState = MutableStateFlow(isBeforeSunriseNow())
  private val dateState = MutableStateFlow(
    if (isBeforeSunriseNow()) LocalDate.now().minusDays(1) else LocalDate.now(),
  )

  private var userPickedDate = false
  private var existingWatchMillis: Long? = null
  private var resolvedTmdbId: Long = -1L
  private var resolvedMediaType: String = "movie"

  fun loadRating(
    idTrakt: IdTrakt,
    type: Type,
    isNewWatchLog: Boolean = false,
  ) {
    viewModelScope.launch {
      try {
        val beforeSunrise = isBeforeSunriseNow()
        sunriseState.value = beforeSunrise
        val sysZone = ZoneId.systemDefault()

        when (type) {
          Type.MOVIE -> {
            resolvedMediaType = "movie"
            resolvedTmdbId = localSource.movies.getById(idTrakt.id)?.idTmdb ?: -1L
            val myMovie = localSource.myMovies.getById(idTrakt.id)
            existingWatchMillis = myMovie?.createdAt?.takeIf { it > 0L }
              ?: myMovie?.updatedAt?.takeIf { it > 0L }
          }
          Type.SHOW -> {
            resolvedMediaType = "series"
            resolvedTmdbId = localSource.shows.getById(idTrakt.id)?.idTmdb ?: -1L
            existingWatchMillis = null
          }
          Type.EPISODE -> {
            resolvedMediaType = "series"
            resolvedTmdbId = -1L
            existingWatchMillis = null
          }
          Type.SEASON -> {
            resolvedMediaType = "series"
            val showTraktId = localSource.seasons.getById(idTrakt.id)?.idShowTrakt
            resolvedTmdbId = showTraktId?.let { localSource.shows.getById(it)?.idTmdb } ?: -1L
            existingWatchMillis = localSource.episodes.getAllForSeason(idTrakt.id)
              .mapNotNull { it.lastWatchedAt?.toInstant()?.toEpochMilli() }
              .maxOrNull()
          }
        }
        if (resolvedTmdbId > 0L) {
          heartState.value = scrobSyncRepository.isHearted(resolvedTmdbId, resolvedMediaType)
        }
        val rating = when (type) {
          Type.SHOW -> showRatingsCase.loadRating(idTrakt)
          Type.MOVIE -> movieRatingsCase.loadRating(idTrakt)
          Type.EPISODE -> episodeRatingsCase.loadRating(idTrakt)
          Type.SEASON -> seasonRatingsCase.loadRating(idTrakt)
        }
        val isUnrated = (rating == TraktRating.EMPTY)
        val isFreshWatch = isNewWatchLog || existingWatchMillis == null
        isInitialRatingState.value = isUnrated && isFreshWatch
        if (!userPickedDate) {
          if (isFreshWatch && isUnrated) {
            dateState.value = if (beforeSunrise) LocalDate.now().minusDays(1) else LocalDate.now()
          } else {
            val recordedMs = existingWatchMillis
            val existingDate = when {
              recordedMs != null -> Instant.ofEpochMilli(recordedMs).atZone(sysZone).toLocalDate()
              !isUnrated -> rating.ratedAt.withZoneSameInstant(sysZone).toLocalDate()
              else -> if (beforeSunrise) LocalDate.now().minusDays(1) else LocalDate.now()
            }
            dateState.value = existingDate
          }
        }
        ratingState.value = rating
      } catch (error: Throwable) {
        handleError(error)
      }
    }
  }

  fun toggleHeart() {
    heartState.value = !heartState.value
  }

  fun setWatchDate(date: LocalDate) {
    userPickedDate = true
    dateState.value = date
  }

  fun saveRating(
    rating: Int,
    id: IdTrakt,
    type: Type,
    seasonNumber: Int?,
    episodeNumber: Int?,
    isNewWatchLog: Boolean = false,
  ) {
    viewModelScope.launch {
      try {
        loadingState.value = true
        val sysZone = ZoneId.systemDefault()
        val today = LocalDate.now()
        val chosenDate = dateState.value
        val isHearted = heartState.value

        val myMovie = if (type == Type.MOVIE) localSource.myMovies.getById(id.id) else null
        val recordedWatchMs = existingWatchMillis
          ?: myMovie?.createdAt?.takeIf { it > 0L }
          ?: myMovie?.updatedAt?.takeIf { it > 0L }
        val recordedWatchDate = recordedWatchMs?.let { Instant.ofEpochMilli(it).atZone(sysZone).toLocalDate() }

        val isFreshWatch = isNewWatchLog || recordedWatchMs == null
        val userChangedWatchDate = userPickedDate && (recordedWatchDate == null || chosenDate != recordedWatchDate)
        val shouldUpdateWatchDate = isFreshWatch || userChangedWatchDate

        val watchedZdt: ZonedDateTime = if (!shouldUpdateWatchDate && recordedWatchMs != null) {
          Instant.ofEpochMilli(recordedWatchMs).atZone(sysZone)
        } else if (chosenDate == today) {
          if (recordedWatchMs != null && recordedWatchDate == today) {
            Instant.ofEpochMilli(recordedWatchMs).atZone(sysZone)
          } else {
            ZonedDateTime.now(sysZone)
          }
        } else if (!userPickedDate && chosenDate == today.minusDays(1)) {
          chosenDate.atTime(23, 59, 0).atZone(sysZone)
        } else {
          chosenDate.atStartOfDay(sysZone).plusHours(12)
        }

        when (type) {
          Type.SHOW -> {
            showRatingsCase.saveRating(id, rating)
            if (resolvedTmdbId > 0L && scrobSyncRepository.isHearted(resolvedTmdbId, "series") != isHearted) {
              scrobSyncRepository.toggleHeart(resolvedTmdbId, "series")
            }
          }
          Type.MOVIE -> {
            val dbMovie = localSource.movies.getById(id.id)
            if (dbMovie != null) {
              val movie = mappers.movie.fromDatabase(dbMovie)
              scrobSyncRepository.rateAndHeartMovie(
                movie = movie,
                stars = rating / 2f,
                hearted = isHearted,
                watchedAt = watchedZdt,
                updateWatchDate = shouldUpdateWatchDate,
                replaceExistingWatchDate = !isFreshWatch && userChangedWatchDate,
              )
            } else {
              movieRatingsCase.saveRating(id, rating)
              scrobSyncRepository.dismissMovieRatePrompt(resolvedTmdbId, id.id)
            }
          }
          Type.EPISODE -> {
            episodeRatingsCase.saveRating(id, rating, seasonNumber ?: -1, episodeNumber ?: -1)
          }
          Type.SEASON -> {
            val dbSeason = localSource.seasons.getById(id.id)
            val dbShow = dbSeason?.let { localSource.shows.getById(it.idShowTrakt) }
            if (dbSeason != null && dbShow != null) {
              val seasonModel = mappers.season.fromDatabase(dbSeason)
              val showModel = mappers.show.fromDatabase(dbShow)
              val effectiveRatedAt = if (userChangedWatchDate) {
                watchedZdt
              } else {
                recordedWatchMs?.let { Instant.ofEpochMilli(it).atZone(sysZone) }
                  ?: ratingState.value?.takeIf { it != TraktRating.EMPTY }?.ratedAt
                  ?: watchedZdt
              }
              scrobSyncRepository.rateAndHeartSeason(
                show = showModel,
                season = seasonModel,
                stars = rating / 2f,
                hearted = isHearted,
                ratedAt = effectiveRatedAt,
                updateSeasonWatchDate = userChangedWatchDate,
              )
            } else {
              seasonRatingsCase.saveRating(id, rating, seasonNumber ?: -1)
              val showTraktId = dbSeason?.idShowTrakt ?: 0L
              scrobSyncRepository.dismissSeasonRatePrompt(resolvedTmdbId, showTraktId, seasonNumber ?: -1)
            }
          }
        }
        eventChannel.send(FinishUiEvent(operation = Operation.SAVE))
      } catch (error: Throwable) {
        loadingState.value = false
        handleError(error)
      }
    }
  }

  fun removeRating(
    id: IdTrakt,
    type: Type,
  ) {
    viewModelScope.launch {
      try {
        loadingState.value = true
        when (type) {
          Type.SHOW -> showRatingsCase.deleteRating(id)
          Type.MOVIE -> movieRatingsCase.deleteRating(id)
          Type.EPISODE -> episodeRatingsCase.deleteRating(id)
          Type.SEASON -> seasonRatingsCase.deleteRating(id)
        }
        if (resolvedTmdbId > 0L && scrobSyncRepository.isHearted(resolvedTmdbId, resolvedMediaType)) {
          scrobSyncRepository.toggleHeart(resolvedTmdbId, resolvedMediaType)
        }
        eventChannel.send(FinishUiEvent(operation = Operation.REMOVE))
      } catch (error: Throwable) {
        loadingState.value = false
        handleError(error)
      }
    }
  }

  private suspend fun handleError(error: Throwable) {
    when (ErrorHelper.parse(error)) {
      is UnauthorizedError -> messageChannel.send(MessageEvent.Error(R.string.errorTraktAuthorization))
      is CoroutineCancellation -> return
      else -> messageChannel.send(MessageEvent.Error(R.string.errorGeneral))
    }
  }

  val uiState = combine(
    combine(loadingState, ratingState, isInitialRatingState) { a, b, c -> Triple(a, b, c) },
    heartState,
    dateState,
    sunriseState,
  ) { (loading, rating, isInitial), hearted, date, sunrise ->
    RatingsUiState(
      isLoading = loading,
      rating = rating,
      isInitialRating = isInitial,
      isHearted = hearted,
      selectedDate = date,
      isBeforeSunrise = sunrise,
    )
  }.stateIn(
    scope = viewModelScope,
    started = SharingStarted.WhileSubscribed(SUBSCRIBE_STOP_TIMEOUT),
    initialValue = RatingsUiState(),
  )
}
