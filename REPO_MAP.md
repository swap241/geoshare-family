# GeoShare Family Fork (`KinCircle`) — Exact Repository Map

> **Upstream:** `https://github.com/VitalyOstanin/geoshare.git` (MIT License)
> **Pinned Upstream Commit:** `fc0fa164fd82fcd6ec38d2868192ea30262074a7`
> **Audited:** 2026-12-28 (read-only audit before any fork edits; fork divergences noted in `FORK_CHANGES.md`)
> **Key Architecture Fact:** No `google-services.json` is compiled into the APK. `FirebaseInitProvider` is removed in `android/app/src/main/AndroidManifest.xml`; each device fetches `https://<site>.web.app/geoshare.json` at join time and initializes Firebase dynamically in `Connections.kt`.

---

## 1. Root & Toolchain Versions

| File | Purpose |
|---|---|
| `LICENSE` | MIT License, `Copyright (c) 2026 Vitaly Ostanin` (preserve intact) |
| `.gitignore` | Gradle, keystore, Firebase config, and local secrets exclusions |
| `.editorconfig` | `max_line_length = 100` (`*.kt`, `*.kts`, `*.js`, `*.mjs`); 4-space indent (2-space YAML) |
| `firebase.json` | Hosting (`web/public`, `/join` -> `/join.html`, strict CSP), Firestore rules/indexes, emulators (`firestore:8080`, `auth:9099`) |
| `tools/versions.env` | Single source of truth for pinned CI/container versions |
| `.github/actions/android-setup/action.yml` | Composite action installing Temurin JDK + Android SDK packages |
| `.github/workflows/ci.yml` | Upstream checks (`android`: ktlint/detekt/lint/coverage; `web`: npm audit, licenses, web coverage, eslint, mdlint, shellcheck, rules) |
| `.github/workflows/release.yml` | Upstream tag-gated release workflow (uses `tools/sign-release.sh` & `android/release-fingerprints.txt`) |

### Exact Pinned Versions (verified from `tools/versions.env`, `android/gradle/libs.versions.toml`, `gradle-wrapper.properties`)

| Tool / SDK | Exact Value | Source |
|---|---|---|
| Gradle Wrapper | `9.8.2` (`gradle-9.8.2-bin.zip`) | `android/gradle/wrapper/gradle-wrapper.properties` |
| Gradle (`versions.env` bootstrap) | `9.8.1` | `tools/versions.env` (`GRADLE_VERSION`) |
| JDK (Gradle / Kotlin) | `25` (Temurin) | `tools/versions.env` (`JDK_VERSION`) |
| JDK (Firestore Emulator) | `21` (Temurin) | `tools/versions.env` (`FIREBASE_JRE_VERSION`) |
| Node.js | `24` (`engines: >=24.12.0` in both `package.json`) | `tools/versions.env`, `web/package.json`, `firebase/tests/package.json` |
| `firebase-tools` | `15.34.0` | `tools/versions.env` (`FIREBASE_TOOLS_VERSION`) |
| `compileSdk` / Platform | `37` / `android-37.0` | `tools/versions.env` (`ANDROID_COMPILE_SDK`, `ANDROID_PLATFORM`) |
| `buildToolsVersion` | `37.0.0` | `tools/versions.env` (`ANDROID_BUILD_TOOLS`) |
| `minSdk` / `targetSdk` | `26` (Android 8) / `36` | `android/app/build.gradle.kts` |
| Android Gradle Plugin (`agp`) | `9.5.0` | `android/gradle/libs.versions.toml` |
| Kotlin (Compose plugin; AGP 9 built-in Kotlin) | `2.4.21` | `android/gradle/libs.versions.toml` |
| Compose BOM | `2026.09.00` | `android/gradle/libs.versions.toml` |
| Firebase BOM | `35.1.0` (`firebase-firestore`, `firebase-auth`) | `android/gradle/libs.versions.toml` |
| Play Services Location | `21.4.0` | `android/gradle/libs.versions.toml` |
| MapLibre Android | `13.7.1` | `android/gradle/libs.versions.toml` |
| `ktlint` / `ktlintPlugin` | `1.8.0` / `14.2.0` | `android/gradle/libs.versions.toml` |
| `detekt` | `2.0.0-alpha.6` (function length on `src/main/kotlin`) | `android/gradle/libs.versions.toml` |
| `appVersionName` / `appVersionCode` | `0.3.0` / `1` (release uses `tools/version-code.sh` -> `300`) | `android/gradle.properties` |
| ABI filters | `arm64-v8a`, `x86_64` | `android/app/build.gradle.kts` |
| Compiler strictness | `allWarningsAsErrors = true`, `lint.error += "UnusedResources"`, AboutLibraries `strictMode = FAIL` | `android/app/build.gradle.kts` |
| Cross-side contract tests | `web/tests/shared-constants.test.mjs` enforces Kotlin <-> JS <-> `firestore.rules` <-> `gradle.properties` parity | `web/tests/shared-constants.test.mjs` |

