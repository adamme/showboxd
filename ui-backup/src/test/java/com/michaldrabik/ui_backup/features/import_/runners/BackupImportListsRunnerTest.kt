package com.michaldrabik.ui_backup.features.import_.runners

import com.google.common.truth.Truth.assertThat
import com.michaldrabik.common_test.UnconfinedCoroutineDispatchers
import com.michaldrabik.data_local.LocalDataSource
import com.michaldrabik.data_local.sources.CustomListsLocalDataSource
import com.michaldrabik.data_local.database.model.CustomList as CustomListDb
import com.michaldrabik.data_local.database.model.CustomListItem as CustomListItemDb
import com.michaldrabik.repository.ListsRepository
import com.michaldrabik.repository.mappers.CustomListMapper
import com.michaldrabik.repository.mappers.Mappers
import com.michaldrabik.repository.movies.MoviesRepository
import com.michaldrabik.repository.shows.ShowsRepository
import com.michaldrabik.ui_backup.model.BackupList
import com.michaldrabik.ui_backup.model.BackupListItem
import com.michaldrabik.ui_backup.model.BackupLists
import com.michaldrabik.ui_model.IdTrakt
import com.michaldrabik.ui_model.Movie
import com.michaldrabik.ui_model.Show
import io.mockk.MockKAnnotations
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.impl.annotations.MockK
import io.mockk.just
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test

class BackupImportListsRunnerTest {

  @MockK lateinit var localSource: LocalDataSource
  @MockK lateinit var customListsSource: CustomListsLocalDataSource
  @MockK lateinit var listsRepository: ListsRepository
  @MockK lateinit var showsRepository: ShowsRepository
  @MockK lateinit var moviesRepository: MoviesRepository
  @MockK lateinit var mappers: Mappers

  private lateinit var SUT: BackupImportListsRunner

  @Before
  fun setUp() {
    MockKAnnotations.init(this)
    every { localSource.customLists } returns customListsSource
    every { mappers.customList } returns CustomListMapper()
    SUT = BackupImportListsRunner(
      dispatchers = UnconfinedCoroutineDispatchers(),
      localSource = localSource,
      listsRepository = listsRepository,
      showsRepository = showsRepository,
      moviesRepository = moviesRepository,
      mappers = mappers,
    )
  }

  @Test
  fun `existing list matched by traktId merges only missing items and skips failed item`() =
    runTest {
      val localList = CustomListDb(
        id = 77L,
        idTrakt = 500L,
        idSlug = "favorites",
        name = "Favorites",
        description = null,
        privacy = "private",
        displayNumbers = false,
        allowComments = true,
        sortBy = "rank",
        sortHow = "asc",
        sortByLocal = "rank",
        sortHowLocal = "asc",
        filterTypeLocal = "shows,movies",
        itemCount = 1,
        commentCount = 0,
        likes = 0,
        createdAt = 1000L,
        updatedAt = 1000L,
      )
      val existingItem = CustomListItemDb(
        id = 1L,
        idList = 77L,
        idTrakt = 10L,
        type = "movie",
        rank = 1L,
        listedAt = 1000L,
        createdAt = 1000L,
        updatedAt = 1000L,
      )
      val backupList = BackupList(
        id = 999L,
        traktId = 500L,
        slugId = "favorites",
        name = "Favorites",
        description = null,
        privacy = "public",
        itemCount = 3,
        createdAt = "2025-01-01T00:00:00Z",
        updatedAt = "2025-01-02T00:00:00Z",
        items = listOf(
          backupItem(10L, "movie"),
          backupItem(20L, "movie"),
          backupItem(30L, "show"),
        ),
      )

      coEvery { customListsSource.getAll() } returns listOf(localList)
      coEvery { listsRepository.loadListItemsForId(77L) } returns listOf(existingItem)
      coEvery { moviesRepository.movieDetails.load(IdTrakt(20L)) } throws RuntimeException("404 not found")
      coEvery { showsRepository.detailsShow.load(IdTrakt(30L)) } returns Show.EMPTY
      coEvery { listsRepository.addToList(any(), any(), any(), any(), any(), any()) } just Runs

      SUT.run(BackupLists(listOf(backupList)))

      coVerify(exactly = 0) { customListsSource.insert(any()) }
      coVerify(exactly = 0) { listsRepository.addToList(77L, IdTrakt(10L), any(), any(), any(), any()) }
      coVerify(exactly = 0) { listsRepository.addToList(77L, IdTrakt(20L), any(), any(), any(), any()) }
      coVerify(exactly = 1) { listsRepository.addToList(77L, IdTrakt(30L), "show", any(), any(), any()) }
    }

  @Test
  fun `new list preserves privacy and timestamps from backup`() =
    runTest {
      val insertedLists = slot<List<CustomListDb>>()
      val backupList = BackupList(
        id = 1L,
        traktId = 800L,
        slugId = "public-list",
        name = "Public List",
        description = "Desc",
        privacy = "public",
        itemCount = 1,
        createdAt = "2024-06-15T10:00:00Z",
        updatedAt = "2024-06-20T12:00:00Z",
        items = listOf(backupItem(42L, "movie")),
      )

      coEvery { customListsSource.getAll() } returns emptyList()
      coEvery { customListsSource.insert(capture(insertedLists)) } returns listOf(55L)
      coEvery { moviesRepository.movieDetails.load(IdTrakt(42L)) } returns Movie.EMPTY
      coEvery { listsRepository.addToList(any(), any(), any(), any(), any(), any()) } just Runs

      SUT.run(BackupLists(listOf(backupList)))

      val inserted = insertedLists.captured.single()
      assertThat(inserted.privacy).isEqualTo("public")
      assertThat(inserted.createdAt).isEqualTo(1718445600000L)
      assertThat(inserted.updatedAt).isEqualTo(1718884800000L)
      coVerify(exactly = 1) { listsRepository.addToList(55L, IdTrakt(42L), "movie", any(), any(), any()) }
    }

  private fun backupItem(
    traktId: Long,
    type: String,
  ) = BackupListItem(
    id = traktId,
    listId = 1L,
    traktId = traktId,
    tmdbId = traktId,
    type = type,
    rank = 1L,
    listedAt = "2025-01-01T00:00:00Z",
    createdAt = "2025-01-01T00:00:00Z",
    updatedAt = "2025-01-01T00:00:00Z",
  )
}
