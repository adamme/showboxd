package com.michaldrabik.ui_progress_movies.main

import com.michaldrabik.data_remote.scrob.model.EnrichedMovieMetadata
import com.michaldrabik.data_remote.scrob.model.LifecycleStage
import com.michaldrabik.data_remote.scrob.model.MoviePriority
import com.michaldrabik.repository.scrob.WatchlistMovieEntry
import com.michaldrabik.ui_model.Ids
import com.michaldrabik.ui_model.Movie
import org.junit.Assert.assertEquals
import org.junit.Test

class ShowboxdMoviesHelperTest {

  private fun entry(
    traktId: Long,
    title: String,
    movieGenres: List<String> = emptyList(),
    enrichedGenre: String = "",
  ): WatchlistMovieEntry {
    val movie = Movie.EMPTY.copy(
      ids = Ids.EMPTY.copy(trakt = com.michaldrabik.ui_model.IdTrakt(traktId)),
      title = title,
      year = 2024,
      genres = movieGenres,
    )
    return WatchlistMovieEntry(
      movie = movie,
      priority = MoviePriority.HIGH,
      isHearted = false,
      userRatingStars = null,
      enriched = EnrichedMovieMetadata(
        title = title,
        year = 2024,
        genre = enrichedGenre,
        stage = LifecycleStage.AVAILABLE,
      ),
    )
  }

  @Test
  fun `filterAndSortBrowse filters by movie genre slugs and enriched genre`() {
    val scifi = entry(1L, "Arrival", movieGenres = listOf("science-fiction", "drama"))
    val comedy = entry(2L, "Superbad", movieGenres = listOf("comedy"))
    val enrichedHorror = entry(3L, "Hereditary", enrichedGenre = "Horror")

    val scifiMatches = ShowboxdMoviesHelper.filterAndSortBrowse(
      allEntries = listOf(scifi, comedy, enrichedHorror),
      query = "",
      filterMode = BrowseFilterMode.ALL,
      selectedGenreSlugs = setOf("science-fiction"),
    )
    assertEquals(listOf("Arrival"), scifiMatches.map { it.movie.title })

    val horrorMatches = ShowboxdMoviesHelper.filterAndSortBrowse(
      allEntries = listOf(scifi, comedy, enrichedHorror),
      query = "",
      filterMode = BrowseFilterMode.ALL,
      selectedGenreSlugs = setOf("horror"),
    )
    assertEquals(listOf("Hereditary"), horrorMatches.map { it.movie.title })

    val allWhenEmpty = ShowboxdMoviesHelper.filterAndSortBrowse(
      allEntries = listOf(scifi, comedy, enrichedHorror),
      query = "",
      filterMode = BrowseFilterMode.ALL,
      selectedGenreSlugs = emptySet(),
    )
    assertEquals(3, allWhenEmpty.size)
  }
}
