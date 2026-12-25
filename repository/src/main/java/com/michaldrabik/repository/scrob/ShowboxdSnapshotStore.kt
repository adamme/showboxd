package com.michaldrabik.repository.scrob

import com.michaldrabik.data_remote.scrob.model.EnrichedMovieMetadata
import com.michaldrabik.data_remote.scrob.model.LifecycleStage
import com.michaldrabik.data_remote.scrob.model.MoviePriority
import com.michaldrabik.ui_model.IdImdb
import com.michaldrabik.ui_model.IdSlug
import com.michaldrabik.ui_model.IdTmdb
import com.michaldrabik.ui_model.IdTrakt
import com.michaldrabik.ui_model.IdTvRage
import com.michaldrabik.ui_model.IdTvdb
import com.michaldrabik.ui_model.Ids
import com.michaldrabik.ui_model.Movie
import com.michaldrabik.ui_model.MovieStatus
import com.michaldrabik.ui_model.Season
import com.michaldrabik.ui_model.Show
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

import java.util.concurrent.atomic.AtomicBoolean

object ShowboxdSnapshotStore {
  private const val DIARY_MAGIC = 0x53425844 // "SBXD"
  private const val MOVIES_MAGIC = 0x5342584D // "SBXM"
  private const val VERSION = 6

  private val diaryLock = Any()
  private val moviesLock = Any()
  private val preloadStarted = AtomicBoolean(false)

  @Volatile private var preloadedDiary: List<DiaryEntry>? = null
  @Volatile private var preloadedMovies: List<WatchlistMovieEntry>? = null

  private fun snapshotDir(cacheDir: File): File {
    val appRoot = cacheDir.parentFile ?: cacheDir
    return File(appRoot, "files/ui_snapshots").apply { mkdirs() }
  }

  fun preloadAsync(filesDir: File, onDiaryLoaded: ((List<DiaryEntry>) -> Unit)? = null) {
    if (!preloadStarted.compareAndSet(false, true)) return
    val fakeCacheDir = File(filesDir.parentFile ?: filesDir, "cache")
    Thread({
      val diary = readDiaryEntriesFromDisk(fakeCacheDir)
      if (diary != null) {
        preloadedDiary = diary
        onDiaryLoaded?.invoke(diary)
      }
      val movies = readWatchlistMoviesFromDisk(fakeCacheDir)
      if (movies != null) {
        preloadedMovies = movies
      }
    }, "sbx-diary-snap").apply {
      isDaemon = true
      priority = Thread.NORM_PRIORITY + 2
      start()
    }
  }

  fun readDiaryEntries(cacheDir: File): List<DiaryEntry>? {
    preloadedDiary?.let {
      preloadedDiary = null
      return it
    }
    return readDiaryEntriesFromDisk(cacheDir)
  }

