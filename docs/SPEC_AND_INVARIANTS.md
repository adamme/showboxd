# Showboxd Product Specification & Architectural Invariants

> Living contract for Showboxd's custom features, product rules, and storage/sync invariants.
> Read this before changing product logic, Scrob sync, caches, snapshots, ratings, genres, or notifications, and update it whenever an intentional product rule changes.

## 1. Product Overview & Navigation

- **Package & Repo**: `com.showboxd.app` (forked from Showly), synced against a self-hosted **Scrob** server.
- **3 Bottom Navigation Tabs**: `Shows` · `Movies` · `Diary` (with `Statistics` opened from Diary).
- **Scrob-First Bidirectional Sync**: Automatically initializes and syncs private Scrob lists (`High Priority`, `Medium Priority`, `Low Priority`, `Pinned 📌`, `Favorites ❤️`), Watchlist, Watched history, and Dropped shows.
- **Secrets Policy**: Zero hardcoded API keys, tokens, credentials, or personal server URLs. All keys are configured in-app under **Settings -> Sync & Integrations** (or build-time defaults via gitignored `local.properties`).

## 2. Feature Specifications & Product Rules

### Shows — Up Next & Watch Timestamps
- **Most-Recently-Watched Anchor**: *Up Next* progresses from the most-recently-watched episode anchor rather than jumping ahead to a later season when an earlier season was watched more recently.
- **Timestamp Resolution (`ScrobSyncRepository.resolveSyncedEpisodeWatchedAt`)**:
  - Unwatched episode -> `null`.
  - Watched episode -> exact `historyWatchedAt`, else `remoteEpisodeWatchedAt`, else preserved `localWatchedAt` (never fabricate a current timestamp when unknown).
- **Phantom Watch Date Cleanup (`ScrobSyncRepository.shouldClearPhantomWatchedAt`)**:
  - Clears fabricated recent dates during full sync (when `historyExhausted` or `localWatchedAtMs >= oldestFetchedHistoryMs`).
  - During `quickMode`, never wipes older real watch dates outside the fetched history window (`showHasHistoryInWindow && localWatchedAtMs > oldestFetchedHistoryMs`).

### Shows — Watchlist, Pinning & Dropped
- `hydrateWatchlistShowsDetails()` persists `overview` and `genres` directly into SQLite `shows`.
- Top pinning syncs bidirectionally to Scrob's `Pinned 📌` list.
- Resuming a dropped show auto-undrops it.

### Movies — Lifecycle Stages & New Release Window
- **4 Lifecycle Stages**: `COMING_SOON`, `IN_THEATERS`, `NEW_RELEASE`, `AVAILABLE`.
- **Configurable New Release Window (`1–6 months`)**: Set in **Settings -> General & UX**. Changing it immediately invalidates the watchlist metadata cache so tags update right away.
- **Catalog Cutoff**: Films with `year <= today.year - 2` or original release date older than `365 days` ignore digital re-issue dates so catalog movies never re-classify as `NEW_RELEASE`.
- **Earliest Home Release Date**: When VOD and streaming dates differ, the **earliest** valid home release date wins (never overwritten by a later SVOD window).

### Movies — Watchlist (Browse) Sorting, Filtering & Summaries
- **Configurable Sort Mode (`BrowseSortMode`)**: `New release on top` vs `Pinned on top` in **Settings -> General & UX**, enforced strictly with chronological `releaseDate` tie-breaking.
- **Filters**: `All` / `Watch Now` / `Hide Unreleased`, Priority + minimum audience score, and multi-select Genres.
- **Summaries Always Present**: Every watchlist row must display a short summary (`enriched.plot.ifBlank { movie.overview }`). Because Scrob list payloads omit `overview`, summaries are permanently hydrated into SQLite `movies.overview` via `hydrateWatchlistMoviesDetails()` (fast direct TMDB v3 JSON -> Scrob detail -> Wikipedia REST summary).

### Movies — Genres (`Time Travel` & `Christmas`)
- **`Genre.CHRISTMAS` is Movies-only** — excluded from Shows genre pickers.
- **Public-DB Vetting Order**: TMDB Keywords (curated lowercase keyword `name` strings) -> Wikipedia film categories -> live-verified Wikidata QIDs (`Q28026639`, `Q19809`, `Q106010`, `Q315796`, `Q130881`, `Q746851`, `Q956699`).
- **Hard Rules**:
  - Never hardcode unverified numeric TMDB keyword IDs.
  - Exclude New Year's Eve, generic `"holiday"` / `"holiday season"`, `"north pole"`, `"christmas island"`, and character/place-name false positives (e.g., *Santa Monica*, *Dr. Christmas Jones*, *The Godfather Part II*).
  - Store Christmas vetting in dedicated preference storage (`SHOWBOXD_CHRISTMAS_VET_V3_JSON`), **never** inside `showboxd_metadata_cache.json`.

### Movies — Random ("Tonight") Carousel
- Only includes `isWatchNow` movies (excludes `IN_THEATERS` and `COMING_SOON`).
- Keeps a persisted stable Top 5 selection until re-rolled.
- Applies October horror/thriller and December holiday rules.

