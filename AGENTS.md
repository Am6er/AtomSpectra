# Atom Spectra development guide

This repository contains one Android application for gamma spectrometry.
Use Java, AndroidX and XML views following the surrounding code. The module
is `:app`. Paths below are relative to the repository root. Java classes live
in `app/src/main/java/org/fe57/atomspectra/`.

## Starting work on Windows or Codex Cloud

- Reply in the user's language. For Russian conversations use masculine forms
  for the user and yourself. Ask only for decisions that affect the outcome.
- Find the checkout with `git rev-parse --show-toplevel`. Check
  `git status --short --branch`, `git remote -v` and `git log -1 --oneline`.
  Confirm the repository is `Am6er/AtomSpectra` or the intended fork.
  Use the branch requested for this task. Spectrogram development has used
  `aswfv8`. A Cloud checkout can be older than the local checkout.
- Before syncing, check the upstream and inspect divergence. When an update
  is requested, fast-forward a clean, matching branch with `git merge --ff-only`
  after fetching. Preserve local changes, untracked files and other people's work.
  Never discard edits to make a sync or a test pass.
- On native Windows use PowerShell 7 (`pwsh.exe`, no profile) and Windows paths.
  In a Linux Cloud workspace use the installed shell and Linux paths. Locate the
  repository inside the workspace before running the wrapper. A local Windows
  path or attachment is not automatically available in Cloud.
- Read relevant project documents below and check the implementation before
  relying on a design plan. Apply any more specific instructions in the
  directories you change. Avoid host-specific dependencies in shared code.

## Build and verification

Use the Gradle wrapper from the root. CI uses JDK 17. Check `java -version`
and the wrapper's `--version` if setup is uncertain. The app compiles and
targets Android API 34 and supports API 21. Install Platform 34 and Build
Tools 34.0.0 when provisioning a new environment. Use `ANDROID_HOME` or
`sdk.dir` in the ignored `local.properties`. Check `app/build.gradle` and
the CI workflow for changes. Guard calls to newer APIs for older devices.

| Purpose | Windows PowerShell 7 | Codex Cloud / Linux |
| --- | --- | --- |
| Compile Java | `.\gradlew.bat :app:compileDebugJavaWithJavac` | `sh gradlew :app:compileDebugJavaWithJavac` |
| Build debug APK | `.\gradlew.bat :app:assembleDebug` | `sh gradlew :app:assembleDebug` |
| Android lint | `.\gradlew.bat :app:lintDebug` | `sh gradlew :app:lintDebug` |
| Local unit tests | `.\gradlew.bat :app:testDebugUnitTest` | `sh gradlew :app:testDebugUnitTest` |
| Build Android tests | `.\gradlew.bat :app:assembleDebugAndroidTest` | `sh gradlew :app:assembleDebugAndroidTest` |
| Run Android tests | `.\gradlew.bat :app:connectedDebugAndroidTest` | `sh gradlew :app:connectedDebugAndroidTest` |

- For app changes, build `app/build/outputs/apk/debug/app-debug.apk` with
  `:app:assembleDebug`. Use lint for resource, manifest or API changes.
  For documentation alone, check links and the diff.
- Run relevant JVM tests in `app/src/test`. Inspect
  `app/build/test-results/testDebugUnitTest/TEST-*.xml` for totals, skips,
  failures and errors. A task marked `NO-SOURCE` ran zero tests.
- For UI, recording and navigation changes, build the tests in
  `app/src/androidTest`. Inspect `adb devices -l` before running them. Use
  a dedicated clean emulator without a configured working folder. The connected
  task can target multiple devices. Keep personal devices out of the run.
  Without an emulator, report compilation separately from execution and
  identify untested gestures, rotation, performance and hardware behavior.
- Check `app/build/reports/lint-results-debug.html` on lint failures.
  Compare findings with the base revision under the same toolchain before
  attributing them to a change. Report failing checks even if pre-existing.
- Keep generated outputs, SDK paths and signing material out of Git. Leave
  `versionCode` and `versionName` in `app/build.gradle` alone unless the task
  involves a version change.

## Regression tests for defects and new requirements

- For every reported or discovered defect, find the related tests and check
  whether they reproduce the exact failure and assert the expected outcome.
  Executing the affected lines alone does not establish regression coverage.
- If coverage is missing or incomplete, extend a related test or add a new
  regression test. Reproduce the failure before fixing it when possible,
  then verify the fix and run the related scenarios. Include UI and end-to-end
  tests when the failure depends on user interaction or multiple components.
