package com.michaldrabik.ui_progress_movies.main

import com.michaldrabik.data_remote.scrob.model.AudienceRatingService
import com.michaldrabik.data_remote.scrob.model.BrowseSortMode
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

  @Test
  fun `filterAndSortBrowse strictly enforces NEW_RELEASE vs PINNED sort mode`() {
    val pinnedAvailable = WatchlistMovieEntry(
      movie = Movie.EMPTY.copy(
        ids = Ids.EMPTY.copy(trakt = com.michaldrabik.ui_model.IdTrakt(30L)),
        title = "Tuner",
        year = 2026,
      ),
      priority = MoviePriority.HIGH,
      isHearted = false,
      userRatingStars = null,
      enriched = EnrichedMovieMetadata(
        title = "Tuner",
        year = 2026,
        releaseDate = "2026-01-10",
        stage = LifecycleStage.AVAILABLE,
      ),
      isPinnedTop5 = true,
    )
    val unpinnedNewRelease = WatchlistMovieEntry(
      movie = Movie.EMPTY.copy(
        ids = Ids.EMPTY.copy(trakt = com.michaldrabik.ui_model.IdTrakt(31L)),
        title = "Truly Naked",
        year = 2025,
      ),
      priority = MoviePriority.LOW,
      isHearted = false,
      userRatingStars = null,
      enriched = EnrichedMovieMetadata(
        title = "Truly Naked",
        year = 2025,
        releaseDate = "2025-11-01",
        stage = LifecycleStage.NEW_RELEASE,
      ),
      isPinnedTop5 = false,
    )
    val unpinnedAvailable = WatchlistMovieEntry(
      movie = Movie.EMPTY.copy(
        ids = Ids.EMPTY.copy(trakt = com.michaldrabik.ui_model.IdTrakt(32L)),
        title = "Older Catalog",
        year = 2026,
      ),
      priority = MoviePriority.HIGH,
      isHearted = false,
      userRatingStars = null,
      enriched = EnrichedMovieMetadata(
        title = "Older Catalog",
        year = 2026,
        releaseDate = "2026-02-01",
        stage = LifecycleStage.AVAILABLE,
      ),
      isPinnedTop5 = false,
    )

    val newReleaseFirst = ShowboxdMoviesHelper.filterAndSortBrowse(
      allEntries = listOf(pinnedAvailable, unpinnedNewRelease, unpinnedAvailable),
      query = "",
      filterMode = BrowseFilterMode.ALL,
      sortMode = BrowseSortMode.NEW_RELEASE,
    )
    assertEquals(listOf("Truly Naked", "Tuner", "Older Catalog"), newReleaseFirst.map { it.movie.title })

    val pinnedFirst = ShowboxdMoviesHelper.filterAndSortBrowse(
      allEntries = listOf(pinnedAvailable, unpinnedNewRelease, unpinnedAvailable),
      query = "",
      filterMode = BrowseFilterMode.ALL,
      sortMode = BrowseSortMode.PINNED,
    )
    assertEquals(listOf("Tuner", "Truly Naked", "Older Catalog"), pinnedFirst.map { it.movie.title })
  }

  @Test
  fun `filterAndSortBrowse tie-breaks release dates chronologically instead of raw string order`() {
    val sepHuman = WatchlistMovieEntry(
      movie = Movie.EMPTY.copy(
        ids = Ids.EMPTY.copy(trakt = com.michaldrabik.ui_model.IdTrakt(40L)),
        title = "Alpha",
        year = 2025,
      ),
      priority = MoviePriority.HIGH,
      isHearted = false,
      userRatingStars = null,
      enriched = EnrichedMovieMetadata(
        title = "Alpha",
        year = 2025,
        releaseDate = "Sep 12, 2025",
        stage = LifecycleStage.NEW_RELEASE,
      ),
    )
    val novIso = WatchlistMovieEntry(
      movie = Movie.EMPTY.copy(
        ids = Ids.EMPTY.copy(trakt = com.michaldrabik.ui_model.IdTrakt(41L)),
        title = "Beta",
        year = 2025,
      ),
      priority = MoviePriority.HIGH,
      isHearted = false,
      userRatingStars = null,
      enriched = EnrichedMovieMetadata(
        title = "Beta",
        year = 2025,
        releaseDate = "2025-11-01",
        stage = LifecycleStage.NEW_RELEASE,
      ),
    )

    val sorted = ShowboxdMoviesHelper.filterAndSortBrowse(
      allEntries = listOf(sepHuman, novIso),
      query = "",
      filterMode = BrowseFilterMode.ALL,
      sortMode = BrowseSortMode.NEW_RELEASE,
    )
    assertEquals(listOf("Beta", "Alpha"), sorted.map { it.movie.title })
  }

  @Test
  fun `filterAndSortBrowse matches christmas genre via Wikidata flag, classics, or December holiday plot`() {
    val plotHoliday = WatchlistMovieEntry(
      movie = Movie.EMPTY.copy(
        ids = Ids.EMPTY.copy(trakt = com.michaldrabik.ui_model.IdTrakt(50L)),
        title = "Snowed In",
        year = 2024,
        genres = listOf("comedy", "romance"),
        overview = "Stranded at a cabin on Christmas Eve, two rivals find holiday spirit.",
      ),
      priority = MoviePriority.HIGH,
      isHearted = false,
      userRatingStars = null,
      enriched = EnrichedMovieMetadata(
        title = "Snowed In",
        year = 2024,
        stage = LifecycleStage.AVAILABLE,
      ),
    )
    val wikidataFlag = WatchlistMovieEntry(
      movie = Movie.EMPTY.copy(
        ids = Ids.EMPTY.copy(trakt = com.michaldrabik.ui_model.IdTrakt(51L)),
        title = "Silent Night",
        year = 2023,
        genres = listOf("action"),
      ),
      priority = MoviePriority.MEDIUM,
      isHearted = false,
      userRatingStars = null,
      enriched = EnrichedMovieMetadata(
        title = "Silent Night",
        year = 2023,
        isChristmas = true,
        stage = LifecycleStage.AVAILABLE,
      ),
    )
    val nonHoliday = entry(52L, "Roman Holiday", movieGenres = listOf("romance"))
    val vettedNotChristmas = WatchlistMovieEntry(
      movie = Movie.EMPTY.copy(
        ids = Ids.EMPTY.copy(trakt = com.michaldrabik.ui_model.IdTrakt(53L)),
        title = "The Expendables",
        year = 2010,
        genres = listOf("action"),
        overview = "Lee Christmas and team celebrate Christmas Eve after a mission.",
      ),
      priority = MoviePriority.MEDIUM,
      isHearted = false,
      userRatingStars = null,
      enriched = EnrichedMovieMetadata(
        title = "The Expendables",
        year = 2010,
        isChristmas = false,
        christmasVetted = true,
        stage = LifecycleStage.AVAILABLE,
      ),
    )

    val matches = ShowboxdMoviesHelper.filterAndSortBrowse(
      allEntries = listOf(plotHoliday, wikidataFlag, nonHoliday, vettedNotChristmas),
      query = "",
      filterMode = BrowseFilterMode.ALL,
      selectedGenreSlugs = setOf("christmas"),
    )
    assertEquals(listOf("Snowed In", "Silent Night"), matches.map { it.movie.title })
  }
}
