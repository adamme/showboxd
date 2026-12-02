package com.michaldrabik.common.extensions

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit.DAYS

fun nowUtc(): ZonedDateTime = ZonedDateTime.now(ZoneOffset.UTC)

fun nowUtcDay(): LocalDate = LocalDate.now()

fun nowUtcMillis(): Long = nowUtc().toMillis()

fun dateFromMillis(millis: Long): ZonedDateTime =
  ZonedDateTime.ofInstant(
    Instant.ofEpochMilli(millis),
    ZoneId.of("UTC"),
  )

fun dateIsoStringFromMillis(millis: Long): String = dateFromMillis(millis).format(DateTimeFormatter.ISO_INSTANT)

fun ZonedDateTime.toMillis() = this.toInstant().toEpochMilli()

fun ZonedDateTime.toLocalZone(): ZonedDateTime = this.withZoneSameInstant(ZoneId.systemDefault())

fun ZonedDateTime.toUtcZone(): ZonedDateTime = this.withZoneSameInstant(ZoneId.of("UTC"))

fun ZonedDateTime.isSameDayOrAfter(date: ZonedDateTime): Boolean =
  this.isEqual(date.truncatedTo(DAYS)) || this.isAfter(date.truncatedTo(DAYS))

fun String?.toZonedDateTime(): ZonedDateTime? {
  val clean = this?.trim().orEmpty()
  if (clean.isEmpty() || clean == "null") return null
  return runCatching { ZonedDateTime.parse(clean) }
    .recoverCatching { Instant.parse(clean).atZone(ZoneOffset.UTC) }
    .recoverCatching { LocalDateTime.parse(clean).atZone(ZoneOffset.UTC) }
    .recoverCatching { LocalDate.parse(clean.take(10)).atStartOfDay(ZoneOffset.UTC) }
    .getOrNull()
}

fun String?.toUtcDateTime(): ZonedDateTime? =
  toZonedDateTime()?.withZoneSameInstant(ZoneId.of("UTC"))
