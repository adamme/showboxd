package com.michaldrabik.showly2.utilities

import android.content.Context
import com.bumptech.glide.Glide
import com.bumptech.glide.GlideBuilder
import com.bumptech.glide.Priority
import com.bumptech.glide.Registry
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.HttpException
import com.bumptech.glide.load.Options
import com.bumptech.glide.load.data.DataFetcher
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.engine.bitmap_recycle.LruBitmapPool
import com.bumptech.glide.load.engine.cache.InternalCacheDiskCacheFactory
import com.bumptech.glide.load.engine.cache.LruResourceCache
import com.bumptech.glide.load.engine.cache.MemorySizeCalculator
import com.bumptech.glide.load.engine.executor.GlideExecutor
import com.bumptech.glide.load.model.GlideUrl
import com.bumptech.glide.load.model.ModelLoader
import com.bumptech.glide.load.model.ModelLoaderFactory
import com.bumptech.glide.load.model.MultiModelLoaderFactory
import com.bumptech.glide.module.GlideModule
import com.bumptech.glide.request.RequestOptions
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit

@Suppress("DEPRECATION")
class ShowboxdGlideModule : GlideModule {

  override fun applyOptions(context: Context, builder: GlideBuilder) {
    val calc = MemorySizeCalculator.Builder(context)
      .setMemoryCacheScreens(3f)
      .setBitmapPoolScreens(3f)
      .build()

    builder
      .setMemoryCache(LruResourceCache(calc.memoryCacheSize.toLong()))
      .setBitmapPool(LruBitmapPool(calc.bitmapPoolSize.toLong()))
      .setDiskCache(InternalCacheDiskCacheFactory(context, 512L * 1024L * 1024L))
      .setDiskCacheExecutor(
        GlideExecutor.newDiskCacheBuilder()
          .setThreadCount(4)
          .build(),
      )
      .setSourceExecutor(
        GlideExecutor.newSourceBuilder()
          .setThreadCount(4)
          .build(),
      )
      .setDefaultRequestOptions(
        RequestOptions()
          .diskCacheStrategy(DiskCacheStrategy.ALL)
          .dontAnimate(),
      )
  }

  override fun registerComponents(context: Context, glide: Glide, registry: Registry) {
    val dispatcher = Dispatcher().apply {
      maxRequests = 64
      maxRequestsPerHost = 24
    }
    val client = OkHttpClient.Builder()
      .dispatcher(dispatcher)
      .connectionPool(ConnectionPool(16, 5, TimeUnit.MINUTES))
      .connectTimeout(10, TimeUnit.SECONDS)
      .readTimeout(15, TimeUnit.SECONDS)
      .build()

    registry.replace(
      GlideUrl::class.java,
      InputStream::class.java,
      OkHttpUrlLoaderFactory(client),
    )
  }

  private class OkHttpUrlLoaderFactory(
    private val client: Call.Factory,
  ) : ModelLoaderFactory<GlideUrl, InputStream> {
    private val loader = OkHttpUrlLoader(client)
    override fun build(multiFactory: MultiModelLoaderFactory): ModelLoader<GlideUrl, InputStream> = loader
    override fun teardown() = Unit
  }

  private class OkHttpUrlLoader(
    private val client: Call.Factory,
  ) : ModelLoader<GlideUrl, InputStream> {
    override fun handles(url: GlideUrl): Boolean = true

    override fun buildLoadData(
      model: GlideUrl,
      width: Int,
      height: Int,
      options: Options,
    ): ModelLoader.LoadData<InputStream> =
      ModelLoader.LoadData(model, OkHttpStreamFetcher(client, model))
  }

  private class OkHttpStreamFetcher(
    private val client: Call.Factory,
    private val url: GlideUrl,
  ) : DataFetcher<InputStream>, Callback {
    @Volatile private var stream: InputStream? = null
    @Volatile private var responseBody: ResponseBody? = null
    @Volatile private var call: Call? = null
    private var callback: DataFetcher.DataCallback<in InputStream>? = null

    override fun loadData(priority: Priority, callback: DataFetcher.DataCallback<in InputStream>) {
      this.callback = callback
      val requestBuilder = Request.Builder().url(url.toStringUrl())
      for ((key, value) in url.headers) {
        requestBuilder.addHeader(key, value)
      }
      val c = client.newCall(requestBuilder.build())
      this.call = c
      c.enqueue(this)
    }

    override fun onFailure(call: Call, e: IOException) {
      callback?.onLoadFailed(e)
    }

    override fun onResponse(call: Call, response: Response) {
      responseBody = response.body
      if (response.isSuccessful) {
        val inputStream = responseBody?.byteStream()
        stream = inputStream
        callback?.onDataReady(inputStream)
      } else {
        callback?.onLoadFailed(HttpException(response.message, response.code))
      }
    }

    override fun cleanup() {
      runCatching { stream?.close() }
      responseBody?.close()
      callback = null
    }

    override fun cancel() {
      call?.cancel()
    }

    override fun getDataClass(): Class<InputStream> = InputStream::class.java

    override fun getDataSource(): DataSource = DataSource.REMOTE
  }
}
