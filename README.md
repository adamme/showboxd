# Showboxd

**Showboxd** is a passion-project Android TV show & movie tracker (`com.showboxd.app`), forked from [**Showly**](https://github.com/trakt/showly) and rebuilt to merge what makes **Showly** great (granular TV show & movie watch progress tracking) with what makes **Letterboxd** great (chronological watch Diary, half-star ratings, Favorites, and Year-in-Review Rewinds).

Showboxd works best and is designed to be used with a self-hosted [**Scrob**](https://github.com/adamme/scrob) server for bidirectional synchronization, alongside optional OMDb, TMDB, Trakt, Wikidata, and Wikipedia integrations.

## Why Showboxd?

- **Showly Watch Progress**: Track TV shows episode-by-episode (`Progress`), view upcoming schedules (`Calendar`), drop shows you've stopped watching (with auto-undrop if you resume), and track your full TV & movie `Collection`.
- **Letterboxd-Style Diary & Ratings**: Dedicated **Diary** bottom tab with monthly chronological watch logs, half-star (`0.5–5.0 ★`) ratings, `❤️ Favorites`, completed TV series rating averages, quick-log watch entries, and pre-sunrise (`< 4:00 AM`) date prompts.
- **Scrob-First Bidirectional Sync**: Connects to any self-hosted Scrob instance (Username/Password + optional 2FA, or API Key, plus optional Cloudflare Access Service Token headers). Automatically initializes and syncs private Scrob lists (`High Priority`, `Medium Priority`, `Low Priority`, `Pinned 📌`, `Favorites ❤️`).

## Key Features

- **3 Bottom Navigation Tabs (`Progress` · `Collection` · `Diary`)**:
  - **Progress (Shows)**: Episode progress tracker (`Progress`) and upcoming airings (`Calendar`), with per-season and series average ratings and Drop Show support.
  - **Collection (Shows & Movies mode switch)**:
    - **Movies (`Browse` · `Random` · `History` · `Watchlist` + `+ Add`)**:
      - **Browse**: Clean frameless Collection-style watchlist (`All`, `High`, `Watch now only`, `Hide unreleased`) showing large posters, white titles, release-stage pills (`Coming soon`, `In theaters`, `New release`), smart date sublines (year for released films, `VOD: <date>` for films still in theaters, full release date for coming soon), short descriptions, priority pills, and configurable popcorn audience scores. Tap any movie for a popup with aligned priority (`High` / `Medium` / `Low`) and status (`Completed` / `Won't Watch`) buttons, **Pin to Top** (synced to Scrob's `Pinned 📌` list), **Fix Match** (re-match via multi-source search), or **Full Movie Page**.
      - **Random**: Infinite-loop carousel of released streaming/VOD films (excluding in-theaters-only titles), enlarged poster modal with plot overview, configurable popcorn audience score, Netflix badge, and random picks (`Random from Top 5` & `All High`) with October horror/thriller and December holiday rules.
      - **History & Watchlist**: Full `All` views of watched and watchlisted movies displaying the configured audience rating source with the popcorn icon alongside your own star ratings, plus sorting, filtering, search, and a top-right **`+ Add`** button for multi-source movie search across Scrob, Trakt, Wikidata, OMDb/IMDb, and Wikipedia.
    - **Shows**: `History`, `Watchlist`, and `Dropped` tabs with sorting, filtering, and search.
  - **Diary**: Unified `All` · `Movies` · `TV Shows` watch log, **The Rewind** (`YYYY Rewind` year-in-review cards built from `5.0 ★` + `❤️` picks), and a top-right **Statistics** button featuring **`Total` · `Movies` · `Shows`** subpages, a **Year selector**, and **Year-over-Year watch hours comparison**.
- **Configurable Audience Rating Source**: Pick **Rotten Tomatoes**, **IMDb**, **TMDB**, or **Metascore** in **Settings -> General & UX -> Audience Rating Source** (popcorn icon) to control the audience score displayed across Browse, Random, Collection History, and Collection Watchlist.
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
