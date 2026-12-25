package com.michaldrabik.repository.scrob

import com.google.common.truth.Truth.assertThat
import com.michaldrabik.data_remote.scrob.model.MoviePriority
import com.michaldrabik.data_remote.scrob.model.ScrobMediaItem
import com.michaldrabik.ui_model.MovieStatus
import org.junit.Test
import java.time.LocalDate
import com.michaldrabik.data_local.database.model.Movie as MovieDb
import com.michaldrabik.data_local.database.model.Show as ShowDb

class ScrobSyncInvariantsTest {

  private fun movieDb(
    idTrakt: Long,
    idTmdb: Long,
    title: String,
    year: Int = 2026,
    overview: String = "",
    released: String = "",
    genres: String = "",
    idImdb: String = "",
    runtime: Int = -1,
    rating: Float = -1f,
    createdAt: Long = 1000L,
  ) = MovieDb(
    idTrakt = idTrakt,
    idTmdb = idTmdb,
    idImdb = idImdb,
    idSlug = "scrob-slug",
    title = title,
    year = year,
    overview = overview,
    released = released,
    runtime = runtime,
    country = "us",
    trailer = "",
    language = "en",
    homepage = "",
    status = "released",
    rating = rating,
    votes = -1L,
    commentCount = -1L,
    genres = genres,
    updatedAt = 2000L,
    createdAt = createdAt,
  )

  private fun showDb(
    idTrakt: Long,
    idTmdb: Long,
    idTvdb: Long = 42L,
    idImdb: String = "tt9999999",
    title: String = "Severance",
    year: Int = 2022,
    overview: String = "Hydrated show overview",
    firstAired: String = "2022-02-18",
    genres: String = "drama,thriller",
    runtime: Int = 50,
    rating: Float = 8.7f,
    createdAt: Long = 1000L,
  ) = ShowDb(
    idTrakt = idTrakt,
    idTmdb = idTmdb,
    idTvdb = idTvdb,
    idImdb = idImdb,
    idSlug = "severance",
    idTvrage = -1L,
    title = title,
    year = year,
    overview = overview,
    firstAired = firstAired,
    runtime = runtime,
    airtimeDay = "",
    airtimeTime = "",
    airtimeTimezone = "",
    certification = "",
    network = "Apple TV+",
    country = "us",
    trailer = "",
    homepage = "",
    status = "returning",
    rating = rating,
    votes = 0L,
    commentCount = 0L,
    genres = genres,
    updatedAt = 2000L,
    createdAt = createdAt,
    airedEpisodes = 0,
  )

  @Test
  fun `mergeMovieWithExisting preserves hydrated SQLite fields when Scrob list stub is blank`() {
    val existing = movieDb(
      idTrakt = -11377237L,
      idTmdb = 1377237L,
      title = "Runner",
      year = 2026,
      overview = "Hydrated summary",
      released = "2026-09-07",
      genres = "action,thriller",
      idImdb = "tt1234567",
      runtime = 112,
      rating = 7.4f,
      createdAt = 1000L,
    )
    val stub = ScrobMediaItem(
      tmdbId = 1377237L,
      imdbId = "",
      type = "movie",
      title = "Runner",
      year = 2026,
      overview = "",
      releaseDate = "",
      runtime = 0,
      genres = emptyList(),
      tmdbRating = 0f,
    )

    val merged = ScrobSyncRepository.mergeMovieWithExisting(
      item = stub,
      existing = existing,
      today = LocalDate.of(2026, 12, 25),
      nowMs = 9999L,
    )

    assertThat(merged.traktId).isEqualTo(-11377237L)
    assertThat(merged.createdAt).isEqualTo(1000L)
    assertThat(merged.updatedAt).isEqualTo(9999L)
    assertThat(merged.overview).isEqualTo("Hydrated summary")
    assertThat(merged.genres).containsExactly("action", "thriller").inOrder()
    assertThat(merged.ids.imdb.id).isEqualTo("tt1234567")
    assertThat(merged.released).isEqualTo(LocalDate.of(2026, 9, 7))
    assertThat(merged.runtime).isEqualTo(112)
    assertThat(merged.rating).isEqualTo(7.4f)
    assertThat(merged.status).isEqualTo(MovieStatus.RELEASED)
  }

