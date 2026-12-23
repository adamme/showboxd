package com.michaldrabik.ui_progress.progress.cases

import com.michaldrabik.ui_model.AirTime
import com.michaldrabik.ui_model.Episode as EpisodeModel
import com.michaldrabik.ui_model.IdImdb
import com.michaldrabik.ui_model.IdSlug
import com.michaldrabik.ui_model.IdTmdb
import com.michaldrabik.ui_model.IdTrakt
import com.michaldrabik.ui_model.IdTvRage
import com.michaldrabik.ui_model.IdTvdb
import com.michaldrabik.ui_model.Ids
import com.michaldrabik.ui_model.Image
import com.michaldrabik.ui_model.ImageFamily
import com.michaldrabik.ui_model.ImageSource
import com.michaldrabik.ui_model.ImageStatus
import com.michaldrabik.ui_model.ImageType
import com.michaldrabik.ui_model.ProgressNextEpisodeType
import com.michaldrabik.ui_model.Season
import com.michaldrabik.ui_model.Show
import com.michaldrabik.ui_model.ShowStatus
import com.michaldrabik.ui_model.SortOrder
import com.michaldrabik.ui_model.SortType
import com.michaldrabik.ui_model.SpoilersSettings
import com.michaldrabik.ui_model.Translation
import com.michaldrabik.ui_progress.helpers.TranslationsBundle
import com.michaldrabik.ui_progress.progress.recycler.ProgressListItem
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

import java.util.concurrent.atomic.AtomicBoolean

object ProgressSnapshotStore {
  private const val MAGIC = 0x53425850 // "SBXP"
  private const val VERSION = 2

  private const val TAG_FILTERS = 1
  private const val TAG_HEADER = 2
  private const val TAG_EPISODE = 3

  private val writeLock = Any()
  private val preloadStarted = AtomicBoolean(false)

  @Volatile
  private var preloadedBytes: ByteArray? = null

  private fun snapshotFile(filesDir: File): File =
    File(File(filesDir, "ui_snapshots"), "progress_items_v1.bin")

  fun preloadAsync(filesDir: File) {
    if (!preloadStarted.compareAndSet(false, true)) return
    Thread({
      val file = snapshotFile(filesDir)
      if (file.exists() && file.length() in 12L..2_000_000L) {
        preloadedBytes = runCatching { file.readBytes() }.getOrNull()
      }
    }, "sbx-progress-snap").apply {
      isDaemon = true
      priority = Thread.MAX_PRIORITY
      start()
    }
  }

  fun read(
    filesDir: File,
    dateFormat: DateTimeFormatter,
    expectedNextEpisodeType: ProgressNextEpisodeType,
  ): List<ProgressListItem>? {
    val memBytes = preloadedBytes
    val stream = if (memBytes != null) {
      preloadedBytes = null
      java.io.ByteArrayInputStream(memBytes)
    } else {
      val file = snapshotFile(filesDir)
      if (!file.exists() || file.length() < 12L) return null
      BufferedInputStream(FileInputStream(file), 32 * 1024)
    }
    return runCatching {
      DataInputStream(stream).use { inp ->
        if (inp.readInt() != MAGIC) return null
        if (inp.readInt() != VERSION) return null
        val storedMode = readStr(inp)
        if (storedMode != expectedNextEpisodeType.name) return null
        val count = inp.readInt()
        if (count < 0 || count > 5000) return null
        val out = ArrayList<ProgressListItem>(count)
        repeat(count) {
          when (inp.readByte().toInt()) {
            TAG_FILTERS -> out.add(readFilters(inp))
            TAG_HEADER -> out.add(readHeader(inp))
            TAG_EPISODE -> out.add(readEpisodeItem(inp, dateFormat))
            else -> return null
          }
        }
        out
      }
    }.getOrNull()
  }

