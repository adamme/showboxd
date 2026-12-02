package com.michaldrabik.ui_base.common.sheets.ratings

import com.michaldrabik.ui_model.TraktRating
import java.time.LocalDate

data class RatingsUiState(
  val isLoading: Boolean? = null,
  val rating: TraktRating? = null,
  val isInitialRating: Boolean = false,
  val isHearted: Boolean = false,
  val selectedDate: LocalDate = LocalDate.now(),
  val isBeforeSunrise: Boolean = false,
)
