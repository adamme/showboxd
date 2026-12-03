@file:Suppress("DEPRECATION")

package com.michaldrabik.ui_my_movies.main

import android.content.Context
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.FragmentStatePagerAdapter
import com.michaldrabik.ui_my_movies.R
import com.michaldrabik.ui_my_movies.mymovies.MyMoviesFragment
import com.michaldrabik.ui_my_movies.watchlist.WatchlistFragment

class FollowedPagesAdapter(
  fragManager: FragmentManager,
  private val context: Context,
) : FragmentStatePagerAdapter(fragManager, BEHAVIOR_RESUME_ONLY_CURRENT_FRAGMENT) {

  companion object {
    const val PAGES_COUNT = 4
  }

  override fun getCount() = PAGES_COUNT

  override fun getItem(position: Int): Fragment =
    when (position) {
      0 -> BrowseMoviesTabFragment()
      1 -> RandomMoviesTabFragment()
      2 -> MyMoviesFragment()
      3 -> WatchlistFragment()
      else -> throw IllegalStateException("Unknown position")
    }

  override fun getPageTitle(position: Int) =
    when (position) {
      0 -> "Browse"
      1 -> "Random"
      2 -> context.getString(R.string.menuMyMovies)
      3 -> context.getString(R.string.menuWatchlistMovies)
      else -> throw IllegalStateException()
    }
}
