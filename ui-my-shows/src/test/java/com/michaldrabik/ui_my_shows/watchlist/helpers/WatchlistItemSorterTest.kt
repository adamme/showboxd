package com.michaldrabik.ui_my_shows.watchlist.helpers

import com.google.common.truth.Truth.assertThat
import com.michaldrabik.data_remote.scrob.model.MoviePriority
import com.michaldrabik.ui_model.Image
import com.michaldrabik.ui_model.ImageType
import com.michaldrabik.ui_model.Show
import com.michaldrabik.ui_model.SortOrder
import com.michaldrabik.ui_model.SortType
import com.michaldrabik.ui_my_shows.common.recycler.CollectionListItem
import org.junit.Test
import java.time.format.DateTimeFormatter

class WatchlistItemSorterTest {

  private val sorter = WatchlistItemSorter()

  private fun item(
    title: String,
    priority: MoviePriority = MoviePriority.UNPRIORITIZED,
    audienceRating: String? = null,
  ) = CollectionListItem.ShowItem(
    show = Show.EMPTY.copy(title = title),
    image = Image.createUnknown(ImageType.POSTER),
    dateFormat = DateTimeFormatter.ISO_LOCAL_DATE,
    spoilers = CollectionListItem.ShowItem.Spoilers(
      isSpoilerHidden = false,
      isSpoilerRatingsHidden = false,
      isSpoilerTapToReveal = false,
    ),
    priority = priority,
    audienceRating = audienceRating,
  )

  @Test
  fun `sort PRIORITY descending orders high, medium, low, unprioritized alphabetically within ties`() {
    val items = listOf(
      item("Zebra", MoviePriority.UNPRIORITIZED),
      item("Charlie", MoviePriority.LOW),
      item("Bravo", MoviePriority.HIGH),
      item("Alpha", MoviePriority.HIGH),
      item("Delta", MoviePriority.MEDIUM),
    )

    val sorted = items.sortedWith(sorter.sort(SortOrder.PRIORITY, SortType.DESCENDING))

    assertThat(sorted.map { it.show.title }).containsExactly(
      "Alpha",
      "Bravo",
      "Delta",
      "Charlie",
      "Zebra",
    ).inOrder()
  }

  @Test
  fun `sort PRIORITY ascending orders low, medium, high, unprioritized alphabetically within ties`() {
    val items = listOf(
      item("Zebra", MoviePriority.UNPRIORITIZED),
      item("Charlie", MoviePriority.LOW),
      item("Bravo", MoviePriority.HIGH),
      item("Alpha", MoviePriority.HIGH),
      item("Delta", MoviePriority.MEDIUM),
    )

    val sorted = items.sortedWith(sorter.sort(SortOrder.PRIORITY, SortType.ASCENDING))

    assertThat(sorted.map { it.show.title }).containsExactly(
      "Charlie",
      "Delta",
      "Alpha",
      "Bravo",
      "Zebra",
    ).inOrder()
  }

  @Test
  fun `sort RATING descending orders resolved audience scores including percentages before missing scores`() {
    val items = listOf(
      item("Unscored", audienceRating = null),
      item("LowRt", audienceRating = "72%"),
      item("HighRt", audienceRating = "95%"),
      item("MidRt", audienceRating = "88%"),
    )

    val sorted = items.sortedWith(sorter.sort(SortOrder.RATING, SortType.DESCENDING))

    assertThat(sorted.map { it.show.title }).containsExactly(
      "HighRt",
      "MidRt",
      "LowRt",
      "Unscored",
    ).inOrder()
  }

  @Test
  fun `sort RANDOM satisfies TimSort transitivity on large lists`() {
    val items = (1..64).map { idx ->
      item(title = "Show $idx").copy(
        show = Show.EMPTY.copy(
          ids = com.michaldrabik.ui_model.Ids.EMPTY.copy(trakt = com.michaldrabik.ui_model.IdTrakt(idx.toLong())),
          title = "Show $idx",
        ),
      )
    }

    val sorted = items.sortedWith(sorter.sort(SortOrder.RANDOM, SortType.DESCENDING))

    assertThat(sorted).hasSize(64)
    assertThat(sorted.map { it.show.traktId }.toSet()).hasSize(64)
  }
}
