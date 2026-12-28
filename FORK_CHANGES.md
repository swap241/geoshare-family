# Fork Changes — KinCircle (Private Family Fork of Geoshare)

## Upstream Attribution

- **Upstream Repository:** `https://github.com/VitalyOstanin/geoshare`
- **Pinned Base Commit SHA:** `fc0fa164fd82fcd6ec38d2868192ea30262074a7`
- **Upstream Commit Date / Summary:** `Collection: an alarm wakes a sleeping device for the rescue and the night`
- **License:** MIT License (`Copyright (c) 2026 Vitaly Ostanin`). Upstream `LICENSE` is preserved unmodified; all third-party vendor licenses (`web/public/lib/vendor/`, `android/app/config/`) remain intact.

## Fork Divergences (WP1 — Phase A)

| File | Change | Reason |
|---|---|---|
| `android/app/build.gradle.kts` | Changed `applicationId` and `cyclonedxDirectBom.componentName` from `io.github.vitalyostanin.geoshare` to `app.kincircle.geoshare` (`namespace` kept unchanged). Added optional `signingConfigs` reading `KEYSTORE_PATH`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD` via `providers.environmentVariable(...)` with **no debug fallback** — `buildTypes.release` stays unsigned when env vars are unset so `tools/sign-release.sh` always signs and verifies against `android/release-fingerprints.txt`. | Avoid colliding with upstream app on phones; prevent ever shipping a debug-signed release APK (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`). |
| `android/app/src/main/res/values/strings.xml` | Renamed `app_name` to `KinCircle`, `app_version` to `KinCircle %1$s`, and updated `licences_intro` to cite `KinCircle (fork of geoshare)` under MIT. | Clear family launcher/display identity with preserved MIT attribution. |
| `android/app/src/main/res/values-ru/strings.xml` | Updated `licences_intro` to cite `KinCircle (форк geoshare)` under MIT. | Matches English attribution text. |
| `android/app/src/main/kotlin/io/github/vitalyostanin/geoshare/update/UpdateStore.kt` | Kept upstream `autoCheck` default of `true` (reverted Phase A's temporary `false` now that `swap241/geoshare-family` is public). | Enables zero-token automatic in-app GitHub Release update prompts (APK download + SHA-256 verification + in-place overwrite). |
| `android/app/src/main/kotlin/io/github/vitalyostanin/geoshare/update/UpdateCheck.kt` | Added `isUpstreamUpdater(url)` guard in `checkForUpdateIfDue()` and `checkForUpdateNow()` blocking network requests if `BuildConfig.LATEST_RELEASE_URL` still contains `VitalyOstanin/geoshare`. | Guarantees phones never prompt to overwrite themselves with upstream APKs; allows `swap241/geoshare-family`. |
| `.github/workflows/release.yml` | Updated `aapt2 dump badging` package assertion from `io.github.vitalyostanin.geoshare` to `app.kincircle.geoshare`. Reuses `ci.yml` (`checks` job) and stays aligned on branch `master`. | Matches forked `applicationId` and avoids duplicating CI workflows. |
| `android/release-fingerprints.txt` | Replaced upstream SHA-1/SHA-256 with fail-safe non-hex placeholders (`REPLACE_WITH_RELEASE_KEYSTORE_SHA1` / `SHA256`) and zero blank lines. | Forces `tools/sign-release.sh` to refuse signing until the permanent release keystore is generated offline and entered. |
| `android/gradle.properties` | Repointed `issuePageUrl`, `latestReleaseUrl`, and `websiteUrl` to `swap241/geoshare-family`. Kept `tools/version-code.sh` intact (`0.3.0` -> `300`, `0.3.1` -> `301`). | Points in-app updater, problem reports, and website link to this public fork. |
| `web/public/lib/join.js` | Updated `APP_PACKAGE` to `app.kincircle.geoshare` and `RELEASES_URL` to `https://github.com/swap241/geoshare-family/releases`. | Ensures `/join` intent links and download fallbacks target KinCircle (`shared-constants.test.mjs` parity). |
| `web/public/join.html` | Updated static `#join-download` href to `https://github.com/swap241/geoshare-family/releases`. | Matches `RELEASES_URL` even before JS executes. |
| `web/public/lib/unexpected.js` | Updated `NEW_ISSUE` to `https://github.com/swap241/geoshare-family/issues/new`. | Required parity with `android/gradle.properties` `issuePageUrl` (`shared-constants.test.mjs`). |
| `SETUP_FIREBASE_SPARK.md`, `SPARK_QUOTA_AUDIT.md`, `FIELD_QA.md` | Added Spark-free setup guide (keystore, SHA-1/SHA-256, GitHub `release` env/secrets, OEM battery/DND/"Install unknown apps"), 6-phone quota audit, and real-device QA matrix (honestly marking deferred WP2 items). | Ship-readiness documentation grounded strictly in repository code. |
| `tools/project.sh` | Updated `PACKAGE_NAME` to `app.kincircle.geoshare`. | Ensures CLI-created Firebase projects register the forked Android package for Google Sign-In. |
| `.gitignore` | Added `android/local.properties`, `*.jks`, `*.p12`, `.env`, `.env.*`, `*-firebase-adminsdk-*.json`, `service-account*.json`. | Prevents accidental commit of signing keystores, env secrets, or Firebase admin credentials. |
| `REPO_MAP.md` | Added exact read-only audit of upstream paths, pinned toolchain versions, geofence/siren/updater architecture, and baseline Spark quota cadence. | Ground truth for WP1 Phase B, WP2, and WP3. |
| `FORK_CHANGES.md` | Added this divergence & attribution log. | Reversible fork hygiene and MIT compliance. |

## Deferred / Notes

- `web/public/lib/setup-project.js` still registers upstream `io.github.vitalyostanin.geoshare` (and is pinned by `web/tests/setup-project.test.mjs`). Do **not** use hosted `geoshare-setup.web.app` for this fork — register `app.kincircle.geoshare` via this fork's `tools/project.sh` or directly in the Firebase Console (see `SETUP_FIREBASE_SPARK.md`).
- **WP2 UI/writer status (honest baseline):** Pure domain helpers (`DomainPrivacyAndAlerts.kt`), rules (`ghostMode`, `pausedUntil`, `sos_triggered`, `sos_resolved`, `low_battery`), and alarm notification channels exist, but `GhostMode` UI/writer (`GhostModeSetting.kt` defaults to `EXACT`), 3 s SOS hold button + SMS/dialer fallback, and `<12%` unplugged low-battery alert writer are not yet wired. `Trail.kt` currently prunes locally at `3` days / `50` fixes (`trail.csv`), not `7` days.
- `android/app/src/main/kotlin/io/github/vitalyostanin/geoshare/service/SharingService.kt` internal action strings (`ACTION_WAKE`, `ACTION_STOP`, etc.) remain unchanged because `SharingService` is `exported="false"`.
- `android/release-fingerprints.txt` currently holds fail-safe placeholders until the permanent release `.jks` keystore is generated offline and its SHA-1/SHA-256 are pasted in.
- Fork git remotes configured: `origin` -> `https://github.com/swap241/geoshare-family.git`, `upstream` -> `https://github.com/VitalyOstanin/geoshare.git` (branch `master`).
- `web/tests/shared-constants.test.mjs` enforces parity between `android/gradle.properties`, `web/public/lib/join.js`, and `web/public/lib/unexpected.js` — keep all three in sync if the repo slug ever changes.
- Before pushing tags (`v0.3.0`, `v0.3.1`, etc.), note `tools/release-notes.sh` requires dated sections with `### Project owners` in `CHANGELOG.md` and `### Владельцам проектов` in `CHANGELOG.ru.md` (`v0.3.0` already exists; add `v0.3.1` before cutting `v0.3.1`).
