package com.michaldrabik.ui_model

import androidx.annotation.StringRes

enum class Genre(
  val slug: String,
  @StringRes val displayName: Int,
) {
  ACTION("action", R.string.textGenreAction),
  ADVENTURE("adventure", R.string.textGenreAdventure),
  ANIMATION("animation", R.string.textGenreAnimation),
  ANIME("anime", R.string.textGenreAnime),
  CHRISTMAS("christmas", R.string.textGenreChristmas),
  COMEDY("comedy", R.string.textGenreComedy),
  CRIME("crime", R.string.textGenreCrime),
  DOCUMENTARY("documentary", R.string.textGenreDocumentary),
  DRAMA("drama", R.string.textGenreDrama),
  FANTASY("fantasy", R.string.textGenreFantasy),
  HISTORY("history", R.string.textGenreHistory),
  HORROR("horror", R.string.textGenreHorror),
  SF("science-fiction", R.string.textGenreScienceFiction),
  ROMANCE("romance", R.string.textGenreRomance),
  THRILLER("thriller", R.string.textGenreThriller),
  TIME_TRAVEL("time-travel", R.string.textGenreTimeTravel),
  WAR("war", R.string.textGenreWar),
  WESTERN("western", R.string.textGenreWestern),
  ;

  companion object {
    fun fromSlug(slug: String) = entries.find { it.slug.equals(slug, ignoreCase = true) }

    fun movieGenres(): List<Genre> = entries

    fun showGenres(): List<Genre> = entries.filter { it != CHRISTMAS }

    fun partitionPinned(
      sortedGenres: List<Genre>,
      pinnedGenres: Set<Genre>,
    ): Pair<List<Genre>, List<Genre>> {
      val pinned = sortedGenres.filter { it in pinnedGenres }
      val unpinned = if (pinned.isNotEmpty()) sortedGenres.filter { it !in pinnedGenres } else sortedGenres
      return pinned to unpinned
    }
  }
}
