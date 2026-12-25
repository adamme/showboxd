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

  @Test
  fun `filterAndSortBrowse orders COMING_SOON nearest-first before IN_THEATERS before released newest-first`() {
    fun stageEntry(
      id: Long,
      title: String,
      stage: LifecycleStage,
      releaseDate: String = "",
      year: Int = 2026,
    ) = WatchlistMovieEntry(
      movie = Movie.EMPTY.copy(
        ids = Ids.EMPTY.copy(trakt = com.michaldrabik.ui_model.IdTrakt(id)),
        title = title,
        year = year,
      ),
      priority = MoviePriority.HIGH,
      isHearted = false,
      userRatingStars = null,
      enriched = EnrichedMovieMetadata(
        title = title,
        year = year,
        releaseDate = releaseDate,
        stage = stage,
      ),
    )

    val csUnknown = stageEntry(1L, "CS TBA", LifecycleStage.COMING_SOON, year = 0)
    val csYearOnly = stageEntry(2L, "CS 2027", LifecycleStage.COMING_SOON, year = 2027)
    val csLate = stageEntry(3L, "CS July", LifecycleStage.COMING_SOON, releaseDate = "2027-07-04", year = 2027)
    val csSoon = stageEntry(4L, "CS Feb", LifecycleStage.COMING_SOON, releaseDate = "2027-02-14", year = 2027)
    val theaters = stageEntry(5L, "Theaters", LifecycleStage.IN_THEATERS, releaseDate = "2026-12-20", year = 2026)
    val availOld = stageEntry(6L, "Avail Old", LifecycleStage.AVAILABLE, releaseDate = "2024-03-01", year = 2024)
    val availNew = stageEntry(7L, "Avail New", LifecycleStage.AVAILABLE, releaseDate = "2025-11-15", year = 2025)

    val sorted = ShowboxdMoviesHelper.filterAndSortBrowse(
      allEntries = listOf(availOld, csUnknown, theaters, csLate, availNew, csYearOnly, csSoon),
      query = "",
      filterMode = BrowseFilterMode.ALL,
    )

    assertEquals(
      listOf("CS Feb", "CS July", "CS 2027", "CS TBA", "Theaters", "Avail New", "Avail Old"),
      sorted.map { it.movie.title },
    )
  }

  @Test
  fun `filterAndSortBrowse enforces WATCH_NOW Hide Unreleased priority and minimum audience rating`() {
    fun scoredEntry(
      id: Long,
      title: String,
      stage: LifecycleStage,
      priority: MoviePriority,
      rt: String,
    ) = WatchlistMovieEntry(
      movie = Movie.EMPTY.copy(
        ids = Ids.EMPTY.copy(trakt = com.michaldrabik.ui_model.IdTrakt(id)),
        title = title,
        year = 2026,
      ),
      priority = priority,
      isHearted = false,
      userRatingStars = null,
      enriched = EnrichedMovieMetadata(title = title, year = 2026, rtAudienceScore = rt, stage = stage),
    )

    val cs = scoredEntry(1L, "Coming Soon", LifecycleStage.COMING_SOON, MoviePriority.HIGH, "95%")
    val theaters = scoredEntry(2L, "In Theaters", LifecycleStage.IN_THEATERS, MoviePriority.HIGH, "90%")
    val availHighGood = scoredEntry(3L, "High Good", LifecycleStage.AVAILABLE, MoviePriority.HIGH, "85%")
    val availHighLow = scoredEntry(4L, "High Low", LifecycleStage.AVAILABLE, MoviePriority.HIGH, "60%")
    val availMedGood = scoredEntry(5L, "Med Good", LifecycleStage.AVAILABLE, MoviePriority.MEDIUM, "92%")
    val all = listOf(cs, theaters, availHighGood, availHighLow, availMedGood)

    assertEquals(
      listOf("High Good", "High Low", "Med Good"),
      ShowboxdMoviesHelper.filterAndSortBrowse(all, "", BrowseFilterMode.WATCH_NOW).map { it.movie.title },
    )
    assertEquals(
      listOf("In Theaters", "High Good", "High Low", "Med Good"),
      ShowboxdMoviesHelper.filterAndSortBrowse(all, "", BrowseFilterMode.HIDE_UNRELEASED).map { it.movie.title },
    )
    val highRated = ShowboxdMoviesHelper.filterAndSortBrowse(
      allEntries = all,
      query = "",
      filterMode = BrowseFilterMode.HIDE_UNRELEASED,
      priorityFilter = MoviePriority.HIGH,
      minAudienceRating = 80,
      ratingService = AudienceRatingService.ROTTEN_TOMATOES,
    )
    assertEquals(
      listOf("In Theaters", "High Good"),
      highRated.map { it.movie.title },
    )
  }

  @Test
  fun `browseDateText formats sublines for IN_THEATERS COMING_SOON and released stages`() {
    val theatersVod = entry(1L, "T1").let {
      it.copy(enriched = it.enriched.copy(stage = LifecycleStage.IN_THEATERS, vodDate = "Dec 30, 2026"))
    }
    val theatersOnly = entry(2L, "T2").let {
      it.copy(enriched = it.enriched.copy(stage = LifecycleStage.IN_THEATERS))
    }
    val comingDated = entry(3L, "C1").let {
      it.copy(enriched = it.enriched.copy(stage = LifecycleStage.COMING_SOON, releaseDate = "2027-02-14"))
    }
    val comingYearOnly = entry(4L, "C2").let {
      it.copy(
        movie = it.movie.copy(year = 2028),
        enriched = it.enriched.copy(stage = LifecycleStage.COMING_SOON, releaseDate = ""),
      )
    }
    val comingTba = entry(5L, "C3").let {
      it.copy(
        movie = it.movie.copy(year = 0),
        enriched = it.enriched.copy(stage = LifecycleStage.COMING_SOON, releaseDate = ""),
      )
    }
    val released = entry(6L, "R1").let {
      it.copy(enriched = it.enriched.copy(stage = LifecycleStage.NEW_RELEASE))
    }

    assertEquals("VOD: Dec 30, 2026", ShowboxdMoviesHelper.browseDateText(theatersVod))
    assertEquals("In theaters only", ShowboxdMoviesHelper.browseDateText(theatersOnly))
    assertEquals("Feb 14, 2027", ShowboxdMoviesHelper.browseDateText(comingDated))
    assertEquals("2028", ShowboxdMoviesHelper.browseDateText(comingYearOnly))
    assertEquals("TBA", ShowboxdMoviesHelper.browseDateText(comingTba))
    assertEquals("2024", ShowboxdMoviesHelper.browseDateText(released))
  }
}
