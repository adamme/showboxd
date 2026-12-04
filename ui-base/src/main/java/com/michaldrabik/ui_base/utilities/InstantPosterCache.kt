package com.michaldrabik.ui_base.utilities

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

object InstantPosterCache {
  const val SLOT_PROGRESS = "p"
  const val SLOT_DIARY = "d"
  const val SLOT_MOVIES = "m"

  private const val MAX_DISK_THUMBS = 72
  private val memCache = ConcurrentHashMap<String, Bitmap>(96)
  private val preloadStarted = AtomicBoolean(false)

  private val ioPool = Executors.newFixedThreadPool(4) { r ->
    Thread(r, "sbx-instant-poster").apply {
      isDaemon = true
      priority = Thread.NORM_PRIORITY + 1
    }
  }

  private fun thumbsDir(filesDir: File): File =
    File(File(filesDir, "ui_snapshots"), "thumbs")

  private fun keyFor(slot: String, url: String): String {
    // 64-bit FNV-1a hash of "$slot|$url"
    var h = -3750763034362895579L
    for (i in slot.indices) {
      h = (h xor slot[i].code.toLong()) * 1099511628211L
    }
    h = (h xor '|'.code.toLong()) * 1099511628211L
    for (i in url.indices) {
      h = (h xor url[i].code.toLong()) * 1099511628211L
    }
    return "${slot}_${java.lang.Long.toUnsignedString(h, 16)}"
  }

  fun preloadAllAsync(filesDir: File) {
    if (!preloadStarted.compareAndSet(false, true)) return
    ioPool.execute {
      val dir = thumbsDir(filesDir)
      val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".webp") } ?: return@execute
      for (file in files) {
        val key = file.name.removeSuffix(".webp")
        if (memCache.containsKey(key)) continue
        ioPool.execute {
          runCatching {
            val bmp = BitmapFactory.decodeFile(file.absolutePath)
            if (bmp != null && !bmp.isRecycled) {
              memCache.putIfAbsent(key, bmp)
            }
          }
        }
      }
      if (files.size > MAX_DISK_THUMBS) {
        runCatching {
          files.sortedByDescending { it.lastModified() }
            .drop(MAX_DISK_THUMBS)
            .forEach { it.delete() }
        }
      }
    }
  }

  fun has(slot: String, url: String): Boolean =
    url.isNotEmpty() && memCache.containsKey(keyFor(slot, url))

  fun get(slot: String, url: String): Bitmap? {
    if (url.isEmpty()) return null
    val bmp = memCache[keyFor(slot, url)] ?: return null
    return if (bmp.isRecycled) null else bmp
  }

  fun captureBitmap(
    filesDir: File,
    slot: String,
    url: String,
    bmp: Bitmap?,
  ) {
    if (url.isEmpty() || bmp == null || bmp.isRecycled || bmp.width <= 0 || bmp.height <= 0) return
    val key = keyFor(slot, url)
    if (memCache.containsKey(key)) return
    val safeCopy = runCatching {
      bmp.copy(bmp.config ?: Bitmap.Config.ARGB_8888, false)
    }.getOrNull() ?: return
    if (memCache.putIfAbsent(key, safeCopy) != null) return
    persistBitmapAsync(filesDir, key, safeCopy)
  }

  fun capture(
    filesDir: File,
    slot: String,
    url: String,
    drawable: Drawable?,
  ) {
    if (url.isEmpty() || drawable == null) return
    val bmp = (drawable as? BitmapDrawable)?.bitmap ?: return
    captureBitmap(filesDir, slot, url, bmp)
  }

  private fun persistBitmapAsync(
    filesDir: File,
    key: String,
    safeCopy: Bitmap,
  ) {
    ioPool.execute {
      runCatching {
        val dir = thumbsDir(filesDir).apply { mkdirs() }
        val target = File(dir, "$key.webp")
        val tmp = File(dir, "$key.webp.tmp")
        BufferedOutputStream(FileOutputStream(tmp), 16 * 1024).use { out ->
          @Suppress("DEPRECATION")
          val fmt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSY
          } else {
            Bitmap.CompressFormat.WEBP
          }
          safeCopy.compress(fmt, 86, out)
          out.flush()
        }
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) tmp.delete()
      }
    }
  }
}
