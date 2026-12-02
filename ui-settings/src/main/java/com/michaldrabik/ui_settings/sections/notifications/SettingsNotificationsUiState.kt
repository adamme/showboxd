package com.michaldrabik.ui_settings.sections.notifications

import com.michaldrabik.ui_model.Settings

data class SettingsNotificationsUiState(
  val settings: Settings? = null,
  val notifyMovieTheaters: Boolean = true,
  val notifyMovieVodStreaming: Boolean = true,
  val movieReleaseNotifyHour: Int = 12,
  val movieReleaseNotifyMinute: Int = 0,
)
