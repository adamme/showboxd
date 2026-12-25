package com.michaldrabik.data_remote.scrob.model

data class ScrobAuthResult(
  val accessToken: String? = null,
  val requires2fa: Boolean = false,
  val tempToken: String? = null,
)

data class ScrobUser(
  val id: Int,
  val username: String,
  val displayName: String,
  val email: String = "",
  val isAdmin: Boolean = false,
)

data class ScrobMediaItem(
  val id: Int = 0,
  val tmdbId: Long,
  val tvdbId: Long = -1L,
  val imdbId: String = "",
  val type: String, // "movie" | "series"
  val title: String,
  val year: Int = 0,
  val overview: String = "",
  val releaseDate: String = "",
  val posterPath: String = "",
  val backdropPath: String = "",
  val runtime: Int = 0,
  val genres: List<String> = emptyList(),
  val tmdbRating: Float = 0f,
  val userRating10: Float? = null,
  val watched: Boolean = false,
  val dropped: Boolean = false,
  val watchPct: Float = 0f,
  val episodesWatched: Int = 0,
  val episodesTotal: Int = 0,
  val lastWatchedAt: String = "",
  val whereToWatch: List<String> = emptyList(),
  val releaseDatesByType: Map<String, String> = emptyMap(),
)

data class ScrobSeasonState(
  val seasonNumber: Int,
  val name: String,
  val episodeCount: Int,
  val episodesWatched: Int = 0,
  val airDate: String,
  val posterPath: String,
  val overview: String,
  val watched: Boolean,
  val watchPct: Float,
  val userRating10: Float?,
)

data class ScrobEpisodeItem(
  val id: Long = 0L,
  val tmdbId: Long = 0L,
  val seasonNumber: Int,
  val episodeNumber: Int,
  val title: String,
  val overview: String = "",
  val airDate: String = "",
  val runtime: Int = 0,
  val tmdbRating: Float = 0f,
  val userRating10: Float? = null,
  val watched: Boolean = false,
  val watchedAt: String = "",
  val stillPath: String = "",
)

data class ScrobNextUpItem(
  val showTmdbId: Long,
  val showTitle: String,
  val showYear: Int = 0,
  val showPosterPath: String = "",
  val seasonNumber: Int,
  val episodeNumber: Int,
  val episodeTitle: String = "",
  val episodeOverview: String = "",
  val airDate: String = "",
  val episodesWatched: Int = 0,
  val episodesTotal: Int = 0,
  val watched: Boolean = false,
)

data class ScrobShowDetail(
  val media: ScrobMediaItem,
  val seasons: List<ScrobSeasonState>,
  val status: String = "",
  val network: String = "",
)

data class ScrobListEntry(
  val itemId: Int,
  val addedAt: String,
  val sortOrder: Int,
  val media: ScrobMediaItem,
)

data class ScrobList(
  val id: Int,
  val name: String,
  val description: String?,
  val privacyLevel: String,
  val isWatchlist: Boolean,
  val itemCount: Int,
  val items: List<ScrobListEntry> = emptyList(),
  val previewPosters: List<String> = emptyList(),
)

data class ScrobHistoryEvent(
  val id: Int,
  val media: ScrobMediaItem,
  val watchedAt: String,
  val completed: Boolean,
  val source: String = "",
  val seasonNumber: Int? = null,
  val episodeNumber: Int? = null,
  val episodeTitle: String? = null,
  val showTmdbId: Long? = null,
  val showTitle: String? = null,
  val seasonUserRating10: Float? = null,
)

data class SearchCandidate(
  val title: String,
  val year: String,
  val releaseDate: String,
  val tmdbId: Long = 0L,
  val imdbId: String = "",
  val mediaType: String = "movie", // "movie" | "series"
  val genre: String = "",
  val source: String = "",
  val description: String = "",
  val posterUrl: String = "",
)

enum class MoviePriority(val label: String) {
  HIGH("High"),
  MEDIUM("Medium"),
  LOW("Low"),
  UNPRIORITIZED("Unprioritized"),
  WONT_WATCH("Won't Watch"),
  COMPLETED("Completed"),
  ;

  companion object {
    fun fromLabel(raw: String): MoviePriority =
      entries.firstOrNull { it.label.equals(raw, ignoreCase = true) } ?: UNPRIORITIZED
  }
}

enum class LifecycleStage(val label: String) {
  COMING_SOON("Coming soon"),
  IN_THEATERS("In theaters"),
  NEW_RELEASE("New release"),
  AVAILABLE("Available"),
}

enum class AudienceRatingService(val key: String, val label: String) {
  ROTTEN_TOMATOES("rt", "Rotten Tomatoes"),
  IMDB("imdb", "IMDb"),
  TMDB("tmdb", "TMDB"),
  METASCORE("metascore", "Metascore"),
  ;

  companion object {
    fun fromKey(raw: String?): AudienceRatingService =
      entries.firstOrNull { it.key.equals(raw, ignoreCase = true) } ?: ROTTEN_TOMATOES
  }
}

enum class BrowseSortMode(val key: String, val label: String) {
  NEW_RELEASE("new_release", "New release on top"),
  PINNED("pinned", "Pinned on top"),
  ;

  companion object {
    fun fromKey(raw: String?): BrowseSortMode =
      entries.firstOrNull { it.key.equals(raw, ignoreCase = true) } ?: NEW_RELEASE
  }
}

data class EnrichedMovieMetadata(
  val tmdbId: Long = 0L,
  val imdbId: String = "",
  val title: String,
  val year: Int = 0,
  val releaseDate: String = "",
  val vodDate: String = "",
  val rtAudienceScore: String = "",
  val rtUrl: String = "",
  val imdbScore: String = "",
  val tmdbScore: String = "",
  val metascore: String = "",
  val isNetflix: Boolean = false,
  val isStreamingFirst: Boolean = false,
  val isTimeTravel: Boolean = false,
  val isChristmas: Boolean = false,
  val christmasVetted: Boolean = false,
  val genre: String = "",
  val plot: String = "",
  val posterUrl: String = "",
  val stage: LifecycleStage = LifecycleStage.AVAILABLE,
  val notes: String = "",
)
