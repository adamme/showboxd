package com.michaldrabik.ui_settings.sections.trakt

import com.michaldrabik.ui_model.Settings

data class SettingsTraktUiState(
  val settings: Settings? = null,
  val isSignedInTrakt: Boolean = false,
  val isSigningIn: Boolean = false,
  val traktUsername: String = "",
  val isPremium: Boolean = true,
  val isSignedInScrob: Boolean = false,
  val isSigningInScrob: Boolean = false,
  val isSyncingScrob: Boolean = false,
  val scrobServerUrl: String = "",
  val scrobDisplayName: String = "",
  val scrobCfId: String = "",
  val scrobCfSecret: String = "",
  val scrobLastSyncAt: Long = 0L,
  val scrobSyncSchedule: String = "HOURS_6",
  val omdbApiKey: String = "",
  val tmdbApiKey: String = "",
  val traktClientId: String = "",
  val plexServerUrl: String = "",
  val plexToken: String = "",
)