- Before implementing a new requirement, compare it with the behavior asserted
  by existing tests. Identify any conflict and the previous regression those
  tests protect against. If the intended behavior is unclear, describe the
  conflict and ask the user which behavior to preserve. When a change is
  intentional, update the affected expectations and cover the new behavior
  while retaining checks for unaffected cases. Never weaken or disable a test
  simply to make the suite pass.
- For spectrograms, check and update the
  [regression matrix](docs/spectrogram-tests.md) alongside the tests. Add or
  update the [E2E scenarios](docs/spectrogram-e2e.md) for user-facing flows.
  Verify both matrices against test results. Report which test covers each
  defect and any checks that could not be run. Report line coverage, branch
  coverage and the fraction of E2E scenarios passed separately.

## Device sessions and acquisition

Read [the session state machine](docs/device-state-machine.md) before changing
selection, recording or reconnect behavior. Some sections describe target
behavior. Compare them with `AtomSpectraService` and the affected source.

- `AtomSpectraStart` launches `AtomSpectra`. The UI displays state and asks
  for decisions. `DeviceScanner` discovers candidates for `AtomSpectraDeviceSelect`.
  A scan result must never change the active session on its own.
- `AtomSpectraService` owns the selected device, recording intent and which
  spectrum is displayed. Keep session choices (`UNSELECTED`, `LOCKED`, `OFFLINE`)
  distinct from the derived `deviceState()`. Serialize source events and
  control actions on `AtomSpectraInput`.
- `SpectrumSource` defines the asynchronous contract. Keep intent actions and
  extras consistent across senders and receivers. Preserve the instance ID
  check in `onSourceReply()` so late replies from a replaced source are ignored.
- A connection normally displays the device spectrum and calibration. Ask
  before replacing unsaved data. Preserve a file opened after connection until
  Clear or Start. Connecting alone must never write calibration to hardware.
