# Implementation Plan: Dash TBR Sync Quieting + Local Glucose Alarms

## Implementation status (updated)

- **Part 1 — DONE & build-verified.** verifyPumpState tiered alerting + shared GlucosePredictor +
  safety keys + notification/string. `GlucosePredictorTest` passes; Dash module + app compile.
- **Part 2 — core DONE & build-verified.** GlucoseAlarmPlugin (EventNewBG → predictive low/high →
  persistent + snooze), GlucoseAlarmSchedule engine (time-of-day blocks), keys, DI, prefs, strings.
  `GlucosePredictorTest` (high side) + `GlucoseAlarmScheduleTest` pass; app compiles (Dagger OK).
- **Part 2 — time-of-day editor DONE & build-verified.** GlucoseAlarmFragment (TimeListEdit,
  low+high per block) edits the schedule; thresholds now come from the schedule. plugins/main + app
  compile (Dagger fragment injector OK).
- **Part 2 — remaining (next increments):**
  1. KeepAliveWorker periodic re-evaluation for redundancy (currently EventNewBG only).
  2. On-device verification of alarm sound / snooze / auto-clear UX and the schedule editor UI.
- **Dev environment notes:** build requires JDK 21 target; the machine's Android Studio JBR is
  JDK 25 (compiles with a Kotlin fallback warning). Kotlin daemon heap raised to 6g (app module
  OOMs at the 2g default). Version set to `-dev` to disable the release clean-tree build guard.

---


Branch: `feature/dash-tempbasal-sync-and-glucose-alarms` (branched from `master`)

This plan covers two independent changes to AndroidAPS:

1. Make the Omnipod Dash "Temp basal status not as expected" alert quiet and smart-suppressed
   after a Bluetooth reconnect.
2. Add a new local plugin providing configurable high/low glucose alarms that are flexible by
   time of day and by rate of change (predictive), with persistent + snooze behaviour.

Both changes must preserve existing safety behaviour: **the pump-state reconciliation logic is
not being weakened — only the user-facing alerting is being changed.**

---

## Background / Root Cause (Part 1)

`OmnipodDashPumpPlugin.verifyPumpState()`
(`pump/omnipod/dash/src/main/kotlin/app/aaps/pump/omnipod/dash/OmnipodDashPumpPlugin.kt:1489`)
runs on every pod status read, including immediately after a reconnect. It compares AAPS's
expected temp-basal state (`pumpSync.expectedPumpState().temporaryBasal`) with the pod's actual
reported `deliveryStatus`, and raises a modal alarm dialog when they disagree:

- **Case A (line 1492):** AAPS expects a TBR, but pod reports plain scheduled basal
  (`basalActive()`). Cause: a lost CANCEL confirmation (or TBR ended on pod). Code already calls
  `pumpSync.syncStopTemporaryBasalWithPumpId(...)` and clears `podStateManager.tempBasal`.
- **Case B (line 1506):** AAPS expects no TBR, but pod reports an active TBR
  (`tempBasalActive()`). Cause: a lost SET confirmation. Code already cancels the pod TBR via
  `observeNoActiveTempBasal()` and re-confirms via `updateActiveCommand()`.

In both cases the state is **already reconciled automatically**. When the phone is out of BLE
range, confirmation packets are commonly lost even though the pod acted correctly, so on
reconnect AAPS and the pod momentarily disagree. The loop re-establishes a fresh TBR on the next
cycle (~5 min). The modal `showErrorDialog(...)` (which calls `uiInteraction.runAlarm(...)` with
the `boluserror` sound) is therefore mostly noise in the common "away from phone" case.

Confirmed available signals (CORRECTED after review):
- `podStateManager.lastStatusResponseReceived: Long` is set from `SystemClock.elapsedRealtime()`
  (`OmnipodDashPodStateManagerImpl.kt:807,852`) — **monotonic uptime, NOT wall-clock**. Must be
  compared against `SystemClock.elapsedRealtime()`, never `System.currentTimeMillis()`.