### Audience Rating Source & Clickable Ratings Strip
- **Global Popcorn Source**: `Rotten Tomatoes` (Popcornmeter audience score only — never critic score fallback), `IMDb`, `TMDB`, or `Metascore`.
- **Always-Clickable Ratings Strip**: Every rating icon on Movie and Show Details pages (including Rotten Tomatoes) must always be clickable, opening either the normalized direct page URL or a `Uri.encode` search fallback. `RatingsStripView` uses a live callback provider so clickability never depends on bind order.

### Notifications (Show Air Time & Movie VOD/Theatrical)
- **TV Shows**: Notify at episode air time.
- **Movies (`ScrobSyncRepository.resolveVodNotificationKeyIfDue`)**:
  - VOD/Streaming alerts fire **at most once per movie** (dedup key `<tmdbOrTrakt>:VOD_STREAMING`), strictly on the **earliest** valid VOD/streaming date.
  - Never fires a second time when SVOD arrives weeks later, and never fires for catalog titles.
  - Respects the user's configured notify hour/minute (default **12:00 PM** local time); never fires early (e.g., at 3:00 AM).

### Diary, Half-Star Ratings, Rewind & Statistics
- **Half-Star Ratings**: `0.5–5.0 ★` (`1–10` internal integer scale).
- **Pre-Sunrise Prompt**: Logs before `4:00 AM` prompt for the watch date.
- **Completed Seasons (`ScrobSyncRepository.isSeasonCompletedAndEnded`)**: Strict check ensuring specials (`seasonNumber <= 0`) are excluded, all planned regular episodes are watched, and no episode airs in the future.
- **Rewind & Statistics**: `YYYY Rewind` surfaces `5.0 ★` + `❤️` picks; Statistics shows `Total` · `Movies` · `Shows` with YoY hours/days comparison and `Recently Watched` filtered strictly by `watchedAt`.

## 3. Architectural & Storage Invariants

1. **Metadata Cache Capacity & Isolation (`ScrobConfigProvider`)**:
   - `METADATA_CACHE_MAX_ENTRIES = 6000` and `METADATA_CACHE_TRIM_TARGET = 5000` so watched movies (`1,400+`) and watchlist movies (`550+`) never evict each other.
   - Auxiliary feature backfills (such as Christmas vetting) must use their own preference/file storage and never write empty stubs into `showboxd_metadata_cache.json`.
   - `pruneEmptyMetadataStubs()` removes entries where `plot`, `posterUrl`, `rtAudienceScore`, `imdbScore`, `metascore`, and `vodDate` are all blank.
2. **Non-Destructive SQLite Sync (`ScrobSyncRepository`)**:
   - Scrob list sync items often omit `overview`, `genres`, `imdbId`, `releaseDate`, `runtime`, and `rating`.
   - `mergeMovieWithExisting()` and `mergeShowWithExisting()` must **never** overwrite non-blank local SQLite columns with blank remote fields, and must always preserve `existing.idTrakt` and `existing.createdAt`.
3. **Fast Background Hydration**:
   - Bulk startup/background hydrators must use direct JSON APIs with bounded concurrency so they complete in seconds before Android freezes the background process.
   - Never run HTML scraping (Rotten Tomatoes, Metacritic) or rate-limited Wikidata SPARQL across hundreds of items during bulk hydration.
   - Prioritization (`sortWatchlistRowsForHydration`): visibly blank plots (missing from both SQLite and cache) -> released before unreleased -> priority (`HIGH` > `MEDIUM` > `LOW` > unprioritized) -> newest release date first.
4. **Binary Snapshot Versioning (`ShowboxdSnapshotStore`)**:
   - Bump `ShowboxdSnapshotStore.VERSION` whenever `WatchlistMovieEntry`, `EnrichedMovieMetadata`, or `DiaryEntry` schema or cached field invariants change so stale snapshots are rejected cleanly on launch.
5. **JVM Test & CI Lint Constraints**:
   - Pure JVM unit tests in `:data-remote` cannot depend on Android's stub `org.json.JSONObject` or `android.net.Uri`. Extract pure Kotlin helpers for unit testing.
   - Follow `.editorconfig` (`indent_size = 2`, `max_line_length = 120`, trailing newline). CI runs `ktlint 1.5.0`.

## 4. Pre-Deploy Verification Checklist

1. Check `ktlint 1.5.0` passes on all added/modified `.kt` files.
2. Run relevant unit/invariant test suites (or all 14 CI module suites for cross-cutting changes):
   ```bash
   ./gradlew :data-remote:testDebugUnitTest :repository:testDebugUnitTest \
     :ui-progress:testDebugUnitTest :ui-progress-movies:testDebugUnitTest \
     :ui-my-movies:testDebugUnitTest :app:assembleDebug
   ```
3. Add a regression test for every bug fixed.
4. Commit and push to `origin/master` (never commit `local.properties`, keystores, or secrets).
5. Install `app/build/outputs/apk/debug/app-debug.apk` in-place onto the Pixel 9 Pro (`adb install -r`).
