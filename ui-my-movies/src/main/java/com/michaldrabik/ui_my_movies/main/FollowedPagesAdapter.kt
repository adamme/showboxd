@file:Suppress("DEPRECATION")

package com.michaldrabik.ui_my_movies.main

import android.content.Context
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.FragmentStatePagerAdapter

class FollowedPagesAdapter(
  fragManager: FragmentManager,
  private val context: Context,
) : FragmentStatePagerAdapter(fragManager, BEHAVIOR_RESUME_ONLY_CURRENT_FRAGMENT) {

  companion object {
    const val PAGES_COUNT = 2
  }

  override fun getCount() = PAGES_COUNT

  override fun getItem(position: Int): Fragment =
    when (position) {
      0 -> BrowseMoviesTabFragment()
      1 -> RandomMoviesTabFragment()
      else -> throw IllegalStateException("Unknown position")
    }

  override fun getPageTitle(position: Int) =
    when (position) {
      0 -> "Watchlist"
      1 -> "Random"
      else -> throw IllegalStateException()
    }
}
