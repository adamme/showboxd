package com.michaldrabik.ui_statistics

import com.michaldrabik.ui_model.Genre
import com.michaldrabik.ui_statistics.views.mostWatched.StatisticsMostWatchedItem
import com.michaldrabik.ui_statistics.views.ratings.recycler.StatisticsRatingItem

enum class StatisticsTab(val label: String) {
  TOTAL("Total"),
  MOVIES("Movies"),
  SHOWS("Shows"),
}

data class RatingBreakdownData(
  val countsByRating: Map<Int, Int> = emptyMap(),
  val totalRated: Int = 0,
  val averageStars: Float? = null,
)

data class StatisticsUiState(
  val selectedTab: StatisticsTab = StatisticsTab.TOTAL,
  val selectedYear: Int? = null,
  val availableYears: List<Int> = emptyList(),
  val isLoaded: Boolean = false,
  val isEmpty: Boolean = false,
  val mostWatchedShows: List<StatisticsMostWatchedItem>? = null,
  val mostWatchedTotalCount: Int? = null,
  val totalTimeSpentMinutes: Int? = null,
  val yoyComparisonText: String? = null,
  val yoyDeltaMinutes: Int? = null,
  val totalWatchedMovies: Int = 0,
  val totalWatchedEpisodes: Int? = null,
  val totalWatchedEpisodesShows: Int? = null,
  val totalCompletedSeasons: Int = 0,
  val totalCompletedSeries: Int = 0,
  val topGenres: List<Genre>? = null,
  val ratings: List<StatisticsRatingItem>? = null,
  val ratingBreakdown: RatingBreakdownData = RatingBreakdownData(),
)
