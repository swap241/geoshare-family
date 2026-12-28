# Real-Device Field QA Matrix (KinCircle Fork)

Pass/fail checklist to run on physical Android phones after CI builds the signed `v0.3.0` (`versionCode 300`) APK. Mark `PASS` / `FAIL` with device model + Android version — do **not** mark untested items as passed.

> **Status note (honest baseline at `v0.3.0`):** WP1/WP3 infrastructure, updater, rules, `alerts` dispatcher/dedup, `activityLog` UI, `geofences` (`zone_1..5`) CRUD + monitor, and siren cooldown batching are wired. Items whose **rules/domain helpers** exist but whose **UI / service writers** are still deferred to WP2 are explicitly tagged `PENDING WP2`.

| #  | Scenario                                           | Wiring Status | Pass Criteria                                                                                                   | Device / OS | Result    | Notes |
| -- | -------------------------------------------------- | ------------- | --------------------------------------------------------------------------------------------------------------- | ----------- | --------- | ----- |
| 1  | In-place upgrade `v0.3.0` (300) -> `v0.3.1` (301)  | Ready         | Auto-updater detects `v0.3.1` on `swap241/geoshare-family`, verifies SHA-256, installs over `v0.3.0` with no `INSTALL_FAILED_UPDATE_INCOMPATIBLE` / `VERSION_DOWNGRADE`, preserves sign-in, group link, settings, and geofences |             | `[ ]`     |       |
| 2  | Doze overnight (`23:00–07:00` local)               | Ready         | Phone idle unplugged on table; `WakeAlarm` fires near night boundaries / rescue deadlines (`>= 9 min` gap), pin stays `< 30 min` old (never stuck grey until morning), switches cleanly out of `Night` at `07:00` |             | `[ ]`     |       |
| 3  | Ghost Mode blur (`neighborhood`) & timed `paused`  | PENDING WP2   | Domain (`applyGhostMode`, `quantizeToNeighborhoodGrid`) + rules verified; once WP2 UI/writer lands, verify ~1 km blur, `paused` hides lat/lng/accuracy and auto-resumes after <= 2 h |             | `[N/A]`   | WP2   |
| 4  | Low battery `< 12%` unplugged alert                | PENDING WP2   | `evaluateLowBatteryTransition` + `low_battery` rules exist; existing `< 15%` `Night` throttle is active. Once WP2 writer lands, confirm single alert below 12% unplugged and hysteresis reset above 20% or charging |             | `[N/A]`   | WP2   |
| 5  | 3 s hold SOS + SMS/dialer fallback                 | PENDING WP2   | `sos_triggered`/`sos_resolved` rules + `family_safety_alarm` DND channel exist; once WP2 button & SMS/dialer fallback land, confirm 3 s hold fires alarm on all other phones and falls back cleanly offline |             | `[N/A]`   | WP2   |
| 6  | DND siren & 30 s cooldown                          | Ready         | Admin triggers siren while target phone is in DND Total Silence (`INTERRUPTION_FILTER_NONE`); plays `siren_sos.ogg` at max alarm volume, lights screen (~22 s), restores prior volume + DND filter on stop. Second call within 30 s is refused by server rules |             | `[ ]`     |       |
| 7  | Named geofences (`zone_1..zone_5`)                 | Ready         | Create/edit/toggle/delete zones in `GeofencesScreen` (cap stops at `5/5`); zones render on Android & web maps; crossing emits `geofence_enter`/`geofence_exit` once (no flap, 180 s cooldown survives restart, suppressed if paused) |             | `[ ]`     |       |
| 8  | Alert reconnect deduplication                      | Ready         | Force-stop app, toggle Airplane mode on/off, reconnect after receiving alerts; fresh install seeds baseline without replaying old alerts, reconnect never duplicates previously notified alert IDs |             | `[ ]`     |       |
| 9  | Local trail self-prune                             | Ready (3 d)   | Verify `files/trail.csv` stays local (zero Firestore writes), caps at `50` fixes, and drops entries older than `TRAIL_REMEMBERS` (`3` days in `Trail.kt`; note if expanding to 7 days later, update `TRAIL_REMEMBERS` + tests) |             | `[ ]`     |       |
| 10 | Activity Log immutability & bounded fetch          | Ready         | Open `ActivityLogScreen` (`limit(100)`, pull-to-refresh); entries show privacy/zone/siren events in descending order; verify rules deny `update` and `delete` on `activityLog` (covered by `family-safety.test.mjs`) |             | `[ ]`     |       |
| 11 | 48 h Firebase Console Usage Tab check              | Ready         | After 48 h of normal family use (6 phones), record peak daily Reads (`< 15,000`), Writes (`< 6,000`), Deletes (`< 6,000`), and Storage (`< 5 MiB`); confirm project remains on Spark free tier |             | `[ ]`     |       |

## 48 h Usage Log

| Date       | Active Phones | Reads / Day | Writes / Day | Deletes / Day | Storage | Notes |
| ---------- | ------------- | ----------- | ------------ | ------------- | ------- | ----- |
| YYYY-MM-DD |               |             |              |               |         | Day 1 |
| YYYY-MM-DD |               |             |              |               |         | Day 2 |
