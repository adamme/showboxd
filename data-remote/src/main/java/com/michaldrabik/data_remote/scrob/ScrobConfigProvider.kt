package com.michaldrabik.data_remote.scrob

import android.content.Context
import android.content.SharedPreferences
import com.michaldrabik.data_remote.Config
import com.michaldrabik.data_remote.scrob.model.AudienceRatingService
import com.michaldrabik.data_remote.scrob.model.BrowseSortMode
import com.michaldrabik.data_remote.scrob.model.MoviePriority
import dagger.hilt.android.qualifiers.ApplicationContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

@Singleton
class ScrobConfigProvider private constructor(
  private val prefs: SharedPreferences,
  private val cacheDirResolver: () -> File,
) {

  @Inject
  constructor(
    @Named("scrobPreferences") prefs: SharedPreferences,
    @ApplicationContext context: Context,
  ) : this(prefs, { context.applicationContext.cacheDir })

  constructor(
    prefs: SharedPreferences,
    cacheDir: File = File(System.getProperty("java.io.tmpdir"), "showboxd_cache"),
  ) : this(prefs, { cacheDir })

  val cacheDir: File
    get() = cacheDirResolver()

  companion object {
    private const val KEY_SCROB_URL = "SHOWBOXD_SCROB_SERVER_URL"
    private const val KEY_SCROB_TOKEN = "SHOWBOXD_SCROB_TOKEN"
    private const val KEY_SCROB_API_KEY = "SHOWBOXD_SCROB_API_KEY"
    private const val KEY_SCROB_USERNAME = "SHOWBOXD_SCROB_USERNAME"
    private const val KEY_SCROB_DISPLAY_NAME = "SHOWBOXD_SCROB_DISPLAY_NAME"
    private const val KEY_SCROB_USER_ID = "SHOWBOXD_SCROB_USER_ID"
    private const val KEY_CF_ACCESS_ID = "SHOWBOXD_CF_ACCESS_CLIENT_ID"
    private const val KEY_CF_ACCESS_SECRET = "SHOWBOXD_CF_ACCESS_CLIENT_SECRET"
    private const val KEY_OMDB_API_KEY = "SHOWBOXD_OMDB_API_KEY"
    private const val KEY_TMDB_API_KEY = "SHOWBOXD_TMDB_API_KEY"
    private const val KEY_TRAKT_CLIENT_ID = "SHOWBOXD_TRAKT_CLIENT_ID"
    private const val KEY_PLEX_SERVER_URL = "SHOWBOXD_PLEX_SERVER_URL"
    private const val KEY_PLEX_TOKEN = "SHOWBOXD_PLEX_TOKEN"
    private const val KEY_SCROB_SYNC_SCHEDULE = "SHOWBOXD_SCROB_SYNC_SCHEDULE"
    private const val KEY_SCROB_LAST_SYNC = "SHOWBOXD_SCROB_LAST_SYNC"
    private const val KEY_PINNED_TOP5 = "SHOWBOXD_PINNED_TOP5_JSON"
    private const val KEY_PINNED_SHOWS = "SHOWBOXD_PINNED_SHOWS_JSON"
    private const val KEY_TONIGHT_TOP5_IDS = "SHOWBOXD_TONIGHT_TOP5_IDS_JSON"
    private const val KEY_METADATA_CACHE = "SHOWBOXD_MOVIE_METADATA_CACHE_JSON"
    private const val KEY_NOTIFIED_NEW_RELEASES = "SHOWBOXD_NOTIFIED_NEW_RELEASES"
    private const val KEY_NOTIFIED_PROMPT_WATCH = "SHOWBOXD_NOTIFIED_PROMPT_WATCH"
    private const val KEY_NOTIFIED_REWIND_YEARS = "SHOWBOXD_NOTIFIED_REWIND_YEARS"
    private const val KEY_NOTIFIED_UNPRIO_SHOWS = "SHOWBOXD_NOTIFIED_UNPRIO_SHOWS"
    private const val KEY_NOTIFIED_DEC31_YEAR = "SHOWBOXD_NOTIFIED_DEC31_YEAR"
    private const val KEY_MIGRATED_RATE_PROMPT_V2 = "SHOWBOXD_MIGRATED_RATE_PROMPT_V2"
    private const val KEY_WATCHLIST_SHOWS_SYNCED = "SHOWBOXD_WATCHLIST_SHOWS_SYNCED"
    private const val KEY_PINNED_SYNCED = "SHOWBOXD_PINNED_LIST_SYNCED"
    private const val KEY_NOTIFY_MOVIE_THEATERS = "SHOWBOXD_NOTIFY_MOVIE_THEATERS"
    private const val KEY_NOTIFY_MOVIE_VOD = "SHOWBOXD_NOTIFY_MOVIE_VOD"
    private const val KEY_NOTIFY_MOVIE_HOUR = "SHOWBOXD_NOTIFY_MOVIE_HOUR"
    private const val KEY_NOTIFY_MOVIE_MINUTE = "SHOWBOXD_NOTIFY_MOVIE_MINUTE"
    private const val KEY_AUDIENCE_RATING_SERVICE = "SHOWBOXD_AUDIENCE_RATING_SERVICE"
    private const val KEY_MOVIES_BROWSE_SORT_MODE = "SHOWBOXD_MOVIES_BROWSE_SORT_MODE"
    private const val KEY_NEW_RELEASE_MONTHS = "SHOWBOXD_NEW_RELEASE_MONTHS"
    private const val KEY_CHRISTMAS_VET_MAP = "SHOWBOXD_CHRISTMAS_VET_V3_JSON"
    private const val KEY_MOVIES_BROWSE_FILTER_MODE = "SHOWBOXD_MOVIES_BROWSE_FILTER_MODE"
    private const val KEY_MOVIES_BROWSE_PRIORITY_FILTER = "SHOWBOXD_MOVIES_BROWSE_PRIORITY_FILTER"
    private const val KEY_MOVIES_BROWSE_MIN_RATING = "SHOWBOXD_MOVIES_BROWSE_MIN_RATING"
    private const val KEY_LIST_FAVORITES_ID = "SHOWBOXD_LIST_FAVORITES_ID"
    private const val KEY_LIST_HIGH_ID = "SHOWBOXD_LIST_HIGH_ID"
    private const val KEY_LIST_MEDIUM_ID = "SHOWBOXD_LIST_MEDIUM_ID"
    private const val KEY_LIST_LOW_ID = "SHOWBOXD_LIST_LOW_ID"
    private const val KEY_LIST_WATCHLIST_ID = "SHOWBOXD_LIST_WATCHLIST_ID"
    private const val KEY_LIST_PINNED_ID = "SHOWBOXD_LIST_PINNED_ID"
    private const val KEY_PRIORITY_MAP_JSON = "SHOWBOXD_PRIORITY_MAP_JSON"
    private const val KEY_SHOW_PRIORITY_MAP_JSON = "SHOWBOXD_SHOW_PRIORITY_MAP_JSON"
    private const val KEY_FAVORITES_SET = "SHOWBOXD_FAVORITES_SET"
    internal const val METADATA_CACHE_MAX_ENTRIES = 6000
    internal const val METADATA_CACHE_TRIM_TARGET = 5000

    internal fun <V> trimLruEntries(
      entries: Map<String, V>,
      maxEntries: Int = METADATA_CACHE_MAX_ENTRIES,
      trimTarget: Int = METADATA_CACHE_TRIM_TARGET,
      updatedAtSelector: (V) -> Long,
    ): MutableMap<String, V> {
      if (entries.size <= maxEntries) {
        return entries.toMutableMap()
      }
      return entries.entries
        .sortedByDescending { updatedAtSelector(it.value) }
        .take(trimTarget)
        .associateTo(mutableMapOf()) { it.key to it.value }
    }

    internal fun isEmptyMetadataStubFields(
      plot: String,
      posterUrl: String,
      rtAudienceScore: String,
      imdbScore: String,
      metascore: String,
      vodDate: String = "",
    ): Boolean =
      plot.isBlank() &&
        posterUrl.isBlank() &&
        rtAudienceScore.isBlank() &&
        imdbScore.isBlank() &&
        metascore.isBlank() &&
        vodDate.isBlank()

    fun normalizeOrigin(raw: String): String {
      var s = raw.trim()
      if (s.isEmpty()) return ""
      val lower = s.lowercase()
      if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
        s = "https://$s"
      }
      s = s.replace(Regex("/+$"), "")
      if (s.endsWith("/api/proxy")) {
        s = s.removeSuffix("/api/proxy")
      }
      return s
    }
  }

  var scrobServerUrl: String
    get() = normalizeOrigin(prefs.getString(KEY_SCROB_URL, null) ?: Config.DEFAULT_SCROB_URL)
    set(value) {
      prefs.edit().putString(KEY_SCROB_URL, normalizeOrigin(value)).apply()
    }

  val scrobProxyBaseUrl: String
    get() = scrobServerUrl.let { if (it.isEmpty()) "" else "$it/api/proxy" }

  var scrobToken: String?
    get() = prefs.getString(KEY_SCROB_TOKEN, null)?.takeIf { it.isNotBlank() }
    set(value) {
      prefs.edit().apply {
        if (value.isNullOrBlank()) remove(KEY_SCROB_TOKEN) else putString(KEY_SCROB_TOKEN, value.trim())
      }.apply()
    }

  var scrobApiKey: String?
    get() = prefs.getString(KEY_SCROB_API_KEY, null)?.takeIf { it.isNotBlank() }
    set(value) {
      prefs.edit().apply {
        if (value.isNullOrBlank()) remove(KEY_SCROB_API_KEY) else putString(KEY_SCROB_API_KEY, value.trim())
      }.apply()
    }

  var scrobUsername: String
    get() = prefs.getString(KEY_SCROB_USERNAME, null) ?: ""
    set(value) {
      prefs.edit().putString(KEY_SCROB_USERNAME, value.trim()).apply()
    }

  var scrobDisplayName: String
    get() = prefs.getString(KEY_SCROB_DISPLAY_NAME, null)?.takeIf { it.isNotBlank() }
      ?: scrobUsername.ifBlank { if (isApiKeyMode) "API Key" else "Scrob User" }
    set(value) {
      prefs.edit().putString(KEY_SCROB_DISPLAY_NAME, value.trim()).apply()
    }

  var scrobUserId: Int?
    get() = prefs.getInt(KEY_SCROB_USER_ID, -1).takeIf { it > 0 }
    set(value) {
      prefs.edit().apply {
        if (value == null || value <= 0) remove(KEY_SCROB_USER_ID) else putInt(KEY_SCROB_USER_ID, value)
      }.apply()
    }

  var cfAccessClientId: String
    get() = prefs.getString(KEY_CF_ACCESS_ID, null)?.trim() ?: ""
    set(value) {
      prefs.edit().putString(KEY_CF_ACCESS_ID, value.trim()).apply()
    }

  var cfAccessClientSecret: String
    get() = prefs.getString(KEY_CF_ACCESS_SECRET, null)?.trim() ?: ""
    set(value) {
      prefs.edit().putString(KEY_CF_ACCESS_SECRET, value.trim()).apply()
    }

  var omdbApiKey: String
    get() = prefs.getString(KEY_OMDB_API_KEY, null)?.takeIf { it.isNotBlank() } ?: Config.OMDB_API_KEY
    set(value) {
      prefs.edit().putString(KEY_OMDB_API_KEY, value.trim()).apply()
    }

  var tmdbApiKey: String
    get() = prefs.getString(KEY_TMDB_API_KEY, null)?.takeIf { it.isNotBlank() } ?: Config.TMDB_API_KEY
    set(value) {
      prefs.edit().putString(KEY_TMDB_API_KEY, value.trim()).apply()
    }

  var traktClientId: String
    get() = prefs.getString(KEY_TRAKT_CLIENT_ID, null)?.takeIf { it.isNotBlank() } ?: Config.TRAKT_CLIENT_ID
    set(value) {
      prefs.edit().putString(KEY_TRAKT_CLIENT_ID, value.trim()).apply()
    }

  var plexServerUrl: String
    get() = normalizeOrigin(prefs.getString(KEY_PLEX_SERVER_URL, null) ?: "")
    set(value) {
      prefs.edit().putString(KEY_PLEX_SERVER_URL, normalizeOrigin(value)).apply()
    }

  var plexToken: String
    get() = prefs.getString(KEY_PLEX_TOKEN, null)?.trim() ?: ""
    set(value) {
      prefs.edit().putString(KEY_PLEX_TOKEN, value.trim()).apply()
    }

  val isPlexConfigured: Boolean
    get() = plexServerUrl.isNotBlank() && plexToken.isNotBlank()

  var scrobSyncScheduleName: String
    get() = prefs.getString(KEY_SCROB_SYNC_SCHEDULE, "HOURS_1") ?: "HOURS_1"
    set(value) {
      prefs.edit().putString(KEY_SCROB_SYNC_SCHEDULE, value).apply()
    }

  var lastScrobSyncAt: Long
    get() = prefs.getLong(KEY_SCROB_LAST_SYNC, 0L)
    set(value) {
      prefs.edit().putLong(KEY_SCROB_LAST_SYNC, value).apply()
    }

  val isScrobConfigured: Boolean
    get() = scrobServerUrl.isNotBlank() && (scrobToken != null || scrobApiKey != null)

  val isApiKeyMode: Boolean
    get() = scrobToken == null && scrobApiKey != null

  val hasTmdbKey: Boolean
    get() = tmdbApiKey.isNotBlank()

  val hasTraktClientId: Boolean
    get() = traktClientId.isNotBlank()

  fun traktAuthorizeUrl(): String {
    val clientId = traktClientId
    return "https://trakt.tv/oauth/authorize?response_type=code&client_id=$clientId&redirect_uri=${Config.TRAKT_REDIRECT_URL}"
  }

  fun clearScrobSession() {
    prefs.edit()
      .remove(KEY_SCROB_TOKEN)
      .remove(KEY_SCROB_API_KEY)
      .remove(KEY_SCROB_USERNAME)
      .remove(KEY_SCROB_DISPLAY_NAME)
      .remove(KEY_SCROB_USER_ID)
      .remove(KEY_LIST_FAVORITES_ID)
      .remove(KEY_LIST_HIGH_ID)
      .remove(KEY_LIST_MEDIUM_ID)
      .remove(KEY_LIST_LOW_ID)
      .remove(KEY_LIST_WATCHLIST_ID)
      .remove(KEY_LIST_PINNED_ID)
      .remove(KEY_PINNED_SYNCED)
      .remove(KEY_PINNED_TOP5)
      .remove(KEY_PINNED_SHOWS)
      .remove(KEY_PRIORITY_MAP_JSON)
      .remove(KEY_SHOW_PRIORITY_MAP_JSON)
      .remove(KEY_FAVORITES_SET)
      .remove(KEY_TONIGHT_TOP5_IDS)
      .remove(KEY_NOTIFIED_UNPRIO_SHOWS)
      .remove(KEY_WATCHLIST_SHOWS_SYNCED)
      .apply()
  }

  fun getPriorityMap(): Map<Long, MoviePriority> {
    val raw = prefs.getString(KEY_PRIORITY_MAP_JSON, null) ?: return emptyMap()
    return try {
      val root = JSONObject(raw)
      val out = mutableMapOf<Long, MoviePriority>()
      val keys = root.keys()
      while (keys.hasNext()) {
        val k = keys.next()
        val id = k.toLongOrNull() ?: continue
        val prio = runCatching { MoviePriority.valueOf(root.optString(k)) }.getOrNull() ?: continue
        out[id] = prio
      }
      out
    } catch (_: Throwable) {
      emptyMap()
    }
  }

  fun savePriorityMap(map: Map<Long, MoviePriority>) {
    val root = JSONObject()
    map.forEach { (id, prio) -> root.put(id.toString(), prio.name) }
    prefs.edit().putString(KEY_PRIORITY_MAP_JSON, root.toString()).apply()
  }

  fun getShowPriorityMap(): Map<Long, MoviePriority> {
    val raw = prefs.getString(KEY_SHOW_PRIORITY_MAP_JSON, null) ?: return emptyMap()
    return try {
      val root = JSONObject(raw)
      val out = mutableMapOf<Long, MoviePriority>()
      val keys = root.keys()
      while (keys.hasNext()) {
        val k = keys.next()
        val id = k.toLongOrNull() ?: continue
        val prio = runCatching { MoviePriority.valueOf(root.optString(k)) }.getOrNull() ?: continue
        out[id] = prio
      }
      out
    } catch (_: Throwable) {
      emptyMap()
    }
  }

  fun saveShowPriorityMap(map: Map<Long, MoviePriority>) {
    val root = JSONObject()
    map.forEach { (id, prio) -> root.put(id.toString(), prio.name) }
    prefs.edit().putString(KEY_SHOW_PRIORITY_MAP_JSON, root.toString()).apply()
  }

  fun getFavoriteKeys(): Set<Pair<Long, String>> {
    val raw = prefs.getStringSet(KEY_FAVORITES_SET, null) ?: return emptySet()
    return raw.mapNotNull { entry ->
      val idx = entry.indexOf(':')
      if (idx <= 0) return@mapNotNull null
      val id = entry.substring(0, idx).toLongOrNull() ?: return@mapNotNull null
      val type = entry.substring(idx + 1).takeIf { it.isNotBlank() } ?: return@mapNotNull null
      id to type
    }.toSet()
  }

  fun saveFavoriteKeys(keys: Set<Pair<Long, String>>) {
    val encoded = keys.map { "${it.first}:${it.second}" }.toSet()
    prefs.edit().putStringSet(KEY_FAVORITES_SET, encoded).apply()
  }

  fun getCachedListId(roleKey: String): Int? {
    val key = when (roleKey) {
      "favorites" -> KEY_LIST_FAVORITES_ID
      "high" -> KEY_LIST_HIGH_ID
      "medium" -> KEY_LIST_MEDIUM_ID
      "low" -> KEY_LIST_LOW_ID
      "watchlist" -> KEY_LIST_WATCHLIST_ID
      "pinned" -> KEY_LIST_PINNED_ID
      else -> return null
    }
    return prefs.getInt(key, -1).takeIf { it > 0 }
  }

  fun setCachedListId(roleKey: String, id: Int?) {
    val key = when (roleKey) {
      "favorites" -> KEY_LIST_FAVORITES_ID
      "high" -> KEY_LIST_HIGH_ID
      "medium" -> KEY_LIST_MEDIUM_ID
      "low" -> KEY_LIST_LOW_ID
      "watchlist" -> KEY_LIST_WATCHLIST_ID
      "pinned" -> KEY_LIST_PINNED_ID
      else -> return
    }
    prefs.edit().apply {
      if (id == null || id <= 0) remove(key) else putInt(key, id)
    }.apply()
  }

  fun getPinnedTop5Ids(): List<Long> {
    val raw = prefs.getString(KEY_PINNED_TOP5, null) ?: return emptyList()
    return try {
      val arr = JSONArray(raw)
      buildList {
        for (i in 0 until arr.length()) {
          val id = arr.optLong(i, -1L)
          if (id > 0) add(id)
        }
      }
    } catch (_: Throwable) {
      emptyList()
    }
  }

  fun setPinnedTop5Ids(ids: List<Long>) {
    val arr = JSONArray()
    ids.distinct().forEach { arr.put(it) }
    prefs.edit().putString(KEY_PINNED_TOP5, arr.toString()).apply()
  }

  fun getTonightTop5Ids(): List<Long> {
    val raw = prefs.getString(KEY_TONIGHT_TOP5_IDS, null) ?: return emptyList()
    return try {
      val arr = JSONArray(raw)
      buildList {
        for (i in 0 until arr.length()) {
          val id = arr.optLong(i, -1L)
          if (id > 0) add(id)
        }
      }
    } catch (_: Throwable) {
      emptyList()
    }
  }

  fun setTonightTop5Ids(ids: List<Long>) {
    val arr = JSONArray()
    ids.distinct().take(5).forEach { arr.put(it) }
    prefs.edit().putString(KEY_TONIGHT_TOP5_IDS, arr.toString()).apply()
  }

  fun togglePinnedTop5(tmdbId: Long): Boolean {
    val current = getPinnedTop5Ids().toMutableList()
    val pinned = if (current.contains(tmdbId)) {
      current.remove(tmdbId)
      false
    } else {
      current.add(tmdbId)
      true
    }
    setPinnedTop5Ids(current)
    return pinned
  }

  fun getPinnedShowIds(): List<Long> {
    val raw = prefs.getString(KEY_PINNED_SHOWS, null) ?: return emptyList()
    return try {
      val arr = JSONArray(raw)
      buildList {
        for (i in 0 until arr.length()) {
          val id = arr.optLong(i, -1L)
          if (id > 0) add(id)
        }
      }
    } catch (_: Throwable) {
      emptyList()
    }
  }

  fun setPinnedShowIds(ids: List<Long>) {
    val arr = JSONArray()
    ids.distinct().forEach { arr.put(it) }
    prefs.edit().putString(KEY_PINNED_SHOWS, arr.toString()).apply()
  }

  fun togglePinnedShow(tmdbId: Long): Boolean {
    val current = getPinnedShowIds().toMutableList()
    val pinned = if (current.contains(tmdbId)) {
      current.remove(tmdbId)
      false
    } else {
      current.add(tmdbId)
      true
    }
    setPinnedShowIds(current)
    return pinned
  }

  private val metadataCacheLock = Any()
  @Volatile private var metadataCacheMem: MutableMap<String, JSONObject>? = null
  private val christmasVetLock = Any()
  @Volatile private var christmasVetMem: MutableMap<String, Boolean>? = null

  private fun metadataCacheFile(): File = File(cacheDir, "showboxd_metadata_cache.json")

  private fun writeMetadataCacheFileLocked(serialized: String) {
    runCatching {
      val dir = cacheDir.apply { mkdirs() }
      val target = File(dir, "showboxd_metadata_cache.json")
      val tmp = File(dir, "showboxd_metadata_cache.json.tmp")
      tmp.writeText(serialized, Charsets.UTF_8)
      if (target.exists()) target.delete()
      if (!tmp.renameTo(target)) {
        tmp.delete()
      }
    }
  }

  private fun ensureMetadataCacheLocked(): MutableMap<String, JSONObject> {
    metadataCacheMem?.let { return it }
    val parsed = mutableMapOf<String, JSONObject>()
    val file = metadataCacheFile()
    val raw = when {
      file.exists() -> runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
      else -> {
        val legacy = prefs.getString(KEY_METADATA_CACHE, null)
        if (!legacy.isNullOrEmpty()) {
          writeMetadataCacheFileLocked(legacy)
          prefs.edit().remove(KEY_METADATA_CACHE).apply()
        }
        legacy
      }
    }
    if (!raw.isNullOrEmpty()) {
      try {
        val root = JSONObject(raw)
        val keys = root.keys()
        while (keys.hasNext()) {
          val k = keys.next()
          root.optJSONObject(k)?.let { parsed[k] = it }
        }
      } catch (_: Throwable) {
      }
    }
    metadataCacheMem = parsed
    return parsed
  }

  fun getMetadataCacheMap(): MutableMap<String, JSONObject> =
    synchronized(metadataCacheLock) {
      HashMap(ensureMetadataCacheLocked())
    }

  fun saveMetadataCacheEntry(key: String, value: JSONObject) {
    saveMetadataCacheEntries(mapOf(key to value))
  }

  fun saveMetadataCacheEntries(updates: Map<String, JSONObject>) {
    if (updates.isEmpty()) return
    synchronized(metadataCacheLock) {
      val map = ensureMetadataCacheLocked()
      map.putAll(updates)
      if (map.size > METADATA_CACHE_MAX_ENTRIES) {
        metadataCacheMem = trimLruEntries(map) { it.optLong("updatedAt", 0L) }
      }
      val current = metadataCacheMem ?: map
      val root = JSONObject()
      current.forEach { (k, v) -> root.put(k, v) }
      writeMetadataCacheFileLocked(root.toString())
    }
    if (prefs.contains(KEY_METADATA_CACHE)) {
      prefs.edit().remove(KEY_METADATA_CACHE).apply()
    }
  }

  fun pruneEmptyMetadataStubs(): Int {
    synchronized(metadataCacheLock) {
      val map = ensureMetadataCacheLocked()
      val toRemove = map.entries
        .filter { (_, v) ->
          isEmptyMetadataStubFields(
            plot = v.optString("plot"),
            posterUrl = v.optString("posterUrl"),
            rtAudienceScore = v.optString("rtAudienceScore"),
            imdbScore = v.optString("imdbScore"),
            metascore = v.optString("metascore"),
            vodDate = v.optString("vodDate"),
          )
        }
        .map { it.key }
      if (toRemove.isEmpty()) return 0
      toRemove.forEach { map.remove(it) }
      val root = JSONObject()
      map.forEach { (k, v) -> root.put(k, v) }
      writeMetadataCacheFileLocked(root.toString())
      return toRemove.size
    }
  }

  private fun ensureChristmasVetMapLocked(): MutableMap<String, Boolean> {
    christmasVetMem?.let { return it }
    val parsed = mutableMapOf<String, Boolean>()
    val raw = prefs.getString(KEY_CHRISTMAS_VET_MAP, null)
    if (!raw.isNullOrEmpty()) {
      runCatching {
        val root = JSONObject(raw)
        val keys = root.keys()
        while (keys.hasNext()) {
          val k = keys.next()
          parsed[k] = root.optBoolean(k, false)
        }
      }
    }
    christmasVetMem = parsed
    return parsed
  }

  fun getChristmasVetMap(): Map<String, Boolean> =
    synchronized(christmasVetLock) {
      HashMap(ensureChristmasVetMapLocked())
    }

  fun saveChristmasVetEntries(updates: Map<String, Boolean>) {
    if (updates.isEmpty()) return
    synchronized(christmasVetLock) {
      val map = ensureChristmasVetMapLocked()
      map.putAll(updates)
      val root = JSONObject()
      map.forEach { (k, v) -> root.put(k, v) }
      prefs.edit().putString(KEY_CHRISTMAS_VET_MAP, root.toString()).apply()
    }
  }

  @Synchronized
  fun getNotifiedSet(type: String): MutableSet<String> {
    val key = when (type) {
      "new_releases" -> KEY_NOTIFIED_NEW_RELEASES
      "prompt_watch" -> KEY_NOTIFIED_PROMPT_WATCH
      "rewind_years" -> KEY_NOTIFIED_REWIND_YEARS
      "unprio_shows" -> KEY_NOTIFIED_UNPRIO_SHOWS
      else -> return mutableSetOf()
    }
    return (prefs.getStringSet(key, null) ?: emptySet()).toMutableSet()
  }

  @Synchronized
  fun hasNotifiedKey(type: String, value: String): Boolean {
    val key = when (type) {
      "new_releases" -> KEY_NOTIFIED_NEW_RELEASES
      "prompt_watch" -> KEY_NOTIFIED_PROMPT_WATCH
      "rewind_years" -> KEY_NOTIFIED_REWIND_YEARS
      "unprio_shows" -> KEY_NOTIFIED_UNPRIO_SHOWS
      else -> return false
    }
    return prefs.getStringSet(key, null)?.contains(value) == true
  }

  @Synchronized
  fun setNotifiedSet(type: String, values: Set<String>) {
    val key = when (type) {
      "new_releases" -> KEY_NOTIFIED_NEW_RELEASES
      "prompt_watch" -> KEY_NOTIFIED_PROMPT_WATCH
      "rewind_years" -> KEY_NOTIFIED_REWIND_YEARS
      "unprio_shows" -> KEY_NOTIFIED_UNPRIO_SHOWS
      else -> return
    }
    prefs.edit().putStringSet(key, values.toSet()).apply()
  }

  @Synchronized
  fun addNotifiedKey(type: String, value: String): Boolean {
    val key = when (type) {
      "new_releases" -> KEY_NOTIFIED_NEW_RELEASES
      "prompt_watch" -> KEY_NOTIFIED_PROMPT_WATCH
      "rewind_years" -> KEY_NOTIFIED_REWIND_YEARS
      "unprio_shows" -> KEY_NOTIFIED_UNPRIO_SHOWS
      else -> return false
    }
    val current = (prefs.getStringSet(key, null) ?: emptySet()).toMutableSet()
    val added = current.add(value)
    if (added) {
      prefs.edit().putStringSet(key, current).apply()
    }
    return added
  }

  @Synchronized
  fun removeNotifiedKey(type: String, value: String): Boolean {
    val key = when (type) {
      "new_releases" -> KEY_NOTIFIED_NEW_RELEASES
      "prompt_watch" -> KEY_NOTIFIED_PROMPT_WATCH
      "rewind_years" -> KEY_NOTIFIED_REWIND_YEARS
      "unprio_shows" -> KEY_NOTIFIED_UNPRIO_SHOWS
      else -> return false
    }
    val current = (prefs.getStringSet(key, null) ?: emptySet()).toMutableSet()
    val removed = current.remove(value)
    if (removed) {
      prefs.edit().putStringSet(key, current).apply()
    }
    return removed
  }

  var hasMigratedRatePromptV2: Boolean
    get() = prefs.getBoolean(KEY_MIGRATED_RATE_PROMPT_V2, false)
    set(value) = prefs.edit().putBoolean(KEY_MIGRATED_RATE_PROMPT_V2, value).apply()

  var lastNotifiedDec31Year: Int
    get() = prefs.getInt(KEY_NOTIFIED_DEC31_YEAR, 0)
    set(value) {
      prefs.edit().putInt(KEY_NOTIFIED_DEC31_YEAR, value).apply()
    }

  var hasSyncedWatchlistShows: Boolean
    get() = prefs.getBoolean(KEY_WATCHLIST_SHOWS_SYNCED, false)
    set(value) {
      prefs.edit().putBoolean(KEY_WATCHLIST_SHOWS_SYNCED, value).apply()
    }

  var hasSyncedPinnedList: Boolean
    get() = prefs.getBoolean(KEY_PINNED_SYNCED, false)
    set(value) {
      prefs.edit().putBoolean(KEY_PINNED_SYNCED, value).apply()
    }

  var notifyMovieTheaters: Boolean
    get() = prefs.getBoolean(KEY_NOTIFY_MOVIE_THEATERS, true)
    set(value) {
      prefs.edit().putBoolean(KEY_NOTIFY_MOVIE_THEATERS, value).apply()
    }

  var notifyMovieVodStreaming: Boolean
    get() = prefs.getBoolean(KEY_NOTIFY_MOVIE_VOD, true)
    set(value) {
      prefs.edit().putBoolean(KEY_NOTIFY_MOVIE_VOD, value).apply()
    }

  var movieReleaseNotifyHour: Int
    get() = prefs.getInt(KEY_NOTIFY_MOVIE_HOUR, 12).coerceIn(0, 23)
    set(value) {
      prefs.edit().putInt(KEY_NOTIFY_MOVIE_HOUR, value.coerceIn(0, 23)).apply()
    }

  var movieReleaseNotifyMinute: Int
    get() = prefs.getInt(KEY_NOTIFY_MOVIE_MINUTE, 0).coerceIn(0, 59)
    set(value) {
      prefs.edit().putInt(KEY_NOTIFY_MOVIE_MINUTE, value.coerceIn(0, 59)).apply()
    }

  var audienceRatingService: AudienceRatingService
    get() = AudienceRatingService.fromKey(prefs.getString(KEY_AUDIENCE_RATING_SERVICE, null))
    set(value) {
      prefs.edit().putString(KEY_AUDIENCE_RATING_SERVICE, value.key).apply()
    }

  var browseSortMode: BrowseSortMode
    get() = BrowseSortMode.fromKey(prefs.getString(KEY_MOVIES_BROWSE_SORT_MODE, null))
    set(value) {
      prefs.edit().putString(KEY_MOVIES_BROWSE_SORT_MODE, value.key).apply()
    }

  var newReleaseWindowMonths: Int
    get() = prefs.getInt(KEY_NEW_RELEASE_MONTHS, 6).coerceIn(1, 6)
    set(value) {
      prefs.edit().putInt(KEY_NEW_RELEASE_MONTHS, value.coerceIn(1, 6)).apply()
    }

  var moviesBrowseFilterMode: String
    get() = prefs.getString(KEY_MOVIES_BROWSE_FILTER_MODE, "ALL") ?: "ALL"
    set(value) {
      prefs.edit().putString(KEY_MOVIES_BROWSE_FILTER_MODE, value).apply()
    }

  var moviesBrowsePriorityFilter: String
    get() = prefs.getString(KEY_MOVIES_BROWSE_PRIORITY_FILTER, "ALL") ?: "ALL"
    set(value) {
      prefs.edit().putString(KEY_MOVIES_BROWSE_PRIORITY_FILTER, value).apply()
    }

  var moviesBrowseMinRating: Int
    get() = prefs.getInt(KEY_MOVIES_BROWSE_MIN_RATING, 0).coerceIn(0, 100)
    set(value) {
      prefs.edit().putInt(KEY_MOVIES_BROWSE_MIN_RATING, value.coerceIn(0, 100)).apply()
    }
}
