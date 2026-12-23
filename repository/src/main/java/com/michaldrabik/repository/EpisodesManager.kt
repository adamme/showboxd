package com.michaldrabik.repository

import com.michaldrabik.common.extensions.nowUtc
import com.michaldrabik.common.extensions.nowUtcMillis
import com.michaldrabik.common.extensions.toMillis
import com.michaldrabik.common.extensions.toUtcZone
import com.michaldrabik.data_local.database.model.EpisodesSyncLog
import com.michaldrabik.data_local.sources.EpisodesLocalDataSource
import com.michaldrabik.data_local.sources.EpisodesSyncLogLocalDataSource
import com.michaldrabik.data_local.sources.SeasonsLocalDataSource
import com.michaldrabik.data_local.utilities.TransactionsProvider
import com.michaldrabik.data_remote.RemoteDataSource
import com.michaldrabik.repository.mappers.Mappers
import com.michaldrabik.repository.scrob.ScrobSyncRepository
import com.michaldrabik.repository.shows.ShowsRepository
import com.michaldrabik.ui_model.Episode
import com.michaldrabik.ui_model.EpisodeBundle
import com.michaldrabik.ui_model.IdTrakt
import com.michaldrabik.ui_model.Season
import com.michaldrabik.ui_model.SeasonBundle
import com.michaldrabik.ui_model.Show
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import timber.log.Timber
import java.time.LocalDate
import java.time.ZonedDateTime
import javax.inject.Inject
import javax.inject.Singleton
import com.michaldrabik.data_local.database.model.Episode as EpisodeDb
import com.michaldrabik.data_local.database.model.Season as SeasonDb