  private fun readDiaryEntriesFromDisk(cacheDir: File): List<DiaryEntry>? {
    val file = File(snapshotDir(cacheDir), "diary_entries_v1.bin")
    if (!file.exists() || file.length() < 12L) return null
    return runCatching {
      DataInputStream(BufferedInputStream(FileInputStream(file), 64 * 1024)).use { inp ->
        if (inp.readInt() != DIARY_MAGIC) return null
        if (inp.readInt() != VERSION) return null
        val zoneId = runCatching { ZoneId.of(readStr(inp)) }.getOrDefault(ZoneId.systemDefault())
        val count = inp.readInt()
        if (count < 0 || count > 50_000) return null
        val out = ArrayList<DiaryEntry>(count)
        repeat(count) {
          val id = readStr(inp)
          val isMovie = inp.readBoolean()
          val title = readStr(inp)
          val subtitle = readStr(inp)
          val year = inp.readInt()
          val watchedMs = inp.readLong()
          val watchedAt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(watchedMs), zoneId)
          val rawStars = inp.readFloat()
          val ratingStars = if (rawStars.isNaN()) null else rawStars
          val isHearted = inp.readBoolean()
          val posterUrl = readStr(inp)
          val rawSeriesAvg = inp.readFloat()
          val seriesAvg = if (rawSeriesAvg.isNaN()) null else rawSeriesAvg
          val audienceScore = readNullableStr(inp)

          if (isMovie) {
            val traktId = inp.readLong()
            val tmdbId = inp.readLong()
            val imdbId = readStr(inp)
            val movie = Movie.EMPTY.copy(
              ids = Ids.EMPTY.copy(
                trakt = IdTrakt(traktId),
                tmdb = IdTmdb(tmdbId),
                imdb = IdImdb(imdbId),
              ),
              title = title,
              year = year,
            )
            out.add(
              DiaryEntry(
                id = id,
                type = DiaryEntryType.MOVIE,
                title = title,
                subtitle = subtitle,
                year = year,
                watchedAt = watchedAt,
                ratingStars = ratingStars,
                isHearted = isHearted,
                posterUrl = posterUrl,
                movie = movie,
                seriesAverageStars = seriesAvg,
                audienceScore = audienceScore,
              ),
            )
          } else {
            val showTraktId = inp.readLong()
            val showTmdbId = inp.readLong()
            val showImdbId = readStr(inp)
            val showTitle = readStr(inp)
            val seasonNumber = inp.readInt()
            val seasonTraktId = inp.readLong()
            val show = Show.EMPTY.copy(
              ids = Ids.EMPTY.copy(
                trakt = IdTrakt(showTraktId),
                tmdb = IdTmdb(showTmdbId),
                imdb = IdImdb(showImdbId),
              ),
              title = showTitle,
              year = year,
            )
            val season = Season.EMPTY.copy(
              ids = Ids.EMPTY.copy(trakt = IdTrakt(seasonTraktId)),
              number = seasonNumber,
            )
            out.add(
              DiaryEntry(
                id = id,
                type = DiaryEntryType.SEASON,
                title = title,
                subtitle = subtitle,
                year = year,
                watchedAt = watchedAt,
                ratingStars = ratingStars,
                isHearted = isHearted,
                posterUrl = posterUrl,
                show = show,
                seasonNumber = seasonNumber,
                season = season,
                seriesAverageStars = seriesAvg,
                audienceScore = audienceScore,
              ),
            )
          }
        }
        out
      }
    }.getOrNull()
  }

  fun writeDiaryEntries(cacheDir: File, entries: List<DiaryEntry>) {
    synchronized(diaryLock) {
      runCatching {
        val dir = snapshotDir(cacheDir)
        val target = File(dir, "diary_entries_v1.bin")
        val tmp = File(dir, "diary_entries_v1.bin.tmp")
        val zoneId = entries.firstOrNull()?.watchedAt?.zone?.id ?: ZoneId.systemDefault().id
        DataOutputStream(BufferedOutputStream(FileOutputStream(tmp), 64 * 1024)).use { out ->
          out.writeInt(DIARY_MAGIC)
          out.writeInt(VERSION)
          writeStr(out, zoneId)
          out.writeInt(entries.size)
          for (e in entries) {
            writeStr(out, e.id)
            val isMovie = e.type == DiaryEntryType.MOVIE
            out.writeBoolean(isMovie)
            writeStr(out, e.title)
            writeStr(out, e.subtitle)
            out.writeInt(e.year)
            out.writeLong(e.watchedAt.toInstant().toEpochMilli())
            out.writeFloat(e.ratingStars ?: Float.NaN)
            out.writeBoolean(e.isHearted)
            writeStr(out, e.posterUrl)
            out.writeFloat(e.seriesAverageStars ?: Float.NaN)
            writeNullableStr(out, e.audienceScore)
            if (isMovie) {
              out.writeLong(e.movie?.traktId ?: 0L)
              out.writeLong(e.movie?.ids?.tmdb?.id ?: 0L)
              writeStr(out, e.movie?.ids?.imdb?.id.orEmpty())
            } else {
              out.writeLong(e.show?.traktId ?: 0L)
              out.writeLong(e.show?.ids?.tmdb?.id ?: 0L)
              writeStr(out, e.show?.ids?.imdb?.id.orEmpty())
              writeStr(out, e.show?.title.orEmpty())
              out.writeInt(e.seasonNumber ?: e.season?.number ?: 1)
              out.writeLong(e.season?.ids?.trakt?.id ?: 0L)
            }
          }
          out.flush()
        }
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) tmp.delete()
      }
    }
  }

  fun readWatchlistMovies(cacheDir: File): List<WatchlistMovieEntry>? {
    preloadedMovies?.let {
      preloadedMovies = null
      return it
    }
    return readWatchlistMoviesFromDisk(cacheDir)
  }

  private fun readWatchlistMoviesFromDisk(cacheDir: File): List<WatchlistMovieEntry>? {
    val file = File(snapshotDir(cacheDir), "watchlist_movies_v1.bin")
    if (!file.exists() || file.length() < 12L) return null
    return runCatching {
      DataInputStream(BufferedInputStream(FileInputStream(file), 64 * 1024)).use { inp ->
        if (inp.readInt() != MOVIES_MAGIC) return null
        if (inp.readInt() != VERSION) return null
        val count = inp.readInt()
        if (count < 0 || count > 50_000) return null
        val out = ArrayList<WatchlistMovieEntry>(count)
        repeat(count) {
          val movie = readMovie(inp)
          val priority = runCatching { MoviePriority.valueOf(readStr(inp)) }.getOrDefault(MoviePriority.UNPRIORITIZED)
          val isHearted = inp.readBoolean()
          val rawStars = inp.readFloat()
          val userRatingStars = if (rawStars.isNaN()) null else rawStars
          val isPinnedTop5 = inp.readBoolean()
          val enriched = readEnriched(inp)
          out.add(
            WatchlistMovieEntry(
              movie = movie,
              priority = priority,
              isHearted = isHearted,
              userRatingStars = userRatingStars,
              enriched = enriched,
              isPinnedTop5 = isPinnedTop5,
            ),
          )
        }
        out
      }
    }.getOrNull()
  }

  fun writeWatchlistMovies(cacheDir: File, entries: List<WatchlistMovieEntry>) {
    synchronized(moviesLock) {
      runCatching {
        val dir = snapshotDir(cacheDir)
        val target = File(dir, "watchlist_movies_v1.bin")
        val tmp = File(dir, "watchlist_movies_v1.bin.tmp")
        DataOutputStream(BufferedOutputStream(FileOutputStream(tmp), 64 * 1024)).use { out ->
          out.writeInt(MOVIES_MAGIC)
          out.writeInt(VERSION)
          out.writeInt(entries.size)
          for (entry in entries) {
            writeMovie(out, entry.movie)
            writeStr(out, entry.priority.name)
            out.writeBoolean(entry.isHearted)
            out.writeFloat(entry.userRatingStars ?: Float.NaN)
            out.writeBoolean(entry.isPinnedTop5)
            writeEnriched(out, entry.enriched)
          }
          out.flush()
        }
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) tmp.delete()
      }
    }
  }

  private fun writeMovie(out: DataOutputStream, m: Movie) {
    out.writeLong(m.ids.trakt.id)
    writeStr(out, m.ids.slug.id)
    out.writeLong(m.ids.tvdb.id)
    writeStr(out, m.ids.imdb.id)
    out.writeLong(m.ids.tmdb.id)
    out.writeLong(m.ids.tvrage.id)
    writeStr(out, m.title)
    out.writeInt(m.year)
    writeStr(out, m.overview)
    out.writeLong(m.released?.toEpochDay() ?: Long.MIN_VALUE)
    out.writeInt(m.runtime)
    writeStr(out, m.country)
    writeStr(out, m.trailer)
    writeStr(out, m.homepage)
    writeStr(out, m.language)
    writeStr(out, m.status.name)
    out.writeFloat(m.rating)
    out.writeLong(m.votes)
    out.writeLong(m.commentCount)
    out.writeInt(m.genres.size)
    m.genres.forEach { writeStr(out, it) }
    out.writeLong(m.updatedAt)
    out.writeLong(m.createdAt)
  }

  private fun readMovie(inp: DataInputStream): Movie {
    val ids = Ids(
      trakt = IdTrakt(inp.readLong()),
      slug = IdSlug(readStr(inp)),
      tvdb = IdTvdb(inp.readLong()),
      imdb = IdImdb(readStr(inp)),
      tmdb = IdTmdb(inp.readLong()),
      tvrage = IdTvRage(inp.readLong()),
    )
    val title = readStr(inp)
    val year = inp.readInt()
    val overview = readStr(inp)
    val epochDay = inp.readLong()
    val released = if (epochDay == Long.MIN_VALUE) null else LocalDate.ofEpochDay(epochDay)
    val runtime = inp.readInt()
    val country = readStr(inp)
    val trailer = readStr(inp)
    val homepage = readStr(inp)
    val language = readStr(inp)
    val status = runCatching { MovieStatus.valueOf(readStr(inp)) }.getOrDefault(MovieStatus.UNKNOWN)
    val rating = inp.readFloat()
    val votes = inp.readLong()
    val commentCount = inp.readLong()
    val genresSize = inp.readInt().coerceIn(0, 64)
    val genres = ArrayList<String>(genresSize)
    repeat(genresSize) { genres.add(readStr(inp)) }
    val updatedAt = inp.readLong()
    val createdAt = inp.readLong()
    return Movie(
      ids = ids,
      title = title,
      year = year,
      overview = overview,
      released = released,
      runtime = runtime,
      country = country,
      trailer = trailer,
      homepage = homepage,
      language = language,
      status = status,
      rating = rating,
      votes = votes,
      commentCount = commentCount,
      genres = genres,
      updatedAt = updatedAt,
      createdAt = createdAt,
    )
  }

  private fun writeEnriched(out: DataOutputStream, e: EnrichedMovieMetadata) {
    out.writeLong(e.tmdbId)
    writeStr(out, e.imdbId)
    writeStr(out, e.title)
    out.writeInt(e.year)
    writeStr(out, e.releaseDate)
    writeStr(out, e.vodDate)
    writeStr(out, e.rtAudienceScore)
    writeStr(out, e.rtUrl)
    writeStr(out, e.imdbScore)
    writeStr(out, e.tmdbScore)
    writeStr(out, e.metascore)
    out.writeBoolean(e.isNetflix)
    out.writeBoolean(e.isStreamingFirst)
    out.writeBoolean(e.isTimeTravel)
    out.writeBoolean(e.isChristmas)
    out.writeBoolean(e.christmasVetted)
    writeStr(out, e.genre)
    writeStr(out, e.plot)
    writeStr(out, e.posterUrl)
    writeStr(out, e.stage.name)
    writeStr(out, e.notes)
  }

  private fun readEnriched(inp: DataInputStream): EnrichedMovieMetadata =
    EnrichedMovieMetadata(
      tmdbId = inp.readLong(),
      imdbId = readStr(inp),
      title = readStr(inp),
      year = inp.readInt(),
      releaseDate = readStr(inp),
      vodDate = readStr(inp),
      rtAudienceScore = readStr(inp),
      rtUrl = readStr(inp),
      imdbScore = readStr(inp),
      tmdbScore = readStr(inp),
      metascore = readStr(inp),
      isNetflix = inp.readBoolean(),
      isStreamingFirst = inp.readBoolean(),
      isTimeTravel = inp.readBoolean(),
      isChristmas = inp.readBoolean(),
      christmasVetted = inp.readBoolean(),
      genre = readStr(inp),
      plot = readStr(inp),
      posterUrl = readStr(inp),
      stage = runCatching { LifecycleStage.valueOf(readStr(inp)) }.getOrDefault(LifecycleStage.AVAILABLE),
      notes = readStr(inp),
    )

  private fun writeNullableStr(out: DataOutputStream, value: String?) {
    if (value == null) {
      out.writeInt(-1)
    } else {
      writeStr(out, value)
    }
  }

  private fun readNullableStr(inp: DataInputStream): String? {
    val len = inp.readInt()
    if (len < 0) return null
    if (len == 0) return ""
    val bytes = ByteArray(len)
    inp.readFully(bytes)
    return String(bytes, Charsets.UTF_8)
  }

  private fun writeStr(out: DataOutputStream, value: String) {
    if (value.isEmpty()) {
      out.writeInt(0)
      return
    }
    val bytes = value.toByteArray(Charsets.UTF_8)
    out.writeInt(bytes.size)
    out.write(bytes)
  }

  private fun readStr(inp: DataInputStream): String {
    val len = inp.readInt()
    if (len <= 0) return ""
    val bytes = ByteArray(len)
    inp.readFully(bytes)
    return String(bytes, Charsets.UTF_8)
  }
}
