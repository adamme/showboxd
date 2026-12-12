package com.michaldrabik.data_remote.tvmaze

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import timber.log.Timber
import java.net.URLEncoder
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

/**
 * Resolves exact episode broadcast air timestamps (UTC ISO-8601 `airstamp`) from the free public TVMaze API.
 * Used to supplement date-only TMDB/Scrob episode air dates so new-episode notifications fire at exact air time.
 */
@Singleton
class TvMazeAirTimeClient @Inject constructor(
  @Named("okHttpBase") private val httpClient: OkHttpClient,
) {

  companion object {
    private const val BASE_URL = "https://api.tvmaze.com"
    private const val CACHE_TTL_MS = 6L * 3600L * 1000L // Re-check every 6 hours for schedule changes
    private const val NEGATIVE_CACHE_TTL_MS = 12L * 3600L * 1000L
  }

  private data class CachedShowId(
    val tvmazeId: Int?,
    val fetchedAtMs: Long,
  )

  private data class CachedAirTime(
    val airDate: ZonedDateTime?,
    val fetchedAtMs: Long,
  )

  private val showIdCache = ConcurrentHashMap<String, CachedShowId>()
  private val episodeAirTimeCache = ConcurrentHashMap<String, CachedAirTime>()

  suspend fun resolveEpisodeAirTime(
    tvdbId: Long,
    imdbId: String,
    title: String,
    seasonNumber: Int,
    episodeNumber: Int,
  ): ZonedDateTime? = withContext(Dispatchers.IO) {
    if (seasonNumber <= 0 || episodeNumber <= 0) return@withContext null

    val showKey = when {
      imdbId.startsWith("tt") -> "imdb:$imdbId"
      tvdbId > 0L -> "tvdb:$tvdbId"
      title.isNotBlank() -> "title:${title.trim().lowercase()}"
      else -> return@withContext null
    }
    val epKey = "$showKey:s${seasonNumber}e$episodeNumber"
    val now = System.currentTimeMillis()

    episodeAirTimeCache[epKey]?.let { cached ->
      val ttl = if (cached.airDate != null) CACHE_TTL_MS else NEGATIVE_CACHE_TTL_MS
      if (now - cached.fetchedAtMs < ttl) {
        return@withContext cached.airDate
      }
    }

    val tvmazeId = resolveShowId(showKey, tvdbId, imdbId, title, now) ?: run {
      episodeAirTimeCache[epKey] = CachedAirTime(null, now)
      return@withContext null
    }

    val airTime = fetchEpisodeAirStamp(tvmazeId, seasonNumber, episodeNumber)
    episodeAirTimeCache[epKey] = CachedAirTime(airTime, now)
    airTime
  }

  private fun resolveShowId(
    showKey: String,
    tvdbId: Long,
    imdbId: String,
    title: String,
    now: Long,
  ): Int? {
    showIdCache[showKey]?.let { cached ->
      val ttl = if (cached.tvmazeId != null) CACHE_TTL_MS * 4 else NEGATIVE_CACHE_TTL_MS
      if (now - cached.fetchedAtMs < ttl) {
        return cached.tvmazeId
      }
    }

    val foundId = run {
      if (imdbId.startsWith("tt")) {
        fetchJson("$BASE_URL/lookup/shows?imdb=${encode(imdbId)}")?.optInt("id", 0)?.takeIf { it > 0 }?.let { return@run it }
      }
      if (tvdbId > 0L) {
        fetchJson("$BASE_URL/lookup/shows?thetvdb=$tvdbId")?.optInt("id", 0)?.takeIf { it > 0 }?.let { return@run it }
      }
      if (title.isNotBlank()) {
        fetchJson("$BASE_URL/singlesearch/shows?q=${encode(title.trim())}")?.optInt("id", 0)?.takeIf { it > 0 }?.let { return@run it }
      }
      null
    }

    showIdCache[showKey] = CachedShowId(foundId, now)
    return foundId
  }

  private fun fetchEpisodeAirStamp(
    tvmazeShowId: Int,
    seasonNumber: Int,
    episodeNumber: Int,
  ): ZonedDateTime? {
    val obj = fetchJson("$BASE_URL/shows/$tvmazeShowId/episodebynumber?season=$seasonNumber&number=$episodeNumber")
      ?: return null
    val airstamp = obj.optString("airstamp", "").trim()
    if (airstamp.isEmpty() || airstamp == "null") return null
    return runCatching {
      ZonedDateTime.parse(airstamp).withZoneSameInstant(ZoneOffset.UTC)
    }.onFailure {
      Timber.w(it, "Failed to parse TVMaze airstamp: $airstamp")
    }.getOrNull()
  }

  private fun fetchJson(url: String): JSONObject? =
    runCatching {
      val req = Request.Builder()
        .url(url)
        .header("Accept", "application/json")
        .header("User-Agent", "Showboxd/1.0")
        .get()
        .build()
      httpClient.newCall(req).execute().use { resp ->
        if (!resp.isSuccessful) return@use null
        val body = resp.body?.string()?.trim().orEmpty()
        if (body.isEmpty() || !body.startsWith("{")) return@use null
        JSONObject(body)
      }
    }.getOrNull()

  private fun encode(raw: String): String = URLEncoder.encode(raw, "UTF-8")
}
