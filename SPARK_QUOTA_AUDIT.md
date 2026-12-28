# Firebase Spark Quota Audit (6 Active Phones)

Worst-case daily math derived strictly from the repository source constants (`collection/CollectionMode.kt`, `collection/ModeSelection.kt`, `collection/Geofence.kt`, `collection/Freshness.kt`, `collection/Watching.kt`, `service/DeviceStatus.kt`, `service/GroupLinks.kt`, `service/ActivityLogSource.kt`, `service/AlertNotificationDispatcher.kt`, `service/FamilyGeofenceSource.kt`, `service/SirenSource.kt`, `web/public/lib/store.js`).

## 1. Spark Free-Tier Caps (No Billing Account)

| Resource         | Spark Free Cap | 30% Target Budget |
| ---------------- | -------------- | ----------------- |
| Document reads   | 50,000 / day   | 15,000 / day      |
| Document writes  | 20,000 / day   | 6,000 / day       |
| Document deletes | 20,000 / day   | 6,000 / day       |
| Stored data      | 1 GiB total    | 307 MiB           |
| Network egress   | 10 GiB / month | 3 GiB / month     |

## 2. Verified Cadence Constants

| Mode / Event          | Interval / Trigger                          | Write Silence / Cooldown | Source File                              |
| --------------------- | ------------------------------------------- | ------------------------ | ---------------------------------------- |
| `Viewing`             | High / 30 s, batch 0, 50 m                  | 3 min                    | `collection/CollectionMode.kt`           |
| `Idle`                | Inside 150 m OS fence (`None`)              | `IDLE_REPEAT` = 25 min   | `collection/Geofence.kt`                 |
| `Night`               | 23:00–07:00 or battery < 15% (LowPower/20m) | 10 min (5 min batch)     | `collection/ModeSelection.kt`            |
| `Moving`              | Balanced / 5 min, 75 m                      | 10 min (5 min batch)     | `collection/CollectionMode.kt`           |
| `Standby`             | Balanced / 15 min, 75 m                     | 10 min (10 min batch)    | `collection/CollectionMode.kt`           |
| `devices/{uid}`       | Mode change, cable (2 s), or every 25 min   | 25 min                   | `service/DeviceStatus.kt`                |
| `watch/{uid}.{dev}`   | While visible/focused/touched (< 5 min)     | Refresh 5 m, ahead 7 m   | `collection/Watching.kt`                 |
| `geofences/zone_1..5` | Max 5 docs; 1 alert + 1 activityLog / event | 180 s per `(zone, type)` | `service/FamilyGeofenceSource.kt`        |
| `sirens` call         | 4 writes (`sirens`, cooldown, alert, log)   | 30 s (rules-enforced)    | `service/SirenSource.kt`                 |
| `alerts` listener     | `orderBy(createdAt desc).limit(25)`         | Bounded realtime query   | `service/AlertNotificationDispatcher.kt` |
| `activityLog` fetch   | `orderBy(createdAt desc).limit(100)`        | One-shot (no listener)   | `service/ActivityLogSource.kt`           |
| Local `trail.csv`     | On-device disk only (`50` fixes, `3` days)  | 0 Firestore ops          | `service/TrailStore.kt`                  |

## 3. Daily Write & Delete Budget (6 Active Phones, 1 Device Each)

Assumes a **heavy day** per phone: 8 h `Night`, 6 h `Moving`, 8 h `Standby`/`Idle`, **2 h actively watched while moving** (`30 s` worst-case fix rate), 12 geofence transitions, 20 family-wide siren calls, plus reserved headroom for WP2 `sos_triggered`/`sos_resolved`/`low_battery` writers.

