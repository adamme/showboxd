package com.michaldrabik.data_remote

import com.michaldrabik.data_remote.aws.AwsRemoteDataSource
import com.michaldrabik.data_remote.plex.PlexApiClient
import com.michaldrabik.data_remote.scrob.MovieMetadataEnricher
import com.michaldrabik.data_remote.scrob.ScrobApiClient
import com.michaldrabik.data_remote.scrob.ScrobConfigProvider
import com.michaldrabik.data_remote.tmdb.TmdbRemoteDataSource
import com.michaldrabik.data_remote.trakt.TraktRemoteDataSource
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Provides external data sources access points.
 */
interface RemoteDataSource {
  val trakt: TraktRemoteDataSource
  val aws: AwsRemoteDataSource
  val tmdb: TmdbRemoteDataSource
  val scrob: ScrobApiClient
  val scrobConfig: ScrobConfigProvider
  val enricher: MovieMetadataEnricher
  val plex: PlexApiClient
}

@Singleton
internal class MainRemoteDataSource @Inject constructor(
  override val trakt: TraktRemoteDataSource,
  override val tmdb: TmdbRemoteDataSource,
  override val aws: AwsRemoteDataSource,
  override val scrob: ScrobApiClient,
  override val scrobConfig: ScrobConfigProvider,
  override val enricher: MovieMetadataEnricher,
  override val plex: PlexApiClient,
) : RemoteDataSource
