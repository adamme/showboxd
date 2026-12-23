package com.michaldrabik.data_local.sources

import com.michaldrabik.data_local.database.model.ShowImage

interface ShowImagesLocalDataSource {

  suspend fun getAllShowImages(): List<ShowImage>

  suspend fun getAllByType(type: String): List<ShowImage>

  suspend fun getByShowId(
    tmdbId: Long,
    type: String,
  ): ShowImage?

  suspend fun getByEpisodeId(
    tmdbId: Long,
    type: String,
  ): ShowImage?

  suspend fun insertShowImage(image: ShowImage)

  suspend fun insertEpisodeImage(image: ShowImage)

  suspend fun upsert(image: ShowImage)

  suspend fun upsertAll(images: List<ShowImage>)

  suspend fun deleteByShowId(
    id: Long,
    type: String,
  )

  suspend fun deleteByEpisodeId(
    id: Long,
    type: String,
  )

  suspend fun deleteLegacySharedEpisodeImages()

  suspend fun deleteAllPosters()

  suspend fun deleteAll()
}
