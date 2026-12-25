package com.michaldrabik.data_remote.scrob

import android.content.SharedPreferences
import com.michaldrabik.data_remote.scrob.model.AudienceRatingService
import com.michaldrabik.data_remote.scrob.model.EnrichedMovieMetadata
import com.michaldrabik.data_remote.scrob.model.LifecycleStage
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class MovieMetadataEnricherTest {

  private fun createEnricher(): MovieMetadataEnricher {
    val noOpPrefs = object : SharedPreferences {
      override fun getAll(): MutableMap<String, *> = mutableMapOf<String, Any?>()
      override fun getString(key: String?, defValue: String?): String? = defValue
      override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
      override fun getInt(key: String?, defValue: Int): Int = defValue
      override fun getLong(key: String?, defValue: Long): Long = defValue
      override fun getFloat(key: String?, defValue: Float): Float = defValue
      override fun getBoolean(key: String?, defValue: Boolean): Boolean = defValue
      override fun contains(key: String?): Boolean = false
      override fun edit(): SharedPreferences.Editor = throw UnsupportedOperationException()
      override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
      override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    }
    val http = OkHttpClient()
    val config = ScrobConfigProvider(noOpPrefs)
    val client = ScrobApiClient(http, config)
    return MovieMetadataEnricher(http, config, client)
  }

  @Test
  fun `future year movie classifies as COMING_SOON even with empty or mismatched past dates`() {
    val enricher = createEnricher()
    val today = LocalDate.of(2026, 12, 2)

    assertEquals(
      LifecycleStage.COMING_SOON,
      enricher.classifyLifecycleStage(
        theatricalRaw = "",
        streamingRaw = "",
        isStreamingFirst = false,
        year = 2027,
        today = today,
      ),
    )

    assertEquals(
      LifecycleStage.COMING_SOON,
      enricher.classifyLifecycleStage(
        theatricalRaw = "2025-11-01",
        streamingRaw = "2025-12-01",
        isStreamingFirst = false,
        year = 2027,
        today = today,
      ),
    )
  }

  @Test
  fun `theatrical release with future VOD date classifies as IN_THEATERS`() {
    val enricher = createEnricher()
    val today = LocalDate.of(2026, 12, 2)

    assertEquals(
      LifecycleStage.IN_THEATERS,
      enricher.classifyLifecycleStage(
        theatricalRaw = "2026-12-02",
        streamingRaw = "2026-12-18",
        isStreamingFirst = false,
        year = 2026,
        today = today,
      ),
    )
  }

  @Test
  fun `same-day VOD release classifies as NEW_RELEASE`() {
    val enricher = createEnricher()
    val today = LocalDate.of(2026, 12, 2)

    assertEquals(
      LifecycleStage.NEW_RELEASE,
      enricher.classifyLifecycleStage(
        theatricalRaw = "2026-12-02",
        streamingRaw = "2026-12-02",
        isStreamingFirst = false,
        year = 2026,
        today = today,
      ),
    )
  }

  @Test
  fun `buildRtSlugCandidates includes apostrophe-stripped and bare slugs`() {
    val enricher = createEnricher()

    val cmonSlugs = enricher.buildRtSlugCandidates("C'mon C'mon", 2021)
    assertTrue(cmonSlugs.contains("https://www.rottentomatoes.com/m/cmon_cmon_2021"))
    assertTrue(cmonSlugs.contains("https://www.rottentomatoes.com/m/cmon_cmon"))

    val padSlugs = enricher.buildRtSlugCandidates("Paddington", 2014)
    assertEquals(
      listOf(
        "https://www.rottentomatoes.com/m/paddington_2014",
        "https://www.rottentomatoes.com/m/paddington",
      ),
      padSlugs,
    )
  }

  @Test
  fun `findMatchingRtSearchUrl handles hyphenated release-year and HTML-escaped apostrophes`() {
    val enricher = createEnricher()
    val searchHtml = """
      <search-page-media-row
          skeleton="panel"
          cast="Joaquin Phoenix,Gaby Hoffmann,Woody Norman"
          data-qa="data-row"
          release-year="2021"
      >
          <a href="https://www.rottentomatoes.com/m/cmon_cmon" class="unset" data-qa="thumbnail-link" slot="thumbnail">
              <img alt="C&#39;mon C&#39;mon" src="https://example.com/poster.jpg">
          </a>
          <a href="https://www.rottentomatoes.com/m/cmon_cmon" class="unset" data-qa="info-name" slot="title">
              C&#39;mon C&#39;mon
          </a>
      </search-page-media-row>
    """.trimIndent()

    assertEquals(
      "https://www.rottentomatoes.com/m/cmon_cmon",
      enricher.findMatchingRtSearchUrl(searchHtml, "C'mon C'mon", 2021),
    )
    assertEquals("C'mon C'mon", MovieMetadataEnricher.unescapeHtml("C&#39;mon C&#39;mon"))
  }

  @Test
  fun `isCacheFresh requires v6 schema and rejects stale v4 or v5 entries`() {
    val enricher = createEnricher()
    val now = 1_700_000_000_000L

    assertFalse(enricher.isCacheFresh(v = 4, updatedAt = now - 60_000L, nowMs = now))
    assertFalse(enricher.isCacheFresh(v = 5, updatedAt = now - 60_000L, nowMs = now))
    assertTrue(enricher.isCacheFresh(v = 6, updatedAt = now - 60_000L, nowMs = now))
    assertFalse(enricher.isCacheFresh(v = 6, updatedAt = now - 13L * 60L * 60L * 1000L, nowMs = now))
  }

  @Test
  fun `buildMetacriticSlugCandidates handles apostrophes and release years`() {
    val enricher = createEnricher()

    val cmonSlugs = enricher.buildMetacriticSlugCandidates("C'mon C'mon", 2021)
    assertEquals(
      listOf("cmon-cmon-2021", "cmon-cmon", "c-mon-c-mon-2021", "c-mon-c-mon"),
      cmonSlugs,
    )

    val deepCoverSlugs = enricher.buildMetacriticSlugCandidates("Deep Cover", 2025)
    assertEquals(
      listOf("deep-cover-2025", "deep-cover"),
      deepCoverSlugs,
    )
  }

  @Test
  fun `resolveAudienceScore supports all four services with Room DB fallbacks`() {
    val populated = EnrichedMovieMetadata(
      title = "Test Movie",
      rtAudienceScore = "91%",
      imdbScore = "7.8",
      tmdbScore = "7.6",
      metascore = "82",
    )
    assertEquals("91%", MovieMetadataEnricher.resolveAudienceScore(AudienceRatingService.ROTTEN_TOMATOES, populated))
    assertEquals("7.8", MovieMetadataEnricher.resolveAudienceScore(AudienceRatingService.IMDB, populated))
    assertEquals("7.6", MovieMetadataEnricher.resolveAudienceScore(AudienceRatingService.TMDB, populated))
    assertEquals("82", MovieMetadataEnricher.resolveAudienceScore(AudienceRatingService.METASCORE, populated))

    val emptyEnriched = EnrichedMovieMetadata(title = "Test Movie")
    assertEquals(
      "85%",
      MovieMetadataEnricher.resolveAudienceScore(AudienceRatingService.ROTTEN_TOMATOES, emptyEnriched, fallbackRt = "85%"),
    )
    assertEquals(
      "8.1",
      MovieMetadataEnricher.resolveAudienceScore(AudienceRatingService.IMDB, emptyEnriched, fallbackImdb = "8.1"),
    )
    assertEquals(
      "7.4",
      MovieMetadataEnricher.resolveAudienceScore(AudienceRatingService.TMDB, emptyEnriched, fallbackTmdbRating = 7.42f),
    )
    assertEquals(
      "79",
      MovieMetadataEnricher.resolveAudienceScore(AudienceRatingService.METASCORE, emptyEnriched, fallbackMeta = "79"),
    )
  }

  @Test
  fun `isTimeTravelText detects explicit genre and plot time travel cues`() {
    assertTrue(
      MovieMetadataEnricher.isTimeTravelText(
        title = "Palm Springs",
        plot = "Two wedding guests get stuck in a time loop at a desert resort.",
      ),
    )
    assertTrue(
      MovieMetadataEnricher.isTimeTravelText(
        title = "Groundhog Day",
        plot = "A weatherman finds himself reliving the same day over and over.",
      ),
    )
    assertTrue(
      MovieMetadataEnricher.isTimeTravelText(
        title = "About Time",
        plot = "A young man discovers he can travel back in time to change his life.",
      ),
    )
    assertTrue(
      MovieMetadataEnricher.isTimeTravelText(
        title = "Dark",
        plot = "Four estranged families uncover a secret.",
        genres = listOf("drama", "time-travel"),
      ),
    )
    assertFalse(
      MovieMetadataEnricher.isTimeTravelText(
        title = "Heat",
        plot = "A master thief and a detective face off in Los Angeles.",
        genres = listOf("crime", "drama"),
      ),
    )
  }

  @Test
  fun `parseImdbRatingFromTsvStream extracts matching rating and skips missing ids`() {
    val enricher = createEnricher()
    val sampleTsv = (
      "tconst\taverageRating\tnumVotes\n" +
        "tt0111161\t9.3\t2900000\n" +
        "tt33406999\t7.1\t1080\n" +
        "tt9999999\t\\N\t0\n"
      ).toByteArray(Charsets.UTF_8)

    assertEquals("7.1", enricher.parseImdbRatingFromTsvStream(sampleTsv.inputStream(), "tt33406999"))
    assertEquals(null, enricher.parseImdbRatingFromTsvStream(sampleTsv.inputStream(), "tt9999999"))
    assertEquals(null, enricher.parseImdbRatingFromTsvStream(sampleTsv.inputStream(), "tt0000000"))
  }

  @Test
  fun `earliestValidHomeDate picks earlier VOD date over later streaming date`() {
    val theatrical = LocalDate.of(2026, 3, 1)
    val vodDate = LocalDate.of(2026, 4, 14)
    val streamingDate = LocalDate.of(2026, 6, 5)

    assertEquals(
      vodDate,
      MovieMetadataEnricher.earliestValidHomeDate(
        candidates = listOf(streamingDate, vodDate),
        effectiveYear = 2026,
        origReleaseLocal = theatrical,
      ),
    )
  }

  @Test
  fun `classifyLifecycleStage respects configurable newReleaseWindowMonths`() {
    val enricher = createEnricher()
    val today = LocalDate.of(2026, 12, 23)

    // Released on VOD 2.5 months ago: NEW_RELEASE with 3-month window, AVAILABLE with 2-month window
    assertEquals(
      LifecycleStage.NEW_RELEASE,
      enricher.classifyLifecycleStage(
        theatricalRaw = "2026-09-01",
        streamingRaw = "2026-10-05",
        isStreamingFirst = false,
        year = 2026,
        today = today,
        newReleaseWindowMonths = 3,
      ),
    )
    assertEquals(
      LifecycleStage.AVAILABLE,
      enricher.classifyLifecycleStage(
        theatricalRaw = "2026-09-01",
        streamingRaw = "2026-10-05",
        isStreamingFirst = false,
        year = 2026,
        today = today,
        newReleaseWindowMonths = 2,
      ),
    )
  }

  @Test
  fun `normalizeRottenTomatoesUrl normalizes relative, http, and schemeless URLs`() {
    assertEquals(
      "https://www.rottentomatoes.com/m/inception",
      MovieMetadataEnricher.normalizeRottenTomatoesUrl("https://www.rottentomatoes.com/m/inception"),
    )
    assertEquals(
      "https://www.rottentomatoes.com/m/inception",
      MovieMetadataEnricher.normalizeRottenTomatoesUrl("http://www.rottentomatoes.com/m/inception"),
    )
    assertEquals(
      "https://www.rottentomatoes.com/m/inception",
      MovieMetadataEnricher.normalizeRottenTomatoesUrl("/m/inception"),
    )
    assertEquals(
      "https://www.rottentomatoes.com/tv/andor",
      MovieMetadataEnricher.normalizeRottenTomatoesUrl("tv/andor"),
    )
    assertEquals(
      "https://rottentomatoes.com/m/tuner",
      MovieMetadataEnricher.normalizeRottenTomatoesUrl("rottentomatoes.com/m/tuner"),
    )
    assertEquals(null, MovieMetadataEnricher.normalizeRottenTomatoesUrl("N/A"))
    assertEquals(null, MovieMetadataEnricher.normalizeRottenTomatoesUrl(""))
  }

  @Test
  fun `isChristmasText detects December holiday movies and avoids false positives`() {
    assertTrue(
      MovieMetadataEnricher.isChristmasText(
        title = "Elf",
        plot = "Raised as an oversized helper at the North Pole.",
      ),
    )
    assertTrue(
      MovieMetadataEnricher.isChristmasText(
        title = "The Holdovers",
        plot = "A cranky teacher stays on campus over winter break.",
      ),
    )
    assertTrue(
      MovieMetadataEnricher.isChristmasText(
        title = "Eight Crazy Nights",
        plot = "A festive animated musical comedy.",
      ),
    )
    assertTrue(
      MovieMetadataEnricher.isChristmasText(
        title = "Untitled Festive Film",
        plot = "Two strangers fall in love during a snowy Hanukkah celebration in December.",
      ),
    )
    assertTrue(
      MovieMetadataEnricher.isChristmasText(
        title = "Winter Miracle",
        plot = "A family gathers on Christmas Eve to save the town bakery.",
      ),
    )
    assertFalse(
      MovieMetadataEnricher.isChristmasText(
        title = "Roman Holiday",
        plot = "A princess explores Rome by herself after sneaking out of the embassy.",
      ),
    )
    assertFalse(
      MovieMetadataEnricher.isChristmasText(
        title = "Inception",
        plot = "A thief finds himself trapped inside a dream world.",
      ),
    )
    assertFalse(
      MovieMetadataEnricher.isChristmasText(
        title = "Beach Cop",
        plot = "A detective investigates a string of heists in Santa Monica and Santa Barbara.",
      ),
    )
    assertFalse(
      MovieMetadataEnricher.isChristmasText(
        title = "The Expendables",
        plot = "Mercenary Barney Ross and knife expert Lee Christmas take on a mission.",
      ),
    )
    assertFalse(
      MovieMetadataEnricher.isChristmasText(
        title = "The World Is Not Enough",
        plot = "James Bond teams up with physicist Dr. Christmas Jones to stop a terrorist.",
      ),
    )
  }

  @Test
  fun `isTmdbChristmasKeyword matches curated December holiday names and rejects non-holiday keywords`() {
    assertTrue(MovieMetadataEnricher.isTmdbChristmasKeyword("christmas"))
    assertTrue(MovieMetadataEnricher.isTmdbChristmasKeyword("hanukkah"))
    assertTrue(MovieMetadataEnricher.isTmdbChristmasKeyword("kwanzaa"))
    assertTrue(MovieMetadataEnricher.isTmdbChristmasKeyword("santa claus"))
    assertTrue(MovieMetadataEnricher.isTmdbChristmasKeyword("christmas eve"))
    assertFalse(MovieMetadataEnricher.isTmdbChristmasKeyword("new year's eve"))
    assertFalse(MovieMetadataEnricher.isTmdbChristmasKeyword("holiday season"))
    assertFalse(MovieMetadataEnricher.isTmdbChristmasKeyword("christmas island"))
    assertFalse(MovieMetadataEnricher.isTmdbChristmasKeyword("north pole"))
    assertFalse(MovieMetadataEnricher.isTmdbChristmasKeyword("santa monica"))
    assertFalse(MovieMetadataEnricher.isTmdbChristmasKeyword("holiday"))
    assertFalse(MovieMetadataEnricher.isTmdbChristmasKeyword("heist"))
    assertFalse(MovieMetadataEnricher.isTmdbChristmasKeyword("short film"))
    assertFalse(MovieMetadataEnricher.isTmdbChristmasKeyword("snowman"))
    assertFalse(MovieMetadataEnricher.isTmdbChristmasKeyword("abandoned building"))
  }

  @Test
  fun `isWikipediaChristmasCategory matches curated December holiday film categories only`() {
    assertTrue(MovieMetadataEnricher.isWikipediaChristmasCategory("2020s Christmas comedy-drama films"))
    assertTrue(MovieMetadataEnricher.isWikipediaChristmasCategory("Hanukkah films"))
    assertTrue(MovieMetadataEnricher.isWikipediaChristmasCategory("Santa Claus in film"))
    assertFalse(MovieMetadataEnricher.isWikipediaChristmasCategory("Films set around New Year"))
    assertFalse(MovieMetadataEnricher.isWikipediaChristmasCategory("American action films"))
    assertFalse(MovieMetadataEnricher.isWikipediaChristmasCategory("Films set in Santa Monica"))
    assertFalse(MovieMetadataEnricher.isWikipediaChristmasCategory("Heist films"))
  }

  @Test
  fun `normalizeGenreSlug converts TMDB genre display names into app slugs`() {
    assertEquals("science-fiction", MovieMetadataEnricher.normalizeGenreSlug("Science Fiction"))
    assertEquals("science-fiction", MovieMetadataEnricher.normalizeGenreSlug("Sci-Fi"))
    assertEquals("tv-movie", MovieMetadataEnricher.normalizeGenreSlug("TV Movie"))
    assertEquals("action-and-adventure", MovieMetadataEnricher.normalizeGenreSlug("Action & Adventure"))
    assertEquals("drama", MovieMetadataEnricher.normalizeGenreSlug("  Drama  "))
  }
}
