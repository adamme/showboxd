@file:Suppress("DEPRECATION")

package com.michaldrabik.ui_progress.main.adapters

import android.content.Context
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.FragmentPagerAdapter
import com.michaldrabik.ui_my_shows.hidden.HiddenFragment
import com.michaldrabik.ui_my_shows.myshows.MyShowsFragment
import com.michaldrabik.ui_my_shows.watchlist.WatchlistFragment
import com.michaldrabik.ui_progress.R
import com.michaldrabik.ui_progress.calendar.CalendarFragment
import com.michaldrabik.ui_progress.progress.ProgressFragment
import com.michaldrabik.ui_my_shows.R as MyShowsR

class ProgressMainAdapter(
  fragManager: FragmentManager,
  private val context: Context,
) : FragmentPagerAdapter(fragManager, BEHAVIOR_RESUME_ONLY_CURRENT_FRAGMENT) {

  companion object {
    const val PAGE_PROGRESS = 0
    const val PAGE_MY_SHOWS = 1
    const val PAGE_DROPPED = 2
    const val PAGE_CALENDAR = 3
    const val PAGE_WATCHLIST = 4
    const val PAGES_COUNT = 5
  }

  override fun getItem(position: Int): Fragment =
    when (position) {
      PAGE_PROGRESS -> ProgressFragment()
      PAGE_MY_SHOWS -> MyShowsFragment()
      PAGE_DROPPED -> HiddenFragment()
      PAGE_CALENDAR -> CalendarFragment()
      PAGE_WATCHLIST -> WatchlistFragment()
      else -> throw IllegalStateException("Unknown position")
    }

  override fun getCount() = PAGES_COUNT

  override fun getPageTitle(position: Int) =
    when (position) {
      PAGE_PROGRESS -> context.getString(R.string.tabProgress)
      PAGE_MY_SHOWS -> context.getString(MyShowsR.string.menuMyShows)
      PAGE_DROPPED -> context.getString(MyShowsR.string.menuHidden)
      PAGE_CALENDAR -> context.getString(R.string.tabCalendar)
      PAGE_WATCHLIST -> context.getString(MyShowsR.string.menuWatchlist)
      else -> throw IllegalStateException()
    }
}
