package com.michaldrabik.data_remote.scrob

import com.michaldrabik.data_remote.scrob.model.AudienceRatingService
import com.michaldrabik.data_remote.scrob.model.EnrichedMovieMetadata
import com.michaldrabik.data_remote.scrob.model.LifecycleStage
import com.michaldrabik.data_remote.scrob.model.ScrobEpisodeItem
import com.michaldrabik.data_remote.scrob.model.SearchCandidate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import timber.log.Timber
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.net.URLEncoder
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

@Singleton
class MovieMetadataEnricher @Inject constructor(
  @Named("okHttpBase") private val httpClient: OkHttpClient,
  private val scrobConfig: ScrobConfigProvider,
  private val scrobClient: ScrobApiClient,
) {

  companion object {
    private const val CURRENT_CACHE_VERSION = 6
    private const val CACHE_TTL_MS = 12L * 60L * 60L * 1000L // 12 hours
    private const val IMDB_DATASET_TTL_MS = 24L * 60L * 60L * 1000L // 24 hours
    private const val IMDB_RATINGS_DATASET_URL = "https://datasets.imdbws.com/title.ratings.tsv.gz"
    private const val OMDB_RATE_LIMIT_COOLDOWN_MS = 60L * 60L * 1000L // 1 hour
    private const val CATALOG_CUTOFF_DAYS = 365L
    private const val DEFAULT_THEATRICAL_WINDOW_DAYS = 45L
    private const val USER_AGENT =
      "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    private val STREAMING_FIRST_DISTRIBUTORS = listOf(
      "netflix", "apple tv", "hulu", "prime video",
      "disney+", "disney plus", "hbo max", "peacock", "paramount+", "shudder", "mubi",
    )

    private val TIME_TRAVEL_QIDS = setOf("Q182154", "Q2750812", "Q1047698")
    // Live-verified Wikidata QIDs:
    // Q28026639=Christmas film, Q19809=Christmas, Q106010=Christmas Eve,
    // Q315796=Santa Claus, Q130881=Hanukkah, Q746851=Kwanzaa, Q956699=Boxing Day
    private val CHRISTMAS_QIDS = setOf(
      "Q28026639",
      "Q19809",
      "Q106010",
      "Q315796",
      "Q130881",
      "Q746851",
      "Q956699",
    )

    // Match TMDB keywords strictly by curated December holiday keyword name
    // (excludes New Year's Eve, bare holiday, and unrelated geographic places).
    private val TMDB_CHRISTMAS_KEYWORD_REGEX = Regex(
      "^(?!(?:.*\\bchristmas\\s+island\\b.*))" +
        "(?:.*\\bchristmas\\b.*|x-?mas|santa claus|secret santa|bad santa|" +
        "mrs\\.?\\s*claus|father christmas|kris kringle|hanukkah|chanukah|" +
        "kwanzaa|krampus|ebenezer scrooge|grinch|yuletide|boxing day|" +
        "winter holiday|december holiday)$",
      RegexOption.IGNORE_CASE,
    )

    private val WIKI_CHRISTMAS_CATEGORY_REGEX = Regex(
      """\b(christmas|hanukkah|chanukah|kwanzaa|santa claus in film|boxing day)\b""",
      RegexOption.IGNORE_CASE,
    )

    internal fun isTmdbChristmasKeyword(
      name: String,
    ): Boolean = TMDB_CHRISTMAS_KEYWORD_REGEX.matches(name.trim())

    internal fun isWikipediaChristmasCategory(
      categoryTitle: String,
    ): Boolean = WIKI_CHRISTMAS_CATEGORY_REGEX.containsMatchIn(categoryTitle)

    internal fun normalizeGenreSlug(raw: String): String {
      val slug = raw.trim().lowercase(Locale.ENGLISH)
        .replace("&", "and")
        .replace(Regex("[^a-z0-9]+"), "-")
        .trim('-')
      return when (slug) {
        "sci-fi" -> "science-fiction"
        else -> slug
      }
    }

    private val HALLOWEEN_KEYWORDS = listOf(
      "halloween", "horror", "thriller", "slasher", "haunted", "ghost", "vampire",
      "zombie", "witch", "demon", "occult", "supernatural", "werewolf", "dracula",
      "frankenstein", "nosferatu", "exorcist", "conjuring", "terrifier", "scream",
    )

    // Strict fallback regex used ONLY before TMDB/Wikidata vetting completes.
    // Deliberately avoids bare "santa" (Santa Monica/Fe/Barbara) and bare "christmas" (character names like Lee Christmas).
    private val CHRISTMAS_REGEX = Regex(
      """\b(christmas\s+(?:eve|day|morning|night|time|spirit|magic|miracle|tree|carol|story|vacation|party|gift\w*|present\w*|season|holiday\w*|chronicles|movie|special|concert|wish|shop\w*|dinner|feast|lights|bell\w*|song\w*|list|angel|elf|elves)|(?:merry|white|last|happy|blue|black|silent|violent|very|for|at|before|until|save|saving|steal|stealing|ruin|ruining|home\s+for|this|next|every)\s+christmas|x-?mas|santa\s+claus|mrs\.?\s*claus|secret\s+santa|bad\s+santa|kris\s+kringle|saint\s+nick|st\.?\s*nick|father\s+christmas|scrooge|grinch|krampus|nutcracker|mistletoe|north\s+pole|reindeer|rudolph|gingerbread|eggnog|candy\s+cane\w*|yuletide|hanukkah|chanukah|menorah|dreidel|kwanzaa|boxing\s+day|winter\s+solstice|polar\s+express|home\s+alone|nakatomi|december\s+2[45]|dec\.?\s*2[45]|(?:christmas|december|winter|festive)\s+holiday\w*|holiday\s+(?:season|spirit|cheer|magic|miracle|romance|comedy|special|party|tradition\w*|eve|wish|feast|gift\w*|shop\w*|tree|lights))\b""",
      RegexOption.IGNORE_CASE,
    )

    private val CHRISTMAS_CLASSIC_TITLES = setOf(
      "elf",
      "the holiday",
      "holiday inn",
      "die hard",
      "die hard 2",
      "gremlins",
      "love actually",
      "its a wonderful life",
      "it s a wonderful life",
      "the family stone",
      "the holdovers",
      "the nightmare before christmas",
      "trading places",
      "tokyo godfathers",
      "klaus",
      "arthur christmas",
      "the polar express",
      "jingle all the way",
      "bad santa",
      "the santa clause",
      "the santa clause 2",
      "the santa clause 3",
      "a boy called christmas",
      "violent night",
      "red one",
      "spirited",
      "noelle",
      "the christmas chronicles",
      "last christmas",
      "happiest season",
      "single all the way",
      "deck the halls",
      "four christmases",
      "the family man",
      "while you were sleeping",
      "fred claus",
      "jack frost",
      "rise of the guardians",
      "miracle on 34th street",
      "a christmas story",
      "a christmas carol",
      "white christmas",
      "national lampoons christmas vacation",
      "national lampoon s christmas vacation",
      "the muppet christmas carol",
      "scrooged",
      "the snowmen",
      "the snowman",
      "joyeux noel",
      "eight crazy nights",
      "the hebrew hammer",
    )

    private val HUMAN_DATE_FORMATTERS = listOf(
      DateTimeFormatter.ISO_LOCAL_DATE,
      DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US),
      DateTimeFormatter.ofPattern("MMMM d, yyyy", Locale.US),
      DateTimeFormatter.ofPattern("d MMM yyyy", Locale.US),
      DateTimeFormatter.ofPattern("MMM dd, yyyy", Locale.US),
    )

    private val OUT_DATE_FORMAT = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US)

    internal fun earliestValidHomeDate(
      candidates: List<LocalDate>,
      effectiveYear: Int,
      origReleaseLocal: LocalDate?,
    ): LocalDate? =
      candidates
        .filter { date ->
          val yearOk = effectiveYear <= 1900 || kotlin.math.abs(date.year - effectiveYear) <= 1
          val relOk = origReleaseLocal == null || (
            ChronoUnit.DAYS.between(origReleaseLocal, date) <= CATALOG_CUTOFF_DAYS &&
              ChronoUnit.DAYS.between(date, origReleaseLocal) <= 30
            )
          yearOk && relOk
        }
        .minOrNull()

    fun normalizeRottenTomatoesUrl(raw: String?): String? {
      val clean = raw?.trim().orEmpty()
      if (clean.isEmpty() || clean.equals("null", ignoreCase = true) || clean.equals("N/A", ignoreCase = true)) {
        return null
      }
      return when {
        clean.startsWith("https://", ignoreCase = true) -> clean
        clean.startsWith("http://", ignoreCase = true) -> "https://${clean.removePrefix("http://").removePrefix("HTTP://")}"
        clean.startsWith("/m/") || clean.startsWith("/tv/") -> "https://www.rottentomatoes.com$clean"
        clean.startsWith("m/") || clean.startsWith("tv/") -> "https://www.rottentomatoes.com/$clean"
        clean.startsWith("www.rottentomatoes.com/", ignoreCase = true) ||
          clean.startsWith("rottentomatoes.com/", ignoreCase = true) -> "https://$clean"
        else -> null
      }
    }

    fun normalizeTitle(raw: String): String =
      raw
        .replace(Regex("\\(\\d{4}\\)\\s*$"), "")
        .lowercase(Locale.US)
        .replace(Regex("[^a-z0-9]+"), " ")
        .trim()

    fun parseLocalDate(raw: String?): LocalDate? {
      val clean = raw
        ?.replace(Regex("\\s*,\\s*(?:wide|limited|original|re-release|estimated|est\\.?).*$", RegexOption.IGNORE_CASE), "")
        ?.replace(Regex("\\s*\\((?:wide|limited|original|estimated|est\\.?)\\).*$", RegexOption.IGNORE_CASE), "")
        ?.trim()
        .orEmpty()
      if (clean.isEmpty()) return null
      val isoPrefix = clean.take(10)
      for (fmt in HUMAN_DATE_FORMATTERS) {
        try {
          return LocalDate.parse(if (fmt == DateTimeFormatter.ISO_LOCAL_DATE) isoPrefix else clean, fmt)
        } catch (_: DateTimeParseException) {
        }
      }
      return null
    }

    fun formatHumanDate(date: LocalDate): String = date.format(OUT_DATE_FORMAT)

    fun isHalloweenMatch(title: String, genre: String, plot: String): Boolean {
      val haystack = "$title $genre $plot".lowercase(Locale.US)
      return HALLOWEEN_KEYWORDS.any { haystack.contains(it) }
    }

    fun isChristmasMatch(title: String, genre: String, plot: String): Boolean =
      isChristmasText(title, plot, if (genre.isNotBlank()) listOf(genre) else emptyList())

    fun isChristmasText(
      title: String,
      plot: String,
      genres: List<String> = emptyList(),
    ): Boolean {
      if (genres.any { it.equals("christmas", true) || it.equals("holiday", true) }) {
        return true
      }
      val normTitle = normalizeTitle(title)
      if (normTitle in CHRISTMAS_CLASSIC_TITLES) {
        return true
      }
      return CHRISTMAS_REGEX.containsMatchIn("$title $plot")
    }

    private val TIME_TRAVEL_REGEX = Regex(
      """\b(time[\s-]?travel\w*|time[\s-]?loop\w*|temporal[\s-]?loop\w*|time[\s-]?machine\w*|time[\s-]?warp\w*|time[\s-]?slip\w*|time[\s-]?jump\w*|back in time|through time|reliv(?:e|ing) the same day|stuck in a (?:time )?loop|trapped in a (?:time )?loop|alternate timeline|chrononaut|rewind(?:s|ing)? time|reverse(?:s|ing)? time|future self|younger self|past self)\b""",
      RegexOption.IGNORE_CASE,
    )

    fun isTimeTravelText(
      title: String,
      plot: String,
      genres: List<String> = emptyList(),
    ): Boolean {
      if (genres.any { it.equals("time-travel", true) || it.equals("time travel", true) }) {
        return true
      }
      return TIME_TRAVEL_REGEX.containsMatchIn("$title $plot")
    }

    private val BARE_ROMAN_REGEX = Regex("^(?:episode\\s+)?([ivxlcdm]+)$", RegexOption.IGNORE_CASE)

    fun extractBareRomanNumeral(title: String): String? =
      BARE_ROMAN_REGEX.matchEntire(title.trim())?.groupValues?.getOrNull(1)?.uppercase(Locale.US)

    fun parseRomanNumeral(roman: String): Int? {
      if (roman.isBlank()) return null
      val vals = mapOf('I' to 1, 'V' to 5, 'X' to 10, 'L' to 50, 'C' to 100, 'D' to 500, 'M' to 1000)
      var total = 0
      var prev = 0
      for (ch in roman.uppercase(Locale.US).reversed()) {
        val v = vals[ch] ?: return null
        if (v < prev) total -= v else total += v
        prev = v
      }
      return total.takeIf { it > 0 }
    }

    internal fun unescapeHtml(raw: String): String =
      raw
        .replace("&#39;", "'")
        .replace("&#x27;", "'")
        .replace("&apos;", "'")
        .replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&nbsp;", " ")
        .trim()

    fun resolveAudienceScore(
      service: AudienceRatingService,
      enriched: EnrichedMovieMetadata,
      fallbackTmdbRating: Float = -1f,
      fallbackImdb: String? = null,
      fallbackMeta: String? = null,
      fallbackRt: String? = null,
    ): String =
      when (service) {
        AudienceRatingService.ROTTEN_TOMATOES ->
          enriched.rtAudienceScore.trim().ifBlank { fallbackRt?.trim().orEmpty() }
        AudienceRatingService.IMDB ->
          enriched.imdbScore.trim().ifBlank { fallbackImdb?.trim().orEmpty() }
        AudienceRatingService.TMDB ->
          enriched.tmdbScore.trim().ifBlank {
            if (fallbackTmdbRating > 0f) String.format(Locale.ENGLISH, "%.1f", fallbackTmdbRating) else ""
          }
        AudienceRatingService.METASCORE ->
          enriched.metascore.trim().ifBlank { fallbackMeta?.trim().orEmpty() }
      }
  }

  private val cacheMutex = Mutex()
  private val imdbDatasetMutex = Mutex()
  private val imdbDatasetMemCache = ConcurrentHashMap<String, String>()
  private var vodCalendarCache: Map<String, String> = emptyMap()
  private var vodCalendarFetchedAt: Long = 0L

  @Volatile
  private var omdbRateLimitedUntilMs: Long = 0L

  private fun isOmdbAvailable(): Boolean =
    scrobConfig.omdbApiKey.isNotBlank() && System.currentTimeMillis() >= omdbRateLimitedUntilMs

  private val scoresHttpClient by lazy {
    httpClient.newBuilder()
      .connectTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
      .readTimeout(6, java.util.concurrent.TimeUnit.SECONDS)
      .callTimeout(7, java.util.concurrent.TimeUnit.SECONDS)
      .build()
  }

  private val datasetHttpClient by lazy {
    httpClient.newBuilder()
      .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
      .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
      .callTimeout(45, java.util.concurrent.TimeUnit.SECONDS)
      .build()
  }

  data class ExternalScoresResult(
    val tmdbScore: String? = null,
    val imdbScore: String? = null,
    val metascore: String? = null,
    val rottenTomatoesScore: String? = null,
    val rottenTomatoesUrl: String? = null,
    val resolvedImdbId: String? = null,
  ) {
    fun hasAnyScore(): Boolean =
      !tmdbScore.isNullOrBlank() ||
        !imdbScore.isNullOrBlank() ||
        !metascore.isNullOrBlank() ||
        !rottenTomatoesScore.isNullOrBlank()
  }

  data class AudienceScoreFetchResult(
    val tmdbScore: String? = null,
    val imdbScore: String? = null,
    val metascore: String? = null,
    val rtAudienceScore: String? = null,
    val rtUrl: String? = null,
    val resolvedImdbId: String? = null,
  ) {
    fun hasAnyScore(): Boolean =
      !tmdbScore.isNullOrBlank() ||
        !imdbScore.isNullOrBlank() ||
        !metascore.isNullOrBlank() ||
        !rtAudienceScore.isNullOrBlank()
  }

  data class QuickMovieDetails(
    val overview: String = "",
    val genres: List<String> = emptyList(),
    val imdbId: String = "",
    val releaseDate: String = "",
    val runtime: Int = -1,
    val tmdbRating: Float = -1f,
    val posterUrl: String = "",
  )

  suspend fun fetchQuickMovieDetails(
    tmdbId: Long,
    title: String,
    year: Int,
  ): QuickMovieDetails? = withContext(Dispatchers.IO) {
    val cleanTitle = title.replace(Regex("\\s*\\(\\d{4}\\)\\s*$"), "").trim()
    var overview = ""
    var genres: List<String> = emptyList()
    var imdbId = ""
    var releaseDate = ""
    var runtime = -1
    var tmdbRating = -1f
    var posterUrl = ""

    // Tier 1: Direct TMDB v3 movie detail (~40ms JSON)
    val token = scrobConfig.tmdbApiKey.trim()
    if (tmdbId > 0L && token.isNotEmpty()) {
      val isBearer = token.contains(".") || token.length > 40
      val url = if (isBearer) {
        "https://api.themoviedb.org/3/movie/$tmdbId?language=en-US"
      } else {
        "https://api.themoviedb.org/3/movie/$tmdbId?language=en-US&api_key=${encode(token)}"
      }
      val req = Request.Builder()
        .url(url)
        .header("Accept", "application/json")
        .header("User-Agent", USER_AGENT)
        .apply { if (isBearer) header("Authorization", "Bearer $token") }
        .get()
        .build()
      runCatching {
        scoresHttpClient.newCall(req).execute().use { resp ->
          if (!resp.isSuccessful) return@use
          val body = resp.body?.string().orEmpty()
          if (body.isBlank()) return@use
          val obj = JSONObject(body)
          overview = obj.optString("overview").takeUnless { it == "null" }?.trim().orEmpty()
          imdbId = obj.optString("imdb_id").takeUnless { it == "null" }?.trim().orEmpty()
          releaseDate = obj.optString("release_date").takeUnless { it == "null" }?.trim()?.take(10).orEmpty()
          runtime = obj.optInt("runtime", -1).takeIf { it > 0 } ?: -1
          tmdbRating = obj.optDouble("vote_average", -1.0).toFloat().takeIf { it > 0f } ?: -1f
          val posterPath = obj.optString("poster_path").takeUnless { it == "null" }?.trim().orEmpty()
          posterUrl = if (posterPath.startsWith("/")) {
            "https://image.tmdb.org/t/p/w500$posterPath"
          } else {
            posterPath
          }
          val genresArr = obj.optJSONArray("genres")
          if (genresArr != null) {
            genres = (0 until genresArr.length()).mapNotNull { idx ->
              val name = genresArr.optJSONObject(idx)?.optString("name").orEmpty()
              normalizeGenreSlug(name).takeIf { it.isNotBlank() }
            }
          }
        }
      }
      if (overview.isNotBlank()) {
        return@withContext QuickMovieDetails(
          overview = overview,
          genres = genres,
          imdbId = imdbId,
          releaseDate = releaseDate,
          runtime = runtime,
          tmdbRating = tmdbRating,
          posterUrl = posterUrl,
        )
      }
    }

    // Tier 2: Scrob /media/movie/$tmdbId fallback
    if (tmdbId > 0L && scrobConfig.isScrobConfigured) {
      runCatching { scrobClient.fetchMovieDetail(tmdbId) }.getOrNull()?.let { sm ->
        if (overview.isBlank() && sm.overview.isNotBlank()) overview = sm.overview
        if (genres.isEmpty() && sm.genres.isNotEmpty()) {
          genres = sm.genres.map(::normalizeGenreSlug).filter { it.isNotBlank() }
        }
        if (imdbId.isBlank() && sm.imdbId.isNotBlank()) imdbId = sm.imdbId
        if (releaseDate.isBlank() && sm.releaseDate.isNotBlank()) releaseDate = sm.releaseDate.take(10)
        if (runtime <= 0 && sm.runtime > 0) runtime = sm.runtime
        if (tmdbRating <= 0f && sm.tmdbRating > 0f) tmdbRating = sm.tmdbRating
        if (posterUrl.isBlank() && sm.posterPath.isNotBlank()) posterUrl = sm.posterPath
      }
      if (overview.isNotBlank()) {
        return@withContext QuickMovieDetails(
          overview = overview,
          genres = genres,
          imdbId = imdbId,
          releaseDate = releaseDate,
          runtime = runtime,
          tmdbRating = tmdbRating,
          posterUrl = posterUrl,
        )
      }
    }

    // Tier 3: Wikipedia REST summary fallback
    if (overview.isBlank() && cleanTitle.isNotBlank()) {
      overview = fetchWikipediaSummary(cleanTitle, year).orEmpty()
    }

    if (overview.isNotBlank() || genres.isNotEmpty() || imdbId.isNotBlank()) {
      QuickMovieDetails(
        overview = overview,
        genres = genres,
        imdbId = imdbId,
        releaseDate = releaseDate,
        runtime = runtime,
        tmdbRating = tmdbRating,
        posterUrl = posterUrl,
      )
    } else {
      null
    }
  }

  suspend fun fetchAudienceScoreForService(
    service: AudienceRatingService,
    tmdbId: Long,
    imdbId: String,
    title: String,
    year: Int,
    existingTmdbRating: Float = -1f,
    isSeries: Boolean = false,
  ): AudienceScoreFetchResult = withContext(Dispatchers.IO) {
    val cleanTitle = title.replace(Regex("\\s*\\(\\d{4}\\)\\s*$"), "").trim()
    var resolvedImdb = imdbId.trim()
    var tmdbVal = existingTmdbRating

    suspend fun ensureScrobIdsIfNeeded() {
      if (scrobConfig.isScrobConfigured && tmdbId > 0L && (resolvedImdb.isBlank() || tmdbVal <= 0f)) {
        if (isSeries) {
          runCatching { scrobClient.fetchShowDetail(tmdbId) }.getOrNull()?.media?.let { sm ->
            if (resolvedImdb.isBlank() && sm.imdbId.isNotBlank()) resolvedImdb = sm.imdbId
            if (tmdbVal <= 0f && sm.tmdbRating > 0f) tmdbVal = sm.tmdbRating
          }
        } else {
          runCatching { scrobClient.fetchMovieDetail(tmdbId) }.getOrNull()?.let { sm ->
            if (resolvedImdb.isBlank() && sm.imdbId.isNotBlank()) resolvedImdb = sm.imdbId
            if (tmdbVal <= 0f && sm.tmdbRating > 0f) tmdbVal = sm.tmdbRating
          }
        }
      }
    }

    when (service) {
      AudienceRatingService.TMDB -> {
        if (tmdbVal <= 0f) ensureScrobIdsIfNeeded()
        AudienceScoreFetchResult(
          tmdbScore = if (tmdbVal > 0f) String.format(Locale.ENGLISH, "%.1f", tmdbVal) else null,
          resolvedImdbId = resolvedImdb.takeIf { it.isNotBlank() },
        )
      }
      AudienceRatingService.IMDB -> {
        if (resolvedImdb.isBlank()) ensureScrobIdsIfNeeded()
        var score = if (resolvedImdb.isNotBlank()) fetchCinemetaImdbScore(resolvedImdb, isSeries = isSeries) else null
        var omdbMeta: String? = null
        if (score.isNullOrBlank() && isOmdbAvailable()) {
          val omdb = fetchOmdbScores(resolvedImdb, cleanTitle, year, isSeries = isSeries)
          if (omdb != null) {
            if (resolvedImdb.isBlank() && omdb.imdbId.isNotBlank()) resolvedImdb = omdb.imdbId
            score = omdb.imdbRating.takeIf { it.isNotBlank() }
            omdbMeta = omdb.metascore.takeIf { it.isNotBlank() }
          }
          if (score.isNullOrBlank() && resolvedImdb.isNotBlank()) {
            score = fetchCinemetaImdbScore(resolvedImdb, isSeries = isSeries)
          }
        }
        if (score.isNullOrBlank() && resolvedImdb.isNotBlank()) {
          score = fetchImdbDatasetScore(resolvedImdb)
        }
        AudienceScoreFetchResult(
          tmdbScore = if (tmdbVal > 0f) String.format(Locale.ENGLISH, "%.1f", tmdbVal) else null,
          imdbScore = score,
          metascore = omdbMeta,
          resolvedImdbId = resolvedImdb.takeIf { it.isNotBlank() },
        )
      }
      AudienceRatingService.ROTTEN_TOMATOES -> {
        val rt = if (cleanTitle.isNotBlank()) {
          if (isSeries) {
            scrapeRottenTomatoesTv(cleanTitle, year)
          } else if (year > 1900) {
            scrapeRottenTomatoes(cleanTitle, year, client = scoresHttpClient)
          } else {
            null
          }
        } else {
          null
        }
        AudienceScoreFetchResult(
          rtAudienceScore = rt?.audienceScore?.takeIf { it.isNotBlank() },
          rtUrl = rt?.url?.takeIf { it.isNotBlank() },
          resolvedImdbId = resolvedImdb.takeIf { it.isNotBlank() },
        )
      }
      AudienceRatingService.METASCORE -> {
        var meta = if (cleanTitle.isNotBlank()) {
          scrapeMetacriticScore(cleanTitle, year = year, isSeries = isSeries)
        } else {
          null
        }
        var omdbImdb: String? = null
        if (meta.isNullOrBlank() && isOmdbAvailable()) {
          if (resolvedImdb.isBlank()) ensureScrobIdsIfNeeded()
          val omdb = fetchOmdbScores(resolvedImdb, cleanTitle, year, isSeries = isSeries)
          if (omdb != null) {
            if (resolvedImdb.isBlank() && omdb.imdbId.isNotBlank()) resolvedImdb = omdb.imdbId
            meta = omdb.metascore.takeIf { it.isNotBlank() }
            omdbImdb = omdb.imdbRating.takeIf { it.isNotBlank() }
          }
        }
        AudienceScoreFetchResult(
          tmdbScore = if (tmdbVal > 0f) String.format(Locale.ENGLISH, "%.1f", tmdbVal) else null,
          imdbScore = omdbImdb,
          metascore = meta,
          resolvedImdbId = resolvedImdb.takeIf { it.isNotBlank() },
        )
      }
    }
  }

  suspend fun fetchExternalScores(
    isSeries: Boolean,
    tmdbId: Long,
    imdbId: String,
    title: String,
    year: Int,
    existingTmdbRating: Float = -1f,
  ): ExternalScoresResult = withContext(Dispatchers.IO) {
    val cleanTitle = title.replace(Regex("\\s*\\(\\d{4}\\)\\s*$"), "").trim()
    var resolvedImdb = imdbId.trim()
    var tmdbVal = existingTmdbRating

    if (scrobConfig.isScrobConfigured && tmdbId > 0L && (resolvedImdb.isBlank() || tmdbVal <= 0f)) {
      if (isSeries) {
        runCatching { scrobClient.fetchShowDetail(tmdbId) }.getOrNull()?.media?.let { sm ->
          if (resolvedImdb.isBlank() && sm.imdbId.isNotBlank()) resolvedImdb = sm.imdbId
          if (tmdbVal <= 0f && sm.tmdbRating > 0f) tmdbVal = sm.tmdbRating
        }
      } else {
        runCatching { scrobClient.fetchMovieDetail(tmdbId) }.getOrNull()?.let { sm ->
          if (resolvedImdb.isBlank() && sm.imdbId.isNotBlank()) resolvedImdb = sm.imdbId
          if (tmdbVal <= 0f && sm.tmdbRating > 0f) tmdbVal = sm.tmdbRating
        }
      }
    }

    var cachedRtScore = ""
    var cachedRtUrl = ""
    if (!isSeries) {
      val cacheMap = scrobConfig.getMetadataCacheMap()
      val cached = cacheMap[cacheKeyFor(tmdbId, resolvedImdb, cleanTitle, year)]
      if (cached != null) {
        val cachedV = cached.optInt("v", 1)
        val cachedYr = cached.optInt("year", year).let { if (it > 0) it else year }
        val cachedScore = cached.optString("rtAudienceScore").trim()
        val isTrustedCache = (cachedV >= CURRENT_CACHE_VERSION || (cachedV >= 4 && cachedYr in 1900..2025)) &&
          cachedScore.isNotBlank()
        if (isTrustedCache) {
          cachedRtScore = cachedScore
          cachedRtUrl = normalizeRottenTomatoesUrl(cached.optString("rtUrl")).orEmpty()
        }
      }
    }

    coroutineScope {
      val cinemetaDef = async {
        if (resolvedImdb.isNotBlank()) fetchCinemetaImdbScore(resolvedImdb, isSeries) else null
      }
      val omdbDef = async {
        fetchOmdbScores(resolvedImdb, cleanTitle, year, isSeries)
      }
      val rtDef = async {
        if (cachedRtScore.isNotBlank() && cachedRtUrl.isNotBlank()) {
          RtScrapeResult(url = cachedRtUrl, audienceScore = cachedRtScore)
        } else if (isSeries) {
          scrapeRottenTomatoesTv(cleanTitle, year)
        } else if (cleanTitle.isNotBlank()) {
          scrapeRottenTomatoes(cleanTitle, year, client = scoresHttpClient)
        } else {
          null
        }
      }
      val mcDef = async {
        scrapeMetacriticScore(cleanTitle, year = year, isSeries = isSeries)
      }

      val cinemetaInitial = cinemetaDef.await()
      val omdb = omdbDef.await()
      val rt = rtDef.await()
      val mc = mcDef.await()

      val finalImdbId = resolvedImdb.ifBlank { omdb?.imdbId.orEmpty() }.takeIf { it.isNotBlank() }
      val finalImdb = cinemetaInitial?.takeIf { it.isNotBlank() }
        ?: omdb?.imdbRating?.takeIf { it.isNotBlank() }
        ?: finalImdbId?.takeIf { it != resolvedImdb }?.let { fetchCinemetaImdbScore(it, isSeries) }
        ?: finalImdbId?.let { fetchImdbDatasetScore(it) }
      val finalMeta = mc?.takeIf { it.isNotBlank() } ?: omdb?.metascore?.takeIf { it.isNotBlank() }
      val finalRt = cachedRtScore.takeIf { it.isNotBlank() }
        ?: rt?.audienceScore?.takeIf { it.isNotBlank() }
        ?: rt?.criticScore?.takeIf { it.isNotBlank() }
        ?: omdb?.rtScore?.takeIf { it.isNotBlank() }
      val finalRtUrl = normalizeRottenTomatoesUrl(rt?.url) ?: normalizeRottenTomatoesUrl(cachedRtUrl)

      if (!isSeries && finalRtUrl != null) {
        runCatching {
          val key = cacheKeyFor(tmdbId, finalImdbId ?: resolvedImdb, cleanTitle, year)
          val existing = scrobConfig.getMetadataCacheMap()[key]
          if (existing != null && normalizeRottenTomatoesUrl(existing.optString("rtUrl")) == null) {
            val patched = JSONObject(existing.toString()).put("rtUrl", finalRtUrl)
            scrobConfig.saveMetadataCacheEntries(mapOf(key to patched))
          }
        }
      }

      ExternalScoresResult(
        tmdbScore = if (tmdbVal > 0f) String.format(Locale.ENGLISH, "%.1f", tmdbVal) else null,
        imdbScore = finalImdb,
        metascore = finalMeta,
        rottenTomatoesScore = finalRt,
        rottenTomatoesUrl = finalRtUrl,
        resolvedImdbId = finalImdbId,
      )
    }
  }

  private data class OmdbScores(
    val imdbId: String,
    val imdbRating: String,
    val metascore: String,
    val rtScore: String,
  )

  private fun fetchOmdbScores(
    imdbId: String,
    cleanTitle: String,
    year: Int,
    isSeries: Boolean,
  ): OmdbScores? {
    if (!isOmdbAvailable()) return null
    val apiKey = scrobConfig.omdbApiKey
    val typeParam = if (isSeries) "&type=series" else "&type=movie"
    val url = if (imdbId.isNotBlank()) {
      "https://www.omdbapi.com/?i=${encode(imdbId)}&apikey=${encode(apiKey)}"
    } else {
      if (!isSeries && year <= 1900) return null
      val yParam = if (!isSeries && year > 1900) "&y=$year" else ""
      "https://www.omdbapi.com/?t=${encode(cleanTitle)}$typeParam$yParam&apikey=${encode(apiKey)}"
    }
    val raw = httpGetOmdb(url, client = scoresHttpClient) ?: return null
    val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return null
    if (obj.optString("Response") != "True") return null
    if (imdbId.isBlank()) {
      val fetchedTitle = obj.optString("Title")
      if (normalizeTitle(fetchedTitle) != normalizeTitle(cleanTitle)) return null
    }
    val imdbRating = obj.optString("imdbRating").takeIf { it.isNotBlank() && it != "N/A" }.orEmpty()
    val meta = obj.optString("Metascore").takeIf { it.isNotBlank() && it != "N/A" }.orEmpty()
    var rt = ""
    val ratings = obj.optJSONArray("Ratings")
    if (ratings != null) {
      for (i in 0 until ratings.length()) {
        val r = ratings.optJSONObject(i) ?: continue
        if (r.optString("Source").equals("Rotten Tomatoes", ignoreCase = true)) {
          val v = r.optString("Value").trim()
          if (v.isNotBlank() && v != "N/A") rt = if (v.endsWith("%")) v else "$v%"
        }
      }
    }
    return OmdbScores(
      imdbId = obj.optString("imdbID").takeIf { it != "N/A" }.orEmpty(),
      imdbRating = imdbRating,
      metascore = meta,
      rtScore = rt,
    )
  }

  private fun scrapeRottenTomatoesTv(cleanTitle: String, year: Int): RtScrapeResult? {
    val candidateUrls = buildRtSlugCandidates(cleanTitle, year, prefix = "tv")
    var bestFallback: RtScrapeResult? = null
    val tried = HashSet<String>()
    for (url in candidateUrls) {
      if (!tried.add(url)) continue
      val html = httpGet(url, client = scoresHttpClient) ?: continue
      val parsed = parseRtHtml(url, html, targetYear = 0) ?: continue
      if (parsed.audienceScore.isNotBlank()) {
        return parsed
      }
      if (bestFallback == null || (bestFallback.criticScore.isBlank() && parsed.criticScore.isNotBlank())) {
        bestFallback = parsed
      }
    }
    val searchHtml = httpGet("https://www.rottentomatoes.com/search?search=${encode(cleanTitle)}", client = scoresHttpClient)
      ?: return bestFallback
    val foundUrl = findMatchingRtSearchUrl(searchHtml, cleanTitle, year, mediaPrefix = "tv") ?: return bestFallback
    if (!tried.add(foundUrl)) return bestFallback
    val html = httpGet(foundUrl, client = scoresHttpClient) ?: return bestFallback
    val parsed = parseRtHtml(foundUrl, html, targetYear = 0)
    return if (parsed != null && parsed.audienceScore.isNotBlank()) parsed else (bestFallback ?: parsed)
  }

  internal fun buildMetacriticSlugCandidates(
    cleanTitle: String,
    year: Int = 0,
  ): List<String> {
    val lower = cleanTitle.lowercase(Locale.US).replace("&", "and")
    val slugNoApos = lower
      .replace(Regex("['\u2018\u2019]"), "")
      .replace(Regex("[^a-z0-9]+"), "-")
      .trim('-')
    val slugWithHyphen = lower
      .replace(Regex("[^a-z0-9]+"), "-")
      .trim('-')
    return buildList {
      if (slugNoApos.isNotBlank()) {
        if (year > 1900) add("$slugNoApos-$year")
        add(slugNoApos)
      }
      if (slugWithHyphen.isNotBlank() && slugWithHyphen != slugNoApos) {
        if (year > 1900) add("$slugWithHyphen-$year")
        add(slugWithHyphen)
      }
    }.distinct()
  }

  private fun scrapeMetacriticScore(
    cleanTitle: String,
    year: Int = 0,
    isSeries: Boolean = false,
  ): String? {
    val candidates = buildMetacriticSlugCandidates(cleanTitle, year = if (isSeries) 0 else year)
    if (candidates.isEmpty()) return null
    val kind = if (isSeries) "tv" else "movie"
    val ldRegex = Regex(
      """<script[^>]*type="application/ld\+json"[^>]*>(.*?)</script>""",
      setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    for (slug in candidates) {
      val html = httpGet("https://www.metacritic.com/$kind/$slug/", client = scoresHttpClient) ?: continue
      for (m in ldRegex.findAll(html)) {
        val rawJson = m.groupValues[1]
        if (!rawJson.contains("ratingValue")) continue
        val parsed = runCatching {
          val obj = JSONObject(rawJson)
          val datePub = obj.optString("datePublished").trim()
          val pubYear = parseLocalDate(datePub)?.year
            ?: Regex("""^(\d{4})""").find(datePub)?.groupValues?.getOrNull(1)?.toIntOrNull()
          val ratingRaw = obj.optJSONObject("aggregateRating")?.opt("ratingValue")?.toString()?.trim()
          pubYear to ratingRaw
        }.getOrNull() ?: continue
        val (pubYear, ratingRaw) = parsed
        if (!isSeries && year > 1900 && pubYear != null && kotlin.math.abs(pubYear - year) > 2) {
          break
        }
        val numericScore = ratingRaw?.toDoubleOrNull()
        if (numericScore != null && numericScore in 0.0..100.0) {
          return kotlin.math.round(numericScore).toInt().toString()
        }
      }
    }
    return null
  }

  private data class TvMazeEp(
    val season: Int,
    val number: Int,
    val name: String,
  )

  private val tvMazeEpisodesCache = java.util.concurrent.ConcurrentHashMap<String, List<TvMazeEp>>()

  suspend fun enrichShowEpisodeTitlesIfNeeded(
    imdbId: String,
    tvdbId: Long,
    seasonsEpisodes: Map<Int, List<ScrobEpisodeItem>>,
  ): Map<Int, List<ScrobEpisodeItem>> = withContext(Dispatchers.IO) {
    val cleanImdb = imdbId.trim().takeIf { it.isNotBlank() && it != "null" }.orEmpty()
    val needsEnrichment = seasonsEpisodes.entries.any { (seasonNum, eps) ->
      seasonNum > 0 && eps.any { ep ->
        val t = ep.title.trim()
        extractBareRomanNumeral(t) != null ||
          t.equals("The Trilogy", ignoreCase = true) ||
          t.equals("Episode ${ep.episodeNumber}", ignoreCase = true)
      }
    }
    if (!needsEnrichment) return@withContext seasonsEpisodes

    val cacheKey = when {
      cleanImdb.isNotBlank() -> "imdb:$cleanImdb"
      tvdbId > 0L -> "tvdb:$tvdbId"
      else -> return@withContext seasonsEpisodes
    }
    val tvmList = tvMazeEpisodesCache[cacheKey] ?: run {
      val lookupUrl = if (cleanImdb.isNotBlank()) {
        "https://api.tvmaze.com/lookup/shows?imdb=${encode(cleanImdb)}"
      } else {
        "https://api.tvmaze.com/lookup/shows?thetvdb=$tvdbId"
      }
      val showJson = httpGet(lookupUrl, client = scoresHttpClient)
      val tvmazeId = showJson?.let { runCatching { JSONObject(it).optInt("id", -1) }.getOrDefault(-1) } ?: -1
      val loaded = if (tvmazeId > 0) {
        val epsJson = httpGet("https://api.tvmaze.com/shows/$tvmazeId/episodes", client = scoresHttpClient)
        val epsArr = epsJson?.let { runCatching { org.json.JSONArray(it) }.getOrNull() }
        if (epsArr != null) {
          buildList {
            for (i in 0 until epsArr.length()) {
              val obj = epsArr.optJSONObject(i) ?: continue
              val s = obj.optInt("season", 0)
              val n = obj.optInt("number", 0)
              val name = obj.optString("name", "").trim()
              if (s > 0 && n > 0 && name.isNotBlank() && name != "null") {
                add(TvMazeEp(s, n, name))
              }
            }
          }.sortedWith(compareBy<TvMazeEp> { it.season }.thenBy { it.number })
        } else {
          emptyList()
        }
      } else {
        emptyList()
      }
      tvMazeEpisodesCache[cacheKey] = loaded
      loaded
    }

    if (tvmList.isEmpty()) return@withContext seasonsEpisodes
    val bySeasonEp = tvmList.associateBy { it.season to it.number }

    seasonsEpisodes.mapValues { (seasonNum, eps) ->
      if (seasonNum <= 0) return@mapValues eps
      eps.map { ep ->
        val rawTitle = ep.title.trim()
        val roman = extractBareRomanNumeral(rawTitle)
        val newTitle = when {
          roman != null -> {
            val idx = (parseRomanNumeral(roman) ?: 0) - 1
            val tvmName = tvmList.getOrNull(idx)?.name
            if (!tvmName.isNullOrBlank() && extractBareRomanNumeral(tvmName) == null) {
              "$roman: $tvmName"
            } else {
              rawTitle
            }
          }
          rawTitle.equals("The Trilogy", ignoreCase = true) && tvmList.size >= 3 -> {
            val parts = tvmList.take(3).map { it.name.replace(Regex("\\s*\\(\\d+\\)\\s*$"), "").trim() }
            "I–III: ${parts.joinToString(" / ")}"
          }
          rawTitle.equals("Episode ${ep.episodeNumber}", ignoreCase = true) -> {
            val hit = bySeasonEp[seasonNum to ep.episodeNumber]?.name
            if (!hit.isNullOrBlank()) hit else rawTitle
          }
          else -> rawTitle
        }
        if (newTitle != ep.title) ep.copy(title = newTitle) else ep
      }
    }
  }

  // ---- Multi-Source Search (Scrob + OMDb + Wikidata + Wikipedia) ----

  suspend fun searchMultiSource(
    query: String,
    mediaType: String = "all", // "all" | "movie" | "series"
  ): List<SearchCandidate> = coroutineScope {
    val cleanQuery = query.trim()
    if (cleanQuery.isBlank()) return@coroutineScope emptyList()

    val byKey = LinkedHashMap<String, SearchCandidate>()

    fun mergeCandidate(c: SearchCandidate) {
      if (c.title.isBlank()) return
      if (mediaType != "all" && c.mediaType != mediaType) return
      val norm = normalizeTitle(c.title)
      val existingByTmdb = if (c.tmdbId > 0) {
        byKey.entries.firstOrNull { it.value.tmdbId == c.tmdbId && it.value.mediaType == c.mediaType }
      } else {
        null
      }
      val existingByImdb = if (existingByTmdb == null && c.imdbId.isNotBlank()) {
        byKey.entries.firstOrNull { it.value.imdbId == c.imdbId }
      } else {
        null
      }
      val key = existingByTmdb?.key
        ?: existingByImdb?.key
        ?: "${c.mediaType}|$norm|${c.year.take(4)}"

      val prev = byKey[key]
      if (prev == null) {
        byKey[key] = c
      } else {
        byKey[key] = prev.copy(
          tmdbId = if (prev.tmdbId > 0) prev.tmdbId else c.tmdbId,
          imdbId = prev.imdbId.ifBlank { c.imdbId },
          year = prev.year.ifBlank { c.year },
          releaseDate = prev.releaseDate.ifBlank { c.releaseDate },
          genre = prev.genre.ifBlank { c.genre },
          description = prev.description.ifBlank { c.description },
          posterUrl = prev.posterUrl.ifBlank { c.posterUrl },
          source = if (prev.source.contains(c.source)) prev.source else "${prev.source} · ${c.source}",
        )
      }
    }

    val scrobDeferred = async(Dispatchers.IO) {
      if (!scrobConfig.isScrobConfigured) return@async emptyList()
      runCatching { scrobClient.searchMedia(cleanQuery, mediaType) }.getOrDefault(emptyList())
    }
    val omdbDeferred = async(Dispatchers.IO) {
      if (scrobConfig.omdbApiKey.isBlank()) return@async emptyList()
      searchOmdb(cleanQuery, mediaType)
    }
    val wikidataDeferred = async(Dispatchers.IO) {
      searchWikidata(cleanQuery, mediaType)
    }

    scrobDeferred.await().forEach(::mergeCandidate)
    omdbDeferred.await().forEach(::mergeCandidate)
    wikidataDeferred.await().forEach(::mergeCandidate)

    // Wikipedia fallback if still sparse (great for newly announced / unreleased titles)
    if (byKey.size < 4) {
      searchWikipedia(cleanQuery, mediaType).forEach(::mergeCandidate)
    }

    byKey.values.toList().take(20)
  }

  private fun searchOmdb(query: String, mediaType: String): List<SearchCandidate> {
    val apiKey = scrobConfig.omdbApiKey
    if (apiKey.isBlank()) return emptyList()
    val omdbType = when (mediaType) {
      "movie" -> "&type=movie"
      "series" -> "&type=series"
      else -> ""
    }
    val url = "https://www.omdbapi.com/?s=${encode(query)}$omdbType&apikey=${encode(apiKey)}"
    val raw = httpGet(url) ?: return emptyList()
    val json = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyList()
    val arr = json.optJSONArray("Search") ?: return emptyList()
    return buildList {
      for (i in 0 until arr.length()) {
        val obj = arr.optJSONObject(i) ?: continue
        val t = obj.optString("Title").trim()
        if (t.isEmpty()) continue
        val rawType = obj.optString("Type", "movie")
        val mappedType = if (rawType == "series") "series" else "movie"
        val poster = obj.optString("Poster").takeIf { it.isNotBlank() && it != "N/A" }.orEmpty()
        add(
          SearchCandidate(
            title = t,
            year = obj.optString("Year").take(4),
            releaseDate = "",
            imdbId = obj.optString("imdbID").trim(),
            mediaType = mappedType,
            source = "OMDb / IMDb",
            posterUrl = poster,
          ),
        )
      }
    }
  }

  private fun searchWikidata(query: String, mediaType: String): List<SearchCandidate> {
    val searchUrl =
      "https://www.wikidata.org/w/api.php?action=wbsearchentities&search=${encode(query)}&language=en&format=json&type=item&limit=8"
    val raw = httpGet(searchUrl) ?: return emptyList()
    val root = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyList()
    val hits = root.optJSONArray("search") ?: return emptyList()

    val filtered = mutableListOf<Triple<String, String, String>>() // qid, label, desc
    for (i in 0 until hits.length()) {
      val item = hits.optJSONObject(i) ?: continue
      val id = item.optString("id")
      val label = item.optString("label")
      val desc = item.optString("description")
      val isFilmDesc = Regex("film|movie|motion picture|animated feature", RegexOption.IGNORE_CASE).containsMatchIn(desc)
      val isTvDesc = Regex("television series|tv series|miniseries|animated series|sitcom", RegexOption.IGNORE_CASE).containsMatchIn(desc)
      val keep = when (mediaType) {
        "movie" -> isFilmDesc
        "series" -> isTvDesc
        else -> isFilmDesc || isTvDesc
      }
      if (keep && id.isNotBlank() && label.isNotBlank()) {
        filtered += Triple(id, label, desc)
      }
    }
    if (filtered.isEmpty()) return emptyList()

    val ids = filtered.joinToString("|") { it.first }
    val entitiesUrl =
      "https://www.wikidata.org/w/api.php?action=wbgetentities&ids=${encode(ids)}&props=claims&format=json"
    val entitiesRaw = httpGet(entitiesUrl)
    val entitiesObj = entitiesRaw?.let { runCatching { JSONObject(it).optJSONObject("entities") }.getOrNull() }

    return filtered.map { (qid, label, desc) ->
      val claims = entitiesObj?.optJSONObject(qid)?.optJSONObject("claims")
      val imdbId = claims?.optJSONArray("P345")
        ?.optJSONObject(0)
        ?.optJSONObject("mainsnak")
        ?.optJSONObject("datavalue")
        ?.optString("value")
        .orEmpty()
      val tmdbMovieId = claims?.optJSONArray("P4947")
        ?.optJSONObject(0)
        ?.optJSONObject("mainsnak")
        ?.optJSONObject("datavalue")
        ?.optString("value")
        ?.toLongOrNull() ?: 0L
      val tmdbSeriesId = claims?.optJSONArray("P4983")
        ?.optJSONObject(0)
        ?.optJSONObject("mainsnak")
        ?.optJSONObject("datavalue")
        ?.optString("value")
        ?.toLongOrNull() ?: 0L
      val releaseTimes = buildList {
        val arr = claims?.optJSONArray("P577")
        if (arr != null) {
          for (j in 0 until arr.length()) {
            val t = arr.optJSONObject(j)
              ?.optJSONObject("mainsnak")
              ?.optJSONObject("datavalue")
              ?.optJSONObject("value")
              ?.optString("time")
              .orEmpty()
              .removePrefix("+")
              .take(10)
            if (t.isNotBlank() && !t.endsWith("-00-00")) add(t)
          }
        }
      }.sorted()

      val isSeries = Regex("television|tv series|miniseries|sitcom", RegexOption.IGNORE_CASE).containsMatchIn(desc) ||
        (tmdbSeriesId > 0L && tmdbMovieId == 0L)
      val rd = releaseTimes.firstOrNull().orEmpty()
      SearchCandidate(
        title = label,
        year = rd.take(4),
        releaseDate = rd,
        tmdbId = if (isSeries) tmdbSeriesId else tmdbMovieId,
        imdbId = imdbId,
        mediaType = if (isSeries) "series" else "movie",
        source = "Wikidata",
        description = desc,
      )
    }
  }

  private fun searchWikipedia(query: String, mediaType: String): List<SearchCandidate> {
    val suffix = if (mediaType == "series") " TV series" else " film"
    val url =
      "https://en.wikipedia.org/w/api.php?action=opensearch&search=${encode(query + suffix)}&limit=5&format=json"
    val raw = httpGet(url) ?: return emptyList()
    return runCatching {
      val root = org.json.JSONArray(raw)
      val titles = root.optJSONArray(1) ?: return emptyList()
      val descs = root.optJSONArray(2)
      buildList {
        for (i in 0 until titles.length()) {
          val rawTitle = titles.optString(i).trim()
          if (rawTitle.isBlank()) continue
          val yearMatch = Regex("\\((\\d{4})\\s*(?:film|TV series|series)?\\)").find(rawTitle)
          val clean = rawTitle
            .replace(Regex("\\s*\\(film\\)\\s*$"), "")
            .replace(Regex("\\s*\\(TV series\\)\\s*$"), "")
            .replace(Regex("\\s*\\(\\d{4}\\s*(?:film|TV series|series)\\)\\s*$"), "")
            .trim()
          val year = yearMatch?.groupValues?.getOrNull(1).orEmpty()
          val isSeries = mediaType == "series" || rawTitle.contains("TV series", ignoreCase = true)
          add(
            SearchCandidate(
              title = clean,
              year = year,
              releaseDate = "",
              mediaType = if (isSeries) "series" else "movie",
              source = "Wikipedia",
              description = descs?.optString(i).orEmpty(),
            ),
          )
        }
      }
    }.getOrDefault(emptyList())
  }

  // ---- Rich Movie Metadata + Lifecycle + RT Audience Score + VOD + Netflix ----

  fun cacheKeyFor(tmdbId: Long, imdbId: String, title: String, year: Int): String = when {
    tmdbId > 0L -> "tmdb:$tmdbId"
    imdbId.isNotBlank() -> "imdb:$imdbId"
    else -> "title:${normalizeTitle(title)}|$year"
  }

  fun isCacheFresh(
    v: Int,
    updatedAt: Long,
    nowMs: Long = System.currentTimeMillis(),
  ): Boolean = v >= CURRENT_CACHE_VERSION && nowMs - updatedAt < CACHE_TTL_MS

  fun isCacheFresh(obj: JSONObject, nowMs: Long = System.currentTimeMillis()): Boolean {
    val isEmptyStub = obj.optString("plot").isBlank() &&
      obj.optString("posterUrl").isBlank() &&
      obj.optString("rtAudienceScore").isBlank() &&
      obj.optString("imdbScore").isBlank() &&
      obj.optString("metascore").isBlank()
    if (isEmptyStub) return false
    return isCacheFresh(
      v = obj.optInt("v", 1),
      updatedAt = obj.optLong("updatedAt", 0L),
      nowMs = nowMs,
    )
  }

  fun getCachedOrFallback(
    cacheMap: Map<String, JSONObject>,
    tmdbId: Long,
    imdbId: String,
    title: String,
    year: Int,
    releaseDateHint: String = "",
    genresHint: List<String> = emptyList(),
    plotHint: String = "",
    posterHint: String = "",
  ): EnrichedMovieMetadata {
    val cacheKey = cacheKeyFor(tmdbId, imdbId, title, year)
    val vetMap = scrobConfig.getChristmasVetMap()
    cacheMap[cacheKey]?.let { cached ->
      return decodeCached(cached, tmdbId, imdbId, title, year, plotHint, posterHint, vetMap)
    }
    val cleanRel = releaseDateHint.take(10)
    val vettedVal = vetMap[cacheKey]
    return EnrichedMovieMetadata(
      tmdbId = tmdbId,
      imdbId = imdbId,
      title = title,
      year = year,
      releaseDate = cleanRel,
      isTimeTravel = isTimeTravelText(title, plotHint, genresHint),
      isChristmas = vettedVal ?: isChristmasText(title, plotHint, genresHint),
      christmasVetted = vettedVal != null,
      genre = genresHint.firstOrNull().orEmpty(),
      plot = plotHint,
      posterUrl = posterHint,
      stage = classifyLifecycleStage(
        theatricalRaw = cleanRel,
        streamingRaw = "",
        isStreamingFirst = false,
        year = year,
      ),
    )
  }

  suspend fun enrichMovie(
    tmdbId: Long,
    imdbId: String,
    title: String,
    year: Int,
    releaseDateHint: String = "",
    genresHint: List<String> = emptyList(),
    whereToWatchHint: List<String> = emptyList(),
    releaseDatesByTypeHint: Map<String, String> = emptyMap(),
    plotHint: String = "",
    posterHint: String = "",
    forceRefresh: Boolean = false,
    persistImmediately: Boolean = true,
  ): EnrichedMovieMetadata = withContext(Dispatchers.IO) {
    val cacheKey = cacheKeyFor(tmdbId, imdbId, title, year)

    if (!forceRefresh) {
      cacheMutex.withLock {
        scrobConfig.getMetadataCacheMap()[cacheKey]
      }?.let { cached ->
        if (isCacheFresh(cached)) {
          return@withContext decodeCached(cached, tmdbId, imdbId, title, year, plotHint, posterHint)
        }
      }
    }

    val cleanTitle = title.replace(Regex("\\s*\\(\\d{4}\\)\\s*$"), "").trim()
    var resolvedImdbId = imdbId
    var resolvedPoster = posterHint
    var resolvedPlot = plotHint
    var resolvedRelease = releaseDateHint.take(10)
    var resolvedGenre = genresHint.firstOrNull().orEmpty()
    var effectiveRelDates = releaseDatesByTypeHint
    var effectiveWhereToWatch = whereToWatchHint
    var resolvedTmdbScore = ""

    // 0. Scrob Server Metadata (TMDB / TVDB / RPDB / Release Dates / Where to Watch)
    if (scrobConfig.isScrobConfigured && tmdbId > 0L) {
      runCatching { scrobClient.fetchMovieDetail(tmdbId) }.getOrNull()?.let { sm ->
        if (resolvedImdbId.isBlank() && sm.imdbId.isNotBlank()) resolvedImdbId = sm.imdbId
        if (resolvedPoster.isBlank() && sm.posterPath.isNotBlank()) resolvedPoster = sm.posterPath
        if (resolvedPlot.isBlank() && sm.overview.isNotBlank()) resolvedPlot = sm.overview
        if (resolvedRelease.isBlank() && sm.releaseDate.isNotBlank()) resolvedRelease = sm.releaseDate
        if (resolvedGenre.isBlank() && sm.genres.isNotEmpty()) resolvedGenre = sm.genres.first()
        if (effectiveRelDates.isEmpty() && sm.releaseDatesByType.isNotEmpty()) effectiveRelDates = sm.releaseDatesByType
        if (effectiveWhereToWatch.isEmpty() && sm.whereToWatch.isNotEmpty()) effectiveWhereToWatch = sm.whereToWatch
        if (sm.tmdbRating > 0f) resolvedTmdbScore = String.format(Locale.ENGLISH, "%.1f", sm.tmdbRating)
      }
    }

    var isNetflix = effectiveWhereToWatch.any { it.contains("netflix", ignoreCase = true) }
    var rtScore = ""
    var rtCriticFallback = ""
    var rtUrl = ""
    var rtTheatrical = ""
    var resolvedImdbScore = ""
    var resolvedMetascore = ""
    val scrobTheatrical = (effectiveRelDates["3"] ?: effectiveRelDates["theatrical"] ?: effectiveRelDates["premiere"] ?: "").take(10)
    val homeDateCandidates = mutableListOf<LocalDate>()
    listOf("4", "digital", "streaming").forEach { key ->
      effectiveRelDates[key]?.take(10)?.let(::parseLocalDate)?.let { homeDateCandidates.add(it) }
    }
    var isStreamingFirst = false

    val omdbLookupYear = year.takeIf { it > 1900 } ?: parseLocalDate(resolvedRelease)?.year ?: 0

    // 1. Cinemeta IMDb score first (free, unlimited) + OMDb fallback / Metascore / Plot / Release
    if (resolvedImdbId.isNotBlank()) {
      resolvedImdbScore = fetchCinemetaImdbScore(resolvedImdbId, isSeries = false).orEmpty()
    }
    val needsOmdb = isOmdbAvailable() && (
      resolvedImdbId.isBlank() ||
        resolvedImdbScore.isBlank() ||
        resolvedMetascore.isBlank() ||
        resolvedPlot.isBlank() ||
        resolvedRelease.isBlank() ||
        resolvedPoster.isBlank() ||
        resolvedGenre.isBlank()
      )
    if (needsOmdb) {
      fetchOmdbDetail(resolvedImdbId, cleanTitle, omdbLookupYear)?.let { omdb ->
        if (resolvedImdbId.isBlank() && omdb.imdbId.isNotBlank()) resolvedImdbId = omdb.imdbId
        if (resolvedPoster.isBlank() && omdb.poster.isNotBlank()) resolvedPoster = omdb.poster
        if (resolvedPlot.isBlank() && omdb.plot.isNotBlank()) resolvedPlot = omdb.plot
        if (resolvedRelease.isBlank() && omdb.releaseDate.isNotBlank()) resolvedRelease = omdb.releaseDate
        if (resolvedGenre.isBlank() && omdb.genre.isNotBlank()) resolvedGenre = omdb.genre
        if (rtCriticFallback.isBlank() && omdb.criticFallback.isNotBlank()) rtCriticFallback = omdb.criticFallback
        if (resolvedImdbScore.isBlank() && omdb.imdbRating.isNotBlank()) resolvedImdbScore = omdb.imdbRating
        if (omdb.metascore.isNotBlank()) resolvedMetascore = omdb.metascore
      }
    }
    if (resolvedImdbScore.isBlank() && resolvedImdbId.isNotBlank()) {
      resolvedImdbScore = fetchCinemetaImdbScore(resolvedImdbId, isSeries = false).orEmpty()
    }
    if (resolvedMetascore.isBlank() && cleanTitle.isNotBlank()) {
      resolvedMetascore = scrapeMetacriticScore(cleanTitle, year = omdbLookupYear, isSeries = false).orEmpty()
    }

    val effectiveYear = year.takeIf { it > 1900 } ?: parseLocalDate(resolvedRelease)?.year ?: 0

    // 2. Rotten Tomatoes Popcornmeter (audience score) + release dates + Netflix distributor
    if (effectiveYear > 1900) {
      scrapeRottenTomatoes(cleanTitle, effectiveYear)?.let { rt ->
        if (rt.audienceScore.isNotBlank()) rtScore = rt.audienceScore
        if (rtCriticFallback.isBlank() && rt.criticScore.isNotBlank()) rtCriticFallback = rt.criticScore
        if (rt.url.isNotBlank()) rtUrl = rt.url
        if (rt.theatricalDate.isNotBlank()) rtTheatrical = rt.theatricalDate
        if (rt.streamingDate.isNotBlank()) parseLocalDate(rt.streamingDate)?.let { homeDateCandidates.add(it) }
        if (rt.isNetflix) isNetflix = true
        if (rt.isStreamingFirst) isStreamingFirst = true
      }
    }

    // Audience score (Popcornmeter) only — never critic score fallback
    val effectiveRtScore = rtScore

    val today = LocalDate.now()
    val effectiveTheatricalRaw = rtTheatrical.ifBlank { scrobTheatrical }.ifBlank { resolvedRelease }
    val origReleaseLocal = parseLocalDate(effectiveTheatricalRaw) ?: parseLocalDate(resolvedRelease)
    val isCatalogMovie = (effectiveYear in 1900..(today.year - 2)) ||
      (origReleaseLocal != null && ChronoUnit.DAYS.between(origReleaseLocal, today) > CATALOG_CUTOFF_DAYS)

    // 3. Resolve VOD / Digital date:
    // Collect all valid VOD/digital/streaming dates and pick the EARLIEST one so a later
    // SVOD/streaming window never overrides an earlier VOD date.
    if (!isCatalogMovie) {
      val vodCalendar = getOrFetchVodCalendar()
      val calRaw = vodCalendar[normalizeTitle(cleanTitle)].orEmpty()
      val calLocal = parseLocalDate(calRaw)
      if (calLocal != null &&
        (origReleaseLocal == null || !calLocal.isBefore(origReleaseLocal)) &&
        (effectiveYear <= 0 || kotlin.math.abs(calLocal.year - effectiveYear) <= 1)
      ) {
        homeDateCandidates.add(calLocal)
      }
    }

    // Discard catalog re-issue digital dates on older films (e.g. 2003 movie re-issued digitally in 2026)
    // and mismatched streaming dates (e.g. a 2017 VOD date from a same-named older film matched against a 2027 movie).
    val streamingLocal: LocalDate? = if (isCatalogMovie) {
      null
    } else {
      earliestValidHomeDate(homeDateCandidates, effectiveYear, origReleaseLocal)
    }
    val vodDate = streamingLocal?.let(::formatHumanDate).orEmpty()

    // 4. Public-database vetting: TMDB Keywords first (fast, authoritative); Wikipedia/Wikidata fallback
    var isTimeTravel = isTimeTravelText(cleanTitle, resolvedPlot, genresHint)
    val tmdbChristmas = if (tmdbId > 0L) fetchTmdbChristmasFlag(tmdbId) else null
    val wikiChristmas = if (tmdbChristmas == null && cleanTitle.isNotBlank()) {
      fetchWikipediaChristmasFlag(cleanTitle, effectiveYear)
    } else {
      null
    }
    val wikidata = if (resolvedImdbId.isNotBlank()) queryWikidataSignals(resolvedImdbId) else null
    if (wikidata != null) {
      if (wikidata.isTimeTravel) isTimeTravel = true
      if (wikidata.isNetflix) isNetflix = true
    }

    // 5. Wikipedia plot fallback if still missing
    if (resolvedPlot.isBlank()) {
      resolvedPlot = fetchWikipediaSummary(cleanTitle, year).orEmpty()
      if (resolvedPlot.isNotBlank() && !isTimeTravel && isTimeTravelText(cleanTitle, resolvedPlot, genresHint)) {
        isTimeTravel = true
      }
    }

    val christmasVetted = tmdbChristmas != null || wikiChristmas != null || wikidata != null
    val isChristmas = if (christmasVetted) {
      tmdbChristmas == true || wikiChristmas == true || wikidata?.isChristmas == true
    } else {
      isChristmasText(cleanTitle, resolvedPlot, genresHint)
    }
    if (christmasVetted) {
      scrobConfig.saveChristmasVetEntries(mapOf(cacheKey to isChristmas))
    }

    val hasTheatricalWindowFirst = origReleaseLocal != null &&
      streamingLocal != null &&
      streamingLocal.isAfter(origReleaseLocal)
    val effectiveStreamingFirst = !isCatalogMovie && !hasTheatricalWindowFirst && (isStreamingFirst || isNetflix)

    // 6. Classify into the 4 lifecycle stages
    val stage = classifyLifecycleStage(
      theatricalRaw = effectiveTheatricalRaw,
      streamingRaw = streamingLocal?.toString().orEmpty(),
      isStreamingFirst = effectiveStreamingFirst,
      year = effectiveYear,
      today = today,
    )

    val effectiveGenre = when {
      isTimeTravel -> "Time Travel"
      resolvedGenre.isNotBlank() -> resolvedGenre
      else -> genresHint.firstOrNull().orEmpty()
    }

    val notes = when {
      isNetflix -> "Netflix"
      (stage == LifecycleStage.IN_THEATERS || stage == LifecycleStage.COMING_SOON) && vodDate.isNotBlank() -> "VOD: $vodDate"
      else -> ""
    }

    val enriched = EnrichedMovieMetadata(
      tmdbId = tmdbId,
      imdbId = resolvedImdbId,
      title = title,
      year = year,
      releaseDate = resolvedRelease.ifBlank { rtTheatrical }.ifBlank { streamingLocal?.toString().orEmpty() },
      vodDate = vodDate,
      rtAudienceScore = effectiveRtScore,
      rtUrl = rtUrl,
      imdbScore = resolvedImdbScore,
      tmdbScore = resolvedTmdbScore,
      metascore = resolvedMetascore,
      isNetflix = isNetflix,
      isStreamingFirst = effectiveStreamingFirst,
      isTimeTravel = isTimeTravel,
      isChristmas = isChristmas,
      christmasVetted = christmasVetted,
      genre = effectiveGenre,
      plot = resolvedPlot,
      posterUrl = resolvedPoster,
      stage = stage,
      notes = notes,
    )

    if (persistImmediately) {
      cacheMutex.withLock {
        scrobConfig.saveMetadataCacheEntry(cacheKey, encodeCached(enriched))
      }
    }

    enriched
  }

  fun classifyLifecycleStage(
    theatricalRaw: String,
    streamingRaw: String,
    isStreamingFirst: Boolean,
    year: Int = 0,
    today: LocalDate = LocalDate.now(),
    newReleaseWindowMonths: Int = scrobConfig.newReleaseWindowMonths,
  ): LifecycleStage {
    val windowMonths = newReleaseWindowMonths.coerceIn(1, 6).toLong()
    val rawTheatrical = parseLocalDate(theatricalRaw)
    val effectiveYear = year.takeIf { it > 1900 } ?: rawTheatrical?.year ?: 0
    if (effectiveYear > today.year) {
      return LifecycleStage.COMING_SOON
    }
    val theatricalDate = rawTheatrical?.takeIf {
      (effectiveYear <= 1900 || kotlin.math.abs(it.year - effectiveYear) <= 2) &&
        !(effectiveYear >= today.year && it.year < effectiveYear)
    }
    val streamingDate = parseLocalDate(streamingRaw)?.takeIf { sd ->
      (effectiveYear <= 1900 || kotlin.math.abs(sd.year - effectiveYear) <= 1) &&
        (theatricalDate == null || (
          ChronoUnit.DAYS.between(theatricalDate, sd) <= CATALOG_CUTOFF_DAYS &&
            ChronoUnit.DAYS.between(sd, theatricalDate) <= 30
          ))
    }

    // Catalog films (> 1 year past original release or older release year) are always AVAILABLE
    if (effectiveYear in 1900..(today.year - 2)) {
      return LifecycleStage.AVAILABLE
    }
    if (theatricalDate != null && ChronoUnit.DAYS.between(theatricalDate, today) > CATALOG_CUTOFF_DAYS) {
      return LifecycleStage.AVAILABLE
    }

    // Undated upcoming / TBA films (e.g. announced sequels or films with no release date yet)
    if (theatricalDate == null && streamingDate == null && (effectiveYear <= 0 || effectiveYear >= today.year)) {
      return LifecycleStage.COMING_SOON
    }

    // If an explicit VOD/streaming date is still in the future:
    if (streamingDate != null && streamingDate.isAfter(today)) {
      return if (theatricalDate != null && !theatricalDate.isAfter(today)) {
        LifecycleStage.IN_THEATERS
      } else {
        LifecycleStage.COMING_SOON
      }
    }

    // Stage 1: Future theatrical release
    if (theatricalDate != null && theatricalDate.isAfter(today) && (streamingDate == null || streamingDate.isAfter(today))) {
      return LifecycleStage.COMING_SOON
    }

    // Check if VOD / streaming premiere already arrived
    val streamingArrived = streamingDate != null && !streamingDate.isAfter(today)
    if (isStreamingFirst && (streamingArrived || (streamingDate == null && theatricalDate != null && !theatricalDate.isAfter(today)))) {
      val ref = streamingDate ?: theatricalDate ?: today
      val isWithinWindow = !today.isBefore(ref) && !today.isAfter(ref.plusMonths(windowMonths))
      return if (isWithinWindow) LifecycleStage.NEW_RELEASE else LifecycleStage.AVAILABLE
    }

    // Stage 2: Currently in theaters (not yet VOD, within theatrical window)
    if (theatricalDate != null && !theatricalDate.isAfter(today) && !streamingArrived) {
      val daysInTheaters = ChronoUnit.DAYS.between(theatricalDate, today)
      if (daysInTheaters <= DEFAULT_THEATRICAL_WINDOW_DAYS) {
        return LifecycleStage.IN_THEATERS
      }
    }

    // Stage 3: New Release (within configured months of home/VOD availability)
    val homeDate = streamingDate ?: theatricalDate?.plusDays(DEFAULT_THEATRICAL_WINDOW_DAYS) ?: theatricalDate
    if (homeDate != null && !homeDate.isAfter(today)) {
      if (!today.isAfter(homeDate.plusMonths(windowMonths))) {
        return LifecycleStage.NEW_RELEASE
      }
    }

    // Stage 4: Graduated (> configured months)
    return LifecycleStage.AVAILABLE
  }

  // ---- OMDb Detail ----

  private data class OmdbDetail(
    val imdbId: String,
    val poster: String,
    val plot: String,
    val releaseDate: String,
    val genre: String,
    val criticFallback: String,
    val imdbRating: String = "",
    val metascore: String = "",
  )

  private fun fetchCinemetaImdbScore(
    imdbId: String,
    isSeries: Boolean,
    client: OkHttpClient = scoresHttpClient,
  ): String? {
    val cleanId = imdbId.trim()
    if (cleanId.isBlank()) return null
    val kind = if (isSeries) "series" else "movie"
    val raw = httpGet("https://v3-cinemeta.strem.io/meta/$kind/${encode(cleanId)}.json", client = client) ?: return null
    val rating = runCatching {
      JSONObject(raw).optJSONObject("meta")?.optString("imdbRating")?.trim()
    }.getOrNull() ?: return null
    if (rating.isBlank() || rating == "N/A" || rating == "0" || rating == "0.0") return null
    return rating
  }

  internal fun parseImdbRatingFromTsvStream(
    stream: InputStream,
    targetImdbId: String,
  ): String? {
    val cleanId = targetImdbId.trim()
    if (cleanId.isBlank()) return null
    val prefix = "$cleanId\t"
    val reader = BufferedReader(InputStreamReader(stream, Charsets.UTF_8), 64 * 1024)
    var line = reader.readLine()
    while (line != null) {
      if (line.startsWith(prefix)) {
        val tab1 = prefix.length
        val tab2 = line.indexOf('\t', tab1)
        val rating = (if (tab2 > tab1) line.substring(tab1, tab2) else line.substring(tab1)).trim()
        if (rating.isNotBlank() && rating != "\\N" && rating != "0" && rating != "0.0") {
          return rating
        }
        return null
      }
      line = reader.readLine()
    }
    return null
  }

  private suspend fun fetchImdbDatasetScore(imdbId: String): String? {
    val cleanId = imdbId.trim()
    if (!cleanId.startsWith("tt")) return null
    imdbDatasetMemCache[cleanId]?.let { cached ->
      return cached.takeIf { it.isNotBlank() }
    }

    return imdbDatasetMutex.withLock {
      imdbDatasetMemCache[cleanId]?.let { cached ->
        return@withLock cached.takeIf { it.isNotBlank() }
      }
      val cacheDir = scrobConfig.cacheDir.apply { mkdirs() }
      val datasetFile = File(cacheDir, "imdb_title_ratings.tsv.gz")
      val now = System.currentTimeMillis()
      val needsDownload = !datasetFile.exists() ||
        datasetFile.length() < 1024L ||
        (now - datasetFile.lastModified()) >= IMDB_DATASET_TTL_MS

      if (needsDownload) {
        val tmpFile = File(cacheDir, "imdb_title_ratings.tsv.gz.tmp")
        val downloaded = runCatching {
          val req = Request.Builder()
            .url(IMDB_RATINGS_DATASET_URL)
            .header("User-Agent", USER_AGENT)
            .get()
            .build()
          datasetHttpClient.newCall(req).execute().use { res ->
            if (!res.isSuccessful) return@use false
            val body = res.body ?: return@use false
            body.byteStream().use { input ->
              FileOutputStream(tmpFile).use { output ->
                input.copyTo(output, 64 * 1024)
              }
            }
            tmpFile.length() > 1024L
          }
        }.getOrElse {
          Timber.d(it, "Failed to download IMDb ratings dataset")
          false
        }
        if (downloaded) {
          if (datasetFile.exists()) datasetFile.delete()
          if (!tmpFile.renameTo(datasetFile)) {
            tmpFile.delete()
          }
        } else {
          tmpFile.delete()
        }
      }

      if (!datasetFile.exists() || datasetFile.length() < 1024L) return@withLock null
      val score = runCatching {
        GZIPInputStream(FileInputStream(datasetFile)).use { gz ->
          parseImdbRatingFromTsvStream(gz, cleanId)
        }
      }.onFailure {
        Timber.d(it, "Failed to parse IMDb dataset for $cleanId")
      }.getOrNull()

      imdbDatasetMemCache[cleanId] = score?.trim().orEmpty()
      score?.takeIf { it.isNotBlank() }
    }
  }

  private fun fetchOmdbDetail(imdbId: String, cleanTitle: String, year: Int): OmdbDetail? {
    if (!isOmdbAvailable()) return null
    val apiKey = scrobConfig.omdbApiKey
    val url = if (imdbId.isNotBlank()) {
      "https://www.omdbapi.com/?i=${encode(imdbId)}&apikey=${encode(apiKey)}"
    } else {
      if (year <= 1900) return null
      "https://www.omdbapi.com/?t=${encode(cleanTitle)}&y=$year&apikey=${encode(apiKey)}"
    }
    val raw = httpGetOmdb(url) ?: return null
    val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return null
    if (obj.optString("Response") != "True") return null
    val fetchedTitle = obj.optString("Title")
    if (imdbId.isBlank() && normalizeTitle(fetchedTitle) != normalizeTitle(cleanTitle)) return null

    var critic = ""
    val ratings = obj.optJSONArray("Ratings")
    if (ratings != null) {
      for (i in 0 until ratings.length()) {
        val r = ratings.optJSONObject(i) ?: continue
        if (r.optString("Source").equals("Rotten Tomatoes", ignoreCase = true)) {
          critic = r.optString("Value").replace("%", "").trim()
        }
      }
    }

    val releasedRaw = obj.optString("Released").takeIf { it != "N/A" }.orEmpty()
    val releasedIso = parseLocalDate(releasedRaw)?.toString().orEmpty()
    return OmdbDetail(
      imdbId = obj.optString("imdbID").takeIf { it != "N/A" }.orEmpty(),
      poster = obj.optString("Poster").takeIf { it != "N/A" }.orEmpty(),
      plot = obj.optString("Plot").takeIf { it != "N/A" }.orEmpty(),
      releaseDate = releasedIso,
      genre = obj.optString("Genre").takeIf { it != "N/A" }?.split(",")?.firstOrNull()?.trim().orEmpty(),
      criticFallback = if (critic.isNotBlank()) "$critic%" else "",
      imdbRating = obj.optString("imdbRating").takeIf { it.isNotBlank() && it != "N/A" }.orEmpty(),
      metascore = obj.optString("Metascore").takeIf { it.isNotBlank() && it != "N/A" }.orEmpty(),
    )
  }

  // ---- Rotten Tomatoes Popcornmeter + Release Info ----

  internal data class RtScrapeResult(
    val url: String = "",
    val audienceScore: String = "",
    val criticScore: String = "",
    val theatricalDate: String = "",
    val streamingDate: String = "",
    val isNetflix: Boolean = false,
    val isStreamingFirst: Boolean = false,
  )

  internal fun buildRtSlugCandidates(
    cleanTitle: String,
    year: Int,
    prefix: String = "m",
  ): List<String> {
    val lower = cleanTitle.lowercase(Locale.US).replace("&", "and")
    val slugNoApos = lower
      .replace(Regex("['\u2018\u2019]"), "")
      .replace(Regex("[^a-z0-9]+"), "_")
      .trim('_')
    val slugWithUnderscore = lower
      .replace(Regex("[^a-z0-9]+"), "_")
      .trim('_')
    val base = "https://www.rottentomatoes.com/$prefix"
    return buildList {
      if (slugNoApos.isNotEmpty()) {
        if (year > 1900) add("$base/${slugNoApos}_$year")
        add("$base/$slugNoApos")
      }
      if (slugWithUnderscore.isNotEmpty() && slugWithUnderscore != slugNoApos) {
        if (year > 1900) add("$base/${slugWithUnderscore}_$year")
        add("$base/$slugWithUnderscore")
      }
    }.distinct()
  }

  internal fun findMatchingRtSearchUrl(
    searchHtml: String,
    cleanTitle: String,
    year: Int,
    mediaPrefix: String = "m",
  ): String? {
    val rowBlockRegex = Regex(
      """<search-page-media-row([^>]*)>(.*?)</search-page-media-row>""",
      setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    val yearAttrRegex = Regex("""release-?year="(\d{0,4})"""", RegexOption.IGNORE_CASE)
    val titleAnchorRegex = Regex(
      """<a[^>]*href="(https://www\.rottentomatoes\.com/$mediaPrefix/[^"]+)"[^>]*(?:slot="title"|data-qa="info-name")[^>]*>(.*?)</a>""",
      setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    val anyAnchorRegex = Regex(
      """<a[^>]*href="(https://www\.rottentomatoes\.com/$mediaPrefix/[^"]+)"[^>]*>(.*?)</a>""",
      setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )

    val normTarget = normalizeTitle(cleanTitle)
    val normTargetNoApos = normalizeTitle(cleanTitle.replace(Regex("['\u2018\u2019]"), ""))

    for (rowMatch in rowBlockRegex.findAll(searchHtml)) {
      val attrs = rowMatch.groupValues[1]
      val body = rowMatch.groupValues[2]
      val y = yearAttrRegex.find(attrs)?.groupValues?.getOrNull(1)?.toIntOrNull()

      val anchor = titleAnchorRegex.find(body)
        ?: anyAnchorRegex.findAll(body).lastOrNull { m ->
          unescapeHtml(m.groupValues[2].replace(Regex("<[^>]+>"), "")).isNotBlank()
        }
        ?: continue

      val href = anchor.groupValues[1].trim()
      val rawText = anchor.groupValues[2].replace(Regex("<[^>]+>"), " ")
      val anchorTitle = unescapeHtml(rawText).replace(Regex("\\s+"), " ").trim()
      val normAnchor = normalizeTitle(anchorTitle)
      val normAnchorNoApos = normalizeTitle(anchorTitle.replace(Regex("['\u2018\u2019]"), ""))

      val titleMatches = normAnchor == normTarget ||
        normAnchorNoApos == normTargetNoApos ||
        normAnchor == normTargetNoApos
      val yearMatches = year <= 0 || y == null || kotlin.math.abs(y - year) <= 1
      if (titleMatches && yearMatches) {
        return href
      }
    }
    return null
  }

  private fun scrapeRottenTomatoes(
    cleanTitle: String,
    year: Int,
    client: OkHttpClient = httpClient,
  ): RtScrapeResult? {
    val candidateUrls = buildRtSlugCandidates(cleanTitle, year, prefix = "m")
    var bestFallback: RtScrapeResult? = null
    val tried = HashSet<String>()

    for (url in candidateUrls) {
      if (!tried.add(url)) continue
      val html = httpGet(url, client = client) ?: continue
      val parsed = parseRtHtml(url, html, year) ?: continue
      if (parsed.audienceScore.isNotBlank()) {
        return parsed
      }
      if (bestFallback == null || (bestFallback.criticScore.isBlank() && parsed.criticScore.isNotBlank())) {
        bestFallback = parsed
      }
    }

    // Fallback: search RT
    val searchHtml = httpGet("https://www.rottentomatoes.com/search?search=${encode(cleanTitle)}", client = client)
      ?: return bestFallback
    val foundUrl = findMatchingRtSearchUrl(searchHtml, cleanTitle, year, mediaPrefix = "m")
      ?: return bestFallback
    if (!tried.add(foundUrl)) return bestFallback
    val html = httpGet(foundUrl, client = client) ?: return bestFallback
    val parsed = parseRtHtml(foundUrl, html, year)
    return if (parsed != null && parsed.audienceScore.isNotBlank()) parsed else (bestFallback ?: parsed)
  }

  internal fun parseRtHtml(url: String, html: String, targetYear: Int): RtScrapeResult? {
    if (!html.contains("media-scorecard-json", ignoreCase = true) &&
      !html.contains("score-board", ignoreCase = true)
    ) {
      return null
    }

    val theatrical = extractRtInfoField(html, "Release Date \\(Theaters\\)")
    val streaming = extractRtInfoField(html, "Release Date \\(Streaming\\)")
    val parsedTheatrical = parseLocalDate(theatrical)
    val parsedStreaming = parseLocalDate(streaming)

    val pageYear =
      Regex("""releaseYear"?\s*:\s*"?((?:19|20)\d{2})""").find(html)?.groupValues?.getOrNull(1)?.toIntOrNull()
        ?: Regex(""""dateCreated"\s*:\s*"((?:19|20)\d{2})""").find(html)?.groupValues?.getOrNull(1)?.toIntOrNull()
        ?: Regex(
          """<rt-text[^>]*slot="metadata-prop"[^>]*>(.*?)</rt-text>""",
          setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
        )
          .findAll(html)
          .mapNotNull { m -> Regex("""\b((?:19|20)\d{2})\b""").find(m.groupValues[1])?.groupValues?.getOrNull(1)?.toIntOrNull() }
          .firstOrNull()
        ?: parsedTheatrical?.year
        ?: parsedStreaming?.year?.takeIf { parsedTheatrical == null }

    if (targetYear > 1900) {
      if (pageYear != null && kotlin.math.abs(pageYear - targetYear) > 1) return null
      if (pageYear == null && !url.endsWith("_$targetYear") && targetYear >= LocalDate.now().year) return null
    }

    var audience = ""
    var critic = ""
    val scorecardMatch = Regex(
      """<script[^>]*id="media-scorecard-json"[^>]*>(.*?)</script>""",
      setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    ).find(html)
    if (scorecardMatch != null) {
      runCatching {
        val json = JSONObject(scorecardMatch.groupValues[1])
        val audObj = json.optJSONObject("audienceScore")
        val critObj = json.optJSONObject("criticsScore")
        val audRaw = audObj?.optString("scorePercent").orEmpty().ifBlank { audObj?.optString("score").orEmpty() }.trim()
        val critRaw = critObj?.optString("scorePercent").orEmpty().ifBlank { critObj?.optString("score").orEmpty() }.trim()
        if (audRaw.isNotEmpty()) audience = "${audRaw.trimEnd('%')}%"
        if (critRaw.isNotEmpty()) critic = "${critRaw.trimEnd('%')}%"
      }
    }

    if (audience.isEmpty()) {
      Regex("""audiencescore="(\d+)"""", RegexOption.IGNORE_CASE)
        .find(html)?.groupValues?.getOrNull(1)?.let { audience = "$it%" }
    }

    val distributor = extractRtInfoField(html, "(?:Distributor|Production Co|Original Network)")
    val netflixMentioned = distributor.contains("netflix", ignoreCase = true)
    val hasTheatricalWindow = parsedTheatrical != null && parsedStreaming != null && parsedStreaming.isAfter(parsedTheatrical)
    val streamingFirst = !hasTheatricalWindow && (
      STREAMING_FIRST_DISTRIBUTORS.any { distributor.contains(it, ignoreCase = true) } ||
        (parsedStreaming != null && parsedTheatrical == null)
    )

    return RtScrapeResult(
      url = url,
      audienceScore = audience,
      criticScore = critic,
      theatricalDate = parsedTheatrical?.toString().orEmpty(),
      streamingDate = parsedStreaming?.toString().orEmpty(),
      isNetflix = netflixMentioned,
      isStreamingFirst = streamingFirst,
    )
  }

  private fun extractRtInfoField(html: String, labelPattern: String): String {
    val modern = Regex(
      """<dt[^>]*>\s*$labelPattern\s*</dt>\s*<dd[^>]*>(.*?)</dd>""",
      setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    ).find(html)
    val raw = modern?.groupValues?.getOrNull(1)
      ?: Regex(
        """$labelPattern.*?</rt-text>\s*.*?<rt-text[^>]*>(.*?)</rt-text>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
      ).find(html)?.groupValues?.getOrNull(1)
      ?: return ""
    return raw.replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()
  }

  // ---- DVDsReleaseDates PVOD Calendar ----

  private fun getOrFetchVodCalendar(): Map<String, String> {
    val now = System.currentTimeMillis()
    if (vodCalendarCache.isNotEmpty() && now - vodCalendarFetchedAt < CACHE_TTL_MS) {
      return vodCalendarCache
    }
    val html = httpGet("https://www.dvdsreleasedates.com/digital-releases/") ?: return vodCalendarCache
    val parsed = LinkedHashMap<String, String>()
    var currentDate = ""
    val tokenRegex = Regex(
      """(<td[^>]*class="reldate"[^>]*>(.*?)</td>|<td[^>]*class="dvdcell"[^>]*>(.*?)</td>)""",
      setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    for (m in tokenRegex.findAll(html)) {
      val dateRaw = m.groupValues[2].replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()
      val cellHtml = m.groupValues[3]
      if (dateRaw.isNotBlank()) {
        val isEstimatedSection = dateRaw.contains("estimated", ignoreCase = true) || dateRaw.contains("est.", ignoreCase = true)
        currentDate = if (isEstimatedSection) "" else (parseLocalDate(dateRaw)?.let(::formatHumanDate) ?: dateRaw)
      } else if (cellHtml.isNotBlank() && currentDate.isNotBlank()) {
        if (cellHtml.contains("estimated", ignoreCase = true)) continue
        val titleRaw = Regex("""<a[^>]*>(.*?)</a>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
          .find(cellHtml)
          ?.groupValues
          ?.getOrNull(1)
          ?.replace(Regex("<[^>]+>"), " ")
          ?.replace(Regex("\\s+"), " ")
          ?.trim()
          .orEmpty()
        if (titleRaw.isNotBlank()) {
          parsed.putIfAbsent(normalizeTitle(titleRaw), currentDate)
        }
      }
    }
    if (parsed.isNotEmpty()) {
      vodCalendarCache = parsed
      vodCalendarFetchedAt = now
    }
    return vodCalendarCache
  }

  // ---- Public Database Vetting (TMDB Keywords + Wikipedia Categories + Wikidata) ----

  internal fun parseTmdbChristmasKeywords(json: String): Boolean {
    val keywords = runCatching { JSONObject(json).optJSONArray("keywords") }.getOrNull() ?: return false
    for (i in 0 until keywords.length()) {
      val obj = keywords.optJSONObject(i) ?: continue
      val name = obj.optString("name", "")
      if (isTmdbChristmasKeyword(name)) {
        return true
      }
    }
    return false
  }

  fun fetchTmdbChristmasFlag(tmdbId: Long): Boolean? {
    if (tmdbId <= 0L) return null
    val token = scrobConfig.tmdbApiKey.trim()
    if (token.isEmpty()) return null
    val url = "https://api.themoviedb.org/3/movie/$tmdbId/keywords"
    val req = Request.Builder()
      .url(url)
      .header("Authorization", "Bearer $token")
      .header("Accept", "application/json")
      .header("User-Agent", USER_AGENT)
      .build()
    return runCatching {
      scoresHttpClient.newCall(req).execute().use { resp ->
        if (!resp.isSuccessful) return@use null
        val body = resp.body?.string().orEmpty()
        if (body.isBlank()) return@use null
        parseTmdbChristmasKeywords(body)
      }
    }.getOrNull()
  }

  fun fetchWikipediaChristmasFlag(
    cleanTitle: String,
    year: Int,
  ): Boolean? {
    if (cleanTitle.isBlank()) return null
    val candidates = buildList {
      if (year > 1900) add("$cleanTitle ($year film)")
      add("$cleanTitle (film)")
      add(cleanTitle)
    }
    for (candidate in candidates) {
      val url = "https://en.wikipedia.org/w/api.php?action=query&prop=categories&cllimit=200&redirects=1&format=json&titles=${encode(candidate)}"
      val raw = httpGet(url, client = scoresHttpClient) ?: continue
      val parsed = runCatching {
        val pages = JSONObject(raw).optJSONObject("query")?.optJSONObject("pages") ?: return@runCatching null
        val keys = pages.keys()
        if (!keys.hasNext()) return@runCatching null
        val pageId = keys.next()
        if (pageId == "-1") return@runCatching null
        val page = pages.optJSONObject(pageId) ?: return@runCatching null
        val categories = page.optJSONArray("categories") ?: return@runCatching null
        val titles = (0 until categories.length()).mapNotNull { idx ->
          categories.optJSONObject(idx)?.optString("title")?.removePrefix("Category:")
        }
        val isFilmPage = titles.any { it.contains("film", ignoreCase = true) }
        if (!isFilmPage) return@runCatching null
        titles.any(::isWikipediaChristmasCategory)
      }.getOrNull()
      if (parsed != null) return parsed
    }
    return null
  }

  suspend fun vetChristmasFromPublicDbs(
    tmdbId: Long,
    imdbId: String,
    title: String = "",
    year: Int = 0,
  ): Boolean? = withContext(Dispatchers.IO) {
    // Prefer TMDB Keywords (authoritative, no aggressive rate-limiting).
    val tmdb = if (tmdbId > 0L) fetchTmdbChristmasFlag(tmdbId) else null
    if (tmdb != null) return@withContext tmdb
    // Fallback to Wikipedia curated film categories if TMDB key/ID unavailable.
    val cleanTitle = title.replace(Regex("\\s*\\(\\d{4}\\)\\s*$"), "").trim()
    val wiki = if (cleanTitle.isNotBlank()) fetchWikipediaChristmasFlag(cleanTitle, year) else null
    if (wiki != null) return@withContext wiki
    val wd = if (imdbId.isNotBlank()) queryWikidataSignals(imdbId) else null
    wd?.isChristmas
  }

  fun isMovieChristmasFromCache(
    cacheMap: Map<String, JSONObject>,
    tmdbId: Long,
    imdbId: String,
    title: String,
    year: Int,
    plot: String,
    genres: List<String>,
  ): Boolean {
    val key = cacheKeyFor(tmdbId, imdbId, title, year)
    val vetted = scrobConfig.getChristmasVetMap()[key]
    if (vetted != null) {
      return vetted
    }
    val cachedPlot = cacheMap[key]?.optString("plot").orEmpty().ifBlank { plot }
    return isChristmasText(title, cachedPlot, genres)
  }

  private data class WikidataSignals(
    val isNetflix: Boolean = false,
    val isTimeTravel: Boolean = false,
    val isChristmas: Boolean = false,
  )

  private fun queryWikidataSignals(imdbId: String): WikidataSignals? {
    val sparql = """
      SELECT ?distLabel ?netLabel ?genre ?genreLabel ?subject ?subjectLabel WHERE {
        ?film wdt:P345 "$imdbId" .
        OPTIONAL { ?film wdt:P750 ?dist . }
        OPTIONAL { ?film wdt:P449 ?net . }
        OPTIONAL { ?film wdt:P136 ?genre . }
        OPTIONAL { ?film wdt:P921 ?subject . }
        SERVICE wikibase:label { bd:serviceParam wikibase:language "en". }
      } LIMIT 30
    """.trimIndent()
    val url = "https://query.wikidata.org/sparql?format=json&query=${encode(sparql)}"
    val raw = httpGet(url, accept = "application/sparql-results+json") ?: return null
    return runCatching {
      val bindings = JSONObject(raw).getJSONObject("results").getJSONArray("bindings")
      var netflix = false
      var timeTravel = false
      var christmas = false
      for (i in 0 until bindings.length()) {
        val row = bindings.optJSONObject(i) ?: continue
        val dist = row.optJSONObject("distLabel")?.optString("value").orEmpty()
        val net = row.optJSONObject("netLabel")?.optString("value").orEmpty()
        val genreUri = row.optJSONObject("genre")?.optString("value").orEmpty()
        val subjectUri = row.optJSONObject("subject")?.optString("value").orEmpty()
        val genreLabel = row.optJSONObject("genreLabel")?.optString("value").orEmpty()
        val subjectLabel = row.optJSONObject("subjectLabel")?.optString("value").orEmpty()
        if (dist.contains("netflix", true) || net.contains("netflix", true)) netflix = true
        if (TIME_TRAVEL_QIDS.any { genreUri.endsWith(it) || subjectUri.endsWith(it) } ||
          genreLabel.contains("time travel", true) ||
          subjectLabel.contains("time travel", true) ||
          subjectLabel.contains("time loop", true)
        ) {
          timeTravel = true
        }
        if (CHRISTMAS_QIDS.any { genreUri.endsWith(it) || subjectUri.endsWith(it) } ||
          genreLabel.contains("christmas", true) ||
          subjectLabel.contains("christmas", true) ||
          genreLabel.contains("hanukkah", true) ||
          subjectLabel.contains("hanukkah", true) ||
          genreLabel.contains("chanukah", true) ||
          subjectLabel.contains("chanukah", true) ||
          genreLabel.contains("kwanzaa", true) ||
          subjectLabel.contains("kwanzaa", true) ||
          genreLabel.contains("holiday film", true)
        ) {
          christmas = true
        }
      }
      WikidataSignals(isNetflix = netflix, isTimeTravel = timeTravel, isChristmas = christmas)
    }.getOrNull()
  }

  // ---- Wikipedia Plot Summary ----

  private fun fetchWikipediaSummary(cleanTitle: String, year: Int): String? {
    val candidates = buildList {
      if (year > 1900) add("$cleanTitle ($year film)")
      add("$cleanTitle (film)")
      add(cleanTitle)
    }
    for (candidate in candidates) {
      val slug = encode(candidate.replace(' ', '_')).replace("%2F", "/")
      val raw = httpGet("https://en.wikipedia.org/api/rest_v1/page/summary/$slug") ?: continue
      val extract = runCatching {
        val obj = JSONObject(raw)
        if (obj.optString("type") == "disambiguation") return@runCatching ""
        val text = obj.optString("extract").trim()
        if (text.length < 30) "" else text
      }.getOrDefault("")
      if (extract.isNotEmpty()) return extract
    }
    return null
  }

  private fun decodeCached(
    obj: JSONObject,
    tmdbId: Long,
    imdbId: String,
    title: String,
    year: Int,
    plotHint: String,
    posterHint: String,
    christmasVetMap: Map<String, Boolean> = scrobConfig.getChristmasVetMap(),
  ): EnrichedMovieMetadata {
    val cachedVersion = obj.optInt("v", 1)
    val resolvedYear = obj.optInt("year", year).let { if (it > 0) it else year }
    val relRaw = obj.optString("releaseDate")
    val rawVod = obj.optString("vodDate")
    val today = LocalDate.now()
    val relLocal = parseLocalDate(relRaw)
    val vodLocal = parseLocalDate(rawVod)
    val effectiveYear = resolvedYear.takeIf { it > 1900 } ?: relLocal?.year ?: 0
    val isFutureMismatchedDates = effectiveYear > today.year && (
      (relLocal != null && relLocal.year < effectiveYear) ||
        (vodLocal != null && vodLocal.year < effectiveYear)
      )
    val safeRelRaw = if (effectiveYear > today.year && relLocal != null && relLocal.year < effectiveYear) "" else relRaw
    val isCatalog = (effectiveYear in 1900..(today.year - 2)) ||
      (!isFutureMismatchedDates && relLocal != null && ChronoUnit.DAYS.between(relLocal, today) > CATALOG_CUTOFF_DAYS) ||
      (!isFutureMismatchedDates && relLocal != null && vodLocal != null && ChronoUnit.DAYS.between(relLocal, vodLocal) > CATALOG_CUTOFF_DAYS)

    val isInvalidVod = vodLocal != null && (
      (effectiveYear > 1900 && kotlin.math.abs(vodLocal.year - effectiveYear) > 1) ||
        (effectiveYear > today.year && vodLocal.year < effectiveYear) ||
        (relLocal != null && ChronoUnit.DAYS.between(vodLocal, relLocal) > 30)
      )

    val cleanVod = if (isCatalog || isInvalidVod) "" else rawVod
    val cleanNetflix = if (cachedVersion < CURRENT_CACHE_VERSION && isCatalog) false else obj.optBoolean("isNetflix")
    val hasTheatricalWindow = relLocal != null && vodLocal != null && !isInvalidVod && vodLocal.isAfter(relLocal)
    val cleanStreamingFirst = !isCatalog && !isInvalidVod && !hasTheatricalWindow && obj.optBoolean("isStreamingFirst")
    val cleanRtScore = if (isInvalidVod || isFutureMismatchedDates) "" else obj.optString("rtAudienceScore")
    val cleanRtUrl = if (isInvalidVod || isFutureMismatchedDates) "" else obj.optString("rtUrl")
    val stage = classifyLifecycleStage(
      theatricalRaw = safeRelRaw,
      streamingRaw = cleanVod,
      isStreamingFirst = cleanStreamingFirst,
      year = effectiveYear,
      today = today,
    )
    val cleanNotes = when {
      cleanNetflix -> "Netflix"
      (stage == LifecycleStage.IN_THEATERS || stage == LifecycleStage.COMING_SOON) && cleanVod.isNotBlank() -> "VOD: $cleanVod"
      else -> ""
    }
    val resolvedPlot = obj.optString("plot").ifBlank { plotHint }
    val vetKey = cacheKeyFor(obj.optLong("tmdbId", tmdbId), obj.optString("imdbId", imdbId), title, resolvedYear)
    val vettedChristmas = christmasVetMap[vetKey]
    return EnrichedMovieMetadata(
      tmdbId = obj.optLong("tmdbId", tmdbId),
      imdbId = obj.optString("imdbId", imdbId),
      title = title,
      year = resolvedYear,
      releaseDate = safeRelRaw,
      vodDate = cleanVod,
      rtAudienceScore = cleanRtScore,
      rtUrl = cleanRtUrl,
      imdbScore = obj.optString("imdbScore"),
      tmdbScore = obj.optString("tmdbScore"),
      metascore = obj.optString("metascore"),
      isNetflix = cleanNetflix,
      isStreamingFirst = cleanStreamingFirst,
      isTimeTravel = obj.optBoolean("isTimeTravel"),
      isChristmas = vettedChristmas ?: isChristmasText(title, resolvedPlot),
      christmasVetted = vettedChristmas != null,
      genre = obj.optString("genre"),
      plot = resolvedPlot,
      posterUrl = obj.optString("posterUrl").ifBlank { posterHint },
      stage = stage,
      notes = cleanNotes,
    )
  }

  fun encodeCached(m: EnrichedMovieMetadata): JSONObject =
    JSONObject()
      .put("v", CURRENT_CACHE_VERSION)
      .put("updatedAt", System.currentTimeMillis())
      .put("tmdbId", m.tmdbId)
      .put("imdbId", m.imdbId)
      .put("year", m.year)
      .put("releaseDate", m.releaseDate)
      .put("vodDate", m.vodDate)
      .put("rtAudienceScore", m.rtAudienceScore)
      .put("rtUrl", m.rtUrl)
      .put("imdbScore", m.imdbScore)
      .put("tmdbScore", m.tmdbScore)
      .put("metascore", m.metascore)
      .put("isNetflix", m.isNetflix)
      .put("isStreamingFirst", m.isStreamingFirst)
      .put("isTimeTravel", m.isTimeTravel)
      .put("isChristmas", m.isChristmas)
      .put("christmasVetted", m.christmasVetted)
      .put("genre", m.genre)
      .put("plot", m.plot)
      .put("posterUrl", m.posterUrl)
      .put("stage", m.stage.name)
      .put("notes", m.notes)

  private fun httpGetOmdb(
    url: String,
    client: OkHttpClient = scoresHttpClient,
  ): String? {
    return try {
      val req = Request.Builder()
        .url(url)
        .header("User-Agent", USER_AGENT)
        .get()
        .build()
      client.newCall(req).execute().use { res ->
        val body = res.body?.string()
        if (res.code == 401 || res.code == 429 ||
          body?.contains("Request limit reached", ignoreCase = true) == true ||
          body?.contains("Invalid API key", ignoreCase = true) == true
        ) {
          omdbRateLimitedUntilMs = System.currentTimeMillis() + OMDB_RATE_LIMIT_COOLDOWN_MS
          return null
        }
        if (!res.isSuccessful) null else body
      }
    } catch (t: Throwable) {
      Timber.d(t, "OMDb fetch failed for $url")
      null
    }
  }

  private fun httpGet(
    url: String,
    accept: String? = null,
    client: OkHttpClient = httpClient,
  ): String? {
    return try {
      val req = Request.Builder()
        .url(url)
        .header("User-Agent", USER_AGENT)
        .apply { if (accept != null) header("Accept", accept) }
        .get()
        .build()
      client.newCall(req).execute().use { res ->
        if (!res.isSuccessful) null else res.body?.string()
      }
    } catch (t: Throwable) {
      Timber.d(t, "Metadata fetch failed for $url")
      null
    }
  }

  private fun encode(raw: String): String = URLEncoder.encode(raw, "UTF-8").replace("+", "%20")
}
