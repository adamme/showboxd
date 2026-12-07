package com.michaldrabik.repository.images

import com.michaldrabik.common.dispatchers.CoroutineDispatchers
import com.michaldrabik.data_local.LocalDataSource
import com.michaldrabik.data_remote.RemoteDataSource
import com.michaldrabik.data_remote.aws.model.AwsImages
import com.michaldrabik.data_remote.tmdb.model.TmdbImage
import com.michaldrabik.data_remote.tmdb.model.TmdbImages
import com.michaldrabik.repository.TranslationsRepository
import com.michaldrabik.repository.mappers.Mappers
import com.michaldrabik.ui_model.IdTmdb
import com.michaldrabik.ui_model.IdTrakt
import com.michaldrabik.ui_model.IdTvdb
import com.michaldrabik.ui_model.Image
import com.michaldrabik.ui_model.ImageFamily.SHOW
import com.michaldrabik.ui_model.ImageSource.AWS
import com.michaldrabik.ui_model.ImageSource.CUSTOM
import com.michaldrabik.ui_model.ImageSource.TMDB
import com.michaldrabik.ui_model.ImageStatus.AVAILABLE
import com.michaldrabik.ui_model.ImageStatus.UNAVAILABLE
import com.michaldrabik.ui_model.ImageType
import com.michaldrabik.ui_model.ImageType.FANART
import com.michaldrabik.ui_model.ImageType.FANART_WIDE
import com.michaldrabik.ui_model.ImageType.POSTER
import com.michaldrabik.ui_model.Show
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ShowImagesProvider @Inject constructor(
  private val dispatchers: CoroutineDispatchers,
  private val remoteSource: RemoteDataSource,
  private val localSource: LocalDataSource,
  private val mappers: Mappers,
  private var translationsRepository: TranslationsRepository,
) {

  private val unavailableCache = mutableSetOf<IdTrakt>()
  private var awsImagesCache: AwsImages? = null

  suspend fun loadCachedImagesByTmdb(type: ImageType): Map<Long, Image> =
    withContext(dispatchers.IO) {
      localSource.showImages
        .getAllByType(type.key)
        .associate { img ->
          img.idTmdb to mappers.image.fromDatabase(img).copy(type = type)
        }
    }

  fun resolveFromCachedMap(
    show: Show,
    type: ImageType,
    cachedByTmdb: Map<Long, Image>,
  ): Image =
    cachedByTmdb[show.ids.tmdb.id]
      ?: if (unavailableCache.contains(show.ids.trakt)) {
        Image.createUnavailable(type, SHOW)
      } else {
        Image.createUnknown(type, SHOW)
      }

  suspend fun findCachedImage(
    show: Show,
    type: ImageType,
  ): Image =
    withContext(dispatchers.IO) {
      val image = localSource.showImages.getByShowId(show.ids.tmdb.id, type.key)
      when (image) {
        null -> {
          if (unavailableCache.contains(show.ids.trakt)) {
            Image.createUnavailable(type, SHOW)
          } else {
            Image.createUnknown(type, SHOW)
          }
        }
        else -> {
          mappers.image.fromDatabase(image).copy(type = type)
        }
      }
    }

  suspend fun loadRemoteImage(
    show: Show,
    type: ImageType,
    force: Boolean = false,
  ): Image =
    withContext(dispatchers.IO) {
      val tvdbId = show.ids.tvdb
      val tmdbId = show.ids.tmdb

      val cachedImage = findCachedImage(show, type)
      if (cachedImage.status in arrayOf(AVAILABLE, UNAVAILABLE)) {
        if (!force || cachedImage.source == CUSTOM) {
          return@withContext cachedImage
        }
      }

      // Prefer self-hosted Scrob first to avoid external TMDB API rate limits
      if (tmdbId.id > 0L && remoteSource.scrobConfig.isScrobConfigured && type in arrayOf(POSTER, FANART, FANART_WIDE)) {
        val detail = runCatching { remoteSource.scrob.fetchShowDetail(tmdbId.id) }.getOrNull()?.media
        val scrobUrl = when (type) {
          POSTER -> detail?.posterPath.orEmpty()
          FANART, FANART_WIDE -> detail?.backdropPath.orEmpty().ifBlank { detail?.posterPath.orEmpty() }
          else -> ""
        }
        if (scrobUrl.isNotBlank()) {
          val scrobImage = Image.createAvailable(show.ids, type, SHOW, scrobUrl, CUSTOM)
          localSource.showImages.insertShowImage(mappers.image.toDatabaseShow(scrobImage))
          val extraType = if (type == POSTER) FANART else POSTER
          val extraUrl = if (extraType == FANART) detail?.backdropPath.orEmpty() else detail?.posterPath.orEmpty()
          if (extraUrl.isNotBlank()) {
            val extraImage = Image.createAvailable(show.ids, extraType, SHOW, extraUrl, CUSTOM)
            localSource.showImages.insertShowImage(mappers.image.toDatabaseShow(extraImage))
          }
          return@withContext scrobImage
        }
      }

      var source = TMDB
      val images = if (remoteSource.scrobConfig.hasTmdbKey && tmdbId.id > 0L) {
        runCatching { remoteSource.tmdb.fetchShowImages(tmdbId.id) }.getOrNull() ?: TmdbImages.EMPTY
      } else {
        TmdbImages.EMPTY
      }

      var typeImages = when (type) {
        POSTER -> images.posters ?: emptyList()
        FANART, FANART_WIDE -> images.backdrops ?: emptyList()
        else -> throw Error("Invalid type")
      }
      // If requested poster is unavailable try backing up to a fanart
      if (typeImages.isEmpty() && type == POSTER) {
        typeImages = images.backdrops ?: emptyList()
        if (typeImages.isEmpty()) {
          // Use custom uploaded S3 image as a final backup
          loadAwsImagesCache()
          awsImagesCache?.posters?.find { poster -> poster.idTmdb == tmdbId.id }?.let {
            val path = "posters/${it.idTmdb}.${it.fileType}"
            typeImages = listOf(TmdbImage(path, 0F, 0, "en"))
            source = AWS
          }
        }
      }

      // Use custom uploaded S3 image as a first backup for fanart.
      if (typeImages.isEmpty() && type in arrayOf(FANART, FANART_WIDE)) {
        loadAwsImagesCache()
        val awsImage = awsImagesCache?.fanarts?.find { fanart -> fanart.idTmdb == tmdbId.id }
        if (awsImage != null) {
          val path = "fanarts/${awsImage.idTmdb}.${awsImage.fileType}"
          typeImages = listOf(TmdbImage(path, 0F, 0, "en"))
          source = AWS
        } else if (show.traktId > 0L && remoteSource.scrobConfig.hasTraktClientId) {
          // If requested fanart is unavailable try backing up to an episode image
          val seasons = runCatching { remoteSource.trakt.fetchSeasons(show.traktId) }.getOrDefault(emptyList())
          if (seasons.isNotEmpty()) {
            val episode = seasons[0].episodes?.firstOrNull()
            episode?.let { ep ->
              runCatching {
                val backupImage = remoteSource.tmdb.fetchEpisodeImage(tmdbId.id, ep.season, ep.number)
                backupImage?.let {
                  typeImages = listOf(TmdbImage(it.file_path, 0F, 0, "en"))
                }
              }
            }
          }
        }
      }

      val remoteImage = findBestImage(typeImages, type)
      val image = when {
        remoteImage != null -> Image.createAvailable(show.ids, type, SHOW, remoteImage.file_path, source)
        else -> Image.createUnavailable(type)
      }

      when (image.status) {
        UNAVAILABLE -> {
          unavailableCache.add(show.ids.trakt)
          localSource.showImages.deleteByShowId(tmdbId.id, image.type.key)
        }
        else -> {
          localSource.showImages.insertShowImage(mappers.image.toDatabaseShow(image))
          saveExtraImage(tmdbId, tvdbId, images, type)
        }
      }

      image
    }

  private suspend fun saveExtraImage(
    tmdbId: IdTmdb,
    tvdbId: IdTvdb,
    images: TmdbImages,
    targetType: ImageType,
  ) {
    val extraType = if (targetType == POSTER) FANART else POSTER
    val typeImages = when (extraType) {
      POSTER -> images.posters ?: emptyList()
      FANART, FANART_WIDE -> images.backdrops ?: emptyList()
      else -> throw Error("Invalid type")
    }
    findBestImage(typeImages, extraType)?.let {
      val extraImage = Image(-1, tvdbId, tmdbId, extraType, SHOW, it.file_path, "", AVAILABLE, TMDB)
      localSource.showImages.insertShowImage(mappers.image.toDatabaseShow(extraImage))
    }
  }

  suspend fun loadRemoteImages(
    show: Show,
    type: ImageType,
  ): List<Image> =
    withContext(dispatchers.IO) {
      val tmdbId = show.ids.tmdb
      if (!remoteSource.scrobConfig.hasTmdbKey || tmdbId.id <= 0L) {
        return@withContext emptyList()
      }
      val remoteImages = runCatching { remoteSource.tmdb.fetchShowImages(tmdbId.id) }.getOrNull()
        ?: return@withContext emptyList()
      val typeImages = when (type) {
        POSTER -> remoteImages.posters ?: emptyList()
        FANART, FANART_WIDE -> remoteImages.backdrops ?: emptyList()
        else -> throw Error("Invalid type")
      }
      typeImages
        .map {
          Image.createAvailable(show.ids, type, SHOW, it.file_path, TMDB)
        }
    }

  private suspend fun loadAwsImagesCache() {
    if (awsImagesCache == null) {
      val awsImages = remoteSource.aws.fetchImagesList()
      awsImagesCache = awsImages.copy()
    }
  }

  private fun findBestImage(
    images: List<TmdbImage>,
    type: ImageType,
  ): TmdbImage? {
    val language = translationsRepository.getLanguage()
    val comparator = when (type) {
      POSTER -> compareBy<TmdbImage> { it.isLanguage(language) }
        .thenBy { it.isEnglish() }
        .thenBy { it.isPlain() }
      else -> compareBy<TmdbImage> { it.isPlain() }
        .thenBy { it.isLanguage(language) }
        .thenBy { it.isEnglish() }
    }
    return images.maxWithOrNull(comparator.thenBy { it.getVoteScore() })
  }

  suspend fun deleteLocalCache() =
    withContext(dispatchers.IO) {
      localSource.showImages.deleteAll()
    }

  fun clear() = unavailableCache.clear()
}
