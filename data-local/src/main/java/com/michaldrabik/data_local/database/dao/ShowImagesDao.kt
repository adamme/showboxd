package com.michaldrabik.data_local.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.michaldrabik.data_local.database.model.ShowImage
import com.michaldrabik.data_local.sources.ShowImagesLocalDataSource

@Dao
interface ShowImagesDao : ShowImagesLocalDataSource {

  @Query("SELECT * FROM shows_images WHERE family = 'show'")
  override suspend fun getAllShowImages(): List<ShowImage>

  @Query("SELECT * FROM shows_images WHERE type = :type AND family = 'show'")
  override suspend fun getAllByType(type: String): List<ShowImage>

  @Query("SELECT * FROM shows_images WHERE id_tmdb = :tmdbId AND type = :type AND family = 'show'")
  override suspend fun getByShowId(
    tmdbId: Long,
    type: String,
  ): ShowImage?

  @Query("SELECT * FROM shows_images WHERE id_tmdb = :tmdbId AND type = :type AND family = 'episode'")
  override suspend fun getByEpisodeId(
    tmdbId: Long,
    type: String,
  ): ShowImage?

  @Transaction
  override suspend fun insertShowImage(image: ShowImage) {
    val localImage = getByShowId(image.idTmdb, image.type)
    if (localImage != null) {
      val updated = image.copy(id = localImage.id)
      upsert(updated)
      return
    }
    upsert(image)
  }

  @Transaction
  override suspend fun insertEpisodeImage(image: ShowImage) {
    val localImage = getByEpisodeId(image.idTmdb, image.type)
    if (localImage != null) {
      val updated = image.copy(id = localImage.id)
      upsert(updated)
      return
    }
    upsert(image)
  }

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  override suspend fun upsert(image: ShowImage)

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  override suspend fun upsertAll(images: List<ShowImage>)

  @Query("DELETE FROM shows_images WHERE id_tmdb = :id AND type = :type AND family = 'show'")
  override suspend fun deleteByShowId(
    id: Long,
    type: String,
  )

  @Query("DELETE FROM shows_images WHERE id_tmdb = :id AND type = :type AND family = 'episode'")
  override suspend fun deleteByEpisodeId(
    id: Long,
    type: String,
  )

  @Query("DELETE FROM shows_images WHERE family = 'episode' AND id_tmdb < 10000000000")
  override suspend fun deleteLegacySharedEpisodeImages()

  @Query("DELETE FROM shows_images WHERE type = 'poster'")
  override suspend fun deleteAllPosters()

  @Query("DELETE FROM shows_images")
  override suspend fun deleteAll()
}
