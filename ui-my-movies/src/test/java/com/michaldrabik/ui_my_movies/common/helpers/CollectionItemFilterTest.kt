package com.michaldrabik.ui_my_movies.common.helpers

import com.google.common.truth.Truth.assertThat
import com.michaldrabik.common.extensions.nowUtcDay
import com.michaldrabik.ui_model.Image
import com.michaldrabik.ui_model.ImageType
import com.michaldrabik.ui_model.Movie
import com.michaldrabik.ui_model.UpcomingFilter
import com.michaldrabik.ui_my_movies.common.recycler.CollectionListItem
import org.junit.Test
import java.time.LocalDate
import java.time.format.DateTimeFormatter

class CollectionItemFilterTest {

  private val filter = CollectionItemFilter()

  private fun movieItem(
    released: LocalDate?,
    year: Int = released?.year ?: 0,
  ) = CollectionListItem.MovieItem(
    movie = Movie.EMPTY.copy(title = "Test", released = released, year = year),
    image = Image.createUnknown(ImageType.POSTER),
    dateFormat = DateTimeFormatter.ISO_LOCAL_DATE,
    fullDateFormat = DateTimeFormatter.ISO_LOCAL_DATE,
    spoilers = CollectionListItem.MovieItem.Spoilers(
      isSpoilerHidden = false,
      isSpoilerRatingsHidden = false,
      isSpoilerTapToReveal = false,
    ),
  )

  @Test
  fun `filterUpcoming RELEASED includes movies released today`() {
    val today = nowUtcDay()
    val releasedToday = movieItem(released = today)
    val releasedYesterday = movieItem(released = today.minusDays(1))
    val releasingTomorrow = movieItem(released = today.plusDays(1))

    assertThat(filter.filterUpcoming(releasedToday, UpcomingFilter.RELEASED)).isTrue()
    assertThat(filter.filterUpcoming(releasedYesterday, UpcomingFilter.RELEASED)).isTrue()
    assertThat(filter.filterUpcoming(releasingTomorrow, UpcomingFilter.RELEASED)).isFalse()
  }

  @Test
  fun `filterUpcoming UPCOMING only includes future release dates or future years`() {
    val today = nowUtcDay()
    val releasedToday = movieItem(released = today)
    val releasingTomorrow = movieItem(released = today.plusDays(1))
    val futureYearNoDate = movieItem(released = null, year = today.year + 1)

    assertThat(filter.filterUpcoming(releasedToday, UpcomingFilter.UPCOMING)).isFalse()
    assertThat(filter.filterUpcoming(releasingTomorrow, UpcomingFilter.UPCOMING)).isTrue()
    assertThat(filter.filterUpcoming(futureYearNoDate, UpcomingFilter.UPCOMING)).isTrue()
  }

  @Test
  fun `filterGenres matches christmas genre for December holiday movies`() {
    val christmasMovie = movieItem(released = LocalDate.of(2003, 11, 7)).copy(
      movie = Movie.EMPTY.copy(
        title = "Elf",
        overview = "Raised by Santa's elves at the North Pole.",
        genres = listOf("comedy", "family"),
      ),
    )
    val nonChristmasMovie = movieItem(released = LocalDate.of(1953, 8, 27)).copy(
      movie = Movie.EMPTY.copy(
        title = "Roman Holiday",
        overview = "A princess explores Rome by herself.",
        genres = listOf("romance", "comedy"),
      ),
    )

    assertThat(filter.filterGenres(christmasMovie, listOf("christmas"))).isTrue()
    assertThat(filter.filterGenres(nonChristmasMovie, listOf("christmas"))).isFalse()
  }
}