- `podStateManager.lastUpdatedSystem: Long` is wall-clock (`System.currentTimeMillis()`, line 851).
- **Both timestamps are overwritten to "now" inside `updateFromDefaultStatusResponse(...)`, which
  runs BEFORE `verifyPumpState()` in the `getPodStatus()` chain** (`OmnipodDashPumpPlugin.kt:330`).
  Therefore the "previous status time" must be snapshotted before `omnipodManager.getStatus(...)`.
- `UiInteraction.addNotificationValidFor(id, text, level, validMinutes)` — silent (no sound param),
  auto-expiring, dismissable (`core/interfaces/.../ui/UiInteraction.kt:97`).
- NOTE: re-adding a notification with the same id only refreshes date/validity; it does NOT
  update text/level/sound or replay the sound (`NotificationStore.kt:61-78`). Persistent re-alarm
  cannot rely on same-id re-adds.

## Part 1 — Design

Change **only** the alerting in `verifyPumpState()`. The reconciliation calls
(`syncStopTemporaryBasalWithPumpId`, `podStateManager.tempBasal = null`,
`observeNoActiveTempBasal()`, `updateActiveCommand()`) remain unchanged.

Replace both `showErrorDialog(rh.gs(R.string.temp_basal_out_of_sync), sound)` calls with a shared
helper `notifyTempBasalOutOfSync(caseDescription)` that:

1. Computes the reconnect gap: `gap = System.currentTimeMillis() - podStateManager.lastStatusResponseReceived`.
2. **If `gap > SYNC_SUPPRESS_THRESHOLD_MS`** (there was a genuine out-of-range period): log at
   INFO/WARN only, no user-facing alert. Default threshold: `7 * 60 * 1000` (covers a loop cycle
   plus typical TBR remaining time). Rationale: a reconnect after a gap fully explains the
   mismatch and the loop will re-set the TBR immediately.
3. **Else** (mismatch appeared while nominally connected — more surprising): raise a silent,
   low-priority, auto-expiring notification:
   `uiInteraction.addNotificationValidFor(Notification.OMNIPOD_TBR_SYNC, <softer text>, Notification.INFO, 60)`.

Additions:
- New notification id constant `OMNIPOD_TBR_SYNC` in
  `core/interfaces/.../notifications/Notification.kt` (next free id).
- New string resource (softer wording) in the Dash module `strings.xml`, e.g.
  `temp_basal_out_of_sync_info` = "Temp basal state was re-synced with the pod after
  reconnecting." Keep the existing `temp_basal_out_of_sync` string in place (may still be
  referenced / used for logs).

Edge cases to verify:
- `lastStatusResponseReceived == 0` (fresh pod / never received): treat as suppressed (log only)
  to avoid a spurious alert at activation.
- Ensure the suppression does not hide a *persistent* mismatch. Because `verifyPumpState()` runs
  on every status read, and after reconciliation the state matches, a persistent real problem
  would re-trigger only if the pod keeps reporting a mismatching state; that still surfaces as a
  repeated INFO notification (not silently swallowed) when connected.

Files touched (Part 1):
- `pump/omnipod/dash/.../OmnipodDashPumpPlugin.kt` (edit `verifyPumpState`, add helper)
- `core/interfaces/.../notifications/Notification.kt` (new id)
- `pump/omnipod/dash/src/main/res/values/strings.xml` (new string)

Risk: Low. No change to insulin delivery or reconciliation. Only alert channel/urgency changes.

---

## Part 2 — Local Glucose Alarms Plugin

New plugin providing configurable high/low BG alarms, flexible by time of day (time-block
schedule) and by rate of change (predictive projection), with persistent + snooze behaviour.
Runs entirely on-phone so it works even when away from the pump.

### Placement & registration
- New package: `plugins/main/src/main/kotlin/app/aaps/plugins/main/general/glucoseAlarm/`
- Class `GlucoseAlarmPlugin : PluginBaseWithPreferences`, `mainType = PluginType.GENERAL`,
  `preferencesId = PluginDescription.PREFERENCE_SCREEN`.
