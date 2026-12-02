package com.michaldrabik.repository.images

import com.michaldrabik.common.dispatchers.CoroutineDispatchers
import com.michaldrabik.data_local.LocalDataSource
import com.michaldrabik.data_remote.RemoteDataSource
import com.michaldrabik.repository.mappers.Mappers
import com.michaldrabik.ui_model.Episode
import com.michaldrabik.ui_model.IdTmdb
import com.michaldrabik.ui_model.Image
import com.michaldrabik.ui_model.ImageFamily.EPISODE
import com.michaldrabik.ui_model.ImageSource
import com.michaldrabik.ui_model.ImageStatus.AVAILABLE
import com.michaldrabik.ui_model.ImageStatus.UNAVAILABLE
import com.michaldrabik.ui_model.ImageType
import com.michaldrabik.ui_model.ImageType.FANART
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

@Singleton
class EpisodeImagesProvider @Inject constructor(
  private val dispatchers: CoroutineDispatchers,
  private val remoteSource: RemoteDataSource,
  private val localSource: LocalDataSource,
  private val mappers: Mappers,
) {

  companion object {
    fun computeEpisodeImageKey(
      showTmdbId: Long,
      seasonNumber: Int,
      episodeNumber: Int,
      fallbackEpisodeTraktId: Long = 0L,
    ): Long =
      if (showTmdbId > 0L) {
        10_000_000_000L +
          (showTmdbId * 1_000_000L) +
          (seasonNumber.coerceAtLeast(0) * 1_000L) +
          episodeNumber.coerceAtLeast(0)
      } else {
        10_000_000_000L + abs(fallbackEpisodeTraktId)
      }
  }

  @Volatile
  private var legacyPurged = false

  suspend fun loadRemoteImage(
    showId: IdTmdb,
    episode: Episode,
  ): Image =
    withContext(dispatchers.IO) {
      if (!legacyPurged) {
        legacyPurged = true
        runCatching { localSource.showImages.deleteLegacySharedEpisodeImages() }
      }

      val epImageKey = computeEpisodeImageKey(
        showTmdbId = showId.id,
        seasonNumber = episode.season,
        episodeNumber = episode.number,
        fallbackEpisodeTraktId = episode.ids.trakt.id,
      )
      val cachedImage = findCachedImage(epImageKey, FANART)
      if (cachedImage.status == AVAILABLE && cachedImage.fileUrl.isNotBlank()) {
        return@withContext cachedImage
      }

      var image = Image.createUnavailable(FANART)

      // 1. Scrob season episodes (respects show's active episode order & requires no separate TMDB API key)
      if (remoteSource.scrobConfig.isScrobConfigured && showId.id > 0L && episode.season >= 0) {
        val scrobStill = runCatching {
          remoteSource.scrob.fetchSeasonEpisodes(showId.id, episode.season)
            .firstOrNull { it.episodeNumber == episode.number }
            ?.stillPath
            .orEmpty()
        }.getOrDefault("")
        if (scrobStill.isNotBlank()) {
          image = Image(
            id = -1,
            idTvdb = episode.ids.tvdb,
            idTmdb = IdTmdb(epImageKey),
            type = FANART,
            family = EPISODE,
            fileUrl = scrobStill,
            thumbnailUrl = scrobStill,
            status = AVAILABLE,
            source = ImageSource.CUSTOM,
          )
        }
      }

      // 2. Direct TMDB fallback if Scrob didn't have a still image
      if (image.status != AVAILABLE && showId.id > 0L) {
        try {
          var remoteImage = remoteSource.tmdb.fetchEpisodeImage(showId.id, episode.season, episode.number)
          if (remoteImage == null && (episode.numberAbs ?: 0) > 0) {
            remoteImage = remoteSource.tmdb.fetchEpisodeImage(showId.id, episode.season, episode.numberAbs)
          }
          val filePath = remoteImage?.file_path.orEmpty()
          if (filePath.isNotBlank()) {
            image = Image(
              id = -1,
              idTvdb = episode.ids.tvdb,
              idTmdb = IdTmdb(epImageKey),
              type = FANART,
              family = EPISODE,
              fileUrl = filePath,
              thumbnailUrl = "",
              status = AVAILABLE,
              source = ImageSource.TMDB,
            )
          }
        } catch (error: Throwable) {
          Timber.w(error)
        }
      }

      when (image.status) {
        UNAVAILABLE -> {
          localSource.showImages.deleteByEpisodeId(
            id = epImageKey,
            type = image.type.key,
          )
        }
        else -> {
          localSource.showImages.insertEpisodeImage(mappers.image.toDatabaseShow(image))
        }
      }

      return@withContext image
    }

  private suspend fun findCachedImage(
    epImageKey: Long,
    type: ImageType,
  ): Image =
    when (val image = localSource.showImages.getByEpisodeId(epImageKey, type.key)) {
      null -> Image.createUnknown(type, EPISODE)
      else -> mappers.image.fromDatabase(image).copy(type = type)
    }
}
