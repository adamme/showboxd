package com.michaldrabik.ui_progress.progress.cases

import com.google.common.truth.Truth.assertThat
import com.michaldrabik.ui_model.AirTime
import com.michaldrabik.ui_model.Episode
import com.michaldrabik.ui_model.IdImdb
import com.michaldrabik.ui_model.IdSlug
import com.michaldrabik.ui_model.IdTmdb
import com.michaldrabik.ui_model.IdTrakt
import com.michaldrabik.ui_model.IdTvRage
import com.michaldrabik.ui_model.IdTvdb
import com.michaldrabik.ui_model.Ids
import com.michaldrabik.ui_model.Image
import com.michaldrabik.ui_model.ImageFamily
import com.michaldrabik.ui_model.ImageSource
import com.michaldrabik.ui_model.ImageStatus
import com.michaldrabik.ui_model.ImageType
import com.michaldrabik.ui_model.ProgressNextEpisodeType
import com.michaldrabik.ui_model.Season
import com.michaldrabik.ui_model.Show
import com.michaldrabik.ui_model.ShowStatus
import com.michaldrabik.ui_model.SortOrder
import com.michaldrabik.ui_model.SortType
import com.michaldrabik.ui_model.SpoilersSettings
import com.michaldrabik.ui_model.Translation
import com.michaldrabik.ui_progress.helpers.TranslationsBundle
import com.michaldrabik.ui_progress.progress.recycler.ProgressListItem
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

class ProgressSnapshotStoreTest {

  private lateinit var filesDir: File
  private val dateFormat = DateTimeFormatter.ISO_LOCAL_DATE

  @Before
  fun setUp() {
    filesDir = Files.createTempDirectory("sbx_prog_snap").toFile()
  }

  @After
  fun tearDown() {
    filesDir.deleteRecursively()
  }

