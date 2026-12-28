# Firebase Spark & Release Setup (KinCircle Fork)

Concise setup guide for `swap241/geoshare-family` (`applicationId`: `app.kincircle.geoshare`, branch: `master`).

> Stay on the **Firebase Spark (free)** plan. Do **not** attach a billing account or upgrade to Blaze. Do **not** use upstream's hosted `geoshare-setup.web.app` — it registers `io.github.vitalyostanin.geoshare`.

## 1. Generate the Permanent Release Keystore (Once, Offline)

Never commit `*.jks`, passwords, `google-services.json`, `web/public/firebase-config.js`, or `web/public/geoshare.json`. Store the keystore **outside** this repository.

```powershell
# Run in PowerShell (requires JDK keytool installed, e.g., from Android Studio or Temurin)
$KsDir = "$HOME\.kincircle-signing"
New-Item -ItemType Directory -Force -Path $KsDir | Out-Null
keytool -genkeypair -v `
  -keystore "$KsDir\kincircle-release.jks" `
  -storetype JKS `
  -keyalg RSA -keysize 4096 -validity 10000 `
  -alias kincircle
```

1. Make **two offline backups** immediately (e.g., encrypted USB drive + password manager attachment). Losing this key permanently breaks in-place updates (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`).
2. Print the public certificate fingerprints:

```powershell
keytool -list -v -keystore "$HOME\.kincircle-signing\kincircle-release.jks" -alias kincircle
```

1. Replace the two `REPLACE_WITH_RELEASE_KEYSTORE_*` lines in [android/release-fingerprints.txt](android/release-fingerprints.txt) with the exact colon-separated `SHA1` and `SHA256` lines. Keep **zero blank lines** — `tools/sign-release.sh` compares all non-comment lines verbatim against `keytool`.

## 2. Create & Configure Firebase Spark Project

1. Open the Firebase Console -> **Create project** on the **Spark (free)** plan (Google Analytics optional/off).
2. **Authentication -> Sign-in method -> Google:** enable and set support email.
3. **Cloud Firestore -> Create database:** production mode, pick your nearest region.
4. **Project settings -> Your apps -> Add Android app:**
   - Package name: `app.kincircle.geoshare`
   - Add **both** the release keystore `SHA-1` and `SHA-256` fingerprints from step 1 (required for Google Sign-In on GitHub Release APKs).
   - You do **not** need to commit `google-services.json`; `FirebaseInitProvider` is removed in `android/app/src/main/AndroidManifest.xml`, and phones load `https://<site>.web.app/geoshare.json` dynamically.
5. **Project settings -> Your apps -> Add Web app:** copy the config object for `firebase-config.js` and `geoshare.json` (used locally during Hosting deploy; keep both untracked).

> Before deploying [firebase/firestore.rules](firebase/firestore.rules), check for the `// @project-owner` marker (or run `tools/project.sh` from bash/WSL with your Google owner UID) so only your founder account can create the initial group document.

## 3. Deploy Rules, Indexes & Web Companion

From Windows PowerShell (after `npx.cmd firebase-tools@15.34.0 login`):

```powershell
# Confirm .firebaserc / hosting target "page" maps to your Firebase Hosting site (see firebase.json)
npx.cmd firebase-tools@15.34.0 deploy --project <YOUR_PROJECT_ID> --only firestore:rules,firestore:indexes

# Ensure web/public/firebase-config.js (from firebase-config.example.js) and web/public/geoshare.json exist locally
npx.cmd firebase-tools@15.34.0 deploy --project <YOUR_PROJECT_ID> --only hosting
```

Alternatively, from Git Bash / WSL you can use [tools/project.sh](tools/project.sh) (already updated to `PACKAGE_NAME="app.kincircle.geoshare"`).

## 4. Configure GitHub Release Environment & Secrets

Repository: `https://github.com/swap241/geoshare-family` (**Public** — required for zero-token in-app auto-updater and GitHub artifact attestations).

1. **Settings -> Environments -> New environment:** name it exactly `release`. Add yourself as a **Required reviewer** (matches `.github/workflows/release.yml`).
2. Inside the `release` environment, add these 3 secrets:

| Secret Name                        | Value                                                                              |
| ---------------------------------- | ---------------------------------------------------------------------------------- |
| `GEOSHARE_RELEASE_KEYSTORE_BASE64` | Single-line Base64 of `kincircle-release.jks`                                      |
| `GEOSHARE_RELEASE_ALIAS`           | Key alias (e.g., `kincircle`)                                                      |
| `GEOSHARE_RELEASE_PASSWORD`        | Keystore/key password (keep storepass and keypass identical for `sign-release.sh`) |

PowerShell command to copy the Base64 value without line breaks:

```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes("$HOME\.kincircle-signing\kincircle-release.jks")) | Set-Clipboard
```

> `android/app/build.gradle.kts` leaves `buildTypes.release` unsigned when `KEYSTORE_*` env vars are unset so `.github/workflows/release.yml` always produces `app-release-unsigned.apk` and signs/verifies it through `tools/sign-release.sh`.

## 5. Cutting Releases (In-Place Overwrite Guarantees)

- `tools/version-code.sh` maps `appVersionName` -> `versionCode` (`0.3.0` -> `300`, `0.3.1` -> `301`). Every tag must strictly increase `appVersionName` (`minor` and `patch` `< 100`).
- `.github/workflows/release.yml` checks out `checks` (`ci.yml`), verifies:
  1. `v<appVersionName>` matches `android/gradle.properties`,
  2. tag is **annotated** (`git tag -a`),
  3. commit is on `master`,
  4. `CHANGELOG.md` (`### Project owners`) and `CHANGELOG.ru.md` (`### Владельцам проектов`) contain a dated section for that version (`tools/release-notes.sh`),
  5. signed APK package name equals `app.kincircle.geoshare` and matches `android/release-fingerprints.txt`.
- First run `Release` via `workflow_dispatch` on GitHub Actions to verify signing end-to-end without publishing, then push annotated tag `v0.3.0`.

## 6. Per-Phone Android Onboarding Checklist

Complete once on every family phone after installing `geoshare-0.3.0.apk`:

1. **Install unknown apps (one-time per phone):** Settings -> Apps -> KinCircle -> **Install unknown apps** -> Allow (required by `REQUEST_INSTALL_PACKAGES` for in-app updates from GitHub Releases). Confirm each installer prompt manually.
2. **Location & background access:** Grant **Allow all the time** (`ACCESS_BACKGROUND_LOCATION`), **Precise location**, and **Physical activity** (`ACTIVITY_RECOGNITION` for `Moving` mode).
3. **Battery & OEM autostart exemptions:**
   - Standard Android (Pixel / AOSP / Samsung): App info -> Battery -> **Unrestricted** (grant `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` prompt inside app).
   - OEM managers queried in `AndroidManifest.xml` (`<queries>`):
     - Xiaomi / Redmi / POCO (`com.miui.securitycenter`): enable **Autostart** + Battery Saver -> **No restrictions**.
     - Huawei / Honor (`com.huawei.systemmanager`, `com.hihonor.systemmanager`): disable automatic management; allow auto-launch, secondary launch, and run in background.
     - Oppo / Realme / OnePlus (`com.coloros.safecenter`): allow **Auto-launch** & **Background activity**.
     - Vivo (`com.vivo.permissionmanager`): enable **Autostart** & **High background power consumption**.
4. **Do Not Disturb override (for SOS / lost-phone siren):** Settings -> Notifications / Special app access -> **Do Not Disturb access** -> Allow KinCircle (`ACCESS_NOTIFICATION_POLICY`). `SirenPlayer` only loosens `INTERRUPTION_FILTER_NONE` to `INTERRUPTION_FILTER_ALARMS` while sounding and restores the prior filter on stop.
5. **Notifications:** Grant `POST_NOTIFICATIONS` on Android 13+; keep **Family Safety Alarm** (`family_safety_alarm`) and **Family Alerts** (`family_alerts`) enabled.
