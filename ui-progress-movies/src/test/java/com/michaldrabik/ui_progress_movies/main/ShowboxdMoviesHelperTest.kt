package com.michaldrabik.ui_progress_movies.main

import com.michaldrabik.data_remote.scrob.model.AudienceRatingService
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

  @Test
  fun `filterAndSortBrowse matches time-travel genre via Wikidata flag or plot keywords`() {
    val plotLoop = WatchlistMovieEntry(
      movie = Movie.EMPTY.copy(
        ids = Ids.EMPTY.copy(trakt = com.michaldrabik.ui_model.IdTrakt(10L)),
        title = "Edge of Tomorrow",
        year = 2014,
        genres = listOf("action", "science-fiction"),
        overview = "A soldier reliving the same day fights an alien invasion.",
      ),
      priority = MoviePriority.HIGH,
      isHearted = false,
      userRatingStars = null,
      enriched = EnrichedMovieMetadata(
        title = "Edge of Tomorrow",
        year = 2014,
        stage = LifecycleStage.AVAILABLE,
      ),
    )
    val wikidataTimeTravel = WatchlistMovieEntry(
      movie = Movie.EMPTY.copy(
        ids = Ids.EMPTY.copy(trakt = com.michaldrabik.ui_model.IdTrakt(11L)),
        title = "Looper",
        year = 2012,
        genres = listOf("action"),
      ),
      priority = MoviePriority.MEDIUM,
      isHearted = false,
      userRatingStars = null,
      enriched = EnrichedMovieMetadata(
        title = "Looper",
        year = 2012,
        isTimeTravel = true,
        stage = LifecycleStage.AVAILABLE,
      ),
    )
    val regularDrama = entry(12L, "Past Lives", movieGenres = listOf("drama"))

    val timeTravelMatches = ShowboxdMoviesHelper.filterAndSortBrowse(
      allEntries = listOf(plotLoop, wikidataTimeTravel, regularDrama),
      query = "",
      filterMode = BrowseFilterMode.ALL,
      selectedGenreSlugs = setOf("time-travel"),
    )
    assertEquals(listOf("Edge of Tomorrow", "Looper"), timeTravelMatches.map { it.movie.title })
  }

  @Test
  fun `resolveAudienceScorePercent does not multiply low Metascore by 10`() {
    val lowMeta = WatchlistMovieEntry(
      movie = Movie.EMPTY.copy(ids = Ids.EMPTY.copy(trakt = com.michaldrabik.ui_model.IdTrakt(20L)), rating = 7.4f),
      priority = MoviePriority.MEDIUM,
      isHearted = false,
      userRatingStars = null,
      enriched = EnrichedMovieMetadata(
        title = "Terrible Movie",
        year = 2024,
        metascore = "8",
        rtAudienceScore = "9%",
        imdbScore = "3.2",
        stage = LifecycleStage.AVAILABLE,
      ),
    )

    assertEquals(8, ShowboxdMoviesHelper.resolveAudienceScorePercent(AudienceRatingService.METASCORE, lowMeta))
    assertEquals(9, ShowboxdMoviesHelper.resolveAudienceScorePercent(AudienceRatingService.ROTTEN_TOMATOES, lowMeta))
    assertEquals(32, ShowboxdMoviesHelper.resolveAudienceScorePercent(AudienceRatingService.IMDB, lowMeta))
    assertEquals(74, ShowboxdMoviesHelper.resolveAudienceScorePercent(AudienceRatingService.TMDB, lowMeta))
  }
}