| Operation                          | Math (6 Phones)                               | Writes / Day | % of 20k Cap |
| ---------------------------------- | --------------------------------------------- | ------------ | ------------ |
| Positions (`Night`, 8 h)           | 6 x 24 (`20 min` interval)                    | 144          | 0.72%        |
| Positions (`Moving`, 6 h)          | 6 x 72 (`5 min` interval)                     | 432          | 2.16%        |
| Positions (`Standby`/`Idle`, 8 h)  | 6 x 32 (`15 min` worst-case vs `25 min` idle) | 192          | 0.96%        |
| Positions (`Viewing`, 2 h moving)  | 6 x 240 (`30 s` interval, continuous motion)  | 1,440        | 7.20%        |
| Device status (`devices/{uid}`)    | 6 x (58 beats + 20 transitions/cable)         | 468          | 2.34%        |
| Watch claims (`watch/{uid}.{dev}`) | 2 watcher-hours x 12/h + opens/closes (x6)    | 168          | 0.84%        |
| Geofence enter/exit batches        | 6 phones x 12 transitions x 2 docs            | 144          | 0.72%        |
| Siren batches                      | 20 calls x 4 docs                             | 80           | 0.40%        |
| Reserved WP2 SOS + low-battery     | 4 SOS (12 writes) + 6 low-batt (12 writes)    | 24           | 0.12%        |
| **Total writes (heavy day)**       |                                               | **3,092**    | **15.46%**   |

- **Deletes / day:** ~`24` `watch` close deletes + ~`10` geofence/search cleanups = **~34 deletes/day** (**0.17%** of 20,000).
- Even at **4 h/day continuously moving while watched** (`+1,440` position writes + `+144` watch writes = **4,676 writes/day**), total writes remain **23.38%** of Spark's 20,000/day cap (< 30%).

## 4. Daily Read Budget (6 Active Phones)

| Read Source                           | Math (Heavy Day: 2 h/day Active Viewing)            | Reads / Day | % of 50k Cap |
| ------------------------------------- | --------------------------------------------------- | ----------- | ------------ |
| `positions` fan-out (2 active maps)   | 1,440 `Viewing` writes x 2 open maps + 200 own/misc | 3,080       | 6.16%        |
| `watch*` listener (all 6 devices)     | 168 `watch` writes x 6 services                     | 1,008       | 2.02%        |
| `alerts` listener (`limit(25)`)       | (72 geofence + 20 siren + 10 WP2) x 6 services      | 612         | 1.22%        |
| `geofences` listener (max 5 docs)     | ~4 zone edits/day x 6 services                      | 24          | 0.05%        |
| `devices/{uid}` on open maps          | ~40 status writes during open maps x 2 open maps    | 80          | 0.16%        |
| `activityLog` one-shot (`limit(100)`) | 5 refreshes/day x 6 phones x 100 docs               | 3,000       | 6.00%        |
| Service reconnects (10/phone/day)     | 60 reconnects x ~40 docs (incl. `alerts` 25 + base) | 2,400       | 4.80%        |
| Rules `get()`/`exists()` overhead     | Per-write `group` + initial map `group`/`grants`    | ~2,800      | 5.60%        |
| **Total reads (heavy day)**           |                                                     | **13,004**  | **26.01%**   |

- **Result:** Heavy daily usage sits at **26.0% reads**, **15.5% writes**, **0.2% deletes** — all **under 30%** of Spark free-tier caps.
- **Extreme stress caveat (honest ceiling):** If all **6 phones simultaneously** hold the map open **and** move continuously for **4 straight hours/day** (24 viewer-hours), `positions` listener fan-out alone hits `2,880 x 6 = 17,280` delivered reads (total **~28,000–32,000 reads/day**, ~56–64% of Spark). It stays free on Spark, and `IDLE_AFTER = 5 min` prevents forgotten screens from holding `Viewing` mode.
- **Live emulator benchmark:** Run `tools/read-cost.sh` (executes `firebase/tests/cost/read-cost.mjs`) once Docker/Podman or JDK 21 + `firebase-tools` is available to confirm exact billed rule evaluations before shipping updates that add listeners.

## 5. Storage Growth (1 GiB Cap)

- Live state (`groups`, `members`, `grants`, `devices`, `positions`, `geofences`, `watch`, `sirens`, `sirenCooldowns`, `labels`): **< 100 KiB** fixed (overwritten in place; `positions` never stores history).
- Append-only logs (`alerts` + `activityLog`, clients cannot delete): ~`180` docs/day worst-case x ~`500 B`/doc = `~90 KiB/day` ≈ **32.9 MiB/year** (**3.2% of 1 GiB/year**).
- No automated Firestore TTL policy is available on Spark without Blaze; an admin can manually prune old docs yearly in Console if ever desired (note `allow delete: if false` applies only to clients, not Console/Admin).
