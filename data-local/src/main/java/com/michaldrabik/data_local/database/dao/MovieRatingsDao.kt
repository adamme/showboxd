package com.michaldrabik.data_local.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import com.michaldrabik.data_local.database.model.MovieRatings
import com.michaldrabik.data_local.sources.MovieRatingsLocalDataSource

@Dao
interface MovieRatingsDao :
  BaseDao<MovieRatings>,
  MovieRatingsLocalDataSource {

  @Transaction
  override suspend fun upsert(entity: MovieRatings) {
    val local = getById(entity.idTrakt)
    if (local != null) {
      update(
        listOf(
          local.copy(
            trakt = entity.trakt?.takeIf { it.isNotBlank() } ?: local.trakt,
            imdb = entity.imdb?.takeIf { it.isNotBlank() } ?: local.imdb,
            metascore = entity.metascore?.takeIf { it.isNotBlank() } ?: local.metascore,
            rottenTomatoes = entity.rottenTomatoes?.takeIf { it.isNotBlank() } ?: local.rottenTomatoes,
            rottenTomatoesUrl = entity.rottenTomatoesUrl?.takeIf { it.isNotBlank() } ?: local.rottenTomatoesUrl,
            updatedAt = entity.updatedAt,
          ),
        ),
      )
      return
    }
    insert(listOf(entity))
  }

  @Query("SELECT * FROM movies_ratings WHERE id_trakt == :traktId")
  override suspend fun getById(traktId: Long): MovieRatings?

  @Query("SELECT * FROM movies_ratings")
  override suspend fun getAll(): List<MovieRatings>
}
