package com.michaldrabik.ui_my_shows.watchlist.helpers

import com.michaldrabik.data_remote.scrob.model.MoviePriority
import com.michaldrabik.ui_model.SortOrder
import com.michaldrabik.ui_model.SortOrder.DATE_ADDED
import com.michaldrabik.ui_model.SortOrder.NAME
import com.michaldrabik.ui_model.SortOrder.NEWEST
import com.michaldrabik.ui_model.SortOrder.PRIORITY
import com.michaldrabik.ui_model.SortOrder.RANDOM
import com.michaldrabik.ui_model.SortOrder.RATING
import com.michaldrabik.ui_model.SortOrder.USER_RATING
import com.michaldrabik.ui_model.SortType
import com.michaldrabik.ui_model.SortType.ASCENDING
import com.michaldrabik.ui_model.SortType.DESCENDING
import com.michaldrabik.ui_my_shows.common.recycler.CollectionListItem
import java.util.Random
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class WatchlistItemSorter @Inject constructor() {

  fun sort(
    sortOrder: SortOrder,
    sortType: SortType,
  ) = when (sortType) {
    ASCENDING -> sortAscending(sortOrder)
    DESCENDING -> sortDescending(sortOrder)
  }

  private fun sortAscending(sortOrder: SortOrder) =
    when (sortOrder) {
      PRIORITY -> {
        compareBy<CollectionListItem.ShowItem> { priorityRankAscending(it.priority) }
          .thenBy { getTitle(it) }
      }
      NAME -> {
        compareBy { getTitle(it) }
      }
      RATING -> {
        compareBy<CollectionListItem.ShowItem> { parseAudienceRating(it.audienceRating) == null }
          .thenBy { parseAudienceRating(it.audienceRating) ?: -1.0 }
          .thenBy { getTitle(it) }
      }
      USER_RATING -> {
        compareByDescending<CollectionListItem.ShowItem> { it.userRating != null }
          .thenBy { it.userRating }
          .thenBy { getTitle(it) }
      }
      DATE_ADDED -> {
        compareBy { it.show.createdAt }
      }
      NEWEST -> {
        compareBy<CollectionListItem.ShowItem> { it.show.firstAired }.thenBy { it.show.year }
      }
      RANDOM -> {
        val keys = HashMap<Long, Long>()
        val rng = Random()
        compareBy { keys.getOrPut(it.show.traktId) { rng.nextLong() } }
      }
      else -> {
        throw IllegalStateException("Invalid sort order")
      }
    }

  private fun sortDescending(sortOrder: SortOrder) =
    when (sortOrder) {
      PRIORITY -> {
        compareBy<CollectionListItem.ShowItem> { priorityRankDescending(it.priority) }
          .thenBy { getTitle(it) }
      }
      NAME -> {
        compareByDescending { getTitle(it) }
      }
      RATING -> {
        compareByDescending<CollectionListItem.ShowItem> { parseAudienceRating(it.audienceRating) != null }
          .thenByDescending { parseAudienceRating(it.audienceRating) ?: -1.0 }
          .thenBy { getTitle(it) }
      }
      USER_RATING -> {
        compareByDescending<CollectionListItem.ShowItem> { it.userRating != null }
          .thenByDescending { it.userRating }
          .thenBy { getTitle(it) }
      }
      DATE_ADDED -> {
        compareByDescending { it.show.createdAt }
      }
      NEWEST -> {
        compareByDescending<CollectionListItem.ShowItem> {
          it.show.firstAired
        }.thenByDescending { it.show.year }
      }
      RANDOM -> {
        val keys = HashMap<Long, Long>()
        val rng = Random()
        compareBy { keys.getOrPut(it.show.traktId) { rng.nextLong() } }
      }
      else -> {
        throw IllegalStateException("Invalid sort order")
      }
    }

  private fun parseAudienceRating(raw: String?): Double? =
    raw?.trim()?.trimEnd('%')?.toDoubleOrNull()

  private fun priorityRankDescending(priority: MoviePriority): Int =
    when (priority) {
      MoviePriority.HIGH -> 0
      MoviePriority.MEDIUM -> 1
      MoviePriority.LOW -> 2
      else -> 3
    }

  private fun priorityRankAscending(priority: MoviePriority): Int =
    when (priority) {
      MoviePriority.LOW -> 0
      MoviePriority.MEDIUM -> 1
      MoviePriority.HIGH -> 2
      else -> 3
    }

  private fun getTitle(item: CollectionListItem.ShowItem): String {
    val translatedTitle =
      if (item.translation?.hasTitle == true) {
        item.translation.title
      } else {
        item.show.titleNoThe
      }
    return translatedTitle.uppercase()
  }
}
