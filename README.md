# Showboxd

**Showboxd** is a passion-project Android TV show & movie tracker (`com.showboxd.app`), forked from [**Showly**](https://github.com/trakt/showly) and rebuilt to merge what makes **Showly** great (granular TV show & movie watch progress tracking) with what makes **Letterboxd** great (chronological watch Diary, half-star ratings, Favorites, and Year-in-Review Rewinds).

Showboxd works best and is designed to be used with a self-hosted [**Scrob**](https://github.com/adamme/scrob) server for bidirectional synchronization, alongside optional OMDb, TMDB, Trakt, Wikidata, Wikipedia, Cinemeta, and IMDb dataset integrations.

## Screenshots

| Shows — Progress | Shows — Watchlist | Movies — Watchlist |
| :---: | :---: | :---: |
| <img src="docs/screenshots/shows-progress.png" width="230" alt="Shows Progress" /> | <img src="docs/screenshots/shows-watchlist.png" width="230" alt="Shows Watchlist" /> | <img src="docs/screenshots/movies-watchlist.png" width="230" alt="Movies Watchlist" /> |

| Movies — Random | Diary | Statistics |
| :---: | :---: | :---: |
| <img src="docs/screenshots/movies-random.png" width="230" alt="Movies Random" /> | <img src="docs/screenshots/diary.png" width="230" alt="Diary" /> | <img src="docs/screenshots/statistics.png" width="230" alt="Statistics" /> |

## Why Showboxd?

- **Showly Watch Progress**: Track TV shows episode-by-episode (`Progress`), view upcoming schedules (`Calendar`), manage `My Shows`, `Watchlist`, and `Dropped` shows (with auto-undrop if you resume), directly inside the **Shows** tab.
- **Letterboxd-Style Diary & Ratings**: Dedicated **Diary** bottom tab with monthly chronological watch logs, half-star (`0.5–5.0 ★`) ratings, `❤️ Favorites`, completed TV series rating averages, quick-log watch entries, and pre-sunrise (`< 4:00 AM`) date prompts.
- **Scrob-First Bidirectional Sync**: Connects to any self-hosted Scrob instance (Username/Password + optional 2FA, or API Key, plus optional Cloudflare Access Service Token headers). Automatically initializes and syncs private Scrob lists (`High Priority`, `Medium Priority`, `Low Priority`, `Pinned 📌`, `Favorites ❤️`).

## Key Features

- **3 Bottom Navigation Tabs (`Shows` · `Movies` · `Diary`)**:
  - **Shows (`Shows` · `Calendar` · `Watchlist`)**: Top-level navigation for TV tracking (`Progress` · `My Shows` · `Dropped` under **Shows**, alongside top-level **Calendar** and **Watchlist**) with magnifying-glass live search, bulk-prewarmed instant cold start, and seamless background preloading across tabs. Includes per-season and series average ratings, **Priority** & rating sorts, `Genres` filtering (including smart **Time Travel** detection), Drop Show support, and a redesigned **Watchlist** tab with **`+ Add`** show search, `All` / `High` priority filter pills, series descriptions, `Coming Soon` (including `In Production`) & priority badges, top pinning synced to Scrob's `Pinned 📌` list, and an explicit status switcher on Show Details.
  - **Movies (`Watchlist` · `Random` + `+ Add`)**:
    - Magnifying-glass collapsible live search bar alongside `+ Add` (multi-source movie search across Scrob, Trakt, Wikidata, OMDb/IMDb, and Wikipedia), sync spinner, and settings access.
    - **Watchlist**: Clean frameless watchlist (`All`, `High`, `Watch Now`, `Hide Unreleased`, plus multi-select **Genres** filter with **pinned/favorite genres** sorted to the top and smart **Time Travel** detection) showing large posters, white titles, release-stage pills (`Coming soon`, `In theaters`, `New release`), smart date sublines (year for released films, `VOD: <date>` for films still in theaters, full release date for coming soon), short descriptions, priority pills, and configurable popcorn audience scores. Tap any movie for a popup with aligned priority (`High` / `Medium` / `Low`) and status (`Completed` / `Won't Watch`) buttons, **Pin to Top**, **Fix Match**, or **Full Movie Page**.
    - **Random**: Infinite-loop swipeable poster carousel of released streaming/VOD films (excluding in-theaters-only titles), enlarged poster modal with plot overview, configurable popcorn audience score, Netflix badge, and random picks (`Random Top 5` & `Random All High`) with October horror/thriller and December holiday rules.
  - **Diary**: Unified `All` · `Movies` · `TV Shows` · `Rewind` log with rating/heart filter, inline magnifying-glass live search, configurable popcorn audience scores across both rated movies and rated TV seasons, **The Rewind** (`YYYY Rewind` cards built from `5.0 ★` + `❤️` picks with combined watched movie + completed TV season totals), and a top-right **Statistics** button featuring **`Total` · `Movies` · `Shows`** subpages, a **Year selector**, clear **`YYYY: hours (~days)` Year-over-Year watch time comparison**, rounded hours & `(~x days)` total watch time, completed seasons/series counts, and **Recently Watched** strictly filtered by watch date.
- **Instant Frame-1 Cold Start & Tab Navigation**: Persists compact binary UI snapshots (`ProgressSnapshotStore` & `ShowboxdSnapshotStore`) alongside pre-scaled WebP poster thumbnails (`InstantPosterCache`) and a 4-thread HTTP/2 `ShowboxdGlideModule` cache so **Shows**, **Movies**, and **Diary** render text and poster art immediately on the first frame—even after force-closing the app.
- **Configurable Audience Rating Source**: Pick **Rotten Tomatoes**, **IMDb** (Cinemeta + OMDb + cached official IMDb public ratings dataset fallback), **TMDB**, or **Metascore** right at the top of **Settings -> General & UX -> Audience Rating Source** (popcorn icon) to control the score displayed across **Shows**, **Movies**, and **Diary**, with all 4 sources pre-loaded in the background for instant Movie & Show detail pages.
- **Smart Movie Release Notifications**: Configure in **Settings -> Notifications** which categories trigger alerts (**Theaters** and/or **VOD / Streaming**) and pick your preferred daily notification time, with each alert explicitly stating whether the film arrived in theaters or on VOD/Streaming.
- **Scrob Sync & Runtime API Keys (No Hardcoded Secrets)**: Configure your self-hosted **Scrob** server connection, manual/scheduled sync, and runtime **OMDb / TMDB / Trakt** API keys directly inside **Settings -> Sync & Integrations** (or provide build-time defaults via gitignored `local.properties`).

## Setup & Build

1. **Requirements**: Android Studio / Android SDK (`compileSdk 36`) and **JDK 21**.
2. **Local Config**: Copy [`local.properties.example`](./local.properties.example) to `local.properties` (gitignored) and set `sdk.dir` (plus any optional build-time defaults):
   ```bash
   cp local.properties.example local.properties
   ```
   Optionally add `app/keystore.properties` (also gitignored) for release signing.
3. **Build & Test**:
   ```bash
   ./gradlew assembleDebug testDebugUnitTest
   ```
4. **In-App Configuration**: Open **Settings -> Sync & Integrations** inside Showboxd to sign in to your Scrob server (all required Scrob lists are checked and created automatically on connect) and optionally enter OMDb / TMDB / Trakt keys.

## Credits

Forked from [Showly](https://github.com/trakt/showly) (`michaldrabik/showly-2.0`).
