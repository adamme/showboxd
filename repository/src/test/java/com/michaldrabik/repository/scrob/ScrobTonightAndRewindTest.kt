package com.michaldrabik.repository.scrob

import com.google.common.truth.Truth.assertThat
import com.michaldrabik.data_remote.scrob.model.EnrichedMovieMetadata
import com.michaldrabik.data_remote.scrob.model.LifecycleStage
import com.michaldrabik.data_remote.scrob.model.MoviePriority
import com.michaldrabik.ui_model.IdTmdb
import com.michaldrabik.ui_model.IdTrakt
import com.michaldrabik.ui_model.Ids
import com.michaldrabik.ui_model.Movie
import org.junit.Test
import java.time.Month
import kotlin.random.Random

class ScrobTonightAndRewindTest {

  private fun entry(
    tmdbId: Long,
    title: String,
    priority: MoviePriority = MoviePriority.HIGH,
    stage: LifecycleStage = LifecycleStage.AVAILABLE,
    overview: String = "",
    plot: String = "",
    movieGenres: List<String> = emptyList(),
    enrichedGenre: String = "",
    isChristmas: Boolean = false,
    christmasVetted: Boolean = false,
  ) = WatchlistMovieEntry(
    movie = Movie.EMPTY.copy(
      ids = Ids.EMPTY.copy(trakt = IdTrakt(-10_000_000L - tmdbId), tmdb = IdTmdb(tmdbId)),
      title = title,
      year = 2026,
      overview = overview,
      genres = movieGenres,
    ),
    priority = priority,
    isHearted = false,
    userRatingStars = null,
    enriched = EnrichedMovieMetadata(
      tmdbId = tmdbId,
      title = title,
      year = 2026,
      genre = enrichedGenre,
      plot = plot,
      isChristmas = isChristmas,
      christmasVetted = christmasVetted,
      stage = stage,
    ),
  )

  @Test
  fun `selectTonightTop5 excludes non-watch-now movies and preserves savedIds order`() {
    val theaters = entry(1L, "In Theaters Only", stage = LifecycleStage.IN_THEATERS)
    val comingSoon = entry(2L, "Coming Soon", stage = LifecycleStage.COMING_SOON)
    val watchA = entry(3L, "Watch A", priority = MoviePriority.LOW)
    val watchB = entry(4L, "Watch B", priority = MoviePriority.HIGH)
    val watchC = entry(5L, "Watch C", priority = MoviePriority.HIGH)
    val watchD = entry(6L, "Watch D", priority = MoviePriority.HIGH)
    val watchE = entry(7L, "Watch E", priority = MoviePriority.HIGH)
    val watchF = entry(8L, "Watch F", priority = MoviePriority.LOW)

    val picked = ScrobSyncRepository.selectTonightTop5(
      entries = listOf(theaters, comingSoon, watchA, watchB, watchC, watchD, watchE, watchF),
      savedIds = listOf(1L, 2L, 3L, 3L, 4L),
      nowMonth = Month.MAY,
      random = Random(42),
    )

    assertThat(picked).hasSize(5)
    assertThat(picked.map { it.movie.ids.tmdb.id }).doesNotContain(1L)
    assertThat(picked.map { it.movie.ids.tmdb.id }).doesNotContain(2L)
    assertThat(picked.take(2).map { it.movie.ids.tmdb.id }).containsExactly(3L, 4L).inOrder()
    assertThat(picked.drop(2).map { it.movie.ids.tmdb.id }).containsExactly(5L, 6L, 7L)
  }

  @Test
  fun `selectTonightTop5 guarantees seasonal high-priority pick in October and December`() {
    val plainMovies = (1L..6L).map {
      entry(it, "Drama $it", priority = MoviePriority.HIGH, movieGenres = listOf("drama"))
    }
    val halloween = entry(
      tmdbId = 99L,
      title = "Night Stalker",
      priority = MoviePriority.HIGH,
      overview = "A terrifying Halloween horror thriller.",
    )
    val christmas = entry(
      tmdbId = 100L,
      title = "Winter Miracle",
      priority = MoviePriority.HIGH,
      isChristmas = true,
      christmasVetted = true,
    )

    val octPicked = ScrobSyncRepository.selectTonightTop5(
      entries = plainMovies + halloween,
      savedIds = emptyList(),
      nowMonth = Month.OCTOBER,
      random = Random(7),
    )
    assertThat(octPicked).hasSize(5)
    assertThat(octPicked.any { it.movie.ids.tmdb.id == 99L }).isTrue()

    val decPicked = ScrobSyncRepository.selectTonightTop5(
      entries = plainMovies + christmas,
      savedIds = emptyList(),
      nowMonth = Month.DECEMBER,
      random = Random(7),
    )
    assertThat(decPicked).hasSize(5)
    assertThat(decPicked.any { it.movie.ids.tmdb.id == 100L }).isTrue()
  }