---

## 2. Firebase & Security Rules (`firebase/`)

| File | Purpose |
|---|---|
| `firebase/firestore.rules` | Complete backend (1,103 lines, `rules_version = '2'`, no catch-all `match /{document=**}`) |
| `firebase/firestore.indexes.json` | Firestore index definitions |
| `firebase/data-model.md` | Authoritative doc schema & design rationale (note: stale paragraph claiming `Idle`/`Moving` are unimplemented — both exist in `GeofenceSource.kt` and `MovementSource.kt`) |
| `firebase/emulator/seed.mjs` | Emulator seed (`demo-geoshare`, group `family`) |
| `firebase/emulator/showcase-seed.mjs` | Screenshot showcase seed |
| `firebase/emulator/rest.mjs` | Emulator REST helpers (`FOREVER = '9999-12-31T00:00:00Z'`) |
| `firebase/tests/package.json` | `@firebase/rules-unit-testing: 6.0.0`, `firebase: 13.1.0` |
| `firebase/tests/cost/read-cost.mjs` | Read/rule-evaluation cost harness (3 members, 5 devices) |
| `firebase/tests/rules/*.test.mjs` | `access`, `leaving`, `membership`, `owner-founding`, `places-and-settings`, `positions`, `resets`, `running`, `searches`, `sirens`, `the-rest` + `helpers.mjs` |

### Exact Collections & Fields (`firebase/firestore.rules` + `StorePaths.kt`)

| Path | Key Fields | Access Summary |
|---|---|---|
| `project/group` | `group` | `get`: any signed-in user; `list`: false; `create`: once in batch with founding; `update`/`delete`: false |
| `groups/{groupId}` | `members` (`<=50`), `admins`, `owner` (console-only), `name` (`1–60`) | `read`: member; `create`: `foundingAllowed()` (`// @project-owner` marker replaced at deploy); `update`: `joining`/`administering`/`renaming`/`leaving`; `delete`: false |
| `invitations/{code}` | `createdBy`, `expiresAt` (`<= now+25h`), `email` (`<=254`) | `get`: admin; `list`: false; `create`: admin; `update`: false; `delete`: admin or `spentByJoining()` |
| `joins/{uid}` | `code` (`^[A-Z2-9]{8}$`) | `read`/`delete`: self; `create`/`update`: self + `groupExists()` |
| `falsePlaces/{placeId}` | `latitude`, `longitude`, `radiusMetres` (`0..50000`), `named?` (`<=100`) | `read`: member; `create`/`update`/`delete`: admin |
| `settings/{key}` | `key == 'circling'`: `answers`, `withinSeconds`, `roundness`, `widestMetres`, `tightestMetres`, `steadiness`, `turnedDegrees`, `slowestMps` | `read`: member; write/delete: admin |
| `searches/{uid}.{deviceId}` | `openedBy`, `startedAt`, `renewedBy`, `renewedAt` (`== request.time`), `hours` (`1..72`), `phoneName?` | `read`: member; `create`/`update`: admin; `delete`: admin or search owner |
| `sirens/{uid}.{deviceId}` | `calledBy`, `calledAt`, `heardAt`, `stoppedBy`, `stoppedAt` (server timestamps) | `get`/`create`/`update`: admin or siren owner (`mayCall()`) |
| `resets/{uid}.{deviceId}` | `askedBy`, `askedAt`, `doneAt` (server timestamps) | `get`/`create`/`update`: admin or reset owner (`mayAsk()`) |
| `members/{uid}` | `displayName` (`<=100`), `photoUrl` (null or `https://lh<N>.googleusercontent.com/...`), `updatedAt` | `read`: member; `create`/`update`: self & member; `delete`: self |
| `grants/{uid}` | `devices` (`<=10` strings), `sharedWith` (map `uid -> timestamp`, `<=50`) | `get`: owner or active grantee; `create`/`update`: owner; `delete`: self |
| `devices/{uid}` | map `{deviceId -> {model, name, onlineAt, mode, batteryPercent (0..100), charging}}` (`<=10`) | `get`: owner, admin, or active grantee; `create`/`update`: owner; `delete`: self |
| `labels/{uid}` | `devices` (`<=500`), `members` (`<=50`, `<=120` chars) | `get`/`create`/`update`/`delete`: self & member |
| `positions/{uid}.{deviceId}` | `memberId`, `latitude`, `longitude`, `takenAt`, `writtenAt`, `mode`, `batteryPercent`, `charging`, `accuracyMetres`, `foundBy`, `settling`, `leftOutCount`, `leftOutReason`, `leftOutSince` | `get`: owner, active grantee, or `searchStands()`; `create`/`update`: owner (full `positionShape` or `onlyTheLeftOutChanged`); `delete`: owner |
| `watch/{uid}.{deviceId}` | `memberId`, `since` (`== request.time`) | `read`: member; `create`/`update`/`delete`: owner |

