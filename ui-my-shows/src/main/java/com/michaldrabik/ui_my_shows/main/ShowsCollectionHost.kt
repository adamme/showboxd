package com.michaldrabik.ui_my_shows.main

import android.os.Bundle
import com.michaldrabik.ui_model.Show
import kotlinx.coroutines.flow.StateFlow

interface ShowsCollectionHost {
  val collectionSearchQuery: StateFlow<String?>
  val preloadTabs: StateFlow<Boolean>

  fun openShowDetails(show: Show)

  fun openShowMenu(show: Show)

  fun resetCollectionTranslations()

  fun openSortOrderDialog(args: Bundle)

  fun openNetworksDialog(args: Bundle)

  fun openGenresDialog(args: Bundle)

  fun openMyShowsFilters()
}