  @Test
  fun `isSeasonalEntryMatch respects December vetting and falls back to movie overview`() {
    val vettedFalsePositive = entry(
      tmdbId = 10L,
      title = "The Expendables",
      plot = "Lee Christmas celebrates Christmas Eve with the team.",
      isChristmas = false,
      christmasVetted = true,
    )
    val vettedTrue = entry(
      tmdbId = 11L,
      title = "Tangerine",
      plot = "Two friends roam Los Angeles.",
      isChristmas = true,
      christmasVetted = true,
    )
    val unvettedOverviewFallback = entry(
      tmdbId = 12L,
      title = "Cabin Snow",
      plot = "",
      overview = "A family gathers on Christmas Eve during a snowstorm.",
      isChristmas = false,
      christmasVetted = false,
    )
    val octoberOverviewFallback = entry(
      tmdbId = 13L,
      title = "Dark House",
      plot = "",
      overview = "A haunted house horror story.",
    )

    assertThat(ScrobSyncRepository.isSeasonalEntryMatch(vettedFalsePositive, Month.DECEMBER)).isFalse()
    assertThat(ScrobSyncRepository.isSeasonalEntryMatch(vettedTrue, Month.DECEMBER)).isTrue()
    assertThat(ScrobSyncRepository.isSeasonalEntryMatch(unvettedOverviewFallback, Month.DECEMBER)).isTrue()
    assertThat(ScrobSyncRepository.isSeasonalEntryMatch(octoberOverviewFallback, Month.OCTOBER)).isTrue()
    assertThat(ScrobSyncRepository.isSeasonalEntryMatch(vettedTrue, Month.JULY)).isFalse()
  }

  @Test
  fun `rewind qualification and half-star conversion enforce exact rules`() {
    assertThat(ScrobSyncRepository.roundStarsToTenScale(0.0f)).isEqualTo(1)
    assertThat(ScrobSyncRepository.roundStarsToTenScale(0.5f)).isEqualTo(1)
    assertThat(ScrobSyncRepository.roundStarsToTenScale(3.5f)).isEqualTo(7)
    assertThat(ScrobSyncRepository.roundStarsToTenScale(5.0f)).isEqualTo(10)
    assertThat(ScrobSyncRepository.roundStarsToTenScale(6.0f)).isEqualTo(10)

    assertThat(ScrobSyncRepository.isQualifyingRewindMovie(rating10 = 10, isHearted = true)).isTrue()
    assertThat(ScrobSyncRepository.isQualifyingRewindMovie(rating10 = 10, isHearted = false)).isFalse()
    assertThat(ScrobSyncRepository.isQualifyingRewindMovie(rating10 = 9, isHearted = true)).isFalse()

    assertThat(
      ScrobSyncRepository.isQualifyingRewindSeries(
        isSeriesComplete = true,
        showRating10 = 10,
        seriesAverageStars = null,
        isHearted = true,
      ),
    ).isTrue()
    assertThat(
      ScrobSyncRepository.isQualifyingRewindSeries(
        isSeriesComplete = true,
        showRating10 = null,
        seriesAverageStars = 4.95f,
        isHearted = true,
      ),
    ).isTrue()
    assertThat(
      ScrobSyncRepository.isQualifyingRewindSeries(
        isSeriesComplete = false,
        showRating10 = 10,
        seriesAverageStars = 5.0f,
        isHearted = true,
      ),
    ).isFalse()
    assertThat(
      ScrobSyncRepository.isQualifyingRewindSeries(
        isSeriesComplete = true,
        showRating10 = 9,
        seriesAverageStars = 4.5f,
        isHearted = true,
      ),
    ).isFalse()
    assertThat(
      ScrobSyncRepository.isQualifyingRewindSeries(
        isSeriesComplete = true,
        showRating10 = 10,
        seriesAverageStars = 5.0f,
        isHearted = false,
      ),
    ).isFalse()
  }
}
