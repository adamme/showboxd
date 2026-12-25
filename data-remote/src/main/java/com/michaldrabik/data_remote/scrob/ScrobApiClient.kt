package com.michaldrabik.data_remote.scrob

import com.michaldrabik.data_remote.scrob.model.MoviePriority
import com.michaldrabik.data_remote.scrob.model.ScrobAuthResult
import com.michaldrabik.data_remote.scrob.model.ScrobEpisodeItem
import com.michaldrabik.data_remote.scrob.model.ScrobHistoryEvent
import com.michaldrabik.data_remote.scrob.model.ScrobList
import com.michaldrabik.data_remote.scrob.model.ScrobListEntry
import com.michaldrabik.data_remote.scrob.model.ScrobMediaItem
import com.michaldrabik.data_remote.scrob.model.ScrobNextUpItem
import com.michaldrabik.data_remote.scrob.model.ScrobSeasonState
import com.michaldrabik.data_remote.scrob.model.ScrobShowDetail
import com.michaldrabik.data_remote.scrob.model.ScrobUser
import com.michaldrabik.data_remote.scrob.model.SearchCandidate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton
import kotlin.math.round

class ScrobApiException(
  val statusCode: Int,
  override val message: String,
) : Exception("HTTP $statusCode: $message")

@Singleton
class ScrobApiClient @Inject constructor(
  @Named("okHttpBase") private val httpClient: OkHttpClient,
  private val config: ScrobConfigProvider,
) {

  companion object {
    const val PROXY_GATE_KEY = "scrob-native-client"
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    const val LIST_FAVORITES_NAME = "Favorites ❤️"
    const val LIST_FAVORITES_FALLBACK = "Favorites"
    const val LIST_HIGH_NAME = "High Priority"
    const val LIST_MEDIUM_NAME = "Medium Priority"
    const val LIST_LOW_NAME = "Low Priority"
    const val LIST_PINNED_NAME = "Pinned 📌"
    const val LIST_PINNED_FALLBACK = "Pinned"

    private const val MARKER_FAVORITES = "showboxd:favorites"
    private const val MARKER_HIGH = "showboxd:priority:high"
    private const val MARKER_MEDIUM = "showboxd:priority:medium"
    private const val MARKER_LOW = "showboxd:priority:low"
    private const val MARKER_PINNED = "showboxd:pinned"

    fun starsToScrob10Scale(stars: Float): Double {
      val clamped = stars.coerceIn(0.5f, 5.0f)
      return round(clamped * 2.0 * 10.0) / 10.0
    }

    fun scrob10ToStarsScale(rating10: Float): Float {
      val halfSteps = round(rating10.coerceIn(0f, 10f)).toInt()
      return (halfSteps / 2f).coerceIn(0f, 5f)
    }
  }

  private val noRedirectClient by lazy {
    httpClient.newBuilder().followRedirects(false).build()
  }

  private fun buildHeaders(
    builder: Request.Builder,
    tokenOverride: String? = config.scrobToken,
    apiKeyOverride: String? = config.scrobApiKey,
    cfIdOverride: String = config.cfAccessClientId,
    cfSecretOverride: String = config.cfAccessClientSecret,
  ): Request.Builder {
    builder.header("Accept", "application/json")
    if (!tokenOverride.isNullOrBlank()) {
      builder.header("Authorization", "Bearer $tokenOverride")
    }
    val xApiKey = if (!apiKeyOverride.isNullOrBlank()) apiKeyOverride else PROXY_GATE_KEY
    builder.header("X-Api-Key", xApiKey)
    if (cfIdOverride.isNotBlank() && cfSecretOverride.isNotBlank()) {
      builder.header("CF-Access-Client-Id", cfIdOverride)
      builder.header("CF-Access-Client-Secret", cfSecretOverride)
    }
    return builder
  }

  private suspend fun executeRaw(
    method: String,
    fullUrl: String,
    body: RequestBody? = null,
    tokenOverride: String? = config.scrobToken,
    apiKeyOverride: String? = config.scrobApiKey,
    cfIdOverride: String = config.cfAccessClientId,
    cfSecretOverride: String = config.cfAccessClientSecret,
  ): String =
    withContext(Dispatchers.IO) {
      val reqBuilder = Request.Builder().url(fullUrl)
      buildHeaders(reqBuilder, tokenOverride, apiKeyOverride, cfIdOverride, cfSecretOverride)
      when (method) {
        "GET" -> reqBuilder.get()
        "POST" -> reqBuilder.post(body ?: "".toRequestBody(JSON_MEDIA))
        "PATCH" -> reqBuilder.patch(body ?: "".toRequestBody(JSON_MEDIA))
        "PUT" -> reqBuilder.put(body ?: "".toRequestBody(JSON_MEDIA))
        "DELETE" -> if (body != null) reqBuilder.delete(body) else reqBuilder.delete()
      }
      noRedirectClient.newCall(reqBuilder.build()).execute().use { resp ->
        val raw = resp.body?.string().orEmpty()
        if (resp.code in 300..399) {
          val loc = resp.header("Location").orEmpty()
          if (loc.contains("cloudflareaccess", ignoreCase = true)) {
            throw ScrobApiException(resp.code, "Blocked by Cloudflare Access. Add CF Access Client ID & Secret.")
          }
          throw ScrobApiException(resp.code, "Unexpected redirect ($loc). Check server URL or credentials.")
        }
        if (!resp.isSuccessful) {
          var detail = raw
          try {
            val obj = JSONObject(raw)
            if (obj.has("detail")) detail = obj.optString("detail", raw)
          } catch (_: Throwable) {
          }
          throw ScrobApiException(resp.code, detail.ifBlank { resp.message })
        }
        raw
      }
    }

  private fun proxyUrl(path: String, query: Map<String, String> = emptyMap()): String {
    val base = config.scrobProxyBaseUrl
    if (base.isBlank()) throw ScrobApiException(0, "No Scrob server configured")
    return buildProxyUrl(base, path, query)
  }

  private fun buildProxyUrl(base: String, path: String, query: Map<String, String> = emptyMap()): String {
    val clean = if (path.startsWith("/")) path else "/$path"
    val parsed = "$base$clean".toHttpUrlOrNull()
      ?: throw ScrobApiException(0, "Invalid Scrob server URL")
    val b = parsed.newBuilder()
    query.forEach { (k, v) -> b.addQueryParameter(k, v) }
    return b.build().toString()
  }

  private suspend fun getJson(path: String, query: Map<String, String> = emptyMap()): Any {
    val raw = executeRaw("GET", proxyUrl(path, query))
    return parseJsonAny(raw)
  }

  private suspend fun postJson(path: String, body: JSONObject? = null, query: Map<String, String> = emptyMap()): Any {
    val rb = (body?.toString() ?: "{}").toRequestBody(JSON_MEDIA)
    val raw = executeRaw("POST", proxyUrl(path, query), rb)
    return parseJsonAny(raw)
  }

  private suspend fun patchJson(path: String, body: JSONObject): Any {
    val raw = executeRaw("PATCH", proxyUrl(path), body.toString().toRequestBody(JSON_MEDIA))
    return parseJsonAny(raw)
  }

  private suspend fun deleteJson(path: String, query: Map<String, String> = emptyMap()): Any {
    val raw = executeRaw("DELETE", proxyUrl(path, query))
    return parseJsonAny(raw)
  }

  private fun parseJsonAny(raw: String): Any {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return JSONObject()
    return if (trimmed.startsWith("[")) JSONArray(trimmed) else JSONObject(trimmed)
  }

  // --- Auth & Server Verification ---

  suspend fun verifyServer(
    serverUrl: String,
    cfId: String = "",
    cfSecret: String = "",
  ): String {
    val origin = ScrobConfigProvider.normalizeOrigin(serverUrl)
    if (origin.isEmpty()) throw ScrobApiException(0, "Enter your Scrob server URL")
    val url = buildProxyUrl("$origin/api/proxy", "/auth/has-users")
    val raw = executeRaw(
      method = "GET",
      fullUrl = url,
      tokenOverride = null,
      apiKeyOverride = null,
      cfIdOverride = cfId.trim(),
      cfSecretOverride = cfSecret.trim(),
    )
    val obj = JSONObject(raw)
    if (!obj.has("has_users")) {
      throw ScrobApiException(0, "That URL is not a Scrob server")
    }
    return origin
  }

  suspend fun login(
    serverUrl: String,
    username: String,
    password: String,
    cfId: String = "",
    cfSecret: String = "",
  ): ScrobAuthResult {
    val origin = verifyServer(serverUrl, cfId, cfSecret)
    val form = FormBody.Builder()
      .add("username", username.trim())
      .add("password", password)
      .add("remember", "true")
      .build()
    val raw = executeRaw(
      method = "POST",
      fullUrl = buildProxyUrl("$origin/api/proxy", "/auth/login"),
      body = form,
      tokenOverride = null,
      apiKeyOverride = null,
      cfIdOverride = cfId.trim(),
      cfSecretOverride = cfSecret.trim(),
    )
    val obj = JSONObject(raw)
    if (obj.optBoolean("requires_2fa", false)) {
      config.scrobServerUrl = origin
      config.cfAccessClientId = cfId
      config.cfAccessClientSecret = cfSecret
      return ScrobAuthResult(
        requires2fa = true,
        tempToken = obj.optString("temp_token"),
      )
    }
    val token = obj.optString("access_token")
    if (token.isBlank()) throw ScrobApiException(0, "Login did not return an access token")

    config.scrobServerUrl = origin
    config.cfAccessClientId = cfId
    config.cfAccessClientSecret = cfSecret
    config.scrobToken = token
    config.scrobApiKey = null
    config.scrobUsername = username.trim()
    runCatching { fetchMe() }.getOrNull()?.let { me ->
      config.scrobUsername = me.username
      config.scrobDisplayName = me.displayName
      config.scrobUserId = me.id
    }
    return ScrobAuthResult(accessToken = token)
  }

  suspend fun verify2fa(tempToken: String, code: String): ScrobAuthResult {
    val body = JSONObject()
      .put("temp_token", tempToken)
      .put("code", code.trim())
    val obj = postJson("/auth/2fa/verify-login", body) as JSONObject
    val token = obj.optString("access_token")
    if (token.isBlank()) throw ScrobApiException(0, "2FA verification did not return a token")
    config.scrobToken = token
    config.scrobApiKey = null
    runCatching { fetchMe() }.getOrNull()?.let { me ->
      config.scrobUsername = me.username
      config.scrobDisplayName = me.displayName
      config.scrobUserId = me.id
    }
    return ScrobAuthResult(accessToken = token)
  }

  suspend fun loginWithApiKey(
    serverUrl: String,
    apiKey: String,
    cfId: String = "",
    cfSecret: String = "",
  ) {
    val origin = verifyServer(serverUrl, cfId, cfSecret)
    val key = apiKey.trim()
    if (key.isEmpty()) throw ScrobApiException(0, "Enter your Scrob API key")
    executeRaw(
      method = "GET",
      fullUrl = buildProxyUrl("$origin/api/proxy", "/lists"),
      tokenOverride = null,
      apiKeyOverride = key,
      cfIdOverride = cfId.trim(),
      cfSecretOverride = cfSecret.trim(),
    )
    config.scrobServerUrl = origin
    config.cfAccessClientId = cfId
    config.cfAccessClientSecret = cfSecret
    config.scrobToken = null
    config.scrobApiKey = key
    config.scrobDisplayName = "API Key"
  }

  suspend fun fetchMe(): ScrobUser {
    val obj = getJson("/profile/me") as JSONObject
    return ScrobUser(
      id = obj.optInt("id", 0),
      username = obj.optString("username", ""),
      displayName = obj.optString("display_name", obj.optString("username", "")),
      email = obj.optString("email", ""),
      isAdmin = obj.optBoolean("is_admin", false),
    )
  }

  // --- Media Search & Details ---

  suspend fun searchMedia(query: String, type: String = "all"): List<SearchCandidate> {
    if (!config.isScrobConfigured || query.trim().length < 2) return emptyList()
    val params = mutableMapOf("q" to query.trim(), "page" to "1")
    if (type == "movie" || type == "series") params["type"] = type
    val obj = getJson("/media/search", params) as? JSONObject ?: return emptyList()
    val results = obj.optJSONArray("results") ?: return emptyList()
    return buildList {
      for (i in 0 until results.length()) {
        val item = results.optJSONObject(i) ?: continue
        val mediaType = item.optString("type", "movie").let { if (it == "show") "series" else it }
        if (mediaType != "movie" && mediaType != "series") continue
        val rel = item.optString("release_date", item.optString("first_air_date", ""))
        add(
          SearchCandidate(
            title = item.optString("title", item.optString("name", "")),
            year = rel.take(4),
            releaseDate = rel.take(10),
            tmdbId = item.optLong("tmdb_id", item.optLong("id", 0L)),
            imdbId = item.optString("imdb_id", ""),
            mediaType = mediaType,
            source = "Scrob",
            description = item.optString("overview", ""),
            posterUrl = normalizePosterUrl(item.optString("poster_path", "")),
          ),
        )
      }
    }
  }

  suspend fun fetchMovieDetail(tmdbId: Long): ScrobMediaItem? {
    if (!config.isScrobConfigured || tmdbId <= 0) return null
    val obj = getJson("/media/movie/$tmdbId") as? JSONObject ?: return null
    return parseMediaItem(obj, defaultType = "movie")
  }

  suspend fun fetchMoviePeople(tmdbId: Long): Map<com.michaldrabik.data_remote.tmdb.model.TmdbPerson.Type, List<com.michaldrabik.data_remote.tmdb.model.TmdbPerson>> {
    if (!config.isScrobConfigured || tmdbId <= 0) return emptyMap()
    val obj = getJson("/media/movie/$tmdbId") as? JSONObject ?: return emptyMap()
    return parsePeopleFromDetail(obj, isSeries = false)
  }

  suspend fun fetchShowPeople(tmdbId: Long): Map<com.michaldrabik.data_remote.tmdb.model.TmdbPerson.Type, List<com.michaldrabik.data_remote.tmdb.model.TmdbPerson>> {
    if (!config.isScrobConfigured || tmdbId <= 0) return emptyMap()
    val obj = getJson("/shows/$tmdbId") as? JSONObject ?: return emptyMap()
    return parsePeopleFromDetail(obj, isSeries = true)
  }

  private fun parsePeopleFromDetail(
    obj: JSONObject,
    isSeries: Boolean,
  ): Map<com.michaldrabik.data_remote.tmdb.model.TmdbPerson.Type, List<com.michaldrabik.data_remote.tmdb.model.TmdbPerson>> {
    fun toTmdbProfilePath(raw: String): String? {
      val clean = raw.trim()
      if (clean.isEmpty() || clean.equals("null", ignoreCase = true)) return null
      val tmdbMarker = Regex("^https?://image\\.tmdb\\.org/t/p/[^/]+(/.+)$")
      val match = tmdbMarker.find(clean)
      return match?.groupValues?.getOrNull(1) ?: clean
    }

    fun departmentForJob(job: String): String =
      when (job) {
        "Director" -> "Directing"
        "Writer", "Story", "Screenplay" -> "Writing"
        "Music", "Original Music Composer" -> "Sound"
        else -> ""
      }

    val castArr = obj.optJSONArray("cast") ?: JSONArray()
    val cast = buildList {
      for (i in 0 until castArr.length()) {
        val c = castArr.optJSONObject(i) ?: continue
        val personId = c.optLong("tmdb_id", c.optLong("id", 0L))
        val name = c.optCleanString("name")
        if (personId <= 0L || name.isBlank()) continue
        val character = c.optCleanString("character")
        val profile = toTmdbProfilePath(c.optCleanString("profile_path"))
        add(
          com.michaldrabik.data_remote.tmdb.model.TmdbPerson(
            id = personId,
            name = name,
            place_of_birth = null,
            homepage = null,
            character = character.takeIf { it.isNotBlank() },
            department = "Acting",
            roles = if (isSeries && character.isNotBlank()) {
              listOf(com.michaldrabik.data_remote.tmdb.model.TmdbPerson.Role(character))
            } else {
              null
            },
            jobs = null,
            job = null,
            deathday = null,
            birthday = null,
            biography = null,
            imdb_id = null,
            known_for_department = "Acting",
            profile_path = profile,
            total_episode_count = null,
          ),
        )
      }
    }

    val crewArr = obj.optJSONArray("crew") ?: JSONArray()
    val crew = mutableListOf<com.michaldrabik.data_remote.tmdb.model.TmdbPerson>()
    val seenCrew = HashSet<Pair<Long, String>>()
    for (i in 0 until crewArr.length()) {
      val c = crewArr.optJSONObject(i) ?: continue
      val personId = c.optLong("tmdb_id", c.optLong("id", 0L))
      val name = c.optCleanString("name")
      val job = c.optCleanString("job")
      val dept = c.optCleanString("department").ifBlank { departmentForJob(job) }
      if (personId <= 0L || name.isBlank() || job.isBlank() || dept.isBlank()) continue
      if (!seenCrew.add(personId to job)) continue
      val profile = toTmdbProfilePath(c.optCleanString("profile_path"))
      crew.add(
        com.michaldrabik.data_remote.tmdb.model.TmdbPerson(
          id = personId,
          name = name,
          place_of_birth = null,
          homepage = null,
          character = null,
          department = dept,
          roles = null,
          jobs = if (isSeries) listOf(com.michaldrabik.data_remote.tmdb.model.TmdbPerson.Job(job)) else null,
          job = job,
          deathday = null,
          birthday = null,
          biography = null,
          imdb_id = null,
          known_for_department = dept,
          profile_path = profile,
          total_episode_count = null,
        ),
      )
    }

    val directorsArr = obj.optJSONArray("directors")
    if (directorsArr != null) {
      for (i in 0 until directorsArr.length()) {
        val d = directorsArr.optJSONObject(i) ?: continue
        val personId = d.optLong("tmdb_id", d.optLong("id", 0L))
        val name = d.optCleanString("name")
        if (personId <= 0L || name.isBlank()) continue
        if (!seenCrew.add(personId to "Director")) continue
        val profile = toTmdbProfilePath(d.optCleanString("profile_path"))
        crew.add(
          com.michaldrabik.data_remote.tmdb.model.TmdbPerson(
            id = personId,
            name = name,
            place_of_birth = null,
            homepage = null,
            character = null,
            department = "Directing",
            roles = null,
            jobs = if (isSeries) listOf(com.michaldrabik.data_remote.tmdb.model.TmdbPerson.Job("Director")) else null,
            job = "Director",
            deathday = null,
            birthday = null,
            biography = null,
            imdb_id = null,
            known_for_department = "Directing",
            profile_path = profile,
            total_episode_count = null,
          ),
        )
      }
    }

    return mapOf(
      com.michaldrabik.data_remote.tmdb.model.TmdbPerson.Type.CAST to cast,
      com.michaldrabik.data_remote.tmdb.model.TmdbPerson.Type.CREW to crew,
    )
  }

  suspend fun fetchShowDetail(tmdbId: Long): ScrobShowDetail? {
    if (!config.isScrobConfigured || tmdbId <= 0) return null
    val obj = getJson("/shows/$tmdbId") as? JSONObject ?: return null
    val parsedMedia = parseMediaItem(obj, defaultType = "series")
    val avgEpisodeRuntime = if (parsedMedia.runtime > 0) {
      parsedMedia.runtime
    } else {
      computeAverageEpisodeRuntime(obj)
    }
    val media = if (avgEpisodeRuntime > 0 && parsedMedia.runtime <= 0) {
      parsedMedia.copy(runtime = avgEpisodeRuntime)
    } else {
      parsedMedia
    }
    val seasonsMeta = obj.optJSONArray("seasons_meta") ?: JSONArray()
    val statesObj = obj.optJSONObject("season_states") ?: JSONObject()
    val seasons = buildList {
      for (i in 0 until seasonsMeta.length()) {
        val s = seasonsMeta.optJSONObject(i) ?: continue
        val num = s.optInt("season_number", 0)
        val state = statesObj.optJSONObject(num.toString())
        val epCount = s.optInt("episode_count", 0)
        val isWatchedState = state?.optBoolean("watched", false) ?: false
        val watchPct = state?.optDouble("watch_pct", 0.0)?.toFloat() ?: 0f
        val explicitEpWatched = state?.takeIf { it.has("episodes_watched") && !it.isNull("episodes_watched") }
          ?.optInt("episodes_watched", -1) ?: -1
        val resolvedEpWatched = when {
          explicitEpWatched >= 0 -> explicitEpWatched
          isWatchedState && epCount > 0 -> epCount
          epCount > 0 && watchPct > 0f -> kotlin.math.round(epCount * (watchPct / 100f)).toInt()
          else -> 0
        }
        val userRating10 = when {
          state != null && state.has("season_user_rating") && !state.isNull("season_user_rating") ->
            state.optDouble("season_user_rating").takeIf { !it.isNaN() }?.toFloat()
          state != null && state.has("user_rating") && !state.isNull("user_rating") ->
            state.optDouble("user_rating").takeIf { !it.isNaN() }?.toFloat()
          else -> null
        }
        add(
          ScrobSeasonState(
            seasonNumber = num,
            name = s.optCleanString("name").ifBlank { if (num == 0) "Specials" else "Season $num" },
            episodeCount = epCount,
            episodesWatched = resolvedEpWatched,
            airDate = s.optCleanString("air_date"),
            posterPath = normalizePosterUrl(s.optCleanString("poster_path")),
            overview = s.optCleanString("overview"),
            watched = isWatchedState,
            watchPct = watchPct,
            userRating10 = userRating10,
          ),
        )
      }
    }
    val networks = obj.optJSONArray("networks")?.let { arr ->
      (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optCleanString("name")?.takeIf { n -> n.isNotBlank() } }.firstOrNull()
    }.orEmpty()
    return ScrobShowDetail(
      media = media,
      seasons = seasons,
      status = obj.optCleanString("status"),
      network = networks,
    )
  }

  private fun computeAverageEpisodeRuntime(obj: JSONObject): Int {
    val regularRuntimes = mutableListOf<Int>()
    val allRuntimes = mutableListOf<Int>()

    fun collectFromEpisodes(episodesArr: JSONArray?, seasonNum: Int) {
      if (episodesArr == null) return
      for (i in 0 until episodesArr.length()) {
        val ep = episodesArr.optJSONObject(i) ?: continue
        val rt = ep.optInt("runtime", 0)
        if (rt > 0) {
          allRuntimes.add(rt)
          val epSeason = ep.optInt("season_number", seasonNum)
          if (epSeason > 0) {
            regularRuntimes.add(rt)
          }
        }
      }
    }

    when (val seasonsNode = obj.opt("seasons")) {
      is JSONObject -> {
        val keys = seasonsNode.keys()
        while (keys.hasNext()) {
          val k = keys.next()
          val seasonNum = k.toIntOrNull() ?: 1
          when (val entry = seasonsNode.opt(k)) {
            is JSONArray -> collectFromEpisodes(entry, seasonNum)
            is JSONObject -> collectFromEpisodes(entry.optJSONArray("episodes"), entry.optInt("season_number", seasonNum))
          }
        }
      }
      is JSONArray -> {
        for (i in 0 until seasonsNode.length()) {
          val se = seasonsNode.optJSONObject(i) ?: continue
          val seasonNum = se.optInt("season_number", 1)
          collectFromEpisodes(se.optJSONArray("episodes"), seasonNum)
        }
      }
    }

    val chosen = regularRuntimes.ifEmpty { allRuntimes }
    if (chosen.isEmpty()) return 0
    return kotlin.math.round(chosen.average()).toInt()
  }

  suspend fun fetchSeasonEpisodes(showTmdbId: Long, seasonNumber: Int): List<ScrobEpisodeItem> {
    if (!config.isScrobConfigured || showTmdbId <= 0L) return emptyList()
    val obj = getJson("/shows/$showTmdbId/season/$seasonNumber") as? JSONObject ?: return emptyList()
    val episodesArr = obj.optJSONArray("episodes") ?: return emptyList()
    return buildList {
      for (i in 0 until episodesArr.length()) {
        val ep = episodesArr.optJSONObject(i) ?: continue
        val epNum = ep.optInt("episode_number", 0)
        if (epNum <= 0) continue
        val epTitle = ep.optCleanString("title")
          .ifBlank { ep.optCleanString("name") }
          .ifBlank { "Episode $epNum" }
        val epAir = ep.optCleanString("air_date")
          .ifBlank { ep.optCleanString("first_aired") }
          .take(10)
        val epStill = ep.optCleanString("still_path")
          .ifBlank { ep.optCleanString("poster_path") }
        val epWatchedAt = ep.optCleanString("watched_at")
          .ifBlank { ep.optCleanString("last_watched_at") }
        add(
          ScrobEpisodeItem(
            id = ep.optLong("id", 0L),
            tmdbId = ep.optLong("tmdb_id", 0L),
            seasonNumber = ep.optInt("season_number", seasonNumber),
            episodeNumber = epNum,
            title = epTitle,
            overview = ep.optCleanString("overview"),
            airDate = epAir,
            runtime = ep.optInt("runtime", 0),
            tmdbRating = ep.optDouble("tmdb_rating", 0.0).toFloat(),
            userRating10 = ep.takeIf { it.has("user_rating") && !it.isNull("user_rating") }
              ?.optDouble("user_rating")?.toFloat(),
            watched = ep.optBoolean("watched", false),
            watchedAt = epWatchedAt,
            stillPath = normalizePosterUrl(epStill),
          ),
        )
      }
    }
  }

  // --- History, Library & Progress ---

  suspend fun fetchWatchedMovies(maxPages: Int = 5): List<ScrobMediaItem> {
    if (!config.isScrobConfigured) return emptyList()
    val out = mutableListOf<ScrobMediaItem>()
    var page = 1
    var totalPages = 1
    while (page <= totalPages && page <= maxPages) {
      val obj = getJson(
        "/media",
        mapOf(
          "type" to "movie",
          "watched" to "watched",
          "sort" to "created_at",
          "page" to page.toString(),
          "page_size" to "100",
        ),
      ) as? JSONObject ?: break
      totalPages = obj.optInt("total_pages", 1).coerceAtLeast(1)
      val results = obj.optJSONArray("results") ?: break
      for (i in 0 until results.length()) {
        val itemObj = results.optJSONObject(i) ?: continue
        out.add(parseMediaItem(itemObj, defaultType = "movie"))
      }
      if (results.length() < 100) break
      page++
    }
    return out
  }

  suspend fun fetchNextUpShows(limit: Int = 100): List<ScrobNextUpItem> {
    if (!config.isScrobConfigured) return emptyList()
    val obj = getJson(
      "/history/next-up",
      mapOf("limit" to limit.coerceIn(1, 200).toString()),
    ) as? JSONObject ?: return emptyList()
    val arr = obj.optJSONArray("next_up") ?: return emptyList()
    return buildList {
      for (i in 0 until arr.length()) {
        val item = arr.optJSONObject(i) ?: continue
        val showTmdb = item.optLong("show_tmdb_id", item.optLong("tmdb_id", 0L))
        if (showTmdb <= 0L) continue
        val sNum = item.optInt("display_season_number", 0).let { if (it > 0) it else item.optInt("season_number", 0) }
        val eNum = item.optInt("display_episode_number", 0).let { if (it > 0) it else item.optInt("episode_number", 0) }
        if (sNum <= 0 || eNum <= 0) continue
        val rawAir = item.optCleanString("air_date")
          .ifBlank { item.optCleanString("first_aired") }
          .ifBlank { item.optCleanString("release_date") }
          .take(10)
        val yearVal = item.optInt("show_year", item.optInt("year", 0))
          .let { if (it > 0) it else rawAir.take(4).toIntOrNull() ?: 0 }
        add(
          ScrobNextUpItem(
            showTmdbId = showTmdb,
            showTitle = item.optCleanString("show_title").ifBlank { item.optCleanString("title") },
            showYear = yearVal,
            showPosterPath = normalizePosterUrl(
              item.optCleanString("show_poster_path").ifBlank { item.optCleanString("poster_path") },
            ),
            seasonNumber = sNum,
            episodeNumber = eNum,
            episodeTitle = item.optCleanString("episode_name")
              .ifBlank { item.optCleanString("episode_title") }
              .ifBlank { item.optCleanString("title") },
            episodeOverview = item.optCleanString("overview"),
            airDate = rawAir,
            episodesWatched = item.optInt("episodes_watched", 0),
            episodesTotal = item.optInt("episodes_total", 0),
            watched = item.optBoolean("watched", false),
          ),
        )
      }
    }
  }

  suspend fun fetchHistory(
    page: Int = 1,
    pageSize: Int = 100,
    type: String? = null,
  ): List<ScrobHistoryEvent> {
    if (!config.isScrobConfigured) return emptyList()
    val safePageSize = pageSize.coerceIn(1, 100)
    val query = mutableMapOf(
      "page" to page.toString(),
      "page_size" to safePageSize.toString(),
    )
    if (!type.isNullOrBlank()) query["type"] = type
    val obj = getJson("/history", query) as? JSONObject ?: return emptyList()
    val results = obj.optJSONArray("results") ?: return emptyList()
    return buildList {
      for (i in 0 until results.length()) {
        val row = results.optJSONObject(i) ?: continue
        val mediaObj = row.optJSONObject("media") ?: continue
        val media = parseMediaItem(mediaObj)
        add(
          ScrobHistoryEvent(
            id = row.optInt("id", 0),
            media = media,
            watchedAt = row.optString("watched_at", ""),
            completed = row.optBoolean("completed", true),
            source = row.optString("source", ""),
            seasonNumber = when {
              mediaObj.has("season_number") && !mediaObj.isNull("season_number") -> mediaObj.optInt("season_number")
              row.has("season_number") && !row.isNull("season_number") -> row.optInt("season_number")
              else -> null
            },
            episodeNumber = when {
              mediaObj.has("episode_number") && !mediaObj.isNull("episode_number") -> mediaObj.optInt("episode_number")
              row.has("episode_number") && !row.isNull("episode_number") -> row.optInt("episode_number")
              else -> null
            },
            episodeTitle = mediaObj.optString("episode_title", "").takeIf { it.isNotBlank() },
            showTmdbId = mediaObj.optLong("show_tmdb_id", row.optLong("show_tmdb_id", 0L)).takeIf { it > 0 },
            showTitle = mediaObj.optString("show_title", row.optString("show_title", "")).takeIf { it.isNotBlank() },
          ),
        )
      }
    }
  }

  suspend fun fetchProgressShows(): List<ScrobMediaItem> {
    if (!config.isScrobConfigured) return emptyList()
    val obj = getJson(
      "/history/progress",
      mapOf("type" to "watched", "sort" to "recent", "page_size" to "200"),
    ) as? JSONObject ?: return emptyList()
    val arr = obj.optJSONArray("shows") ?: return emptyList()
    return (0 until arr.length()).mapNotNull { i ->
      arr.optJSONObject(i)?.let { parseMediaItem(it, "series") }
    }
  }

  suspend fun fetchDroppedShows(): List<ScrobMediaItem> {
    if (!config.isScrobConfigured) return emptyList()
    val obj = getJson("/history/dropped") as? JSONObject ?: return emptyList()
    val arr = obj.optJSONArray("shows") ?: return emptyList()
    return (0 until arr.length()).mapNotNull { i ->
      arr.optJSONObject(i)?.let { parseMediaItem(it, "series") }
    }
  }

  suspend fun postHistory(
    tmdbId: Long,
    mediaType: String,
    watchedAtIso: String? = null,
    seriesTmdbId: Long? = null,
    seasonNumber: Int? = null,
    episodeNumber: Int? = null,
  ) {
    if (!config.isScrobConfigured || tmdbId <= 0) return
    val body = JSONObject()
      .put("media_type", mediaType)
      .put("completed", true)
    if (mediaType == "episode") {
      body.put("tmdb_id", tmdbId)
      if (seriesTmdbId != null && seriesTmdbId > 0) body.put("series_tmdb_id", seriesTmdbId)
      if (seasonNumber != null) body.put("season_number", seasonNumber)
      if (episodeNumber != null) body.put("episode_number", episodeNumber)
    } else {
      body.put("tmdb_id", tmdbId)
    }
    if (!watchedAtIso.isNullOrBlank()) {
      body.put("watched_at", watchedAtIso)
    }
    postJson("/history", body)
  }

  suspend fun postSeasonWatched(
    seriesTmdbId: Long,
    seasonNumber: Int,
    watchedAtIso: String? = null,
  ) {
    if (!config.isScrobConfigured || seriesTmdbId <= 0) return
    val body = JSONObject()
      .put("series_tmdb_id", seriesTmdbId)
      .put("season_number", seasonNumber)
    if (!watchedAtIso.isNullOrBlank()) {
      body.put("watched_at", watchedAtIso)
    }
    postJson("/history/season", body)
  }

  suspend fun deleteSeasonWatched(seriesTmdbId: Long, seasonNumber: Int) {
    if (!config.isScrobConfigured || seriesTmdbId <= 0) return
    deleteJson(
      "/history/season",
      mapOf(
        "series_tmdb_id" to seriesTmdbId.toString(),
        "season_number" to seasonNumber.toString(),
      ),
    )
  }

  suspend fun deleteHistoryItem(tmdbId: Long, mediaType: String) {
    if (!config.isScrobConfigured || tmdbId <= 0) return
    val normalizedType = if (mediaType == "show") "series" else mediaType
    val scrobId = runCatching {
      when (normalizedType) {
        "movie" -> fetchMovieDetail(tmdbId)?.id
        "series" -> fetchShowDetail(tmdbId)?.media?.id
        else -> null
      }
    }.getOrNull() ?: 0
    val params = buildMap {
      if (scrobId > 0) put("id", scrobId.toString())
      put("tmdb_id", tmdbId.toString())
      put("media_type", normalizedType)
    }
    runCatching { deleteJson("/history/item", params) }

    // Also delete any remaining history events for this TMDB ID (e.g. Plex-imported or duplicate events)
    for (page in 1..3) {
      val events = runCatching { fetchHistory(page = page, pageSize = 100, type = normalizedType) }
        .getOrDefault(emptyList())
      if (events.isEmpty()) break
      for (ev in events) {
        if (ev.id > 0 && ev.media.tmdbId == tmdbId) {
          runCatching { deleteJson("/history/event/${ev.id}") }
        }
      }
      if (events.size < 100) break
    }
  }

  suspend fun deleteEpisodeWatched(
    seriesTmdbId: Long,
    seasonNumber: Int,
    episodeNumber: Int,
  ) {
    if (!config.isScrobConfigured || seriesTmdbId <= 0) return
    val epTmdbId = runCatching {
      fetchSeasonEpisodes(seriesTmdbId, seasonNumber)
        .firstOrNull { it.episodeNumber == episodeNumber }
        ?.tmdbId
        ?.takeIf { it > 0L }
    }.getOrNull() ?: seriesTmdbId
    deleteJson(
      "/history/item",
      mapOf(
        "tmdb_id" to epTmdbId.toString(),
        "media_type" to "episode",
        "series_tmdb_id" to seriesTmdbId.toString(),
        "season_number" to seasonNumber.toString(),
        "episode_number" to episodeNumber.toString(),
      ),
    )
  }

  suspend fun dropShow(showTmdbId: Long) {
    if (!config.isScrobConfigured || showTmdbId <= 0) return
    val detail = fetchShowDetail(showTmdbId)
    val showId = detail?.media?.id ?: 0
    if (showId > 0) {
      postJson("/history/drop/show", JSONObject().put("show_id", showId))
    }
  }

  suspend fun undropShow(showTmdbId: Long) {
    if (!config.isScrobConfigured || showTmdbId <= 0) return
    val detail = fetchShowDetail(showTmdbId)
    val showId = detail?.media?.id ?: 0
    if (showId > 0) {
      deleteJson("/history/drop/show", mapOf("show_id" to showId.toString()))
    }
  }

  // --- Ratings (Showboxd 0.5..5.0 <-> Scrob 1.0..10.0) ---

  fun starsToScrob10(stars: Float): Double = starsToScrob10Scale(stars)

  fun scrob10ToStars(rating10: Float): Float = scrob10ToStarsScale(rating10)

  suspend fun postRatingStars(
    mediaType: String,
    tmdbId: Long,
    stars: Float,
    seasonNumber: Int? = null,
  ) {
    if (!config.isScrobConfigured || tmdbId <= 0) return
    val scrobType = if (seasonNumber != null || mediaType == "show") "series" else mediaType
    val body = JSONObject()
      .put("media_type", scrobType)
      .put("tmdb_id", tmdbId)
      .put("rating", starsToScrob10(stars))
    if (seasonNumber != null) body.put("season_number", seasonNumber)
    postJson("/ratings", body)
  }

  suspend fun deleteRating(
    mediaType: String,
    tmdbId: Long,
    seasonNumber: Int? = null,
  ) {
    if (!config.isScrobConfigured || tmdbId <= 0) return
    val scrobType = if (seasonNumber != null || mediaType == "show") "series" else mediaType
    val query = mutableMapOf(
      "media_type" to scrobType,
      "tmdb_id" to tmdbId.toString(),
    )
    if (seasonNumber != null) query["season_number"] = seasonNumber.toString()
    deleteJson("/ratings", query)
  }

  // --- Lists & Approach A Native Scrob Lists ---

  suspend fun fetchLists(): List<ScrobList> {
    if (!config.isScrobConfigured) return emptyList()
    val obj = getJson("/lists") as? JSONObject ?: return emptyList()
    val arr = obj.optJSONArray("lists") ?: return emptyList()
    return (0 until arr.length()).mapNotNull { i ->
      arr.optJSONObject(i)?.let { parseListSummary(it) }
    }
  }

  suspend fun fetchListDetail(listId: Int): ScrobList? {
    if (!config.isScrobConfigured || listId <= 0) return null
    val obj = getJson("/lists/$listId") as? JSONObject ?: return null
    return parseListDetail(obj)
  }

  suspend fun createList(
    name: String,
    description: String?,
    privacyLevel: String = "private",
  ): ScrobList {
    val body = JSONObject()
      .put("name", name.trim())
      .put("privacy_level", privacyLevel)
    if (!description.isNullOrBlank()) body.put("description", description.trim())
    val obj = postJson("/lists", body) as JSONObject
    return parseListSummary(obj)
  }

  suspend fun updateList(
    listId: Int,
    name: String,
    description: String?,
    privacyLevel: String? = null,
  ) {
    val body = JSONObject().put("name", name.trim())
    if (description != null) body.put("description", description.trim())
    if (privacyLevel != null) body.put("privacy_level", privacyLevel)
    patchJson("/lists/$listId", body)
  }

  suspend fun deleteList(listId: Int) {
    deleteJson("/lists/$listId")
  }

  suspend fun addListItem(listId: Int, tmdbId: Long, mediaType: String) {
    if (!config.isScrobConfigured || listId <= 0 || tmdbId <= 0) return
    val normalizedType = if (mediaType == "show") "series" else mediaType
    postJson(
      "/lists/$listId/items",
      JSONObject()
        .put("tmdb_id", tmdbId)
        .put("media_type", normalizedType),
    )
  }

  suspend fun removeListItem(listId: Int, itemId: Int) {
    if (!config.isScrobConfigured || listId <= 0 || itemId <= 0) return
    deleteJson("/lists/$listId/items/$itemId")
  }

  suspend fun removeMediaFromList(listId: Int, tmdbId: Long, mediaType: String? = null) {
    val detail = fetchListDetail(listId) ?: return
    val target = detail.items.firstOrNull { entry ->
      entry.media.tmdbId == tmdbId && (mediaType == null || entry.media.type == mediaType)
    } ?: return
    removeListItem(listId, target.itemId)
  }

  data class ShowboxdListsBundle(
    val watchlist: ScrobList?,
    val favorites: ScrobList,
    val high: ScrobList,
    val medium: ScrobList,
    val low: ScrobList,
    val pinned: ScrobList,
    val allLists: List<ScrobList>,
  )

  suspend fun ensureShowboxdLists(useCachedIfAvailable: Boolean = false): ShowboxdListsBundle {
    if (useCachedIfAvailable) {
      val wlId = config.getCachedListId("watchlist")
      val favId = config.getCachedListId("favorites")
      val highId = config.getCachedListId("high")
      val medId = config.getCachedListId("medium")
      val lowId = config.getCachedListId("low")
      val pinnedId = config.getCachedListId("pinned")
      if (wlId != null && favId != null && highId != null && medId != null && lowId != null && pinnedId != null) {
        val wlStub = ScrobList(id = wlId, name = "Watchlist", description = null, privacyLevel = "private", isWatchlist = true, itemCount = 0)
        val favStub = ScrobList(id = favId, name = LIST_FAVORITES_NAME, description = MARKER_FAVORITES, privacyLevel = "private", isWatchlist = false, itemCount = 0)
        val highStub = ScrobList(id = highId, name = LIST_HIGH_NAME, description = MARKER_HIGH, privacyLevel = "private", isWatchlist = false, itemCount = 0)
        val medStub = ScrobList(id = medId, name = LIST_MEDIUM_NAME, description = MARKER_MEDIUM, privacyLevel = "private", isWatchlist = false, itemCount = 0)
        val lowStub = ScrobList(id = lowId, name = LIST_LOW_NAME, description = MARKER_LOW, privacyLevel = "private", isWatchlist = false, itemCount = 0)
        val pinnedStub = ScrobList(id = pinnedId, name = LIST_PINNED_NAME, description = MARKER_PINNED, privacyLevel = "private", isWatchlist = false, itemCount = 0)
        return ShowboxdListsBundle(
          watchlist = wlStub,
          favorites = favStub,
          high = highStub,
          medium = medStub,
          low = lowStub,
          pinned = pinnedStub,
          allLists = listOf(wlStub, favStub, highStub, medStub, lowStub, pinnedStub),
        )
      }
    }

    val all = fetchLists()
    val watchlist = all.firstOrNull { it.isWatchlist }
    watchlist?.let { config.setCachedListId("watchlist", it.id) }

    suspend fun findOrCreate(
      role: String,
      primaryName: String,
      fallbackName: String?,
      marker: String,
    ): ScrobList {
      val cachedId = config.getCachedListId(role)
      val byCached = cachedId?.let { id -> all.firstOrNull { it.id == id } }
      val found = byCached ?: all.firstOrNull { list ->
        val desc = list.description.orEmpty()
        desc.contains(marker) ||
          list.name.equals(primaryName, ignoreCase = true) ||
          (fallbackName != null && list.name.equals(fallbackName, ignoreCase = true))
      }
      if (found != null) {
        config.setCachedListId(role, found.id)
        return found
      }
      val created = try {
        createList(primaryName, marker, "private")
      } catch (e: Throwable) {
        if (fallbackName != null) {
          Timber.w(e, "Retrying list creation without emoji: $fallbackName")
          createList(fallbackName, marker, "private")
        } else {
          throw e
        }
      }
      config.setCachedListId(role, created.id)
      return created
    }

    val favorites = findOrCreate("favorites", LIST_FAVORITES_NAME, LIST_FAVORITES_FALLBACK, MARKER_FAVORITES)
    val high = findOrCreate("high", LIST_HIGH_NAME, null, MARKER_HIGH)
    val medium = findOrCreate("medium", LIST_MEDIUM_NAME, null, MARKER_MEDIUM)
    val low = findOrCreate("low", LIST_LOW_NAME, null, MARKER_LOW)
    val pinned = findOrCreate("pinned", LIST_PINNED_NAME, LIST_PINNED_FALLBACK, MARKER_PINNED)

    return ShowboxdListsBundle(
      watchlist = watchlist,
      favorites = favorites,
      high = high,
      medium = medium,
      low = low,
      pinned = pinned,
      allLists = all,
    )
  }

  suspend fun setMoviePriority(tmdbId: Long, priority: MoviePriority) {
    if (!config.isScrobConfigured || tmdbId <= 0) return
    var bundle = ensureShowboxdLists(useCachedIfAvailable = true)
    var highDetail = fetchListDetail(bundle.high.id)
    var mediumDetail = fetchListDetail(bundle.medium.id)
    var lowDetail = fetchListDetail(bundle.low.id)
    if (highDetail == null || mediumDetail == null || lowDetail == null) {
      bundle = ensureShowboxdLists(useCachedIfAvailable = false)
      highDetail = fetchListDetail(bundle.high.id)
      mediumDetail = fetchListDetail(bundle.medium.id)
      lowDetail = fetchListDetail(bundle.low.id)
    }
    val watchlistId = bundle.watchlist?.id

    suspend fun removeFrom(detail: ScrobList?) {
      detail?.items?.filter { it.media.tmdbId == tmdbId && it.media.type == "movie" }?.forEach {
        removeListItem(detail.id, it.itemId)
      }
    }

    when (priority) {
      MoviePriority.HIGH -> {
        if (watchlistId != null) runCatching { addListItem(watchlistId, tmdbId, "movie") }
        if (highDetail?.items?.none { it.media.tmdbId == tmdbId && it.media.type == "movie" } != false) {
          addListItem(bundle.high.id, tmdbId, "movie")
        }
        removeFrom(mediumDetail)
        removeFrom(lowDetail)
      }
      MoviePriority.MEDIUM -> {
        if (watchlistId != null) runCatching { addListItem(watchlistId, tmdbId, "movie") }
        if (mediumDetail?.items?.none { it.media.tmdbId == tmdbId && it.media.type == "movie" } != false) {
          addListItem(bundle.medium.id, tmdbId, "movie")
        }
        removeFrom(highDetail)
        removeFrom(lowDetail)
      }
      MoviePriority.LOW -> {
        if (watchlistId != null) runCatching { addListItem(watchlistId, tmdbId, "movie") }
        if (lowDetail?.items?.none { it.media.tmdbId == tmdbId && it.media.type == "movie" } != false) {
          addListItem(bundle.low.id, tmdbId, "movie")
        }
        removeFrom(highDetail)
        removeFrom(mediumDetail)
      }
      MoviePriority.WONT_WATCH, MoviePriority.COMPLETED -> {
        if (watchlistId != null) {
          runCatching { removeMediaFromList(watchlistId, tmdbId, "movie") }
        }
        removeFrom(highDetail)
        removeFrom(mediumDetail)
        removeFrom(lowDetail)
      }
      MoviePriority.UNPRIORITIZED -> {
        if (watchlistId != null) runCatching { addListItem(watchlistId, tmdbId, "movie") }
        removeFrom(highDetail)
        removeFrom(mediumDetail)
        removeFrom(lowDetail)
      }
    }
  }

  suspend fun setShowPriority(tmdbId: Long, priority: MoviePriority, addToWatchlist: Boolean = false) {
    if (!config.isScrobConfigured || tmdbId <= 0) return
    var bundle = ensureShowboxdLists(useCachedIfAvailable = true)
    var highDetail = fetchListDetail(bundle.high.id)
    var mediumDetail = fetchListDetail(bundle.medium.id)
    var lowDetail = fetchListDetail(bundle.low.id)
    if (highDetail == null || mediumDetail == null || lowDetail == null) {
      bundle = ensureShowboxdLists(useCachedIfAvailable = false)
      highDetail = fetchListDetail(bundle.high.id)
      mediumDetail = fetchListDetail(bundle.medium.id)
      lowDetail = fetchListDetail(bundle.low.id)
    }
    val watchlistId = bundle.watchlist?.id

    suspend fun removeFrom(detail: ScrobList?) {
      detail?.items?.filter { it.media.tmdbId == tmdbId && it.media.type == "series" }?.forEach {
        removeListItem(detail.id, it.itemId)
      }
    }

    if (addToWatchlist && watchlistId != null && priority in listOf(MoviePriority.HIGH, MoviePriority.MEDIUM, MoviePriority.LOW)) {
      runCatching { addListItem(watchlistId, tmdbId, "series") }
    }

    when (priority) {
      MoviePriority.HIGH -> {
        if (highDetail?.items?.none { it.media.tmdbId == tmdbId && it.media.type == "series" } != false) {
          addListItem(bundle.high.id, tmdbId, "series")
        }
        removeFrom(mediumDetail)
        removeFrom(lowDetail)
      }
      MoviePriority.MEDIUM -> {
        if (mediumDetail?.items?.none { it.media.tmdbId == tmdbId && it.media.type == "series" } != false) {
          addListItem(bundle.medium.id, tmdbId, "series")
        }
        removeFrom(highDetail)
        removeFrom(lowDetail)
      }
      MoviePriority.LOW -> {
        if (lowDetail?.items?.none { it.media.tmdbId == tmdbId && it.media.type == "series" } != false) {
          addListItem(bundle.low.id, tmdbId, "series")
        }
        removeFrom(highDetail)
        removeFrom(mediumDetail)
      }
      MoviePriority.WONT_WATCH -> {
        if (watchlistId != null) {
          runCatching { removeMediaFromList(watchlistId, tmdbId, "series") }
        }
        removeFrom(highDetail)
        removeFrom(mediumDetail)
        removeFrom(lowDetail)
      }
      MoviePriority.UNPRIORITIZED, MoviePriority.COMPLETED -> {
        removeFrom(highDetail)
        removeFrom(mediumDetail)
        removeFrom(lowDetail)
      }
    }
  }

  suspend fun setHearted(tmdbId: Long, mediaType: String, hearted: Boolean) {
    if (!config.isScrobConfigured || tmdbId <= 0) return
    val normalizedType = if (mediaType == "show") "series" else mediaType
    var bundle = ensureShowboxdLists(useCachedIfAvailable = true)
    var detail = fetchListDetail(bundle.favorites.id)
    if (detail == null) {
      bundle = ensureShowboxdLists(useCachedIfAvailable = false)
      detail = fetchListDetail(bundle.favorites.id)
    }
    val existing = detail?.items?.filter {
      it.media.tmdbId == tmdbId && it.media.type == normalizedType
    }.orEmpty()
    if (hearted) {
      if (existing.isEmpty()) {
        addListItem(bundle.favorites.id, tmdbId, normalizedType)
      }
    } else {
      existing.forEach { removeListItem(bundle.favorites.id, it.itemId) }
    }
  }

  suspend fun fetchFavoriteKeys(): Set<Pair<Long, String>> {
    if (!config.isScrobConfigured) return emptySet()
    val bundle = ensureShowboxdLists()
    val detail = fetchListDetail(bundle.favorites.id) ?: return emptySet()
    return detail.items.map { it.media.tmdbId to it.media.type }.toSet()
  }

  suspend fun setPinned(
    tmdbId: Long,
    pinned: Boolean,
    mediaType: String = "movie",
  ) {
    if (!config.isScrobConfigured || tmdbId <= 0) return
    var bundle = ensureShowboxdLists(useCachedIfAvailable = true)
    var detail = fetchListDetail(bundle.pinned.id)
    if (detail == null) {
      bundle = ensureShowboxdLists(useCachedIfAvailable = false)
      detail = fetchListDetail(bundle.pinned.id)
    }
    val existing = detail?.items?.filter {
      it.media.tmdbId == tmdbId && it.media.type == mediaType
    }.orEmpty()
    if (pinned) {
      if (existing.isEmpty()) {
        addListItem(bundle.pinned.id, tmdbId, mediaType)
      }
    } else {
      existing.forEach { removeListItem(bundle.pinned.id, it.itemId) }
    }
  }

  // --- Parsing helpers ---

  private fun parseListSummary(obj: JSONObject): ScrobList {
    val previews = buildList {
      val arr = obj.optJSONArray("preview_posters")
      if (arr != null) {
        for (i in 0 until arr.length()) {
          val u = arr.optJSONObject(i)?.optString("url", "")
          if (!u.isNullOrBlank()) add(normalizePosterUrl(u))
        }
      }
    }
    return ScrobList(
      id = obj.optInt("id", 0),
      name = obj.optString("name", ""),
      description = obj.optString("description", "").takeIf { it.isNotBlank() && it != "null" },
      privacyLevel = obj.optString("privacy_level", "private"),
      isWatchlist = obj.optBoolean("is_watchlist", false),
      itemCount = obj.optInt("item_count", 0),
      previewPosters = previews,
    )
  }

  private fun parseListDetail(obj: JSONObject): ScrobList {
    val summary = parseListSummary(obj)
    val itemsArr = obj.optJSONArray("items") ?: JSONArray()
    val entries = buildList {
      for (i in 0 until itemsArr.length()) {
        val row = itemsArr.optJSONObject(i) ?: continue
        val mediaObj = row.optJSONObject("media") ?: continue
        add(
          ScrobListEntry(
            itemId = row.optInt("id", 0),
            addedAt = row.optString("added_at", ""),
            sortOrder = row.optInt("sort_order", i),
            media = parseMediaItem(mediaObj),
          ),
        )
      }
    }
    return summary.copy(items = entries)
  }

  private fun JSONObject.optCleanString(key: String, fallback: String = ""): String {
    if (isNull(key)) return fallback
    val v = optString(key, fallback)
    return if (v == "null") fallback else v
  }

  private fun parseMediaItem(obj: JSONObject, defaultType: String = "movie"): ScrobMediaItem {
    val rawType = obj.optCleanString("type").ifBlank { obj.optCleanString("media_type", defaultType) }
    val type = if (rawType == "show") "series" else rawType
    val rel = obj.optCleanString("release_date").ifBlank { obj.optCleanString("first_air_date") }
    val year = obj.optInt("year", 0).let { if (it > 0) it else rel.take(4).toIntOrNull() ?: 0 }
    val genres = buildList {
      val arr = obj.optJSONArray("genres")
      if (arr != null) {
        for (i in 0 until arr.length()) {
          val g = arr.optString(i, "")
          if (g.isNotBlank() && g != "null") add(g)
        }
      }
    }
    val whereToWatch = buildList {
      val arr = obj.optJSONArray("where_to_watch")
      if (arr != null) {
        for (i in 0 until arr.length()) {
          val item = arr.opt(i)
          when (item) {
            is JSONObject -> {
              val n = item.optCleanString("provider_name").ifBlank { item.optCleanString("name") }.takeIf { it.isNotBlank() }
              if (n != null) add(n)
            }
            is String -> item.takeIf { it.isNotBlank() && it != "null" }?.let(::add)
          }
        }
      } else {
        obj.optJSONObject("where_to_watch")?.let { wObj ->
          val keys = wObj.keys()
          while (keys.hasNext()) {
            val k = keys.next()
            val subArr = wObj.optJSONArray(k)
            if (subArr != null) {
              for (i in 0 until subArr.length()) {
                val sub = subArr.opt(i)
                when (sub) {
                  is JSONObject -> sub.optCleanString("provider_name").ifBlank { sub.optCleanString("name") }
                    .takeIf { it.isNotBlank() }?.let(::add)
                  is String -> sub.takeIf { it.isNotBlank() && it != "null" }?.let(::add)
                }
              }
            }
          }
        }
      }
    }
    val relDatesMap = mutableMapOf<String, String>()
    obj.optJSONObject("release_dates")?.let { rd ->
      val keys = rd.keys()
      while (keys.hasNext()) {
        val k = keys.next()
        val v = rd.optCleanString(k)
        if (v.isNotBlank()) relDatesMap[k] = v
      }
    }
    return ScrobMediaItem(
      id = obj.optInt("id", 0),
      tmdbId = obj.optLong("tmdb_id", obj.optLong("show_tmdb_id", 0L)),
      tvdbId = obj.optLong("tvdb_id", -1L).let { if (it > 0L) it else -1L },
      imdbId = obj.optCleanString("imdb_id"),
      type = type,
      title = obj.optCleanString("title").ifBlank { obj.optCleanString("name") },
      year = year,
      overview = obj.optCleanString("overview"),
      releaseDate = rel.take(10),
      posterPath = normalizePosterUrl(obj.optCleanString("poster_path").ifBlank { obj.optCleanString("rpdb_poster") }),
      backdropPath = normalizePosterUrl(obj.optCleanString("backdrop_path")),
      runtime = obj.optInt("runtime", 0),
      genres = genres,
      tmdbRating = obj.optDouble("tmdb_rating", 0.0).toFloat(),
      userRating10 = obj.takeIf { it.has("user_rating") && !it.isNull("user_rating") }
        ?.optDouble("user_rating")?.toFloat(),
      watched = obj.optBoolean("watched", false),
      dropped = obj.optBoolean("dropped", false),
      watchPct = obj.optDouble("watch_pct", 0.0).toFloat(),
      episodesWatched = obj.optInt("episodes_watched", 0),
      episodesTotal = obj.optInt("episodes_total", 0),
      lastWatchedAt = obj.optCleanString("last_watched_at"),
      whereToWatch = whereToWatch,
      releaseDatesByType = relDatesMap,
    )
  }

  private fun normalizePosterUrl(raw: String): String {
    val clean = raw.trim()
    if (clean.isEmpty() || clean == "null") return ""
    val tmdbProxy = Regex("(?:https?://[^/]+)?(?:/api/proxy)?/media/image/(w\\d+|original)/(.+)$").find(clean)
    if (tmdbProxy != null) {
      return "https://image.tmdb.org/t/p/${tmdbProxy.groupValues[1]}/${tmdbProxy.groupValues[2]}"
    }
    val tvdbProxy = Regex("(?:https?://[^/]+)?(?:/api/proxy)?/media/image/tvdb(/.*)$").find(clean)
    if (tvdbProxy != null) {
      return "https://artworks.thetvdb.com${tvdbProxy.groupValues[1]}"
    }
    if (clean.startsWith("http://") || clean.startsWith("https://")) return clean
    if (clean.startsWith("/")) return "https://image.tmdb.org/t/p/w500$clean"
    return clean
  }
}