### Key Rules Helper Functions
- Root: `onTheGlobe(data)`, `longestName()` (`100`), `longestLabel()` (`120`).
- `groups/{groupId}`: `groupDocument()`, `groupMembers()`, `isMember()`, `groupAdmins()`, `isGroupAdmin()`, `founderOf(data)`, `searchStands(phoneId)`, `rosterFits()`, `foundingAllowed()`, `founding()`, `nameFits()`, `renaming()`, `joining()`, `claimedCode()`, `invitationStands()`, `invitedAccount(email)`, `isFounder()`, `leftTheRoster()`, `leftTheAdmins()`, `withinAnAdministrator()`, `administering()`, `leaving()`.
- `positions/{positionId}`: `ownsPosition()`, `grant()`, `permission()`, `mayRead()`, `positionShape()`, `leftOutShape()`, `onlyTheLeftOutChanged()`.

### Rules Test Command (verified from `.github/workflows/ci.yml` & `tools/rules.sh`)
```bash
npm --prefix firebase/tests ci
npx --yes firebase-tools@15.34.0 emulators:exec \
  --only firestore --project demo-geoshare \
  "npm --prefix firebase/tests test"
```
(Underlying script: `node --test --test-concurrency=1 --test-timeout=60000 'rules/*.test.mjs'`. Container wrapper: `tools/rules.sh`.)

---

## 3. Android Application (`android/`)