- Register in `app/src/main/kotlin/app/aaps/di/PluginsListModule.kt` (CORRECTED path) using the
  existing Dagger `@Binds @IntoMap @IntKey(...)` `AllConfigs`-style binding used by the others
  (NOT `@Provides`).

### Data flow / engine
- Subscribe (in `onStart`) to `EventNewBG` on `rxBus`.
- On each new BG:
  - Read the newest `GlucoseValue` / `InMemoryGlucoseValue` and a `GlucoseStatus`
    (`glucoseStatusProvider.getGlucoseStatusData(allowOldData = false)`), which provides
    `glucose`, `delta`, and `shortAvgDelta` (rate of change, per 5 min).
  - Resolve current thresholds from the time-block schedules for `dateUtil.now()`.
  - Evaluate low and high conditions (see below).
  - Fire / re-fire / clear alarms honouring snooze timestamps.

### Thresholds — time-block schedule
- Two schedules: **low** and **high**, each a list of `{ secondsFromMidnight, valueMgdl }`.
- Stored as JSON string preferences (keys added to `core/keys`), e.g.
  `GlucoseAlarmLowSchedule`, `GlucoseAlarmHighSchedule` (StringPreferenceKey).
- Editor UI reuses the existing `TimeListEdit` component (same UX as basal/target schedules).
  A dedicated preferences fragment hosts two `TimeListEdit` widgets. Values entered in the user's
  display unit (mg/dL or mmol/L via AAPS's `UnitDouble` handling) and stored internally as mg/dL.
- Helper `thresholdAt(schedule, timestamp): Double` returns the active block's value for a given
  time (wrap-around at midnight, like profile blocks).

### Predictive projection (rate of change)
- `projected = bg + shortAvgDelta * (horizonMinutes / 5.0)`.
- **Low alarm active** when: `bg <= low` OR (`projected <= low` AND `shortAvgDelta < 0`).
  Suppressed when `shortAvgDelta > 0` and `bg > low` (already recovering).
- **High alarm active** when: `bg >= high` OR (`projected >= high` AND `shortAvgDelta > 0`).
  Suppressed when `shortAvgDelta < 0` and `bg < high` (already recovering).
- `horizonMinutes` configurable (IntKey), default **15**.

### Persistent + snooze
- When an alarm is active and not snoozed, raise via existing notification/alarm playback:
  `uiInteraction.addNotificationWithSound(id, text, Notification.URGENT, R.raw.alarm)` (or
  `addNotificationValidFor` + sound), re-raised each BG cycle while active → persistent.
- Snooze: per-type `snooze-until` timestamp stored as LongKey
  (`GlucoseAlarmLowSnoozedUntil`, `GlucoseAlarmHighSnoozedUntil`). While
  `now < snoozeUntil`, suppress that alarm. Snooze duration configurable (IntKey, minutes,
  default e.g. 30). Use `addNotificationWithAction(...)` so the notification carries a Snooze
  action button that writes the snooze timestamp.
- Auto-clear: when the alarm condition is no longer active, dismiss the notification
  (`uiInteraction.dismissNotification(id)`) and reset the snooze timestamp so the next crossing
  re-alarms.

### Preferences (all under the plugin's screen)
- `GlucoseAlarmEnabled` (BooleanKey master toggle)
- `GlucoseAlarmLowEnabled`, `GlucoseAlarmHighEnabled` (BooleanKey)
- `GlucoseAlarmLowSchedule`, `GlucoseAlarmHighSchedule` (StringKey, JSON)
- `GlucoseAlarmPredictiveHorizon` (IntKey, minutes, default 15)
- `GlucoseAlarmSnoozeMinutes` (IntKey, default 30)
- Keys added to the `core/keys` enums (`BooleanKey`, `IntKey`, `StringKey`) following existing
  conventions (default, min/max, dependency chains where relevant).

### Notifications / ids
- New notification ids in `Notification.kt`: `GLUCOSE_ALARM_LOW`, `GLUCOSE_ALARM_HIGH`.
- New strings in `plugins/main` `strings.xml` for plugin name, descriptions, alarm texts,
  preference titles/summaries.

### Files touched (Part 2)
- `plugins/main/.../general/glucoseAlarm/GlucoseAlarmPlugin.kt` (new)
- `plugins/main/.../general/glucoseAlarm/GlucoseAlarmFragment.kt` (new, schedule editor prefs)
- `plugins/main/src/main/res/xml/pref_glucosealarm.xml` (new preference screen, if static)
- `plugins/main/src/main/res/values/strings.xml` (new strings)
- `plugins/main/.../di/PluginsListModule.kt` (register plugin)
- `core/keys/.../BooleanKey.kt`, `IntKey.kt`, `StringKey.kt`, `LongKey.kt` (new keys)
- `core/interfaces/.../notifications/Notification.kt` (new ids)

Risk: Medium (new plugin, DI wiring, preferences UI). No effect on insulin delivery; alarms are
advisory only.

---

## Testing / Verification
- Part 1: unit-level reasoning + build; manually verify that a simulated reconnect gap suppresses
  the alert and a while-connected mismatch produces an INFO notification (no sound / no modal).
- Part 2: build; verify plugin appears and can be enabled; verify schedule editor persists;
  simulate BG values (Random BG source) crossing thresholds and dropping/rising fast to confirm
  predictive triggering, persistence, snooze, and auto-clear.
- Full Gradle build must pass. Existing tests must not regress.

## Decisions already made (by user)
- TBR alert: **Quiet by default; loud modal ONLY when the mismatch cannot be auto-corrected AND
  BG is predicted to drop below a configured low threshold within a configured horizon.**
  "Cannot be auto-corrected" = loop not in active closed-loop **OR** the correction cannot actually
  be delivered (pump unreachable / command fails or times out / mismatch persists past a cycle) —
  this covers "closed-loop on but pump stuck out of range while dropping." Otherwise silent INFO
  notice. Unconfirmed-cancel delivery alert stays urgent. (Refines "quiet + smart suppress".)
- **No-data rule:** if the CGM is also unreachable (no fresh BG), the new logic makes NO audible
  alarm — a predicted-low alarm requires real data. The existing (separate) missed-BG alarm owns
  the no-data audible warning. (Overrides the earlier "conservative on unknown" stance.)
- Thresholds: **Time-block schedule**.
- Rate of change: **Predictive projection**.
- Alarm behaviour: **Persistent + snooze**.
- Projection horizon default: **15 min**. Full time-block schedule editor (not day/night split).

---

## Revisions after Codex review (SUPERSEDES conflicting design above)

The initial design was reviewed by Codex against the live code. Two claims were independently
verified and confirmed (clock source at `OmnipodDashPodStateManagerImpl.kt:807,852`; plugin
registration at `app/.../di/PluginsListModule.kt`). The following revisions are now authoritative.

### Part 1 — corrected & de-risked

1. **Correct gap measurement.** In `getPodStatus()`, snapshot `prevStatusRealtime =
   podStateManager.lastStatusResponseReceived` (and `prevUpdatedSystem = lastUpdatedSystem`)
   BEFORE `omnipodManager.getStatus(...)`. Pass it into `verifyPumpState(prevStatusRealtime)`.
   Compute `gap = SystemClock.elapsedRealtime() - prevStatusRealtime`. If `prevStatusRealtime == 0`
   (fresh pod), treat as "unknown" → do NOT suppress on that basis.

2. **Loud alert only when the situation is uncorrectable AND a low is predicted** (user decision,
   supersedes the earlier "reducing-TBR / persistence" heuristic). The out-of-sync condition
   raises the urgent modal (`uiInteraction.runAlarm` + `boluserror`) if and only if ALL hold:
   - **(a) Cannot self-correct — deliverability, not just loop mode** (per re-review). Closed-loop
     being *enabled* does NOT prove a correction will be delivered: `LoopPlugin.runningModePreCheck()`
     checks suspension/constraints, not BLE reachability, and the TBR command can still fail in the
     queue/driver (`QueueWorker.kt:70`, `CommandTempBasalAbsolute.kt:37`, `OmnipodDashPumpPlugin.kt:1016`).
     So (a) is true (cannot self-correct) when EITHER:
       - loop is not active closed-loop — **exactly** `!(loop.isEnabled() && loop.runningMode ==
         RM.Mode.CLOSED_LOOP)` using the injected core `Loop` interface (`Loop.kt:17,50`,
         `RM.kt:43`). Do NOT use `isClosedLoopOrLgs()` (includes LGS), and do NOT use
         `Preferences.apsMode` (that is config mode, not runtime state); OR
       - corrective delivery is not currently confirmable — the mismatch **persists past one loop /
         command attempt**, the corrective TBR/cancel command **fails or times out**, the pump is
         **unreachable / `pump.lastDataTime` is stale relative to the prediction horizon**, or the
         command **queue cannot connect**.
     Do NOT downgrade to silent solely because `loop.runningMode == CLOSED_LOOP`.
   - **(b) Predicted low FROM REAL DATA:** the shared predictor (below) returns `LOW_NOW` or
     `PREDICTED_LOW` from a fresh BG reading. **If there is no current/fresh BG (`UNKNOWN_NO_CURRENT_BG`,
     e.g. the CGM is also unreachable), (b) is FALSE and NO audible alarm is raised** — you cannot
     predict a low with no data, and the no-data case is owned by the separate missed-BG alarm
     (see "No-data behaviour" below). This overrides the earlier "be conservative on unknown"
     stance per explicit user decision.
   - **(c)** a real mismatch exists (reconciliation has already run in code as today).

   If (a)–(c) are not all true → silent low/INFO notice only via
   `addNotificationValidFor(..., Notification.INFO, 60)` (or nothing if truly benign). This applies
   to BOTH Case A (AAPS expected TBR, pod on scheduled basal) and the out-of-sync *notice* portion
   of Case B.

2a. **Dedicated low-risk unreachability gate (per re-review).** The existing pump-unreachable
   alerting is too slow for a hypo (status "outdated" after 15 min, `KeepAliveWorker.kt:68,196`;
   default `AlertsPumpUnreachableThreshold` 30 min, `IntKey.kt:61`). Add a low-specific escalation
   independent of that timeout: if there is a predicted low (from REAL BG data) + a delivery
   mismatch and no successful corrective enactment is confirmed within the configured horizon (or
   one command timeout / loop cycle), raise the urgent modal even if closed-loop remains enabled.
   This catches "closed-loop on, but pump stuck out of range while dropping." **This gate also
   requires condition (b) — so if the CGM is unreachable and there is no fresh BG, it does NOT
   fire an audible alarm.**

3. **Case B cancel path is untouched.** `observeNoActiveTempBasal()` already raises
   `OMNIPOD_TBR_ALERTS` urgently when the cancel is unconfirmed — that "did the command land"
   delivery-safety alert **stays urgent/audible and is NOT gated** by the predictive logic. Only
   the extra out-of-sync *notice* follows the rule in (2).

4. **Split the two cases** into separate helpers with distinct wording/log lines — they carry
   different risk and different recovery actions.

5. **Shared predictive-low helper (links Part 1 & Part 2), placement corrected per re-review.**
   - **Location:** `core:interfaces` (both `pump/omnipod/dash` and `plugins/main` already depend on
     it, and `GlucoseStatus` lives there — `GlucoseStatus.kt:3`, dep confirmed in
     `pump/omnipod/dash/build.gradle.kts:21` and `plugins/main/build.gradle.kts:14`). Keep it a
     PURE function (inputs: `GlucoseStatus?`, latest BG mg/dL, low threshold mg/dL, horizon minutes,
     now) so it is trivially unit-testable and has no illegal module deps.
   - **Math:** `projected = bg + shortAvgDelta * (horizonMinutes / 5.0)` (`shortAvgDelta` is mg/dL
     per 5 min — `DeltaCalculator.kt:48,50`). Require `shortAvgDelta < 0` for a predictive-low
     crossing; treat `bg <= low` as immediate low; validate horizon bounds.
   - **Result is a tri/quad-state**, NOT a boolean (per re-review), so callers can be conservative:
     `LOW_NOW`, `PREDICTED_LOW`, `NOT_LOW`, `UNKNOWN_NO_CURRENT_BG`.
   - **Null/stale handling:** `GlucoseStatusProvider` delegates to the active APS and returns null
     when data is older than ~7 min with `allowOldData = false` (`GlucoseStatusProviderImpl.kt:17`,
     `GlucoseStatusCalculatorSMB.kt:38`). The predictor returns `UNKNOWN_NO_CURRENT_BG` (it must not
     claim `NOT_LOW`, since that would be an unfounded "all clear"). **Callers must NOT raise an
     audible alarm on `UNKNOWN_NO_CURRENT_BG`** (user decision — no BG means no predicted-low
     alarm). Part 1 may record a SILENT visual INFO notice in the no-data + mismatch case, but no
     sound. The audible "no data" warning is owned by the separate missed-BG alarm (see below).
   - **Units:** `GlucoseStatus.glucose`/`shortAvgDelta` are mg/dL. Any threshold read from a
     `UnitDoubleKey` returns *display* units, so convert to mg/dL first via
     `ProfileUtil.convertToMgdlDetect(...)` (`ProfileUtil.kt:117`). Only mg/dL is passed into the
     predictor.
   - **Shared settings must be in `core:keys`, not plugin-local** (per re-review): if Part 1 and the
     Part 2 alarm share the low threshold + horizon, those keys go in `core:keys` (plugin-local keys
     are invisible to Dash). Alternative: Part 1 uses its own `core:keys` threshold/horizon and only
     the pure math helper is shared. Decision noted in open questions.

### No-data behaviour (explicit guarantee)

When there is **no fresh BG (CGM unreachable / stale)**, the predictor returns
`UNKNOWN_NO_CURRENT_BG` and **no audible alarm is produced by any of the new logic**:
- Part 1 predicted-low escalation (2) and the unreachability gate (2a) both require condition (b)
  (a real predicted low), which `UNKNOWN` does not satisfy → silent at most (visual INFO notice).
- Part 2 low/high glucose alarms require a fresh reading to evaluate a threshold → they do not fire
  on missing data.

The audible "you have no BG data" warning remains the responsibility of the EXISTING, separately
toggleable missed-BG alarm (`AlertMissedBgReading`, `Notification.BG_READINGS_MISSED`, `R.raw.alarm`,
threshold `AlertsStaleDataThreshold`, default OFF) — the new code does not duplicate or trigger it.

One audible path is unaffected by BG availability BY DESIGN: the **Case B unconfirmed-cancel**
delivery alert (`OMNIPOD_TBR_ALERTS`, URGENT). It reports "an insulin command did not confirm,"
which is a delivery-safety fact independent of CGM data, so it is intentionally NOT gated by BG
availability. If you want that silenced too when the CGM is down, say so — but note it is not a
glucose alarm.

6. **Tests** (Dash module test source set + `core:interfaces` for the predictor): correct
   `elapsedRealtime` clock handling; loud alert ONLY when uncorrectable + predicted-low;
   closed-loop active AND delivery confirmable → silent; **closed-loop active BUT pump
   unreachable / command fails / mismatch persists past a cycle + predicted low → LOUD** (the key
   new case); uncorrectable but no predicted-low → silent; **`UNKNOWN_NO_CURRENT_BG` (no CGM) +
   pump unreachable + mismatch → NO audible alarm (silent INFO only)** — explicit regression test
   for this requirement; Case B unconfirmed-cancel stays urgent regardless; `prevStatusRealtime
   == 0` behaviour. Predictor unit tests: `LOW_NOW`/`PREDICTED_LOW`/`NOT_LOW`/`UNKNOWN`, horizon
   bounds, `shortAvgDelta >= 0` never predicts a low, mg/dL vs mmol conversion.

### Part 2 — corrected & de-risked

1. **Evaluation home / redundancy.** Keep the plugin (for the enable toggle, preferences UI, and
   discoverability), but do NOT rely solely on an `EventNewBG` RxBus subscription. Evaluate the
   alarm both (a) on `EventNewBG` and (b) periodically from `KeepAliveWorker` (mirroring
   `LocalAlertUtils.checkStaleBGAlert()` at `KeepAliveWorker.kt:134`). This guarantees evaluation
   even if an event is missed and covers the "no new BG / stale" case.

2. **`EventNewBG` carries no glucose data** (only `glucoseValueTimestamp`, `EventNewBG.kt:3`). The
   engine fetches the latest `GlucoseValue` from the repository/persistence layer and guards
   against duplicate, out-of-order, and stale readings (ignore readings older than N minutes).

3. **`GlucoseStatus` may be null/old** (delegated to active APS, `GlucoseStatusProviderImpl.kt:17`).
   Define fallback: if no valid status, evaluate **level-only** on the latest reading and skip the
   predictive projection rather than erroring. `shortAvgDelta` is mg/dL per 5 min
   (`DeltaCalculator.kt:48`) — projection uses `bg + shortAvgDelta * (horizon / 5.0)`.

4. **Persistent alarm mechanism.** Because same-id re-adds do NOT replay sound, implement
   persistence via an explicit repeating alarm: track active-alarm state and re-trigger the sound
   on each evaluation while active (e.g. `uiInteraction.runAlarm`/`startAlarm`), and explicitly
   `stopAlarm` + `dismissNotification` on snooze or clear. Do not depend on notification-store
   re-add semantics.

5. **Snooze storage** uses a module-local `LongNonPreferenceKey` (e.g. `LongNonKey`-style enum),
   not a non-existent global `core/keys/LongKey.kt`. Per-type snooze-until timestamps.

6. **Preference keys — split by scope** (clarified per re-review). Alarm-only settings (enable
   toggles, snooze duration, high schedule, per-type snooze-until longs) are module-local enums
   registered via `PluginBaseWithPreferences`. BUT any setting shared with Part 1 (the **low
   threshold + prediction horizon**) MUST live in `core:keys`, because plugin-local keys are not
   visible to the Dash module. Snooze-until timestamps use a `LongNonPreferenceKey`-style enum
   (there is no global `core/keys/LongKey.kt`).

7. **Notification ids** allocated below `USER_MESSAGE`; urgent glucose alarms must be visible on
   lock screen / as an Android system notification (note action-style notifications are excluded
   from system notifications at `NotificationStore.kt:72`, so the urgent alarm should not be an
   action-only notification — carry the snooze action separately or via the alarm UI).

8. **Schedule storage** as JSON-in-string is acceptable only behind a typed parser with schema
   validation and safe default recovery on corrupt/empty JSON. Values stored internally as mg/dL;
   display/entry converted for mmol/L. Range-validate entries.

9. **Schedule editor.** `TimeListEdit` is not a drop-in preference widget — it needs a mutable
   `JSONArray` of `{time, timeAsSeconds, value}` and a custom view holder, and is hour-granular
   (`TimeListEdit.kt:27-42,238`). Decision pending (see open questions): either wrap `TimeListEdit`
   in a dedicated fragment with the required JSON shape, or build a small custom schedule editor.

10. **Tests**: schedule parser (empty/corrupt/valid, day-wrap/DST, mg/dL↔mmol), predictive vs
    level-only fallback, stale/duplicate/null-status handling, snooze/clear/re-alarm, horizon bounds.

## Open questions for reviewer
- Is reusing `TimeListEdit` outside the profile UI feasible/clean, or is a lighter custom editor
  preferable?
- Is `7 min` a good default suppression threshold, or should it be derived from the actual
  remaining TBR duration at disconnect?
- Should glucose alarm thresholds instead be *derived* from profile targets to avoid duplicate
  configuration? (User chose independent schedule, but reviewer input welcome.)