- Follow the [recovery event contract](docs/device-state-machine.md#recovery-event-contract).
  Successful silent recovery resumes with `STATUS_CONNECTED_COLLECTING` and
  no new `READY`. Keep the displayed spectrum intact. An idle return emits
  `DISCONNECTED` followed by `READY`.

| Source | Thread ownership and references |
| --- | --- |
| [AtomSpectraAudioSource](docs/audio-source-threading.md) | The capture worker posts session-tagged PCM results. The source handler owns recorder lifecycle and processing. |
| [AtomSpectraProSource](docs/spectra-pro-threading.md) | USB workers deliver bytes and assemble packets. The source handler owns command ordering, timeouts and reconnects. |
| [BluZBleSource](docs/bluz-threading.md) | Dispatch and validate GATT callbacks on the service input handler. Check [the BluZ protocol](docs/bluz-device-protocol.md) for wire changes. |

For lifecycle changes, exercise the affected source through selection, start,
loss and return, stop, and switching offline. Check for duplicate counts and
stale events after switching devices. Update the relevant document if the
contract changes.

## Spectra, files and maps

- `SpectrumData.instance` exposes live objects. Hold `SpectrumData.instance.lock`
  for compound reads of the foreground spectrum. Copy under the lock before
  slow work such as file I/O. `MeasurementData` holds rates and search histories.
- `Spectrum` stores counts as `long[]` and acquisition time in seconds.
  `SourceChannelCount` may differ from the array length after remapping. Check
  total counts, calibration and peak positions with a known spectrum when
  changing channel mapping, compression or background subtraction.
- For a native `SpectrumFileAS` round trip, save a single spectrum and compare
  counts, acquisition time and calibration after reloading. The native format
  rejects an attached background. Test background export with `SpectrumFileBqMoni`.
  BqMoni, CSV, N42, SPE and SRS are export-only. For SRS check channel
  grouping, the stored calibration and its maximum deviation with
  `SpectrumFileSRSTest`.
- For map changes, check `MapPayload` against `app/src/main/assets/map/map.js`.
  Track points use longitude before latitude. Keep spectrum and spectrogram
  sessions separate in `MapViewSession`. Regenerate `countries.geojson` using
  [the map instructions](tools/map/README.md). Keep Leaflet and its license intact.

## Performance issues

For Atom Spectra performance complaints or regressions, use
[`$atomspectra-performance`](.agents/skills/atomspectra-performance/SKILL.md)
before proposing a fix. This includes slow first results, unresponsive UI,
ASWF opening, zoom, stuttering gestures and delayed slice or background previews.
If automatic discovery is unavailable, read the linked file directly.
Follow the affected UI action through to its visible result. For changes to
shared spectrogram paths, check the full scenario matrix in the skill.

## Spectrograms and ASWF

Read [the ASWF guide](docs/aswf.md) before changing import, recording,
recovery, rendering or export. Check [the emulator measurements](docs/spectrogram-performance.md)
for scenarios and conditions. Measure again on the target build before
claiming a performance improvement.

- Keep the shared Java codec in `app/src/main/java/aswf/`. Gradle's
  `generateAswf8` creates the v8 package under `app/build/generated/`.
  Edit the source and generation rules as needed, then verify both versions.
  Use the [JVM year benchmark](tools/aswf/README.md) for long-archive work.
- `SpectrogramIntervalSetting.initialize` defaults a fresh profile to 10 seconds.
  Preserve explicit settings and the previous off state of an existing
  profile with no key. Keep write failures visible independently of acquisition.
- An explicit pause followed by Start on the same instrument opens a new
  file. Keep eligible previous parts in one view with visible gaps.
  Closing completed recordings affects the view and selection, preserving
  saved recordings. Test the writing tail, stale menu actions, device switches
  and selection across parts. Keep file ownership and publication checks intact.
- Global rows, local indices and display groups have different meanings.
  For file ranges use the snapshot's conversion methods. Segment offsets
  include `fileStart + evictedRowCount`. Test a range spanning a boundary
  after eviction. Verify counts, acquisition time and calibration.
- Preserve access to the first page during deferred verification. A gesture
  may cancel the automatic fit while validation continues. Export must wait
  for successful verification. Check damaged data, cancellation and retention
  of the user's viewport. Measure first interaction and full overview separately.
- Check the probe's time and energy bounds, cell value and whole-row rate.
  Exercise partial groups as new rows arrive and transitions between calibrations.
  Preserve optional seconds and milliseconds, field-specific errors, requested
  versus displayed energy bounds, and readable comparison controls on narrow screens.

### Test recordings

Small test fixtures live in `app/src/test/resources/aswf/`, including `v8/`.
Gradle also exposes them to Android tests. Keep private recordings outside
the checkout. Use read-only snapshots and verify their size and SHA-256
after transfer. Never commit recordings supplied for local checks or upload
them to a public location.

Two JVM tests in `SpectrogramReaderTest` and `SpectrogramBlockSumsTest`
require the specific 14 December 2026 ASWF v7 control recording with 8192
channels and at least the original 263686 rows. A different file cannot
replace its reference data. With no `ATOM_ASWF_CONTROL` these tests skip.
Set the variable to the actual absolute path for this run and force the test
task to execute when changing the input. Adapt the example paths to the host.

Windows PowerShell 7, in a temporary shell:

```powershell
$env:ATOM_ASWF_CONTROL = (Resolve-Path -LiteralPath '..\controls\spectrogram_2026-12-14_124641.aswf').Path
.\gradlew.bat :app:testDebugUnitTest --rerun
```

Codex Cloud / Linux:

```sh
ATOM_ASWF_CONTROL=/workspace/controls/spectrogram_2026-12-14_124641.aswf \
  sh gradlew :app:testDebugUnitTest --rerun
```

## UI, settings and diagnostics

- Update matching English and Russian resources together under
  `app/src/main/res/values/` and `app/src/main/res/values-ru/`. Match formatting arguments.
  Check all `layout*` variants of the affected screen, especially the four
  versions of `activity_atom_spectra.xml`. Verify rotation and view IDs.
- For device settings, follow `SettingDescriptor`, `SettingsSchema` and the
  scope routing in `AtomSpectraDeviceSettings`. `HardwareSettingsStore` writes
  to the device. `SoftwareSettingsStore` saves per-device preferences.
  [The settings plan](docs/device-settings-plan.md) describes an earlier phase.
- Use `AtomSpectraLog` with `LogTag`. Record user commands as actions, outcomes
  and failures as events, and protocol traffic as details. Keep errors visible
  with diagnostics disabled. See [logging](docs/logging.md).

## Finishing work

- Check `git diff --check`, the actual diff, untracked files and the index.
  Keep local attachments, credentials, reports and generated APKs out of commits.
  Distinguish tested behavior from assumptions and name any unavailable inputs.
- Commit, push, create a PR or tag a release only when authorized for the
  current task. For a push to all remotes, inspect the configured push URLs,
  push the intended branch without force and verify each remote SHA against
  local HEAD. Report rejected or unverified destinations explicitly.
