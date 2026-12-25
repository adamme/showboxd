package com.michaldrabik.data_remote.plex

import com.michaldrabik.data_remote.scrob.ScrobConfigProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

@Singleton
class PlexApiClient @Inject constructor(
  @Named("okHttpBase") private val httpClient: OkHttpClient,
  private val config: ScrobConfigProvider,
) {

  internal data class PlexCandidate(
    val ratingKey: String,
    val title: String,
    val guids: List<String>,
  )

  companion object {
    internal fun buildTargetGuids(
      tmdbId: Long,
      tvdbId: Long,
      imdbId: String,
    ): Set<String> =
      buildSet {
        if (tmdbId > 0L) add("tmdb://$tmdbId")
        if (tvdbId > 0L) add("tvdb://$tvdbId")
        if (imdbId.startsWith("tt", ignoreCase = true)) add("imdb://${imdbId.lowercase()}")
      }

    internal fun selectMatchingRatingKey(
      candidates: List<PlexCandidate>,
      targetGuids: Set<String>,
      title: String,
    ): String? {
      if (candidates.isEmpty()) return null
      var titleFallbackKey: String? = null
      for (candidate in candidates) {
        val ratingKey = candidate.ratingKey.trim()
        if (ratingKey.isEmpty()) continue
        if (targetGuids.isNotEmpty() && candidate.guids.any { it.trim().lowercase() in targetGuids }) {
          return ratingKey
        }
        if (titleFallbackKey == null && title.isNotEmpty() && candidate.title.trim().equals(title, ignoreCase = true)) {
          titleFallbackKey = ratingKey
        }
      }
      return titleFallbackKey
    }
  }

  suspend fun removeShowFromContinueWatching(
    tmdbId: Long,
    tvdbId: Long,
    imdbId: String,
    title: String,
  ): Boolean = withContext(Dispatchers.IO) {
    if (!config.isPlexConfigured) return@withContext false
    val baseUrl = config.plexServerUrl
    val token = config.plexToken
    val ratingKey = findShowRatingKey(baseUrl, token, tmdbId, tvdbId, imdbId, title)
    if (ratingKey.isNullOrBlank()) {
      Timber.d("Plex: Could not find ratingKey for dropped show '$title' (tmdb=$tmdbId, tvdb=$tvdbId, imdb=$imdbId)")
      return@withContext false
    }
    val url = "$baseUrl/actions/removeFromContinueWatching?ratingKey=${encode(ratingKey)}"
    val putOk = executeAction("PUT", url, token)
    if (putOk) {
      Timber.d("Plex: Removed '$title' (ratingKey=$ratingKey) from Continue Watching")
      return@withContext true
    }
    val postOk = executeAction("POST", url, token)
    if (postOk) {
      Timber.d("Plex: Removed '$title' (ratingKey=$ratingKey) from Continue Watching (POST)")
    }
    postOk
  }

  private fun findShowRatingKey(
    baseUrl: String,
    token: String,
    tmdbId: Long,
    tvdbId: Long,
    imdbId: String,
    title: String,
  ): String? {
    val cleanTitle = title.trim()
    val targetGuids = buildTargetGuids(tmdbId, tvdbId, imdbId)

    if (cleanTitle.isNotEmpty()) {
      val hubJson = fetchJson("$baseUrl/hubs/search?query=${encode(cleanTitle)}&includeGuids=1&limit=15", token)
      val hubs = hubJson?.optJSONObject("MediaContainer")?.optJSONArray("Hub")
      if (hubs != null) {
        for (i in 0 until hubs.length()) {
          val hub = hubs.optJSONObject(i) ?: continue
          if (hub.optString("type").equals("show", ignoreCase = true)) {
            val match = matchShowMetadata(hub.optJSONArray("Metadata"), targetGuids, cleanTitle)
            if (match != null) return match
          }
        }
      }
    }

    val sectionsJson = fetchJson("$baseUrl/library/sections", token)
    val dirs = sectionsJson?.optJSONObject("MediaContainer")?.optJSONArray("Directory") ?: return null
    for (i in 0 until dirs.length()) {
      val dir = dirs.optJSONObject(i) ?: continue
      if (!dir.optString("type").equals("show", ignoreCase = true)) continue
      val key = dir.optString("key").trim()
      if (key.isEmpty()) continue

      val queryUrl = if (cleanTitle.isNotEmpty()) {
        "$baseUrl/library/sections/$key/all?type=2&includeGuids=1&title=${encode(cleanTitle)}"
      } else {
        "$baseUrl/library/sections/$key/all?type=2&includeGuids=1"
      }
      val itemsJson = fetchJson(queryUrl, token)
      val match = matchShowMetadata(
        itemsJson?.optJSONObject("MediaContainer")?.optJSONArray("Metadata"),
        targetGuids,
        cleanTitle,
      )
      if (match != null) return match
    }
    return null
  }

  private fun matchShowMetadata(
    metadataArr: JSONArray?,
    targetGuids: Set<String>,
    title: String,
  ): String? {
    if (metadataArr == null || metadataArr.length() == 0) return null
    val candidates = (0 until metadataArr.length()).mapNotNull { i ->
      val item = metadataArr.optJSONObject(i) ?: return@mapNotNull null
      val guidsArr = item.optJSONArray("Guid")
      val guids = if (guidsArr != null) {
        (0 until guidsArr.length()).mapNotNull { g ->
          guidsArr.optJSONObject(g)?.optString("id")
        }
      } else {
        emptyList()
      }
      PlexCandidate(
        ratingKey = item.optString("ratingKey"),
        title = item.optString("title"),
        guids = guids,
      )
    }
    return selectMatchingRatingKey(candidates, targetGuids, title)
  }

  private fun fetchJson(
    url: String,
    token: String,
  ): JSONObject? =
    runCatching {
      val req = Request.Builder()
        .url(url)
        .header("Accept", "application/json")
        .header("X-Plex-Token", token)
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

  private fun executeAction(
    method: String,
    url: String,
    token: String,
  ): Boolean =
    runCatching {
      val req = Request.Builder()
        .url(url)
        .header("Accept", "application/json")
        .header("X-Plex-Token", token)
        .header("User-Agent", "Showboxd/1.0")
        .method(method, "".toRequestBody(null))
        .build()
      httpClient.newCall(req).execute().use { resp -> resp.isSuccessful }
    }.getOrDefault(false)

  private fun encode(raw: String): String = URLEncoder.encode(raw, "UTF-8")
}