  fun write(
    filesDir: File,
    items: List<ProgressListItem>,
    nextEpisodeType: ProgressNextEpisodeType,
  ) {
    synchronized(writeLock) {
      runCatching {
        val dir = File(filesDir, "ui_snapshots").apply { mkdirs() }
        val target = File(dir, "progress_items_v1.bin")
        val tmp = File(dir, "progress_items_v1.bin.tmp")
        DataOutputStream(BufferedOutputStream(FileOutputStream(tmp), 32 * 1024)).use { out ->
          out.writeInt(MAGIC)
          out.writeInt(VERSION)
          writeStr(out, nextEpisodeType.name)
          out.writeInt(items.size)
          for (item in items) {
            when (item) {
              is ProgressListItem.Filters -> {
                out.writeByte(TAG_FILTERS)
                writeFilters(out, item)
              }
              is ProgressListItem.Header -> {
                out.writeByte(TAG_HEADER)
                writeHeader(out, item)
              }
              is ProgressListItem.Episode -> {
                out.writeByte(TAG_EPISODE)
                writeEpisodeItem(out, item)
              }
            }
          }
          out.flush()
        }
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
          tmp.delete()
        }
      }
    }
  }

  private fun writeFilters(out: DataOutputStream, item: ProgressListItem.Filters) {
    writeStr(out, item.sortOrder.name)
    writeStr(out, item.sortType.name)
    out.writeBoolean(item.isUpcoming)
    out.writeBoolean(item.isUpcomingEnabled)
    out.writeBoolean(item.isOnHold)
    out.writeBoolean(item.newAtTop)
  }

  private fun readFilters(inp: DataInputStream): ProgressListItem.Filters =
    ProgressListItem.Filters(
      sortOrder = enumValueOf(readStr(inp)),
      sortType = enumValueOf(readStr(inp)),
      isUpcoming = inp.readBoolean(),
      isUpcomingEnabled = inp.readBoolean(),
      isOnHold = inp.readBoolean(),
      newAtTop = inp.readBoolean(),
    )

  private fun writeHeader(out: DataOutputStream, item: ProgressListItem.Header) {
    writeStr(out, item.type.name)
    out.writeInt(item.textResId)
    out.writeBoolean(item.isCollapsed)
  }

  private fun readHeader(inp: DataInputStream): ProgressListItem.Header =
    ProgressListItem.Header.create(
      type = enumValueOf(readStr(inp)),
      textResId = inp.readInt(),
      isCollapsed = inp.readBoolean(),
    )

  private fun writeEpisodeItem(out: DataOutputStream, item: ProgressListItem.Episode) {
    writeShow(out, item.show)
    writeImage(out, item.image)
    val ep = item.episode
    out.writeBoolean(ep != null)
    if (ep != null) writeEpisodeModel(out, ep)
    val season = item.season
    out.writeBoolean(season != null)
    if (season != null) writeSeason(out, season)
    out.writeInt(item.totalCount)
    out.writeInt(item.watchedCount)
    out.writeBoolean(item.isWatched)
    out.writeBoolean(item.isUpcoming)
    out.writeBoolean(item.isPinned)
    out.writeBoolean(item.isOnHold)
    writeNullableStr(out, item.sortOrder?.name)
    out.writeInt(item.userRating ?: Int.MIN_VALUE)
    val sp = item.spoilers
    out.writeBoolean(sp != null)
    if (sp != null) writeSpoilers(out, sp)
    writeNullableStr(out, item.seasonRatingsSummary)
    val tr = item.translations
    out.writeBoolean(tr != null)
    if (tr != null) {
      writeTranslation(out, tr.show)
      writeTranslation(out, tr.episode)
    }
  }

  private fun readEpisodeItem(
    inp: DataInputStream,
    dateFormat: DateTimeFormatter,
  ): ProgressListItem.Episode {
    val show = readShow(inp)
    val image = readImage(inp)
    val ep = if (inp.readBoolean()) readEpisodeModel(inp) else null
    val season = if (inp.readBoolean()) readSeason(inp) else null
    val totalCount = inp.readInt()
    val watchedCount = inp.readInt()
    val isWatched = inp.readBoolean()
    val isUpcoming = inp.readBoolean()
    val isPinned = inp.readBoolean()
    val isOnHold = inp.readBoolean()
    val sortOrder = readNullableStr(inp)?.let { runCatching { SortOrder.valueOf(it) }.getOrNull() }
    val rawRating = inp.readInt()
    val userRating = if (rawRating == Int.MIN_VALUE) null else rawRating
    val spoilers = if (inp.readBoolean()) readSpoilers(inp) else null
    val seasonRatingsSummary = readNullableStr(inp)
    val translations = if (inp.readBoolean()) {
      TranslationsBundle(
        show = readTranslation(inp),
        episode = readTranslation(inp),
      )
    } else {
      null
    }
    return ProgressListItem.Episode(
      show = show,
      image = image,
      isLoading = false,
      episode = ep,
      season = season,
      totalCount = totalCount,
      watchedCount = watchedCount,
      isWatched = isWatched,
      isUpcoming = isUpcoming,
      isPinned = isPinned,
      isOnHold = isOnHold,
      translations = translations,
      dateFormat = dateFormat,
      sortOrder = sortOrder,
      userRating = userRating,
      spoilers = spoilers,
      seasonRatingsSummary = seasonRatingsSummary,
    )
  }

  private fun writeShow(out: DataOutputStream, show: Show) {
    writeIds(out, show.ids)
    writeStr(out, show.title)
    out.writeInt(show.year)
    writeStr(out, show.overview)
    writeStr(out, show.firstAired)
    out.writeInt(show.runtime)
    writeStr(out, show.airTime.day)
    writeStr(out, show.airTime.time)
    writeStr(out, show.airTime.timezone)
    writeStr(out, show.certification)
    writeStr(out, show.network)
    writeStr(out, show.country)
    writeStr(out, show.trailer)
    writeStr(out, show.homepage)
    writeStr(out, show.status.name)
    out.writeFloat(show.rating)
    out.writeLong(show.votes)
    out.writeLong(show.commentCount)
    out.writeInt(show.genres.size)
    show.genres.forEach { writeStr(out, it) }
    out.writeInt(show.airedEpisodes)
    out.writeLong(show.createdAt)
    out.writeLong(show.updatedAt)
  }

  private fun readShow(inp: DataInputStream): Show {
    val ids = readIds(inp)
    val title = readStr(inp)
    val year = inp.readInt()
    val overview = readStr(inp)
    val firstAired = readStr(inp)
    val runtime = inp.readInt()
    val airTime = AirTime(day = readStr(inp), time = readStr(inp), timezone = readStr(inp))
    val certification = readStr(inp)
    val network = readStr(inp)
    val country = readStr(inp)
    val trailer = readStr(inp)
    val homepage = readStr(inp)
    val status = runCatching { ShowStatus.valueOf(readStr(inp)) }.getOrDefault(ShowStatus.UNKNOWN)
    val rating = inp.readFloat()
    val votes = inp.readLong()
    val commentCount = inp.readLong()
    val genresSize = inp.readInt().coerceIn(0, 64)
    val genres = ArrayList<String>(genresSize)
    repeat(genresSize) { genres.add(readStr(inp)) }
    val airedEpisodes = inp.readInt()
    val createdAt = inp.readLong()
    val updatedAt = inp.readLong()
    return Show(
      ids = ids,
      title = title,
      year = year,
      overview = overview,
      firstAired = firstAired,
      runtime = runtime,
      airTime = airTime,
      certification = certification,
      network = network,
      country = country,
      trailer = trailer,
      homepage = homepage,
      status = status,
      rating = rating,
      votes = votes,
      commentCount = commentCount,
      genres = genres,
      airedEpisodes = airedEpisodes,
      createdAt = createdAt,
      updatedAt = updatedAt,
    )
  }

  private fun writeImage(out: DataOutputStream, image: Image) {
    out.writeLong(image.id)
    out.writeLong(image.idTvdb.id)
    out.writeLong(image.idTmdb.id)
    writeStr(out, image.type.name)
    writeStr(out, image.family.name)
    writeStr(out, image.fileUrl)
    writeStr(out, image.thumbnailUrl)
    writeStr(out, image.status.name)
    writeStr(out, image.source.name)
  }

  private fun readImage(inp: DataInputStream): Image =
    Image(
      id = inp.readLong(),
      idTvdb = IdTvdb(inp.readLong()),
      idTmdb = IdTmdb(inp.readLong()),
      type = enumValueOf<ImageType>(readStr(inp)),
      family = enumValueOf<ImageFamily>(readStr(inp)),
      fileUrl = readStr(inp),
      thumbnailUrl = readStr(inp),
      status = enumValueOf<ImageStatus>(readStr(inp)),
      source = enumValueOf<ImageSource>(readStr(inp)),
    )

  private fun writeEpisodeModel(out: DataOutputStream, ep: EpisodeModel) {
    out.writeInt(ep.season)
    out.writeInt(ep.number)
    writeStr(out, ep.title)
    writeIds(out, ep.ids)
    writeStr(out, ep.overview)
    out.writeFloat(ep.rating)
    out.writeInt(ep.votes)
    out.writeInt(ep.commentCount)
    writeZdt(out, ep.firstAired)
    out.writeInt(ep.runtime)
    out.writeInt(ep.numberAbs ?: Int.MIN_VALUE)
    writeZdt(out, ep.lastWatchedAt)
  }

  private fun readEpisodeModel(inp: DataInputStream): EpisodeModel {
    val season = inp.readInt()
    val number = inp.readInt()
    val title = readStr(inp)
    val ids = readIds(inp)
    val overview = readStr(inp)
    val rating = inp.readFloat()
    val votes = inp.readInt()
    val commentCount = inp.readInt()
    val firstAired = readZdt(inp)
    val runtime = inp.readInt()
    val rawAbs = inp.readInt()
    val numberAbs = if (rawAbs == Int.MIN_VALUE) null else rawAbs
    val lastWatchedAt = readZdt(inp)
    return EpisodeModel(
      season = season,
      number = number,
      title = title,
      ids = ids,
      overview = overview,
      rating = rating,
      votes = votes,
      commentCount = commentCount,
      firstAired = firstAired,
      runtime = runtime,
      numberAbs = numberAbs,
      lastWatchedAt = lastWatchedAt,
    )
  }

  private fun writeSeason(out: DataOutputStream, season: Season) {
    writeIds(out, season.ids)
    out.writeInt(season.number)
    out.writeInt(season.episodeCount)
    out.writeInt(season.airedEpisodes)
    writeStr(out, season.title)
    writeZdt(out, season.firstAired)
    writeStr(out, season.overview)
    out.writeFloat(season.rating)
  }

  private fun readSeason(inp: DataInputStream): Season =
    Season(
      ids = readIds(inp),
      number = inp.readInt(),
      episodeCount = inp.readInt(),
      airedEpisodes = inp.readInt(),
      title = readStr(inp),
      firstAired = readZdt(inp),
      overview = readStr(inp),
      rating = inp.readFloat(),
      episodes = emptyList(),
    )

  private fun writeIds(out: DataOutputStream, ids: Ids) {
    out.writeLong(ids.trakt.id)
    writeStr(out, ids.slug.id)
    out.writeLong(ids.tvdb.id)
    writeStr(out, ids.imdb.id)
    out.writeLong(ids.tmdb.id)
    out.writeLong(ids.tvrage.id)
  }

  private fun readIds(inp: DataInputStream): Ids =
    Ids(
      trakt = IdTrakt(inp.readLong()),
      slug = IdSlug(readStr(inp)),
      tvdb = IdTvdb(inp.readLong()),
      imdb = IdImdb(readStr(inp)),
      tmdb = IdTmdb(inp.readLong()),
      tvrage = IdTvRage(inp.readLong()),
    )

  private fun writeSpoilers(out: DataOutputStream, sp: SpoilersSettings) {
    var mask = 0
    if (sp.isNotCollectedShowsHidden) mask = mask or (1 shl 0)
    if (sp.isNotCollectedShowsRatingsHidden) mask = mask or (1 shl 1)
    if (sp.isMyShowsHidden) mask = mask or (1 shl 2)
    if (sp.isMyShowsRatingsHidden) mask = mask or (1 shl 3)
    if (sp.isWatchlistShowsHidden) mask = mask or (1 shl 4)
    if (sp.isWatchlistShowsRatingsHidden) mask = mask or (1 shl 5)
    if (sp.isHiddenShowsHidden) mask = mask or (1 shl 6)
    if (sp.isHiddenShowsRatingsHidden) mask = mask or (1 shl 7)
    if (sp.isNotCollectedMoviesHidden) mask = mask or (1 shl 8)
    if (sp.isNotCollectedMoviesRatingsHidden) mask = mask or (1 shl 9)
    if (sp.isMyMoviesHidden) mask = mask or (1 shl 10)
    if (sp.isMyMoviesRatingsHidden) mask = mask or (1 shl 11)
    if (sp.isWatchlistMoviesHidden) mask = mask or (1 shl 12)
    if (sp.isWatchlistMoviesRatingsHidden) mask = mask or (1 shl 13)
    if (sp.isHiddenMoviesHidden) mask = mask or (1 shl 14)
    if (sp.isHiddenMoviesRatingsHidden) mask = mask or (1 shl 15)
    if (sp.isEpisodeTitleHidden) mask = mask or (1 shl 16)
    if (sp.isEpisodeDescriptionHidden) mask = mask or (1 shl 17)
    if (sp.isEpisodeRatingHidden) mask = mask or (1 shl 18)
    if (sp.isEpisodeImageHidden) mask = mask or (1 shl 19)
    if (sp.isTapToReveal) mask = mask or (1 shl 20)
    out.writeInt(mask)
  }

  private fun readSpoilers(inp: DataInputStream): SpoilersSettings {
    val mask = inp.readInt()
    fun bit(i: Int) = (mask and (1 shl i)) != 0
    return SpoilersSettings(
      isNotCollectedShowsHidden = bit(0),
      isNotCollectedShowsRatingsHidden = bit(1),
      isMyShowsHidden = bit(2),
      isMyShowsRatingsHidden = bit(3),
      isWatchlistShowsHidden = bit(4),
      isWatchlistShowsRatingsHidden = bit(5),
      isHiddenShowsHidden = bit(6),
      isHiddenShowsRatingsHidden = bit(7),
      isNotCollectedMoviesHidden = bit(8),
      isNotCollectedMoviesRatingsHidden = bit(9),
      isMyMoviesHidden = bit(10),
      isMyMoviesRatingsHidden = bit(11),
      isWatchlistMoviesHidden = bit(12),
      isWatchlistMoviesRatingsHidden = bit(13),
      isHiddenMoviesHidden = bit(14),
      isHiddenMoviesRatingsHidden = bit(15),
      isEpisodeTitleHidden = bit(16),
      isEpisodeDescriptionHidden = bit(17),
      isEpisodeRatingHidden = bit(18),
      isEpisodeImageHidden = bit(19),
      isTapToReveal = bit(20),
    )
  }

  private fun writeTranslation(out: DataOutputStream, tr: Translation?) {
    out.writeBoolean(tr != null)
    if (tr != null) {
      writeStr(out, tr.title)
      writeStr(out, tr.overview)
      writeStr(out, tr.language)
    }
  }

  private fun readTranslation(inp: DataInputStream): Translation? =
    if (!inp.readBoolean()) {
      null
    } else {
      Translation(
        title = readStr(inp),
        overview = readStr(inp),
        language = readStr(inp),
      )
    }

  private fun writeZdt(out: DataOutputStream, zdt: ZonedDateTime?) {
    if (zdt == null) {
      out.writeLong(Long.MIN_VALUE)
    } else {
      out.writeLong(zdt.toInstant().toEpochMilli())
      writeStr(out, zdt.zone.id)
    }
  }

  private fun readZdt(inp: DataInputStream): ZonedDateTime? {
    val epochMs = inp.readLong()
    if (epochMs == Long.MIN_VALUE) return null
    val zoneId = readStr(inp)
    val zone = runCatching { ZoneId.of(zoneId) }.getOrDefault(ZoneOffset.UTC)
    return ZonedDateTime.ofInstant(Instant.ofEpochMilli(epochMs), zone)
  }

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