@Singleton
class EpisodesManager @Inject constructor(
  private val showsRepository: ShowsRepository,
  private val episodesLocalSource: EpisodesLocalDataSource,
  private val seasonsLocalSource: SeasonsLocalDataSource,
  private val syncLogLocalSource: EpisodesSyncLogLocalDataSource,
  private val remoteSource: RemoteDataSource,
  private val transactions: TransactionsProvider,
  private val mappers: Mappers,
  private val scrobSyncRepository: ScrobSyncRepository,
) {

  private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  suspend fun getWatchedSeasonsIds(show: Show) = seasonsLocalSource.getAllWatchedIdsForShows(listOf(show.traktId))

  suspend fun getWatchedEpisodesIds(show: Show) = episodesLocalSource.getAllWatchedIdsForShows(listOf(show.traktId))

  suspend fun setSeasonWatched(
    seasonBundle: SeasonBundle,
    customDate: ZonedDateTime?,
  ): List<Episode> {
    val date = customDate?.toUtcZone() ?: nowUtc()
    val toAdd = mutableListOf<EpisodeDb>()
    var newlyCompleted = false
    transactions.withTransaction {
      val (season, show) = seasonBundle
      val localSeason = seasonsLocalSource.getById(season.ids.trakt.id)
      val wasWatched = localSeason?.isWatched == true
      val today = LocalDate.now()
      val anyFutureEpisode = season.episodes.any { ep ->
        ep.firstAired?.toLocalDate()?.isAfter(today) == true
      }
      val isCompletedSeason = season.number > 0 && !anyFutureEpisode
      val plannedCount = maxOf(season.episodeCount, localSeason?.episodesCount ?: 0, season.episodes.size)

      val dbSeason = mappers.season.toDatabase(season, show.ids.trakt, isCompletedSeason).copy(
        episodesCount = plannedCount,
        episodesAiredCount = maxOf(season.airedEpisodes, localSeason?.episodesAiredCount ?: 0, plannedCount),
        seasonFirstAired = season.firstAired ?: localSeason?.seasonFirstAired,
        rating = localSeason?.rating,
      )

      val watchedEpisodes = episodesLocalSource.getAllForSeason(season.ids.trakt.id).filter { it.isWatched }
      season.episodes.forEach { ep ->
        if (watchedEpisodes.none { it.idTrakt == ep.ids.trakt.id }) {
          val dbEpisode = mappers.episode.toDatabase(ep, season, show.ids.trakt, true, null, date)
          toAdd.add(dbEpisode)
        }
      }

      episodesLocalSource.upsert(toAdd)
      seasonsLocalSource.upsert(listOf(dbSeason))
      showsRepository.myShows.updateWatchedAt(show.traktId, date.toMillis())
      newlyCompleted = !wasWatched && isCompletedSeason
    }
    autoUndropIfNeeded(seasonBundle.show, date.toMillis())
    scrobSyncRepository.onLocalWatchChanged()
    if (newlyCompleted) {
      scrobSyncRepository.notifySeasonCompletedIfUnrated(
        show = seasonBundle.show,
        season = seasonBundle.season,
        watchedAtMillis = date.toMillis(),
      )
    }
    val showTmdbId = seasonBundle.show.ids.tmdb.id
    if (showTmdbId > 0L && remoteSource.scrobConfig.isScrobConfigured) {
      val seasonNum = seasonBundle.season.number
      val watchedAtIso = date.toInstant().toString()
      bgScope.launch {
        runCatching { remoteSource.scrob.postSeasonWatched(showTmdbId, seasonNum, watchedAtIso = watchedAtIso) }
          .onFailure { Timber.w(it, "Failed to push watched season to Scrob") }
      }
    }
    return toAdd.map { mappers.episode.fromDatabase(it) }
  }

  suspend fun setSeasonUnwatched(seasonBundle: SeasonBundle) {
    transactions.withTransaction {
      val (season, show) = seasonBundle

      val dbSeason = mappers.season.toDatabase(season, show.ids.trakt, false)
      val watchedEpisodes = episodesLocalSource.getAllForSeason(season.ids.trakt.id).filter { it.isWatched }
      val toSet = watchedEpisodes.map { it.copy(isWatched = false, lastExportedAt = null, lastWatchedAt = null) }

      val isShowFollowed = showsRepository.myShows.load(show.ids.trakt) != null

      when {
        isShowFollowed -> {
          episodesLocalSource.upsert(toSet)
          seasonsLocalSource.update(listOf(dbSeason))
          val remainingMaxMs = episodesLocalSource
            .getAllByShowId(show.traktId)
            .filter { it.isWatched }
            .mapNotNull { it.lastWatchedAt?.toMillis() }
            .maxOrNull() ?: 0L
          showsRepository.myShows.updateWatchedAt(show.traktId, remainingMaxMs)
        }
        else -> {
          episodesLocalSource.delete(toSet)
          seasonsLocalSource.delete(listOf(dbSeason))
        }
      }
    }
    scrobSyncRepository.clearSeasonRatePrompt(seasonBundle.show, seasonBundle.season.number)
    scrobSyncRepository.onLocalWatchChanged()
    val showTmdbId = seasonBundle.show.ids.tmdb.id
    if (showTmdbId > 0L && remoteSource.scrobConfig.isScrobConfigured) {
      val seasonNum = seasonBundle.season.number
      bgScope.launch {
        runCatching { remoteSource.scrob.deleteSeasonWatched(showTmdbId, seasonNum) }
          .onFailure { Timber.w(it, "Failed to push unwatched season to Scrob") }
      }
    }
  }

  suspend fun setEpisodeWatched(
    episodeId: Long,
    seasonId: Long,
    showId: IdTrakt,
    customDate: ZonedDateTime?,
  ) {
    val episodeDb = episodesLocalSource.getAllForSeason(seasonId).find { it.idTrakt == episodeId }!!
    val seasonDb = seasonsLocalSource.getById(seasonId)!!
    val show = showsRepository.myShows.load(showId)
      ?: showsRepository.hiddenShows.load(showId)
      ?: showsRepository.detailsShow.load(showId)
    setEpisodeWatched(
      episodeBundle = EpisodeBundle(
        episode = mappers.episode.fromDatabase(episodeDb),
        season = mappers.season.fromDatabase(seasonDb),
        show = show,
      ),
      customDate = customDate,
    )
  }

  suspend fun setEpisodeWatched(
    episodeBundle: EpisodeBundle,
    customDate: ZonedDateTime?,
  ) {
    val watchedZdt = customDate?.toUtcZone() ?: nowUtc()
    var newlyCompletedSeason: Season? = null
    transactions.withTransaction {
      val (episode, season, show) = episodeBundle

      val dbEpisode = mappers.episode.toDatabase(episode, season, show.ids.trakt, true, null, watchedZdt)
      val dbSeason = mappers.season.toDatabase(season, show.ids.trakt, false)

      val localSeason = seasonsLocalSource.getById(season.ids.trakt.id)
      val wasWatched = localSeason?.isWatched == true
      if (localSeason == null) {
        seasonsLocalSource.upsert(listOf(dbSeason))
      }
      episodesLocalSource.upsert(listOf(dbEpisode))
      showsRepository.myShows.updateWatchedAt(show.traktId, watchedZdt.toMillis())
      val nowWatched = onEpisodeSet(season, show)
      if (!wasWatched && nowWatched && season.number > 0) {
        newlyCompletedSeason = season
      }
    }
    autoUndropIfNeeded(episodeBundle.show, watchedZdt.toMillis())
    scrobSyncRepository.onLocalWatchChanged()
    newlyCompletedSeason?.let { completedSeason ->
      scrobSyncRepository.notifySeasonCompletedIfUnrated(
        show = episodeBundle.show,
        season = completedSeason,
        watchedAtMillis = watchedZdt.toMillis(),
      )
    }
    val showTmdbId = episodeBundle.show.ids.tmdb.id
    if (showTmdbId > 0L && remoteSource.scrobConfig.isScrobConfigured) {
      val ep = episodeBundle.episode
      val epTmdbId = ep.ids.tmdb.id.takeIf { it > 0L } ?: showTmdbId
      val watchedIso = watchedZdt.toInstant().toString()
      bgScope.launch {
        runCatching {
          remoteSource.scrob.postHistory(
            tmdbId = epTmdbId,
            mediaType = "episode",
            watchedAtIso = watchedIso,
            seriesTmdbId = showTmdbId,
            seasonNumber = ep.season,
            episodeNumber = ep.number,
          )
        }.onFailure { Timber.w(it, "Failed to push watched episode to Scrob") }
      }
    }
  }

  suspend fun setEpisodeUnwatched(episodeBundle: EpisodeBundle) {
    var becameUnwatched = false
    transactions.withTransaction {
      val (episode, season, show) = episodeBundle
      val wasWatched = seasonsLocalSource.getById(season.ids.trakt.id)?.isWatched == true

      val isShowFollowed = showsRepository.myShows.load(show.ids.trakt) != null
      val dbEpisode = mappers.episode.toDatabase(episode, season, show.ids.trakt, true, null, episode.lastWatchedAt)

      when {
        isShowFollowed -> {
          val ep = dbEpisode.copy(
            isWatched = false,
            lastExportedAt = null,
            lastWatchedAt = null,
          )
          episodesLocalSource.upsert(listOf(ep))
        }
        else -> {
          episodesLocalSource.delete(listOf(dbEpisode))
        }
      }

      val nowWatched = onEpisodeSet(season, show)
      becameUnwatched = wasWatched && !nowWatched
      if (isShowFollowed) {
        val remainingMaxMs = episodesLocalSource
          .getAllByShowId(show.traktId)
          .filter { it.isWatched }
          .mapNotNull { it.lastWatchedAt?.toMillis() }
          .maxOrNull() ?: 0L
        showsRepository.myShows.updateWatchedAt(show.traktId, remainingMaxMs)
      }
    }
    if (becameUnwatched) {
      scrobSyncRepository.clearSeasonRatePrompt(episodeBundle.show, episodeBundle.season.number)
    }
    scrobSyncRepository.onLocalWatchChanged()
    val showTmdbId = episodeBundle.show.ids.tmdb.id
    if (showTmdbId > 0L && remoteSource.scrobConfig.isScrobConfigured) {
      val ep = episodeBundle.episode
      bgScope.launch {
        runCatching {
          remoteSource.scrob.deleteEpisodeWatched(showTmdbId, ep.season, ep.number)
        }.onFailure { Timber.w(it, "Failed to push unwatched episode to Scrob") }
      }
    }
  }

  suspend fun setAllUnwatched(
    showId: IdTrakt,
    skipSpecials: Boolean = false,
  ) {
    var clearedSeasonNums: List<Int> = emptyList()
    transactions.withTransaction {
      val watchedEpisodes = episodesLocalSource.getAllByShowId(showId.id)
      val watchedSeasons = seasonsLocalSource.getAllByShowId(showId.id)

      val updateEpisodes = watchedEpisodes
        .filter { if (skipSpecials) it.seasonNumber > 0 else true }
        .map { it.copy(isWatched = false, lastExportedAt = null, lastWatchedAt = null) }
      val targetSeasons = watchedSeasons.filter { if (skipSpecials) it.seasonNumber > 0 else true }
      clearedSeasonNums = targetSeasons.filter { it.seasonNumber > 0 }.map { it.seasonNumber }
      val updateSeasons = targetSeasons.map { it.copy(isWatched = false) }

      episodesLocalSource.upsert(updateEpisodes)
      seasonsLocalSource.update(updateSeasons)
      val remainingMaxMs = if (skipSpecials) {
        watchedEpisodes
          .filter { it.seasonNumber == 0 && it.isWatched }
          .mapNotNull { it.lastWatchedAt?.toMillis() }
          .maxOrNull() ?: 0L
      } else {
        0L
      }
      showsRepository.myShows.updateWatchedAt(showId.id, remainingMaxMs)
    }
    val show = runCatching {
      showsRepository.myShows.load(showId)
        ?: showsRepository.hiddenShows.load(showId)
        ?: showsRepository.detailsShow.load(showId)
    }.getOrNull()
    if (show != null) {
      clearedSeasonNums.forEach { sNum -> scrobSyncRepository.clearSeasonRatePrompt(show, sNum) }
      val showTmdbId = show.ids.tmdb.id
      if (showTmdbId > 0L && remoteSource.scrobConfig.isScrobConfigured && clearedSeasonNums.isNotEmpty()) {
        val seasonsToDelete = clearedSeasonNums.toList()
        bgScope.launch {
          for (sNum in seasonsToDelete) {
            runCatching { remoteSource.scrob.deleteSeasonWatched(showTmdbId, sNum) }
              .onFailure { Timber.w(it, "Failed to push unwatched season %d to Scrob", sNum) }
          }
        }
      }
    }
    scrobSyncRepository.onLocalWatchChanged()
  }

  @Suppress("UNCHECKED_CAST")
  suspend fun invalidateSeasons(
    show: Show,
    remoteSeasons: List<Season>,
  ) {
    if (remoteSeasons.isEmpty()) {
      return
    }
    coroutineScope {
      val (localSeasons, localEpisodes) = awaitAll(
        async { seasonsLocalSource.getAllByShowId(show.traktId) },
        async { episodesLocalSource.getAllByShowId(show.traktId) },
      )
      localSeasons as List<SeasonDb>
      localEpisodes as List<EpisodeDb>

      val seasonsToAdd = mutableListOf<SeasonDb>()
      val episodesToAdd = mutableListOf<EpisodeDb>()

      remoteSeasons.forEach { remoteSeason ->
        var isAnyEpisodeUnwatched = false

        remoteSeason.episodes.forEach { remoteEpisode ->
          var localEpisode = localEpisodes.find {
            it.episodeNumber == remoteEpisode.number &&
              it.seasonNumber == remoteEpisode.season
          }
          if (localEpisode == null) {
            // Double check by Trakt ID as season/episode combination might be old.
            localEpisode = localEpisodes.find {
              it.idTrakt == remoteEpisode.ids.trakt.id
            }
          }

          val isWatched = localEpisode?.isWatched ?: false
          if (!isWatched) {
            isAnyEpisodeUnwatched = true
          }

          val episodeDb = mappers.episode.toDatabase(
            episode = remoteEpisode,
            season = remoteSeason,
            showId = show.ids.trakt,
            isWatched = isWatched,
            lastExportedAt = localEpisode?.lastExportedAt,
            lastWatchedAt = localEpisode?.lastWatchedAt,
          )
          episodesToAdd.add(episodeDb)
        }

        val seasonDb = mappers.season.toDatabase(
          season = remoteSeason,
          showId = show.ids.trakt,
          isWatched = remoteSeason.episodes.isNotEmpty() && !isAnyEpisodeUnwatched,
        )
        seasonsToAdd.add(seasonDb)
      }

      transactions.withTransaction {
        episodesLocalSource.deleteAllForShow(show.traktId)
        seasonsLocalSource.deleteAllForShow(show.traktId)

        seasonsLocalSource.upsert(seasonsToAdd)
        episodesLocalSource.upsertChunked(episodesToAdd)

        syncLogLocalSource.upsert(EpisodesSyncLog(show.traktId, nowUtcMillis()))
      }

      Timber.d("Episodes updated: ${episodesToAdd.size} Seasons updated: ${seasonsToAdd.size}")
    }
  }

  private suspend fun onEpisodeSet(
    season: Season,
    show: Show,
  ): Boolean {
    val localSeason = seasonsLocalSource.getById(season.ids.trakt.id)
    val localEpisodes = episodesLocalSource.getAllForSeason(season.ids.trakt.id).filter { it.episodeNumber > 0 }
    val plannedCount = maxOf(season.episodeCount, localSeason?.episodesCount ?: 0, localEpisodes.size)
    val today = LocalDate.now()
    val anyFutureEpisode = localEpisodes.any { ep ->
      ep.firstAired?.toLocalDate()?.isAfter(today) == true
    }
    val isWatched = season.number > 0 &&
      plannedCount > 0 &&
      !anyFutureEpisode &&
      localEpisodes.count { it.isWatched } >= plannedCount
    val dbSeason = mappers.season.toDatabase(season, show.ids.trakt, isWatched).let { mapped ->
      if (localSeason != null) {
        mapped.copy(
          episodesCount = maxOf(mapped.episodesCount, localSeason.episodesCount, plannedCount),
          episodesAiredCount = maxOf(mapped.episodesAiredCount, localSeason.episodesAiredCount, plannedCount),
          seasonFirstAired = mapped.seasonFirstAired ?: localSeason.seasonFirstAired,
          rating = localSeason.rating,
        )
      } else {
        mapped.copy(
          episodesCount = maxOf(mapped.episodesCount, plannedCount),
          episodesAiredCount = maxOf(mapped.episodesAiredCount, plannedCount),
        )
      }
    }
    seasonsLocalSource.upsert(listOf(dbSeason))
    return isWatched
  }

  private suspend fun autoUndropIfNeeded(
    show: Show,
    watchedAtMillis: Long,
  ) {
    if (showsRepository.hiddenShows.exists(show.ids.trakt)) {
      showsRepository.myShows.insert(show.ids.trakt, watchedAtMillis)
      if (remoteSource.scrobConfig.isScrobConfigured && show.ids.tmdb.id > 0L) {
        runCatching { remoteSource.scrob.undropShow(show.ids.tmdb.id) }
          .onFailure { Timber.w(it, "Failed to auto-undrop show on Scrob") }
      }
    }
  }
}