  @Test
  fun `mergeMovieWithExisting upgrades blank SQLite fields while preserving idTrakt and createdAt`() {
    val existing = movieDb(
      idTrakt = -10000123L,
      idTmdb = 123L,
      title = "Future Film",
      year = 2027,
      overview = "",
      createdAt = 500L,
    )
    val rich = ScrobMediaItem(
      tmdbId = 123L,
      imdbId = "tt7654321",
      type = "movie",
      title = "Future Film",
      year = 2027,
      overview = "Brand new overview",
      releaseDate = "2027-06-15",
      runtime = 128,
      genres = listOf("science-fiction", "drama"),
      tmdbRating = 8.1f,
    )

    val merged = ScrobSyncRepository.mergeMovieWithExisting(
      item = rich,
      existing = existing,
      today = LocalDate.of(2026, 12, 25),
      nowMs = 9999L,
    )

    assertThat(merged.traktId).isEqualTo(-10000123L)
    assertThat(merged.createdAt).isEqualTo(500L)
    assertThat(merged.overview).isEqualTo("Brand new overview")
    assertThat(merged.genres).containsExactly("science-fiction", "drama").inOrder()
    assertThat(merged.ids.imdb.id).isEqualTo("tt7654321")
    assertThat(merged.released).isEqualTo(LocalDate.of(2027, 6, 15))
    assertThat(merged.runtime).isEqualTo(128)
    assertThat(merged.rating).isEqualTo(8.1f)
    assertThat(merged.status).isEqualTo(MovieStatus.PLANNED)
  }

  @Test
  fun `mergeShowWithExisting preserves hydrated SQLite fields when Scrob stub is blank`() {
    val existing = showDb(
      idTrakt = -10095396L,
      idTmdb = 95396L,
      idTvdb = 371980L,
      idImdb = "tt11280740",
      title = "Severance",
      year = 2022,
      overview = "Mark leads a team of office workers whose memories have been surgically divided.",
      firstAired = "2022-02-18",
      genres = "drama,mystery,science-fiction",
      runtime = 50,
      rating = 8.7f,
      createdAt = 1234L,
    )
    val stub = ScrobMediaItem(
      tmdbId = 95396L,
      tvdbId = -1L,
      imdbId = "",
      type = "series",
      title = "Severance",
      year = 0,
      overview = "",
      releaseDate = "",
      runtime = 0,
      genres = emptyList(),
      tmdbRating = 0f,
    )

    val merged = ScrobSyncRepository.mergeShowWithExisting(stub, existing, nowMs = 8888L)

    assertThat(merged.traktId).isEqualTo(-10095396L)
    assertThat(merged.ids.tvdb.id).isEqualTo(371980L)
    assertThat(merged.ids.imdb.id).isEqualTo("tt11280740")
    assertThat(merged.year).isEqualTo(2022)
    assertThat(merged.overview).isEqualTo(existing.overview)
    assertThat(merged.firstAired).isEqualTo("2022-02-18")
    assertThat(merged.genres).containsExactly("drama", "mystery", "science-fiction").inOrder()
    assertThat(merged.runtime).isEqualTo(50)
    assertThat(merged.rating).isEqualTo(8.7f)
    assertThat(merged.createdAt).isEqualTo(1234L)
    assertThat(merged.updatedAt).isEqualTo(8888L)
  }

  @Test
  fun `sortWatchlistRowsForHydration orders blank plots then released then priority then newest`() {
    val cachedPlotRow = movieDb(idTrakt = 1L, idTmdb = 1L, title = "Has Cached Plot", released = "2026-12-01")
    val futureHighRow = movieDb(idTrakt = 2L, idTmdb = 2L, title = "Future High", released = "2027-05-01")
    val releasedLowRow = movieDb(idTrakt = 3L, idTmdb = 3L, title = "Released Low", released = "2026-11-01")
    val releasedHighOld = movieDb(idTrakt = 4L, idTmdb = 4L, title = "Released High Old", released = "2025-03-01")
    val releasedHighNew = movieDb(idTrakt = 5L, idTmdb = 5L, title = "Released High New", released = "2026-10-01")

    val sorted = ScrobSyncRepository.sortWatchlistRowsForHydration(
      rows = listOf(cachedPlotRow, futureHighRow, releasedLowRow, releasedHighOld, releasedHighNew),
      keysWithCachedPlot = setOf("tmdb:1"),
      prioritiesByTmdb = mapOf(
        2L to MoviePriority.HIGH,
        3L to MoviePriority.LOW,
        4L to MoviePriority.HIGH,
        5L to MoviePriority.HIGH,
      ),
      todayStr = "2026-12-25",
    ) { "tmdb:${it.idTmdb}" }

    assertThat(sorted.map { it.title })
      .containsExactly(
        "Released High New",
        "Released High Old",
        "Released Low",
        "Future High",
        "Has Cached Plot",
      ).inOrder()
  }
}
