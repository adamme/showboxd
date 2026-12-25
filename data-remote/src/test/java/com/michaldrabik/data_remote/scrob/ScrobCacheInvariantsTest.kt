package com.michaldrabik.data_remote.scrob

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrobCacheInvariantsTest {

  @Test
  fun `metadata cache capacity exceeds combined watched and watchlist library size`() {
    assertTrue(ScrobConfigProvider.METADATA_CACHE_MAX_ENTRIES >= 5000)
    assertTrue(ScrobConfigProvider.METADATA_CACHE_TRIM_TARGET >= 4000)
    assertTrue(
      ScrobConfigProvider.METADATA_CACHE_TRIM_TARGET < ScrobConfigProvider.METADATA_CACHE_MAX_ENTRIES,
    )
  }

  @Test
  fun `trimLruEntries preserves all watchlist entries when 1500 watched and 600 watchlist coexist`() {
    val entries = linkedMapOf<String, Long>()
    for (i in 0 until 600) {
      entries["wl:$i"] = 1_000L + i
    }
    for (i in 0 until 1500) {
      entries["watched:$i"] = 10_000L + i
    }

    val result = ScrobConfigProvider.trimLruEntries(entries) { it }

    assertEquals(2100, result.size)
    for (i in 0 until 600) {
      assertTrue("Expected wl:$i to be retained", result.containsKey("wl:$i"))
    }
  }

  @Test
  fun `trimLruEntries evicts only oldest entries when exceeding max capacity`() {
    val entries = linkedMapOf<String, Long>()
    for (i in 1..6050) {
      entries["k:$i"] = i.toLong()
    }

    val result = ScrobConfigProvider.trimLruEntries(entries) { it }

    assertEquals(ScrobConfigProvider.METADATA_CACHE_TRIM_TARGET, result.size)
    assertFalse(result.containsKey("k:1"))
    assertFalse(result.containsKey("k:1050"))
    assertTrue(result.containsKey("k:1051"))
    assertTrue(result.containsKey("k:6050"))
  }

  @Test
  fun `isEmptyMetadataStubFields detects blank stubs and spares entries with any real field`() {
    assertTrue(
      ScrobConfigProvider.isEmptyMetadataStubFields(
        plot = "",
        posterUrl = "   ",
        rtAudienceScore = "",
        imdbScore = "",
        metascore = "",
        vodDate = "",
      ),
    )
    assertFalse(ScrobConfigProvider.isEmptyMetadataStubFields("A plot", "", "", "", "", ""))
    assertFalse(ScrobConfigProvider.isEmptyMetadataStubFields("", "https://img", "", "", "", ""))
    assertFalse(ScrobConfigProvider.isEmptyMetadataStubFields("", "", "85%", "", "", ""))
    assertFalse(ScrobConfigProvider.isEmptyMetadataStubFields("", "", "", "7.8", "", ""))
    assertFalse(ScrobConfigProvider.isEmptyMetadataStubFields("", "", "", "", "72", ""))
    assertFalse(ScrobConfigProvider.isEmptyMetadataStubFields("", "", "", "", "", "Dec 1, 2026"))
  }

  @Test
  fun `normalizeOrigin enforces scheme and strips trailing slash and proxy suffix`() {
    assertEquals(
      "https://scrob.example.com",
      ScrobConfigProvider.normalizeOrigin("scrob.example.com/api/proxy/"),
    )
    assertEquals(
      "http://10.0.0.5:8080",
      ScrobConfigProvider.normalizeOrigin("http://10.0.0.5:8080///"),
    )
    assertEquals("", ScrobConfigProvider.normalizeOrigin("   "))
  }
}
