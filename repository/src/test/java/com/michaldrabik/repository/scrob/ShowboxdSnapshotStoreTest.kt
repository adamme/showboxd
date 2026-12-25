package com.michaldrabik.repository.scrob

import com.google.common.truth.Truth.assertThat
import com.michaldrabik.data_remote.scrob.model.EnrichedMovieMetadata
import com.michaldrabik.data_remote.scrob.model.LifecycleStage
import com.michaldrabik.data_remote.scrob.model.MoviePriority
import com.michaldrabik.ui_model.IdImdb
import com.michaldrabik.ui_model.IdSlug
import com.michaldrabik.ui_model.IdTmdb
import com.michaldrabik.ui_model.IdTrakt
import com.michaldrabik.ui_model.IdTvRage
import com.michaldrabik.ui_model.IdTvdb
import com.michaldrabik.ui_model.Ids
import com.michaldrabik.ui_model.Movie
import com.michaldrabik.ui_model.MovieStatus
import com.michaldrabik.ui_model.Season
import com.michaldrabik.ui_model.Show
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class ShowboxdSnapshotStoreTest {

  private lateinit var tempAppRoot: File
  private lateinit var cacheDir: File

  @Before
  fun setUp() {
    tempAppRoot = Files.createTempDirectory("sbx_snap_test").toFile()
    cacheDir = File(tempAppRoot, "cache").apply { mkdirs() }
  }

  @After
  fun tearDown() {
    tempAppRoot.deleteRecursively()
  }

  @Test
  fun `watchlist movies snapshot round-trips all movie priority and enriched metadata fields`() {
    val first = WatchlistMovieEntry(
      movie = Movie(
        ids = Ids(
          trakt = IdTrakt(-10840430L),
          slug = IdSlug("the-holdovers"),
          tvdb = IdTvdb(-1L),
          imdb = IdImdb("tt14849194"),
          tmdb = IdTmdb(840430L),
          tvrage = IdTvRage(-1L),
        ),
        title = "The Holdovers",
        year = 2023,
        overview = "A cranky history teacher stays at school over Christmas break.",
        released = LocalDate.of(2023, 10, 27),
        runtime = 133,
        country = "us",
        trailer = "https://youtu.be/trailer",
        homepage = "https://example.com",
        language = "en",
        status = MovieStatus.RELEASED,
        rating = 7.7f,
        votes = 2100L,
        commentCount = 45L,
        genres = listOf("comedy", "drama"),
        updatedAt = 2000L,
        createdAt = 1000L,
      ),
      priority = MoviePriority.HIGH,
      isHearted = true,
      userRatingStars = 4.5f,
      enriched = EnrichedMovieMetadata(
        tmdbId = 840430L,
        imdbId = "tt14849194",
        title = "The Holdovers",
        year = 2023,
        releaseDate = "2023-10-27",
        vodDate = "Dec 1, 2026",
        rtAudienceScore = "92%",
        rtUrl = "https://www.rottentomatoes.com/m/the_holdovers",
        imdbScore = "7.9",
        tmdbScore = "7.7",
        metascore = "82",
        isNetflix = true,
        isStreamingFirst = false,
        isTimeTravel = false,
        isChristmas = true,
        christmasVetted = true,
        genre = "Comedy",
        plot = "A cranky history teacher stays at school over Christmas break.",
        posterUrl = "https://image.tmdb.org/t/p/w500/poster.jpg",
        stage = LifecycleStage.NEW_RELEASE,
        notes = "Netflix",
      ),
      isPinnedTop5 = true,
    )

    val second = WatchlistMovieEntry(
      movie = Movie.EMPTY.copy(
        ids = Ids.EMPTY.copy(trakt = IdTrakt(-11234567L), tmdb = IdTmdb(1234567L)),
        title = "Upcoming Sci-Fi",
        year = 2027,
        released = null,
        status = MovieStatus.PLANNED,
      ),
      priority = MoviePriority.LOW,
      isHearted = false,
      userRatingStars = null,
      enriched = EnrichedMovieMetadata(
        tmdbId = 1234567L,
        title = "Upcoming Sci-Fi",
        year = 2027,
        stage = LifecycleStage.COMING_SOON,
      ),
      isPinnedTop5 = false,
    )

    ShowboxdSnapshotStore.writeWatchlistMovies(cacheDir, listOf(first, second))
    val restored = ShowboxdSnapshotStore.readWatchlistMovies(cacheDir)

    assertThat(restored).isEqualTo(listOf(first, second))
  }

  @Test
  fun `diary entries snapshot round-trips movie and season entries with nullable fields`() {
    val zone = ZoneId.of("UTC")
    val movieTime = ZonedDateTime.ofInstant(Instant.ofEpochMilli(1_766_600_000_000L), zone)
    val seasonTime = ZonedDateTime.ofInstant(Instant.ofEpochMilli(1_766_500_000_000L), zone)

    val movieEntry = DiaryEntry(
      id = "m:101",
      type = DiaryEntryType.MOVIE,
      title = "Dune: Part Two",
      subtitle = "2024",
      year = 2024,
      watchedAt = movieTime,
      ratingStars = 4.5f,
      isHearted = true,
      posterUrl = "https://image.tmdb.org/t/p/w500/dune2.jpg",
      movie = Movie.EMPTY.copy(
        ids = Ids.EMPTY.copy(
          trakt = IdTrakt(-10693134L),
          tmdb = IdTmdb(693134L),
          imdb = IdImdb("tt15239678"),
        ),
        title = "Dune: Part Two",
        year = 2024,
      ),
      seriesAverageStars = null,
      audienceScore = "95%",
    )

    val seasonEntry = DiaryEntry(
      id = "s:202:2",
      type = DiaryEntryType.SEASON,
      title = "Severance",
      subtitle = "Season 2",
      year = 2025,
      watchedAt = seasonTime,
      ratingStars = null,
      isHearted = false,
      posterUrl = "https://image.tmdb.org/t/p/w500/sev.jpg",
      show = Show.EMPTY.copy(
        ids = Ids.EMPTY.copy(
          trakt = IdTrakt(-10095396L),
          tmdb = IdTmdb(95396L),
          imdb = IdImdb("tt11280740"),
        ),
        title = "Severance",
        year = 2025,
      ),
      seasonNumber = 2,
      season = Season.EMPTY.copy(
        ids = Ids.EMPTY.copy(trakt = IdTrakt(-20095396L)),
        number = 2,
      ),
      seriesAverageStars = 4.0f,
      audienceScore = null,
    )

    ShowboxdSnapshotStore.writeDiaryEntries(cacheDir, listOf(movieEntry, seasonEntry))
    val restored = ShowboxdSnapshotStore.readDiaryEntries(cacheDir)

    assertThat(restored).hasSize(2)
    val rMovie = restored!![0]
    assertThat(rMovie.id).isEqualTo("m:101")
    assertThat(rMovie.type).isEqualTo(DiaryEntryType.MOVIE)
    assertThat(rMovie.title).isEqualTo("Dune: Part Two")
    assertThat(rMovie.watchedAt.toInstant()).isEqualTo(movieTime.toInstant())
    assertThat(rMovie.ratingStars).isEqualTo(4.5f)
    assertThat(rMovie.isHearted).isTrue()
    assertThat(rMovie.audienceScore).isEqualTo("95%")
    val rMovieIds = requireNotNull(rMovie.movie).ids
    assertThat(rMovieIds.tmdb.id).isEqualTo(693134L)
    assertThat(rMovieIds.imdb.id).isEqualTo("tt15239678")

    val rSeason = restored[1]
    assertThat(rSeason.id).isEqualTo("s:202:2")
    assertThat(rSeason.type).isEqualTo(DiaryEntryType.SEASON)
    assertThat(rSeason.watchedAt.toInstant()).isEqualTo(seasonTime.toInstant())
    assertThat(rSeason.ratingStars).isNull()
    assertThat(rSeason.isHearted).isFalse()
    assertThat(rSeason.seriesAverageStars).isEqualTo(4.0f)
    assertThat(rSeason.audienceScore).isNull()
    assertThat(rSeason.seasonNumber).isEqualTo(2)
    assertThat(requireNotNull(rSeason.show).ids.tmdb.id).isEqualTo(95396L)
    assertThat(requireNotNull(rSeason.season).ids.trakt.id).isEqualTo(-20095396L)
  }

  @Test
  fun `stale version or corrupted magic header returns null safely`() {
    val snapDir = File(tempAppRoot, "files/ui_snapshots").apply { mkdirs() }

    val moviesFile = File(snapDir, "watchlist_movies_v1.bin")
    DataOutputStream(FileOutputStream(moviesFile)).use { out ->
      out.writeInt(0x5342584D) // MOVIES_MAGIC
      out.writeInt(1) // stale version
      out.writeInt(0) // count
    }
    assertThat(ShowboxdSnapshotStore.readWatchlistMovies(cacheDir)).isNull()

    val diaryFile = File(snapDir, "diary_entries_v1.bin")
    DataOutputStream(FileOutputStream(diaryFile)).use { out ->
      out.writeInt(0x12345678) // corrupted magic
      out.writeInt(6)
      out.writeInt(0)
    }
    assertThat(ShowboxdSnapshotStore.readDiaryEntries(cacheDir)).isNull()
  }
}
