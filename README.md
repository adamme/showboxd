# Showboxd

**Showboxd** is a passion-project Android TV show & movie tracker (`com.showboxd.app`), forked from [**Showly**](https://github.com/trakt/showly) and rebuilt to merge what makes **Showly** great (granular TV show & movie watch progress tracking) with what makes **Letterboxd** great (chronological watch Diary, half-star ratings, Favorites, and Year-in-Review Rewinds).

Showboxd works best and is designed to be used with a self-hosted [**Scrob**](https://github.com/adamme/scrob) server for bidirectional synchronization, alongside optional OMDb, TMDB, Trakt, Wikidata, and Wikipedia integrations.

## Why Showboxd?

- **Showly Watch Progress**: Track TV shows episode-by-episode (`Progress`), view upcoming schedules (`Calendar`), manage `My Shows`, `Watchlist`, and `Dropped` shows (with auto-undrop if you resume), directly inside the **Shows** tab.
- **Letterboxd-Style Diary & Ratings**: Dedicated **Diary** bottom tab with monthly chronological watch logs, half-star (`0.5–5.0 ★`) ratings, `❤️ Favorites`, completed TV series rating averages, quick-log watch entries, and pre-sunrise (`< 4:00 AM`) date prompts.
- **Scrob-First Bidirectional Sync**: Connects to any self-hosted Scrob instance (Username/Password + optional 2FA, or API Key, plus optional Cloudflare Access Service Token headers). Automatically initializes and syncs private Scrob lists (`High Priority`, `Medium Priority`, `Low Priority`, `Pinned 📌`, `Favorites ❤️`).

## Key Features

- **3 Bottom Navigation Tabs (`Shows` · `Movies` · `Diary`)**:
  - **Shows (`Shows` · `Calendar` · `Watchlist`)**: Unified top-level home for TV tracking (`Progress` · `My Shows` · `Dropped` under **Shows**, alongside top-level **Calendar** and **Watchlist**) with per-season and series average ratings, sorting (including **Priority** sort on Watchlist), `Genres` filtering (including smart **Time Travel** detection), Drop Show support, and a redesigned **Watchlist** tab with **`+ Add`** show search, `All` / `High` priority filter pills, series descriptions, `Coming soon` & priority badges, and top pinning synced to Scrob's `Pinned 📌` list (plus an explicit status switcher on Show Details).
  - **Movies (`Watchlist` · `Random` + `+ Add`)**:
    - Consolidated top live **Search** bar (with inline filter-as-you-type and clear button) alongside settings access, large top-level tab typography, and the **`+ Add`** button for multi-source movie search across Scrob, Trakt, Wikidata, OMDb/IMDb, and Wikipedia.
    - **Watchlist**: Clean frameless watchlist (`All`, `High`, `Watch now only`, `Hide unreleased`, plus multi-select **Genres** filter with **pin/favorite genres to top** and smart **Time Travel** detection from Wikidata + plot keywords) showing large posters, white titles, release-stage pills (`Coming soon`, `In theaters`, `New release`), smart date sublines (year for released films, `VOD: <date>` for films still in theaters, full release date for coming soon), short descriptions, priority pills, and configurable popcorn audience scores. Tap any movie for a popup with aligned priority (`High` / `Medium` / `Low`) and status (`Completed` / `Won't Watch`) buttons, **Pin to Top** (synced to Scrob's `Pinned 📌` list), **Fix Match** (re-match via multi-source search), or **Full Movie Page**.
    - **Random**: Infinite-loop swipeable poster carousel of released streaming/VOD films (excluding in-theaters-only titles), enlarged poster modal with plot overview, configurable popcorn audience score, Netflix badge, and random picks (`Random from Top 5` & `All High`) with October horror/thriller and December holiday rules.
  - **Diary**: Unified `All` · `Movies` · `TV Shows` watch log with rating/heart filter + inline magnifying-glass live search, configurable popcorn audience scores on rated movies, **The Rewind** (`YYYY Rewind` year-in-review cards built from `5.0 ★` + `❤️` picks with combined watched movie + completed TV season totals), and a top-right **Statistics** button featuring **`Total` · `Movies` · `Shows`** subpages, a **Year selector**, **Year-over-Year watch hours comparison**, rounded hours & `(~x days)` total watch time, completed seasons/series counts, and **Recently Watched** strictly filtered by watch date.
- **Configurable Audience Rating Source**: Pick **Rotten Tomatoes**, **IMDb**, **TMDB**, or **Metascore** in **Settings -> General & UX -> Audience Rating Source** (popcorn icon) to control the audience score displayed across Movies (`Watchlist` & `Random`) and Diary rated movie entries.
- **Smart Movie Release Notifications**: Configure in **Settings -> Notifications** which categories trigger alerts (**Theaters** and/or **VOD / Streaming**) and pick your preferred daily notification time, with each alert explicitly stating whether the film arrived in theaters or on VOD/Streaming.
- **Runtime API Keys (No Hardcoded Secrets)**: OMDb, TMDB, and Trakt keys can be provided in gitignored `local.properties` or configured directly inside **Settings -> Sync & Integrations**.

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
