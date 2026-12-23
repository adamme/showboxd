package com.michaldrabik.showly2.utilities.deeplink.resolvers

import com.google.common.truth.Truth.assertThat
import com.michaldrabik.showly2.utilities.deeplink.DeepLinkSource
import com.michaldrabik.ui_model.IdTmdb
import org.junit.Test

class TmdbSourceResolverTest {

  private val resolver = TmdbSourceResolver()

  @Test
  fun `resolve parses single-digit and slugged TMDB IDs`() {
    assertThat(resolver.resolve(listOf("movie", "5")))
      .isEqualTo(DeepLinkSource.TmdbSource(IdTmdb(5L), "movie"))
    assertThat(resolver.resolve(listOf("movie", "5-four-rooms")))
      .isEqualTo(DeepLinkSource.TmdbSource(IdTmdb(5L), "movie"))
    assertThat(resolver.resolve(listOf("tv", "1396-breaking-bad")))
      .isEqualTo(DeepLinkSource.TmdbSource(IdTmdb(1396L), "tv"))
  }

  @Test
  fun `resolve returns null for unsupported paths or non-numeric IDs`() {
    assertThat(resolver.resolve(listOf("person", "123"))).isNull()
    assertThat(resolver.resolve(listOf("movie", "not-a-number"))).isNull()
    assertThat(resolver.resolve(listOf("movie"))).isNull()
  }
}
