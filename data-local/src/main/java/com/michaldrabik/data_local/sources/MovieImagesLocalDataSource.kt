package com.michaldrabik.data_local.sources

import com.michaldrabik.data_local.database.model.MovieImage

interface MovieImagesLocalDataSource {

  suspend fun getAll(): List<MovieImage>

  suspend fun getAllByType(type: String): List<MovieImage>

  suspend fun getByMovieId(
    tmdbId: Long,
    type: String,
  ): MovieImage?

  suspend fun insertMovieImage(image: MovieImage)

  suspend fun upsert(image: MovieImage)

  suspend fun upsertAll(images: List<MovieImage>)

  suspend fun deleteByMovieId(
    id: Long,
    type: String,
  )

  suspend fun deleteAllPosters()

  suspend fun deleteAll()
}