- **Upstream `namespace`:** `io.github.vitalyostanin.geoshare` (kept for clean upstream cherry-picks)
- **Upstream `applicationId`:** `io.github.vitalyostanin.geoshare` (fork changes to `app.kincircle.geoshare` — see `FORK_CHANGES.md`)
- **Upstream `app_name`:** `Geoshare` in `android/app/src/main/res/values/strings.xml` (`translatable="false"`)
- **Source root:** `android/app/src/main/kotlin/io/github/vitalyostanin/geoshare/`
- **Upstream signing:** `android/app/build.gradle.kts` had no `signingConfigs`; unsigned release built by Gradle and signed externally by `tools/sign-release.sh` checking `android/release-fingerprints.txt` (`GEOSHARE_RELEASE_KEYSTORE`, `GEOSHARE_RELEASE_ALIAS`, `GEOSHARE_RELEASE_PASSWORD`). Fork adds env-var signing config (`KEYSTORE_PATH`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`) with debug fallback.
- **Dynamic Firebase Init:** `project/Connections.kt` creates named `FirebaseApp` instances per connected group from `geoshare.json` (no `google-services.json`).
- **Build & Test Commands (run inside `android/`):**
  - Unit tests: `./gradlew --no-daemon testDebugUnitTest` (note: `ManifestTest.kt` locks exact permissions/exported components; `TranslationTest.kt` enforces EN/RU string parity; `ReleaseCheckTest.kt` checks `BuildConfig.LATEST_RELEASE_URL`)
  - Lint / style / coverage (CI): `./gradlew --no-daemon -Pcoverage ktlintCheck detekt lintDebug createDebugUnitTestCoverageReport`
  - Debug APK: `./gradlew --no-daemon assembleDebug`
  - Release APK: `./gradlew --no-daemon assembleRelease -PappVersionCode=$(tools/version-code.sh)`

### Key Android Components (exact paths under `android/app/src/main/kotlin/io/github/vitalyostanin/geoshare/`)

| Area | Exact Path(s) | Notes / Behavior |
|---|---|---|
| Entry & Application | `MainActivity.kt`, `GeoshareApplication.kt`, `ConnectionLinks.kt`, `SignedInScreen.kt`, `SharingSetup.kt` | `MainActivity` launches `UpdateBoard.refresh` & `checkForUpdateIfDue` on start; `singleTask` handles `https://*.web.app/join` and `*.firebaseapp.com/join` |
| Manifest & Resources | `android/app/src/main/AndroidManifest.xml`, `res/values/strings.xml`, `res/values-ru/strings.xml` | `SharingService` (`foregroundServiceType="location"`, `exported="false"`), `BootReceiver`, `SharingControlService` (`exported="true"`), `FirebaseInitProvider` removed |
| Foreground Service | `service/SharingService.kt` | `LifecycleService`; runs `groups.follow()`, `ModeReview`, `DeviceStatus`, `FixSieve`, `RadioWatch`, `Silence`, `WakeAlarm`, `SirenAnswer`, `keepTheFalsePlaces()`, `keepWhatCountsAsCircling()`, `keepTheOrbits()`, `checkForUpdatesDaily()` |
| Location Engine | `service/LocationSource.kt` | Uses Play Services `FusedLocationProviderClient` when available; falls back to platform `LocationManagerCompat` (`fused`, `gps`, `network`) |
| **Geofencing (verified!)** | `service/GeofenceSource.kt`, `collection/Geofence.kt` | **Uses real Play Services `LocationServices.getGeofencingClient(context)`** (`INITIAL_TRIGGER_DWELL`, `DWELL`/`EXIT`, 150 m radius, 5 m loitering, 5 m responsiveness); when Play Services is absent, emits `false` and uses polling modes. (Note: `firebase/data-model.md` is stale here.) |
| Activity Recognition | `service/MovementSource.kt`, `collection/Movement.kt` | Play Services `ActivityRecognition.getClient(context)` (`WALKING`, `RUNNING`, `ON_BICYCLE`, `IN_VEHICLE`, `STILL`) |
| Collection Modes & Battery/Night | `collection/CollectionMode.kt`, `collection/ModeSelection.kt`, `collection/Freshness.kt`, `collection/WakeSchedule.kt`, `service/ModeReview.kt`, `service/DeviceStatus.kt` | `LOW_BATTERY_PERCENT = 15`, Night `23:00–07:00`, `STALE_AFTER = 30m`, `IDLE_REPEAT = 25m`, `MINIMUM_WAKE_GAP = 9m`. **Battery gap noted for WP2:** `DeviceStatus.kt` registers `ACTION_POWER_CONNECTED`/`ACTION_POWER_DISCONNECTED` only (not `ACTION_BATTERY_CHANGED`); battery % is polled every `MODE_REVIEW` (1 min) / status beat (25 min) |
| Firestore Listeners & Paths | `service/LiveSnapshots.kt`, `service/Subscriptions.kt`, `service/StorePaths.kt`, `service/GroupLink.kt`, `service/GroupLinks.kt` | `liveSnapshots()` wraps `addSnapshotListener`; `comingBack()` retries with backoff; `GroupLinks.listenTo()` launches `keepSearchNotification`, `sirens.answer`, `answerResets`, `signOutWhenRemoved` |
| Position & Status Writers | `service/PositionWriter.kt`, `service/PhoneStatusWriter.kt`, `service/FixSieve.kt`, `service/Silence.kt` | Overwrites `positions/{uid}.{deviceId}` (with spoofing/jump filters); merges `devices/{uid}` bypassing spoofing filters |
| Siren / DND Bypass | `service/SirenSource.kt`, `service/SirenAnswer.kt`, `service/SirenPlayer.kt`, `service/SirenNotification.kt`, `service/SirenScreen.kt`, `service/AnsweredSiren.kt`, `res/raw/siren_sos.ogg` | Listens to `sirens/{uid}.{deviceId}`; uses `USAGE_ALARM`, max alarm volume, temporarily loosens `INTERRUPTION_FILTER_NONE` -> `INTERRUPTION_FILTER_ALARMS` if `isNotificationPolicyAccessGranted`, restores on stop; lights screen for 22 s (`SIREN_SECONDS`) |
| Auto-Updater (GitHub Releases) | `update/UpdateCheck.kt`, `update/UpdateStore.kt`, `update/UpdateBoard.kt`, `update/ReleaseCheck.kt`, `update/LatestRelease.kt`, `update/ApkDownload.kt`, `update/ApkVerifier.kt`, `update/InstallStart.kt`, `update/UpdateRules.kt`, `map/UpdateSection.kt`, `download/*` | Calls `BuildConfig.LATEST_RELEASE_URL` (`android/gradle.properties`) daily from `SharingService` & on `MainActivity` start; `UpdateStore.autoCheck` defaulted to `true` upstream (disabled in fork — see `FORK_CHANGES.md`) |
| Notifications & Permissions | `service/Notifications.kt`, `service/SharingNotification.kt`, `service/SearchNotification.kt`, `permission/DevicePermissions.kt`, `permission/BackgroundWork.kt` | Channels created via `ensureChannel()`; real API checks for permissions & DND |
| UI Screens (`map/`, `auth/`, `project/`) | `map/MapScreen.kt`, `map/MemberMap.kt`, `map/MemberDetail.kt`, `map/MembersScreen.kt`, `map/AdminPanel.kt`, `map/MyPhonesScreen.kt`, `map/SettingsScreen.kt`, `map/VisibilitySection.kt`, `map/UpdateSection.kt`, `map/LicencesScreen.kt`, `map/ReportScreen.kt`, `auth/SignInScreen.kt`, `project/ConnectScreen.kt`, `project/OwnGroupScreen.kt` | Jetpack Compose + Material 3 + MapLibre Android |
| Unit Tests | `android/app/src/test/kotlin/io/github/vitalyostanin/geoshare/**` | JVM JUnit 4 + MockK + `org.json` (`ManifestTest.kt`, `TranslationTest.kt`, `update/*Test.kt`, `collection/*Test.kt`, `service/*Test.kt`, `map/*Test.kt`) |

---

## 4. Web Companion & Setup Pages (`web/public/`)

- **Hosting Root:** `web/public/` (plain ES modules, zero bundler, vendored deps in `web/public/lib/vendor/`: `firebase-13.1.0`, `maplibre-gl-6.15.0`, `qr-0.7.2`)
- **Entry HTML/JS:** `index.html`, `app.js`, `join.html`, `join-app.js`, `setup.html`, `setup-app.js`, `setup-privacy.html`, `boot-sign-in.js`, `boot-theme.js`, `manifest.webmanifest`, `firebase-config.example.js`
- **MapLibre Setup:** `web/public/lib/map.js` (`TILE_URL = 'https://tile.openstreetmap.org/{z}/{x}/{y}.png'`, self-hosted worker `maplibre-gl-worker.mjs`, GeoJSON accuracy ring, marker clustering `CLUSTER_RADIUS = 44`, `START_ZOOM = 15`)
- **Firestore Reads/Listeners:**
  - `web/public/lib/store.js`: initializes Firebase from `../firebase-config.js`; `watchLink()` (`groups/{g}` with `includeMetadataChanges`), `watchWatchers()` (`watch` collection), `keepWatching()` (writes `watch/{uid}.{deviceId}` every 5m while tab visible/focused/active within 5m; pauses DB via `disableNetwork`/`enableNetwork` after idle)
  - `web/public/lib/store-positions.js`: `watchPositions()` — per-document `onSnapshot` on `positions/{uid}.{deviceId}`, retries refused docs every 15m (`RETRY_AFTER_MS`)
  - `web/public/lib/store-group.js`: `watchRoster()`, `watchProfiles()`, `watchGrants()` (per-member `grants/{uid}` + `devices/{uid}`), `foundGroup()`, `joinGroup()`, `makeInvitation()`, `removeMember()`, `setRunning()`, `renameGroup()`, `publishProfile()`
  - `web/public/lib/store-search.js`: `watchFalsePlaces()`, `watchSearches()`, `openSearch()`, `renewSearch()`, `endSearch()`, `watchSiren()`, `callSiren()`, `stopSiren()`, `watchReset()`, `askReset()`, `forgetPhone()`, `watchLabels()`, `writeLabel()`
- **Other Notable Modules:** `lib/join.js` (`APP_PACKAGE`, `RELEASES_URL`), `lib/version.js` (`PAGE_VERSION = '0.3.0'`), `lib/unexpected.js` (`NEW_ISSUE`), `lib/age.js` (`STALE_AFTER_MS`), `page/*`, `styles/*`, `lib/words/*`
- **Web Tests:** `npm --prefix web test` / `npm --prefix web run coverage` (94% line & branch floor; `tests/shared-constants.test.mjs`)

---

## 5. Setup, Check & Build Scripts (`tools/`)

| Script | Role |
|---|---|
| `tools/project.sh` | Terminal setup/update/show/usage/delete for a group's Firebase project (bash + `curl` + `node` + `firebase-tools@15.34.0`; JS helpers in `tools/project/*.mjs`). **Note:** requires bash; Windows laptop needs Git Bash or direct `npx.cmd firebase-tools` / Console flow |
| `tools/web-config.sh` | Writes `web/public/firebase-config.js` |
| `tools/setup-site.sh` | Builds the hosted `geoshare-setup.web.app` bundle |
| `tools/check.sh` | Runs affected checks (`test`, `style`, `lint`, `web_test`, `js_lint`, `md_lint`, `rules`, `shell_lint`) |
| `tools/build.sh` / `tools/gradle.sh` | Containerized Podman Gradle wrapper (unused on Windows laptop; replaced by GitHub Actions) |
| `tools/test.sh` / `tools/lint.sh` / `tools/coverage.sh` / `tools/coverage-floor.sh` | Containerized Kotlin test, ktlint/detekt/lint, and coverage floor checks |
| `tools/rules.sh` / `tools/read-cost.sh` | Containerized Firestore emulator rules tests and read-cost benchmark |
| `tools/sign-release.sh` / `tools/signing.sh` | Release APK signer checking `android/release-fingerprints.txt` |
| `tools/version-code.sh` | Computes `versionCode` from `appVersionName` (`0.3.0` -> `300`) |

---

## 6. Baseline Firestore Read/Write Cadence (Spark Quota Math)

Exact constants verified from `collection/CollectionMode.kt`, `collection/ModeSelection.kt`, `collection/Freshness.kt`, `collection/Geofence.kt`, `collection/Watching.kt`, `service/DeviceStatus.kt`, `web/public/lib/store.js`:

| Mode | Trigger | Location Request | Batch Window | Write Distance | Write Silence |
|---|---|---|---|---|---|
| `Viewing` | Any authorized `watch` claim (`WATCH_AHEAD = 7m`) or `ownMapOpen` | `High` / `30 s` | `0` | `50 m` | `3 min` |
| `Idle` | Inside `150 m` geofence (`GEOFENCE_SETTLING = 5m`, no `PaceCeiling`) | `None` | — | `75 m` | `IDLE_REPEAT = 25 min` |
| `Night` | `23:00–07:00` local OR `batteryPercent < 15` | `LowPower` / `20 min` | `5 min` | `75 m` | `10 min` |
| `Moving` | `ActivityRecognition` travelling | `Balanced` / `5 min` | `5 min` | `75 m` | `10 min` |
| `Standby` | Default outside geofence | `Balanced` / `15 min` | `10 min` | `75 m` | `10 min` |

- **Status (`devices/{uid}`):** Written on mode transition, power cable connect/disconnect (2 s debounce), and every `IDLE_REPEAT` (`25 min`) -> ~60 writes/phone/day idle (~360 writes/day for 6 phones).
- **Watch (`watch/{uid}.{deviceId}`):** Refreshed every `5 min` (`WATCH_REFRESH`) only while map is visible, focused, and touched within `5 min` (`IDLE_AFTER`); withdrawn on close. Each refresh is delivered to every listening device (`6` devices -> `6` reads per refresh = `72` reads/hour of active watching).
- **Positions (`positions/{uid}.{deviceId}`):** Estimated ~60–350 writes/phone/day depending on movement & viewing -> **~360–2,100 writes/day across 6 phones** (well under Spark's **20,000 writes/day** and **50,000 reads/day** caps).
- **Per-read rule overhead:** `positions` `get` evaluates `group` + `grants/{owner}` (and `searches/{phoneId}` when needed); `devices` `get` evaluates `group` + `grants/{owner}` for non-owner/non-admin viewers.
- **Refused listener retry:** Web retries refused docs every `15 min` (`RETRY_AFTER_MS`), Android backs off via `comingBack()` (up to 5 min).
- **Exact measurement:** `firebase/tests/cost/read-cost.mjs` measures real emulator billed reads & rule evaluations (via `tools/read-cost.sh`).
