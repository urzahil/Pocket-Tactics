# Pocket Tactics

An offline chess tactics trainer for Android. Pocket Tactics downloads the open [Lichess puzzle database](https://database.lichess.org/#puzzles) onto your phone once, then lets you solve puzzles with no connection, filtered by rating and tactical theme, while it tracks your own puzzle rating.

## Features

- **Fully offline play.** The whole Lichess puzzle archive (`lichess_db_puzzle.csv.zst`) is downloaded in its compressed form, then decompressed and imported into a local Room database. No uncompressed copy is ever written to disk, and the compressed file is deleted once imported.
- **Background download.** The download and import run as a foreground service with a progress notification, so they continue when you leave the app.
- **Resumable download.** A dropped connection is retried and picks up from the bytes already saved, and so does a download you stopped from the app or the notification. Stopping during the import keeps everything imported so far.
- **Storage check.** The imported catalog takes about 11 times the archive's size (about 3.4 GB for the 310 MB archive of November 2026), so the app checks for that much free space before downloading and again before importing, and stops with a clear message if storage runs out anyway.
- **Safe refresh.** Refreshing never empties the catalog first. Puzzles are updated in place, and puzzles Lichess has dropped are removed only once the whole new archive has arrived, so a failed or stopped refresh leaves your library as it was.
- **Interactive board**
  - Tap-to-move and drag-and-drop, with legal-move highlights and a promotion picker on the promotion file.
  - Moves slide across the board, with optional move and capture sounds and haptics.
  - The opponent's setup move is played automatically, and the board is oriented to the side you play.
  - Two-stage **hints** (first the piece, then the target square), **Solution** reveal, **Retry** and **Skip**.
  - Step back and forward through the moves played, or tap any move in the history strip to jump to it.
  - Any move that delivers checkmate is accepted, even when it differs from the stored solution.
  - Once a puzzle is over, the board is free: try sidelines for either side from any move, then go back to the solution. Links open the puzzle and its source game on Lichess.
  - Optionally, the puzzle's themes stay hidden until it is solved, so they do not give the idea away.
  - Playable with TalkBack and Switch Access: every square reads out its piece and can be activated.
- **Filters.** Pick a rating range, or **My level** (±200 around your rating, following it as it changes), and combine any of the Lichess tactical themes (fork, pin, back-rank mate, mate in 2, …). Each theme shows how many unsolved puzzles match, and the total updates live as you drag the rating slider.
  - The slider spans the lowest to the highest puzzle rating in your library, rounded out to steps of 50 (350–3350 for the current Lichess archive), and follows it after every download or refresh.
  - A handle at either end means "no limit" on that side, so **All**, **<1200** and **2200+** keep including the easiest and hardest puzzles whatever a refresh brings. A range you narrowed yourself is kept.
- **Rating and stats**
  - An Elo-style puzzle rating (starts at 1500, K = 32). A puzzle counts as a win only if you solve it with no mistakes and no hint. As on Lichess, the first mistake or hint (or revealing the solution) rates it as a loss right away, so closing the app cannot dodge it. Each puzzle is rated once: a puzzle you missed can come up again, but playing it again is unrated.
  - A rating-over-time chart, peak rating, current and best streak, accuracy per theme, and a list of recent puzzles; tap one to play it again (unrated).
- **Solved puzzles stay solved.** Solves and rating history live in their own small database (`user_progress.db`), apart from the catalog. Refreshing the catalog never brings back puzzles you've already solved, and the progress database is included in Android's cloud backup (the multi-gigabyte catalog is not, and is downloaded again after a restore).
- **Monthly refresh reminder.** Once the local catalog is more than 30 days old, the app suggests a refresh.
- **Board palettes:** Walnut Wood, Tournament Green and Slate Stone.
- Adaptive layout: a bottom navigation bar on phones and a navigation rail on wide screens.

## Tech stack

- Kotlin and Jetpack Compose with Material 3
- Room for the puzzle catalog (`pocket_tactics.db`) and, separately, the solved ledger and rating history (`user_progress.db`); DataStore for preferences
- OkHttp and [zstd-jni](https://github.com/luben/zstd-jni) for downloading and decompressing the archive
- A self-contained chess rules engine in pure Kotlin: FEN parsing, legal move generation including castling, en passant, promotion and pins, check and mate detection, UCI parsing and SAN output
- WorkManager for the background download
- JUnit, Robolectric, Compose UI tests and MockWebServer for unit tests

## Project structure

```
app/
├── schemas/                     # Exported Room schemas, used by the migration tests
└── src/main/java/rocks/urzahil/pockettactics/
    ├── PocketTacticsApplication.kt  # Owns the shared repository
    ├── MainActivity.kt          # Scaffold, navigation bar / rail
    ├── chess/                   # ChessEngine (rules) and ChessModels (board, moves, pieces)
    ├── data/                    # Room databases (catalog, progress) and DAOs, Lichess downloader
    │                            # and CSV parser, repository, preferences, Elo, theme names
    ├── download/                # WorkManager worker and the controller the UI observes
    └── ui/
        ├── MainViewModel.kt     # Puzzle state machine, filters, download control
        ├── components/          # ChessBoardView, move sounds
        ├── icons/               # The few Material icons beyond the core set
        ├── screens/             # Play, Topics (filters), Stats (dashboard), Library (download)
        └── theme/               # Colors, typography, board palettes
```

## Building

Requirements: JDK 21 or newer (Robolectric needs it to run the unit tests against Android SDK 36) and the Android SDK (compileSdk 37.2, targetSdk 36, minSdk 24).

The build uses Gradle 9.9.3, Android Gradle Plugin 9.5.3, Kotlin 2.4.21 and KSP 2.3.14; versions live in `gradle/libs.versions.toml`. AGP 9 compiles Kotlin itself, and the Kotlin version used is set by the Compose compiler plugin's version (`kotlin` in the catalog).

```bash
./gradlew testDebugUnitTest lintDebug
```

The puzzle-selection benchmark is skipped unless asked for; the variable sets the size of the synthetic catalog it builds:

```bash
PUZZLE_SELECTION_BENCHMARK=300000 ./gradlew testDebugUnitTest --tests '*PuzzleSelectionBenchmark*'
```

```bash
./gradlew assembleDebug
```

The debug build is signed with `debug.keystore` in the project root when it is there, so debug builds from different machines can be installed over each other. That file is gitignored; without it the build uses the Android Gradle plugin's own debug key. To create one:

```bash
keytool -genkeypair -keystore debug.keystore -storepass android -keypass android -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug,O=Android,C=US"
```

### Release builds

The release signing config reads its keystore from the environment.

| Variable | Meaning |
| --- | --- |
| `KEYSTORE_PATH` | Path to the upload keystore (defaults to `my-upload-key.jks` in the project root) |
| `STORE_PASSWORD` | Keystore password |
| `KEY_ALIAS` | Name of the signing key inside the keystore (defaults to `upload`) |
| `KEY_PASSWORD` | Password of that key |

To list the aliases in a keystore:

```bash
keytool -list -keystore my-upload-key.jks
```

```bash
./gradlew assembleRelease bundleRelease
```

Release builds are minified and resource-shrunk with R8. Keep the generated `app/build/outputs/mapping/release/mapping.txt` to read crash stack traces; `play-release.yml` uploads it to Google Play.

### Database changes

The Room schema of every version is exported to `app/schemas/` and checked in. When you change an entity, bump the database version, add a `Migration` to `AppDatabase.ALL_MIGRATIONS`, build once to export the new schema, and commit it. `MigrationTest` builds each older version from its schema and checks that it migrates.

### Maven Central rate limits

If dependency or Robolectric downloads fail with HTTP 429, set `MAVEN_CENTRAL_MIRROR` (CI uses `https://maven-central.storage-download.googleapis.com/maven2`). Gradle resolves through the mirror first and falls back to Maven Central, and Robolectric fetches its `android-all` jars from the mirror too.

## GitHub Actions

| Workflow | Trigger | What it does |
| --- | --- | --- |
| `ci.yml` | Push to `main`, pull requests | Unit tests, lint and a debug APK, uploaded as an artifact. Test and lint reports are uploaded if the run fails. |
| `release-apk.yml` | Manual | Builds a signed release APK and AAB and uploads them as artifacts. When run from a tag, it also publishes a GitHub Release for that tag. |
| `play-release.yml` | Manual, from a branch | Bumps `versionCode`, builds a signed AAB, commits and tags the bump (`v<versionName>-<versionCode>`), uploads the bundle to the Google Play **closed testing (alpha)** track and publishes a GitHub Release. |
| `cleanup.yml` | Daily, or manual | Deletes completed workflow runs older than 3 days, keeping the 3 newest. |

Repository secrets used by the release workflows:

| Secret | Used by | Meaning |
| --- | --- | --- |
| `KEYSTORE_BASE64` | both | The upload keystore, base64-encoded (`base64 -w0 my-upload-key.jks`) |
| `STORE_PASSWORD` | both | Keystore password |
| `KEY_ALIAS` | both | Name of the signing key inside the keystore |
| `KEY_PASSWORD` | both | Password of that key |
| `PLAY_SERVICE_ACCOUNT_JSON` | `play-release.yml` | JSON key of a Google Cloud service account with release access to the app in the Play Console |

The Play API can't create an app, so the first release of `rocks.urzahil.pockettactics` has to be uploaded by hand in the Play Console before `play-release.yml` can publish updates.

## Tests

```bash
./gradlew testDebugUnitTest
```

The unit tests cover the chess rules and SAN output, the CSV parser, the Elo calculator, the DAO queries, the database migrations, the downloader (against a local MockWebServer, including truncated and failed downloads), the preferences store, the mapping of the background work state, the ViewModel's puzzle flow (solving, mistakes, hints, skipping, revealing, exploring, restoring after process death), the board's accessibility and promotion picker, and the Topics screen.

## License

Released under the [GNU General Public License v3.0](LICENSE).

## Credits

Puzzles come from the [Lichess open database](https://database.lichess.org/), released under [CC0](https://creativecommons.org/publicdomain/zero/1.0/). Pocket Tactics isn't affiliated with Lichess.
