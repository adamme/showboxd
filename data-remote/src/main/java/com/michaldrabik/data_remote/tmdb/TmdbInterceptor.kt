package com.michaldrabik.data_remote.tmdb

import com.michaldrabik.data_remote.scrob.ScrobConfigProvider
import okhttp3.Interceptor
import okhttp3.Response

class TmdbInterceptor(
  private val scrobConfig: ScrobConfigProvider,
) : Interceptor {
  override fun intercept(chain: Interceptor.Chain): Response {
    val request = chain
      .request()
      .newBuilder()
      .header("Content-Type", "application/json")
      .header("Authorization", "Bearer ${scrobConfig.tmdbApiKey}")
      .build()

    return chain.proceed(request)
  }
}
