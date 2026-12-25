package com.michaldrabik.data_remote.scrob

import com.michaldrabik.data_remote.plex.PlexApiClient
import com.michaldrabik.data_remote.tvmaze.TvMazeAirTimeClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.ZoneOffset

class RemoteClientsInvariantsTest {

  @Test
  fun `TvMazeAirTimeClient buildShowCacheKey prefers imdb over tvdb over title`() {
    assertEquals(
      "imdb:tt11280740",
      TvMazeAirTimeClient.buildShowCacheKey(tvdbId = 371980L, imdbId = "tt11280740", title = "Severance"),
    )
    assertEquals(
      "tvdb:371980",
      TvMazeAirTimeClient.buildShowCacheKey(tvdbId = 371980L, imdbId = "", title = "Severance"),
    )
    assertEquals(
      "title:severance",
      TvMazeAirTimeClient.buildShowCacheKey(tvdbId = 0L, imdbId = "", title = "  Severance "),
    )
    assertNull(TvMazeAirTimeClient.buildShowCacheKey(tvdbId = 0L, imdbId = "", title = "   "))
  }

  @Test
  fun `TvMazeAirTimeClient parseAirStampToUtc converts offsets and rejects invalid values`() {
    val parsed = TvMazeAirTimeClient.parseAirStampToUtc("2026-12-25T21:00:00-05:00")
    assertEquals(ZoneOffset.UTC, parsed?.offset)
    assertEquals(2026, parsed?.year)
    assertEquals(12, parsed?.monthValue)
    assertEquals(26, parsed?.dayOfMonth)
    assertEquals(2, parsed?.hour)

    assertNull(TvMazeAirTimeClient.parseAirStampToUtc(null))
    assertNull(TvMazeAirTimeClient.parseAirStampToUtc("   "))
    assertNull(TvMazeAirTimeClient.parseAirStampToUtc("null"))
    assertNull(TvMazeAirTimeClient.parseAirStampToUtc("not-a-timestamp"))
  }

  @Test
  fun `PlexApiClient matches exact GUID over same-titled wrong show and falls back to title`() {
    val targetGuids = PlexApiClient.buildTargetGuids(
      tmdbId = 95396L,
      tvdbId = 371980L,
      imdbId = "TT11280740",
    )
    assertEquals(
      setOf("tmdb://95396", "tvdb://371980", "imdb://tt11280740"),
      targetGuids,
    )

    val candidates = listOf(
      PlexApiClient.PlexCandidate(ratingKey = "10", title = "Severance", guids = listOf("tmdb://999")),
      PlexApiClient.PlexCandidate(ratingKey = "42", title = "Severance (US)", guids = listOf("tvdb://371980")),
    )
    assertEquals("42", PlexApiClient.selectMatchingRatingKey(candidates, targetGuids, "Severance"))

    val titleOnly = listOf(
      PlexApiClient.PlexCandidate(ratingKey = "77", title = "severance", guids = emptyList()),
    )
    assertEquals("77", PlexApiClient.selectMatchingRatingKey(titleOnly, emptySet(), "Severance"))
    assertNull(PlexApiClient.selectMatchingRatingKey(emptyList(), targetGuids, "Severance"))
  }

  @Test
  fun `ScrobApiClient converts half-star ratings symmetrically with clamping`() {
    val expectedPairs = listOf(
      0.5f to 1.0,
      1.0f to 2.0,
      1.5f to 3.0,
      2.0f to 4.0,
      2.5f to 5.0,
      3.0f to 6.0,
      3.5f to 7.0,
      4.0f to 8.0,
      4.5f to 9.0,
      5.0f to 10.0,
    )
    for ((stars, scrob10) in expectedPairs) {
      assertEquals(scrob10, ScrobApiClient.starsToScrob10Scale(stars), 0.001)
      assertEquals(stars, ScrobApiClient.scrob10ToStarsScale(scrob10.toFloat()), 0.001f)
    }
    assertEquals(1.0, ScrobApiClient.starsToScrob10Scale(0.0f), 0.001)
    assertEquals(10.0, ScrobApiClient.starsToScrob10Scale(9.0f), 0.001)
    assertEquals(0.0f, ScrobApiClient.scrob10ToStarsScale(-2.0f), 0.001f)
    assertEquals(5.0f, ScrobApiClient.scrob10ToStarsScale(12.0f), 0.001f)
  }
}