  @Test
  fun `progress snapshot round-trips Filters Header and Episode items with full and nullable fields`() {
    val airInstant = Instant.ofEpochMilli(1_766_600_000_000L)
    val watchedInstant = Instant.ofEpochMilli(1_766_500_000_000L)
    val zone = ZoneId.of("UTC")

    val filters = ProgressListItem.Filters(
      sortOrder = SortOrder.RATING,
      sortType = SortType.DESCENDING,
      isUpcoming = true,
      isUpcomingEnabled = true,
      isOnHold = false,
      newAtTop = true,
    )
    val header = ProgressListItem.Header.create(
      type = ProgressListItem.Header.Type.UPCOMING,
      textResId = 1234,
      isCollapsed = true,
    )
    val fullEpisode = ProgressListItem.Episode(
      show = Show(
        ids = Ids(
          trakt = IdTrakt(101L),
          slug = IdSlug("severance"),
          tvdb = IdTvdb(371980L),
          imdb = IdImdb("tt11280740"),
          tmdb = IdTmdb(95396L),
          tvrage = IdTvRage(99L),
        ),
        title = "Severance",
        year = 2022,
        overview = "Memories divided.",
        firstAired = "2022-02-18",
        runtime = 50,
        airTime = AirTime(day = "Friday", time = "21:00", timezone = "America/New_York"),
        certification = "TV-MA",
        network = "Apple TV+",
        country = "us",
        trailer = "https://youtu.be/sev",
        homepage = "https://tv.apple.com",
        status = ShowStatus.RETURNING,
        rating = 8.7f,
        votes = 4500L,
        commentCount = 120L,
        genres = listOf("drama", "thriller"),
        airedEpisodes = 19,
        createdAt = 1000L,
        updatedAt = 2000L,
      ),
      image = Image(
        id = 55L,
        idTvdb = IdTvdb(371980L),
        idTmdb = IdTmdb(95396L),
        type = ImageType.POSTER,
        family = ImageFamily.SHOW,
        fileUrl = "https://image.tmdb.org/t/p/w500/sev.jpg",
        thumbnailUrl = "https://image.tmdb.org/t/p/w200/sev.jpg",
        status = ImageStatus.AVAILABLE,
        source = ImageSource.TMDB,
      ),
      episode = Episode(
        season = 2,
        number = 3,
        title = "Who Is Alive?",
        ids = Ids.EMPTY.copy(trakt = IdTrakt(2003L), tmdb = IdTmdb(99003L)),
        overview = "Mark seeks answers.",
        rating = 8.9f,
        votes = 500,
        commentCount = 30,
        firstAired = ZonedDateTime.ofInstant(airInstant, zone),
        runtime = 52,
        numberAbs = 12,
        lastWatchedAt = ZonedDateTime.ofInstant(watchedInstant, zone),
      ),
      season = Season(
        ids = Ids.EMPTY.copy(trakt = IdTrakt(200L)),
        number = 2,
        episodeCount = 10,
        airedEpisodes = 3,
        title = "Season 2",
        firstAired = ZonedDateTime.ofInstant(airInstant, zone),
        overview = "Second season.",
        rating = 9.0f,
        episodes = emptyList(),
      ),
      totalCount = 19,
      watchedCount = 11,
      isWatched = false,
      isUpcoming = false,
      isPinned = true,
      isOnHold = true,
      translations = TranslationsBundle(
        show = Translation(title = "Severance TR", overview = "Desc", language = "es"),
        episode = null,
      ),
      dateFormat = dateFormat,
      sortOrder = SortOrder.PRIORITY,
      userRating = 9,
      spoilers = SpoilersSettings.INITIAL.copy(
        isEpisodeTitleHidden = true,
        isTapToReveal = true,
      ),
      seasonRatingsSummary = "S1: 4.5★",
    )
    val minimalEpisode = ProgressListItem.Episode(
      show = Show.EMPTY.copy(ids = Ids.EMPTY.copy(trakt = IdTrakt(202L)), title = "Minimal"),
      image = Image.createUnavailable(ImageType.POSTER),
      episode = null,
      season = null,
      totalCount = 0,
      watchedCount = 0,
      isWatched = true,
      isUpcoming = true,
      isPinned = false,
      isOnHold = false,
      translations = null,
      dateFormat = dateFormat,
      sortOrder = null,
      userRating = null,
      spoilers = null,
      seasonRatingsSummary = null,
    )

    val items = listOf(filters, header, fullEpisode, minimalEpisode)
    ProgressSnapshotStore.write(filesDir, items, ProgressNextEpisodeType.LAST_WATCHED)
    val restored = ProgressSnapshotStore.read(filesDir, dateFormat, ProgressNextEpisodeType.LAST_WATCHED)

    assertThat(restored).isEqualTo(items)
  }

  @Test
  fun `read rejects snapshot when expectedNextEpisodeType differs from stored mode`() {
    val header = ProgressListItem.Header.create(
      type = ProgressListItem.Header.Type.ON_HOLD,
      textResId = 42,
      isCollapsed = false,
    )
    ProgressSnapshotStore.write(filesDir, listOf(header), ProgressNextEpisodeType.LAST_WATCHED)

    assertThat(ProgressSnapshotStore.read(filesDir, dateFormat, ProgressNextEpisodeType.OLDEST)).isNull()
    assertThat(ProgressSnapshotStore.read(filesDir, dateFormat, ProgressNextEpisodeType.LATEST_RELEASED)).isNull()
  }

  @Test
  fun `read rejects stale version or corrupted magic bytes safely`() {
    val dir = File(filesDir, "ui_snapshots").apply { mkdirs() }
    val file = File(dir, "progress_items_v1.bin")

    DataOutputStream(FileOutputStream(file)).use { out ->
      out.writeInt(0x53425850) // MAGIC
      out.writeInt(1) // stale version
      out.writeInt(0)
    }
    assertThat(ProgressSnapshotStore.read(filesDir, dateFormat, ProgressNextEpisodeType.LAST_WATCHED)).isNull()

    DataOutputStream(FileOutputStream(file)).use { out ->
      out.writeInt(0x0BADC0DE) // bad magic
      out.writeInt(2)
      out.writeInt(0)
    }
    assertThat(ProgressSnapshotStore.read(filesDir, dateFormat, ProgressNextEpisodeType.LAST_WATCHED)).isNull()
  }
}
