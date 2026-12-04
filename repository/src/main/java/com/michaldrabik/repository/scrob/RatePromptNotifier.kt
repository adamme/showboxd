package com.michaldrabik.repository.scrob

interface RatePromptNotifier {
  fun notifyRatePrompt(prompt: PendingRatePrompt)

  fun cancelRatePrompt(promptKey: String)

  companion object {
    fun moviePromptKey(tmdbId: Long, traktId: Long): String =
      if (tmdbId > 0L) "movie:$tmdbId" else "movie:trakt:$traktId"

    fun seasonPromptKey(showTmdbId: Long, showTraktId: Long, seasonNumber: Int): String =
      if (showTmdbId > 0L) "season:$showTmdbId:$seasonNumber" else "season:trakt:$showTraktId:$seasonNumber"
  }
}
