package com.michaldrabik.data_remote.scrob

import android.content.SharedPreferences
import com.michaldrabik.data_remote.scrob.model.LifecycleStage
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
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
}
