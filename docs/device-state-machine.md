# Device session state machine

How `AtomSpectraService` and the spectrum sources (`AtomSpectraAudioSource`, `AtomSpectraProSource`, `BluZBleSource`) decide which device the app works with, whether it is there, and what happens to the spectrum on the screen when a device comes, goes or starts recording.

Diagrams are Mermaid; they render on GitHub and in most IDE markdown previews.

> Updated 2026-10-07: debug Java compilation succeeds using the existing JDK/Android
> SDK. Recovery behaviour has not been verified on physical hardware; no ADB
> device/emulator was attached.

> Updated 2026-10-21: section 5 now states one rule for every device (see "The
> invariant" below). Sections 1, 5, 6 and 9 describe that target behaviour; the
> service code is being aligned to it.

## 1. The idea in one picture

The UI never shows "a state"; it shows a **pair**:

```
session state  (what the user chose)   +   device state  (what the chosen device is doing)
UNSELECTED | LOCKED | OFFLINE               NONE | WAITING | IDLE | RECORDING | BUSY | RECOVERING | ERROR
```

The device state only exists while the session is `LOCKED`, and it is **derived**, never stored: it is computed from the source's status, whether the source has reported ready, and the source's last error.

```mermaid
flowchart LR
    subgraph UI["AtomSpectra / AtomSpectraDeviceSelect"]
        icon["status icon + dialogs"]
        sel["device selection screen"]
    end
    subgraph SVC["AtomSpectraService (input thread)"]
        sess["sessionState<br/>UNSELECTED / LOCKED / OFFLINE"]
        mirror["mirrors: deviceReady, deviceStatus, deviceError"]
        derived["deviceState()<br/>derived"]
        screen["screen ownership<br/>screenFromDevice, pending decision"]
    end
    subgraph SRC["SpectrumSource (one per lock)"]
        status["status() STATUS_*"]
        err["lastError()"]
        wait["waits for its device by itself"]
    end
    pref[("PrefHelper<br/>DeviceChoice")]

    sel -- "selectDevice / selectOffline" --> SVC
    SVC -- "requestConnect / Start / Stop / Reset" --> SRC
    SRC -- "READY / STATUS / ERROR / DISCONNECTED / DATA broadcasts" --> SVC
    mirror --> derived
    sess --> derived
    derived -- "ACTION_UPDATE_MENU" --> icon
    SVC -- "ACTION_DEVICE_SELECTED / SELECTION_REQUIRED / CONNECT_DECISION" --> UI
    SVC <--> pref
```

### The invariant

**Whenever a device is connected, the screen shows the device state: its spectrum and its calibration.** This holds for every device type. The microphone follows it too; the state it shows is an empty spectrum plus the calibration stored for that input.

The only exceptions:

1. **Unsaved data on screen.** The user decides first (save, discard, or go offline); the device does not replace it silently.
2. **Calibration editing.** While connected the user can change the calibration and save it to the device. Connecting never does this for them.
3. **A file the user loaded after connecting.** It was asked for, so it stays until Clear or Start.
4. **Silent recovery** (`RECOVERING`, within its window): the device is expected to be in the same state; the screen is not touched.

Responsibilities:

| Layer | Owns | Does not do |
|---|---|---|
| Source | Talking to the hardware, waiting for an absent device, noticing loss and return, `status()`, `lastError()` | Decide what the user wants, touch the screen spectrum |
| Service | The lock, the remembered choice, recording intent, who produced the screen spectrum, mirrors for the UI, user-requested recovery | Scan for devices, implement transport retries |
| UI | Showing the pair, asking the user, the selection screen | Any state of its own |

### BluZ Source

Wire states, transmission timing, frame headers and command payloads are in
[bluz-device-protocol.md](bluz-device-protocol.md). Handler ownership, callback
validation, frame-confirmed operations, recovery deadlines, deferred Stop and
shutdown are described in [BluZ threading and connection lifecycle](bluz-threading.md).

BluZ can silently recover an eligible collecting device without suspending the
service's recording. A returned idle device follows the normal disconnect/ready
resume flow. Recovery remains a device state within the existing locked session.

Selection discovery is separate from source waiting and never owns a GATT.
Bluetooth-off produces a persistent selection-screen warning and enable action;
permission denial or absent BLE hardware are distinct states. Audio, USB and
offline choices remain usable. Device-type icons are vectors with existing
status badges above them; WAITING dims only the base icon.

The picker keeps connection status and Bluetooth controls below the device list,
without blocking a replacement choice while connecting. The chosen row is marked.
Saved devices remain listed when absent, with an unavailable label separate from
permission requirements. Paired Bluetooth devices are unavailable until detected
by the current picker scan, but can still be selected for a connection attempt.
A connected locked device remains available even when it is not advertising.
Unavailable USB/audio devices cannot be selected until present; missing microphone
permission can still be requested. Discovery availability does not change the
service's lock or its reconnection behavior.

### Spectra Pro Source

Thread ownership, callback invalidation and detailed sequence diagrams are in
[Spectra Pro threading and connection lifecycle](spectra-pro-threading.md).

USB events, requests, command replies, recovery deadlines and the data watchdog
run on one dedicated source handler. The serial worker only assembles packets
and posts them with a connection generation. Teardown invalidates that generation
before cancelling commands and closing the transport; old packets, serial
callbacks and command timeouts cannot affect a replacement connection. Cancelled
commands do not report artificial connection failures. The worker can exit
without waiting for lifecycle locks, and `close()` waits for source cleanup.

The device has five seconds to return during silent recovery. Once a permitted
reconnect starts, a separate bounded 26.6-second deadline covers the four-command
handshake and transient retries without resetting the budget. The status stays
`RECOVERING` through that handshake, and an ordinary handshake stays
`CONNECTING`; collecting confirmation completes recovery. A source that receives Stop
during recovery cancels it and retains a Stop-on-return request, as it does for Stop during an ordinary handshake;
the service currently refuses Stop in that state (see the Recovery Event Contract).
A failed connect step releases the port, so Retry reconnects.

### Audio Source

Audio handler ownership, PCM handoff, capture confirmation, recovery and shutdown
are described separately in
[Audio source threading and capture lifecycle](audio-source-threading.md).

## 2. Session state (what the user chose)

```mermaid
stateDiagram-v2
    [*] --> UNSELECTED: service starts
    UNSELECTED --> LOCKED: remembered device restored<br/>or user picks a device
    UNSELECTED --> OFFLINE: remembered "files only"<br/>or user picks "work offline"
    LOCKED --> LOCKED: user picks same device<br/>(existing session kept, request connection if needed)
    LOCKED --> LOCKED: user picks another device<br/>(old source closed, recording stopped)
    LOCKED --> OFFLINE: user picks "work offline",<br/>"Stop and work offline"<br/>or "Disconnect and work offline"
    OFFLINE --> LOCKED: user picks a device
    LOCKED --> UNSELECTED: chosen device cannot be used<br/>(permission missing, pick failed)
```

| State | Meaning | Source held? | Selection screen |
|---|---|---|---|
| `UNSELECTED` | Nothing chosen, nothing remembered or the choice could not be used | no | opens automatically, cannot be dismissed |
| `LOCKED` | A device is chosen. The device may be present or absent | yes, exactly one | optional (status icon → switch) |
| `OFFLINE` | Files only | no | optional |

`LOCKED` deliberately does not say "connected". That is the device state.

### Remembered choice (`DeviceChoice`)

Stored in app preferences as one of: none, offline, or device (type + identity + display name).

| Event | Remembered choice |
|---|---|
| User picks a device and it **connects** | device |
| User picks "work offline" in the selection screen | offline |
| "Stop and work offline" in the recording-suspended dialog | **unchanged** |
| "Disconnect and work offline" in the connect decision dialog | **unchanged** |
| Device lost, waiting, errors | unchanged |
| Pick fails, or permission is missing (falls back to `UNSELECTED`) | unchanged, so the next launch tries again |

### Startup

```mermaid
flowchart TD
    A([service onStartCommand, first time]) --> B{remembered choice}
    B -- none --> U[UNSELECTED]
    B -- offline --> O[OFFLINE]
    B -- device --> L["lockDevice(type, identity)<br/>LOCKED, source created from identity"]
    U --> S["activity opens the selection screen when started,<br/>service bound and working folder prompt finished"]
    L --> C["source.requestConnect()"]
    C --> P{device present?}
    P -- yes --> R["handshake → READY → first connect<br/>(section 5)"]
    P -- no --> W["source waits silently<br/>device state WAITING"]
    W -- "device appears" --> R
```

On API 26+ with no working folder, the activity first explains the folder request
and waits for the system picker. Both selection and cancellation let the device
picker proceed. A cancelled folder request can be retried on export. Recreating
the activity while the system picker is open must not launch a second picker.

## 3. Source status (what the device is doing)

Sources report through broadcasts: `READY`, `STATUS`, `ERROR`, `DISCONNECTED`, `DATA`. A source that cannot find its device is **not** in error: it stays `STATUS_DISCONNECTED`, waits for it (USB attach, audio device callback, or BLE scan) and connects when it shows up. On loss while collecting, audio, Pro USB and BluZ may first enter `STATUS_RECOVERING`; losses while idle or during a command use the regular disconnect/error path.

```mermaid
stateDiagram-v2
    [*] --> DISCONNECTED
    DISCONNECTED --> DISCONNECTED: requestConnect, device absent<br/>(waits silently)
    DISCONNECTED --> CONNECTING: device present, permission granted
    CONNECTING --> CONNECTED_IDLE: handshake ok → READY
    CONNECTING --> DISCONNECTED: handshake failed → ERROR(CONNECT)<br/>source stops, waits for user
    CONNECTED_IDLE --> CONNECTED_COLLECTING: requestStart ok
    CONNECTED_COLLECTING --> CONNECTED_IDLE: requestStop ok
    CONNECTED_IDLE --> EXECUTING_COMMAND: command sent
    CONNECTED_COLLECTING --> EXECUTING_COMMAND: command sent
    EXECUTING_COMMAND --> CONNECTED_IDLE: ok
    EXECUTING_COMMAND --> CONNECTED_COLLECTING: ok, was collecting
    EXECUTING_COMMAND --> COMMAND_FAILED: error / timeout → ERROR(op)
    COMMAND_FAILED --> CONNECTED_IDLE: next command ok<br/>(error cleared)
    CONNECTED_IDLE --> DISCONNECTED: device lost → DISCONNECTED
    CONNECTED_COLLECTING --> RECOVERING: eligible loss while collecting
    CONNECTED_COLLECTING --> DISCONNECTED: ineligible loss / command interruption
    RECOVERING --> EXECUTING_COMMAND: recovery handshake in progress
    EXECUTING_COMMAND --> RECOVERING: transient recovery attempt failed
    RECOVERING --> CONNECTED_COLLECTING: reconnected and collecting confirmed
    RECOVERING --> DISCONNECTED: recovery expires or cannot resume
    DISCONNECTED --> CONNECTED_IDLE: device returned → READY
    DISCONNECTED --> CONNECTED_COLLECTING: device returned already collecting
    CONNECTED_IDLE --> CLOSED: close()
    DISCONNECTED --> CLOSED: close()
    CLOSED --> [*]
```

Audio and Pro USB use a 5-second recovery window after loss while collecting. Audio restarts capture when the selected input returns within the window. Pro USB reconnects and checks device status; if it is still collecting, recovery completes in place, otherwise it reports a disconnect and follows the regular ready/resume flow. The Pro source also has a data watchdog that reconnects a silent serial link by itself; that watchdog runs independently of physical detach recovery.

BluZ's bounded, progress-extended scan-based recovery window is described in [BluZ threading and connection lifecycle](bluz-threading.md). `RECOVERING` is a source status, not a separate session state. It is shown only while the source has already reported ready; after a reported disconnect the device state returns to `WAITING`.

### Recovery Event Contract

All three sources use the same recovery outcomes. Busy may be an intermediate
status; recovery is an episode, not a requirement to remain in one status until
the device returns.

| Outcome | Source reporting |
|---|---|
| Eligible collecting loss | Emit `STATUS_RECOVERING` |
| Collecting is confirmed again | Emit `STATUS_CONNECTED_COLLECTING`; do not emit `READY` |
| Device unavailable or recovery budget exhausted | Set disconnected and emit `DISCONNECTED` |
| Returned device is idle | Emit `DISCONNECTED`, then `READY` with idle status |
| Terminal recovery failure | End recovery, emit `DISCONNECTED`, then `ERROR(OP_CONNECT)` |
| Stop during recovery | End recovery and emit `DISCONNECTED`; use ordinary readiness if the device is available. The source supports this, but the service does not forward Stop while `RECOVERING` (see below) |

The service latches recovery independently of `deviceStatus`. It logs recovering
once per episode and recovered once on the collecting status event, including
after a busy handshake. Disconnect, readiness and terminal connect errors end
the latch. There is no persistent recovered status.

An eligible silent recovery does not suspend recording or close the current
spectrogram part. Data received during the recovery handshake is ignored until
collecting is confirmed. The next accepted snapshot must still pass the normal
device identity, calibration, counter and acquisition-time continuity checks.
An identical snapshot adds no counts. A reset or a different device cannot
contribute a delta to the previous part.

While the state is `RECOVERING` the service refuses Start, Stop, Clear all and
Reset counts with a toast; the sources reject commands in that state as well.
Stop is refused too, so the cancel-by-Stop path above is unreachable from the UI:
recovery ends by the device returning, expiring or failing, or by the user going offline or switching device (the lock is released).

Transient reconnect/setup failures retry within the source's existing budget
without terminal errors. Permission loss remains terminal and lets the service
release the unusable session. Transport-specific timeout values and retry pacing
are documented in the three source threading documents.

An idle-ready event after disconnect is ordinary initialization: the service,
not the source recovery path, decides whether to restart acquisition. A device
that returns after Stop must not auto-start; Pro and BluZ retain a Stop-on-return
intent until idle is established.

## 4. Device state (derived) and what the user sees

`deviceState()` in the service:

```mermaid
flowchart TD
    A{sessionState} -- "not LOCKED" --> NONE
    A -- LOCKED --> B{"lastError is a<br/>failed connect?"}
    B -- yes --> ERROR
    B -- no --> C{"source reported READY<br/>and no loss since?"}
    C -- no --> D{status == CONNECTING?}
    D -- yes --> BUSY
    D -- no --> WAITING
    C -- yes --> E{status}
    E -- RECOVERING --> RECOVERING
    E -- COLLECTING --> RECORDING
    E -- EXECUTING_COMMAND --> BUSY
    E -- COMMAND_FAILED --> ERROR
    E -- otherwise --> IDLE
```

| Device state | Icon (base = mic / USB / none) | Tap on the icon | Requirement |
|---|---|---|---|
| `NONE` | base icon, no badge | selection screen | |
| `WAITING` | base icon dimmed + orange clock badge | selection screen | 7A |
| `IDLE` | base icon + pause badge | selection screen | 7B |
| `RECORDING` | base icon + red dot | selection screen | 7C |
| `BUSY` | base icon + hourglass | selection screen | 7D |
| `RECOVERING` | base icon + recovering badge | selection screen; record toggle, Reset and Clear refused with a toast | |
| `ERROR` | base icon + amber triangle "!" | error text, **Retry** (failed connect only), **Select device** | 7E |

While a connect decision is pending (section 5), a tap on the icon reopens that decision dialog instead.

Badges are `res/drawable/badge_*.xml`, drawn in the lower-right of a shared 24×24 viewport and stacked over the base icon in a `LayerDrawable`.

The foreground notification text follows the same pair: suspended recording, error, waiting, no device, recording, paused.

### Toasts

The device is named Spectra Pro, BluZ or Audio device.

| Event | Toast |
|---|---|
| Connect, screen adopted | "<device> connected, showing the device state"; when user content was replaced: "<device> connected, the spectrum on the screen is replaced". One toast, no separate calibration toast |
| Idle disconnect | "<device> disconnected" |
| Disconnect while recording | none: the suspended dialog, notification and sound cover it |
| Recovery starts / succeeds | "<device> connection lost, recovering" / "<device> connection recovered", once per episode |
| Return after a reported disconnect | "<device> reconnected"; replaced by the connect toast when the returned device is collecting and there is no recording intent (that return is a connect) |
| Load calibration from the device (explicit) | "Calibration applied from the device" |
| Device calibration unusable | warning, default calibration applied; shown on every path |

When recording is suspended the screen spectrum is saved to a file (suffix `recording_suspended`) and the suspended dialog says so. The save is a safety copy: the screen is not marked as saved.

## 5. The screen spectrum and the device

The service owns the spectrum on the screen. Two facts decide what a device may do to it.

**Who produced the screen content.** `screenFromDevice` is true once the connected device has written to the screen in the current lock. It becomes false when a device is locked, a file is loaded, a spectrum is added from a file, or the screen is cleared.

**Whether the user loaded it.** `screenFromFile` is true after a file is loaded or added. It becomes false when the screen is cleared, the device takes the screen over, or recording writes to it. Locking, losing or releasing a device does not change it.

**Whether the content is unsaved.** `foreground.isChanged()`. A loaded file, an empty screen and a saved spectrum are clean.

**Two kinds of device.**

| Kind | Example | Device state it shows | Can continue a spectrum it is given |
|---|---|---|---|
| Owns the spectrum | Spectra Pro, BluZ | its histogram (held in hardware) + its calibration | no |
| Append only | microphone | an empty spectrum + the calibration stored for the input (preferences, per device name) | yes, if the channel count matches |

A device whose channel count differs from the screen's is treated as one that owns the spectrum.

**Calibration travels with the spectrum.** A fresh spectrum (adopted at connect, started new, or recorded on an empty screen) takes the device calibration. A non-empty spectrum that is continued keeps its own calibration; appending never changes it.

Rule: **unsaved data is never lost without being asked.** Replacing a clean screen (empty, saved, or loaded file) is allowed and announced with a toast when it held user content. There are three moments where a device could overwrite the screen; each has the same answer.

### Connect and return

```mermaid
flowchart TD
    R(["device READY"]) --> F{first connect<br/>of this lock?}
    F -- yes --> D
    F -- "no (return)" --> RC{recording<br/>intent?}
    RC -- "yes (suspended,<br/>'Wait for connection')" --> RES{append only?}
    RES -- yes --> RA["hand the screen spectrum to the source,<br/>requestStart; the calibration of a<br/>non-empty screen is kept"]
    RES -- no --> RO["the device overwrites the screen with its spectrum<br/>and calibration, requestStart; no question"]
    RC -- no --> CL{device<br/>collecting?}
    CL -- no --> KEEP["nothing changes"]
    CL -- yes --> D{"screen has<br/>unsaved data?"}
    D -- no --> AD["ADOPT: clear screen, take device calibration,<br/>show device state (or join a collecting device);<br/>toast if user content was replaced"]
    D -- yes --> P["PENDING DECISION"]
```

A file loaded while the device is connected stays on screen until Clear or Start (exception 3); an idle return does not replace it. A device that returns collecting with no recording intent is treated as a connect and adopts, because the file would otherwise hide a measurement in progress.

### Connect decision

Every device shows its state by replacing the screen. When the screen has unsaved data, the service waits for the user. While it waits the device data is ignored and recording cannot start.

```mermaid
stateDiagram-v2
    [*] --> Pending: Pro ready, screen has unsaved data<br/>(dialog opens, cannot be dismissed)
    Pending --> Adopted: Discard and switch
    Pending --> Adopted: Save… and the spectrum gets saved
    Pending --> Adopted: Clear spectrum
    Pending --> Offline: Disconnect and work offline<br/>(remembered device unchanged)
    Pending --> [*]: device lost or lock released
    Adopted --> [*]
    Offline --> [*]
```

| Button | Effect |
|---|---|
| Save… | starts the regular save flow; when the spectrum is saved the device takes the screen over by itself |
| Discard and switch | the unsaved spectrum is dropped, the device takes the screen over |
| Disconnect and work offline | the device is released, the session goes `OFFLINE`, the remembered device is unchanged |

The service cannot show a dialog itself. It sends `ACTION_DEVICE_CONNECT_DECISION`; the activity shows the dialog when it is in front, and shows it again from `onStart`, from the service binding and from a tap on the status icon while the decision is pending.

### Start

Pressing record asks the service what has to be decided first (`startDecision()`):

| Screen content | Microphone (can continue) | Pro (cannot continue) |
|---|---|---|
| Empty, or produced by the device | start | start |
| A saved spectrum from elsewhere | **Continue** / **Start new** / Cancel | start; the screen is cleared to the device's channel count and calibration (toast) |
| An unsaved spectrum from elsewhere | **Continue** / **Discard and start new** / Cancel | **Save…** / **Discard and start new** / Cancel |

"Continue" is offered only when the source can start from a supplied histogram and the channel counts match. It hands the screen spectrum to the source, which goes on with it under the screen's calibration. "Start new" and "Discard and start new" clear the screen first and apply the device calibration. "Save…" starts the regular save flow; after saving, the screen is a saved spectrum and recording starts without a question.

A start request that needs a decision and carries none is refused, so no path replaces the screen by accident.

### Data

- Idle snapshots from a device never overwrite a loaded file, nor unsaved data the device did not produce.
- Device data is ignored while a connect decision is pending.
- A source can include `EXTRA_SOURCE_DATA_TEMPERATURE` in `ACTION_SOURCE_DATA` as an integer in °C. BluZ uses the reading from the same frame. Spectra Pro takes the latest available detector reading when publishing the histogram. If the extra is absent, the spectrogram row omits temperature. The separate telemetry notification updates the display independently.
- Switching device never asks anything by itself: the screen stays as it is, and the question is asked when the new device connects (any device, if the screen has unsaved data) or when recording starts with a file that was loaded after connecting.

### Clear and reset

The clear button offers two actions, with or without a connected device.

| Action | Broadcast | Effect |
|---|---|---|
| Clear all (Stop and clear all while recording) | `ACTION_CLEAR_SPECTRUM` | recording stops; spectrum, suffix, background, search data and spectrogram are cleared, calibration returns to the device's |
| Reset counts | `ACTION_RESET_SPECTRUM` | a connected source is asked to reset (idle or collecting); the service zeroes the histogram and search; the device keeps its mode, and calibration, suffix, background and the shown spectrogram remain as they are |

Both actions reset the connected device as well, so the confirmation says what will be lost: with a device connected it states "The device spectrum will be reset.", and when the screen has unsaved data it states "The spectrum on the screen is not saved." The dialog is only informative; it adds no save step.

Without a connected device Reset counts only zeroes the screen. The spectrogram file is closed, because deltas against the old baseline would be negative; the next frame starts a new file.

While the source is `RECOVERING`, Clear all, Reset counts, Start and Stop are refused with a toast ("Restoring connection, action unavailable. Wait or switch device."): the source rejects commands during recovery, so changing only the screen would put it out of step with the device. The record button stays enabled and the Reset/Clear dialog does not open, so the toast is shown at the tap instead of after a confirmation.

### Loading a file

| Situation | Behaviour |
|---|---|
| Recording (menu, "Open with", share) | refused with a toast |
| Screen has unsaved data | **Save…** / **Discard and open file** / Cancel, before the file picker opens (after it for "Open with"); after a successful save the load goes on |
| Otherwise, offline or with any device locked | loads; the device stays locked and leaves the file on screen until Clear, Start, or the device is found collecting |

## 6. Loss and return

```mermaid
sequenceDiagram
    participant U as User / UI
    participant S as Service
    participant D as Source

    Note over S,D: LOCKED, RECORDING
    alt eligible collecting loss (Audio, Pro USB, or BluZ)
        D->>S: STATUS RECOVERING
        S->>U: RECOVERING indicator; recording intent retained
        alt recovery succeeds before its deadline
            D->>S: collecting confirmed / READY
            S->>S: remain RECORDING; no suspension episode
        else recovery expires or cannot resume
            D->>S: DISCONNECTED
            S->>S: deviceReady = false → WAITING<br/>recording intent kept → recording suspended
        end
    else idle loss, command interruption, or unsupported recovery
        D->>S: DISCONNECTED
        S->>S: deviceReady = false → WAITING<br/>recording intent kept → recording suspended
    end
    opt source has reported DISCONNECTED
        S->>U: suspended dialog "Wait for connection" / "Stop and work offline"
        opt user chooses "Wait for connection"
            U->>S: acknowledge current suspension episode
            U->>U: dismiss dialog; indicator and notification remain suspended
        end
        opt user selects same device in picker
            U->>S: selectDevice(same type and identity)
            S->>D: requestConnect if not connected
            S->>S: keep source, spectrum ownership and recording intent
            S->>U: ACTION_DEVICE_SELECTED (picker may close while waiting)
        end
        alt device returns after a reported disconnect, with or without user action
            D->>S: READY
            opt device is not already collecting
                S->>D: push screen spectrum, requestStart
            end
            S->>U: dialog dismissed, RECORDING again
        else user chooses "Stop and work offline"
            U->>S: stopAndGoOffline()
            S->>S: recording stopped, OFFLINE<br/>remembered device unchanged
        end
    end
```

While suspended there is no way to load a file (loading is blocked while the recording intent is set), so a resume always lands on the spectrum that was being recorded.

**"Wait for connection"** is the user's explicit consent to resume: once the device is back, recording continues until the user stops it. A device that owns the spectrum overwrites whatever is on the screen with its own spectrum and calibration, with no question; the suspended dialog message says so, and for an append-only device it says the recording continues the screen spectrum. An append-only device continues the screen spectrum instead, and a screen cleared while the device was away starts fresh with the device calibration.

Acknowledgement is held by the service for one suspension episode and survives
activity recreation. It does not stop recording, release the device or request a
connection. A later loss creates a new episode and warns again. An acknowledgement
from an old dialog cannot suppress a newer episode.

Same-device selection is determined on the input thread using source type and
stable identity, including if the device returned while the picker was open. It
does not create a new source, reset the spectrum, or enter first-connect adoption.
Return follows `onDeviceReturned`; hardware-owned spectra continue updating from
the device. Selecting a different device or working offline keeps the existing
switching and spectrum-protection rules.

`requestConnect()` ensures connection or source-owned waiting, retries a failed
connect, and leaves an existing connection attempt alone. Repeated requests do not
clear acquisition data. This is not a forced transport restart; UI and service do
not implement transport retries. During `RECOVERING`, the service keeps the
recording intent but blocks start/stop actions until recovery succeeds or the
source reports a disconnect.

## 7. Errors

| Kind | Origin | State | Recovery |
|---|---|---|---|
| Permission missing or denied at connect (`REASON_PERMISSION`) | microphone permission, USB permission | session falls back to `UNSELECTED`, toast, selection screen opens | user picks a device; remembered choice untouched |
| Unsupported device protocol (`REASON_UNSUPPORTED`) | BluZ frame with a protocol version newer than the app knows | session falls back to `UNSELECTED`, toast asks to update the app, selection screen opens | update the app; no retry, remembered choice untouched |
| Failed connect (`OP_CONNECT`), not permission | handshake error, port open failure | session stays `LOCKED`, device state `ERROR`, the source stops trying | status dialog: **Retry** (`retryConnect`) or reselect the same device. No automatic retry |
| Failed command (`OP_START`, `OP_STOP`, `OP_RESET`, `OP_CALIBRATION_SAVE`, …) | timeout, device error | device state `ERROR` while status is `COMMAND_FAILED`; a start/stop failure reverts the recording intent; toast | clears by itself when the source next reaches idle or collecting |
| Pick failed during selection | any of the above while the user is choosing | session `UNSELECTED`, `ACTION_DEVICE_SELECTION_REQUIRED` carries the text, the selection screen shows it | user picks again |

The error itself lives on the source (`SpectrumSource.lastError()`), is cleared by the source when it recovers, and is mirrored by the service after each reply.

## 8. Selection screen

The following flow applies to a different device. Reselecting the locked device
keeps the session, requests connection if needed, and does not gate leaving the
picker during recovery. The picker displays waiting, connecting, recovering or error status
for suspended recording and refreshes on `ACTION_DEVICE_STATE_CHANGED`, emitted
for source lifecycle, selection, recovery and recording-state updates, not menu
refreshes. An already-recording
session never receives another start command from the picker. An initial pending
selection still uses the first-connect result flow.

```mermaid
sequenceDiagram
    participant U as Selection screen
    participant S as Service
    participant D as New source

    U->>S: selectDevice(descriptor)
    S->>S: stop recording, close old source, LOCKED,<br/>selectionPending = true
    S->>D: requestConnect()
    alt connects
        D->>S: READY
        S->>S: remember device, reconcile screen (section 5)
        S->>U: ACTION_DEVICE_SELECTED
        U->>U: finish; start recording if requested<br/>and nothing has to be decided first
    else fails / vanishes / permission
        D->>S: ERROR or DISCONNECTED
        S->>S: UNSELECTED
        S->>U: ACTION_DEVICE_SELECTION_REQUIRED (+ text)
        U->>U: toast, list stays
    end
```

The screen cannot be left (Cancel hidden, back disabled) while the session is `UNSELECTED` or a pick is pending. It can be left freely once a device is locked or offline.

## 9. Requirements map

| # | Requirement | Where it is met |
|---|---|---|
| 1 | Pick a device at startup | `UNSELECTED` opens the selection screen |
| 2 | Remember the choice, auto-connect, wait if absent | `DeviceChoice`, `restoreDeviceChoice`, source-owned waiting |
| 3 | Switch devices while running | `selectDevice`: old source closed, recording stopped |
| 4 | Warn before unsaved data is replaced or lost | connect decision, start decision, load confirm, exit confirm when `isChanged()` |
| 5 | Device lost while recording: warn, wait or stop and go offline, preference unchanged | suspension episode acknowledgement or `stopAndGoOffline()` |
| 6 | Device back, no action: recording resumes | `onDeviceReturned` |
| 7 | UI always shows the pair, states A–E | `deviceState()` + badges, section 4 |
| 8 | A connected device is always shown on screen (spectrum + calibration), apart from the listed exceptions | the invariant, section 1; section 5 |

## 10. Known limits

- The notification's **Exit** action goes straight to `ACTION_STOP_FOREGROUND`; only the menu's Exit asks about unsaved data.
- "Save…" starts the regular save flow, which can be cancelled. The decision then stays pending; a tap on the status icon reopens the dialog.
- Only the native spectrum save marks the screen as saved. The export formats (SPE, N42, …) do not.
- A spectrum can be continued on the microphone whenever the channel counts match, including one recorded by another kind of device; calibration and instrument differences are the user's call.
- A remembered Pro without USB permission makes the system permission dialog appear from the background wait; if the user refuses, the session falls back to `UNSELECTED`.
- A `COMMAND_FAILED` source relies on the source to recover; the service does not poll it.
- Audio devices that re-enumerate with a different product name are a different identity and are not recognised as "the same device returning".
- The source recovery state and UI have only been compile-checked; their timing
    and indicator behaviour have not been verified on a physical device.

## Spectrogram recording and recovery

USB VID/PID identifies a driver, so Spectra Pro also compares the serial
from the calibration response with the serial captured at detach. A different
or missing serial takes the disconnect and fresh READY path. The service
ends the prior recording intent and applies the usual unsaved-data decision
before adopting the returned instrument and its calibration. Silent recovery
of the same instrument keeps the existing screen and emits no READY.

The service keeps the device choice and source instance checks on
`AtomSpectraInput`. File writes and recovery boundaries are serialized on the
spectrogram worker. A silent transport return retains the screen and does not
emit READY. A return to idle follows DISCONNECTED then READY. Neither event
alone proves counter continuity.

During silent recovery the recorder retains its last accepted snapshot and
continues the same ASWF when the returned device, calibration, counters and
acquisition time remain continuous. Monotonic growth is included in the next
delta. An identical snapshot adds no counts. A reset or device change closes
the old part before a new baseline is established.

A real recording suspension closes the old part and preserves its last
accepted tail. The next snapshot starts a linked part with a new baseline and
an explicit gap, even if its counters and time are identical to the last
snapshot. A failed local write stops the file recorder independently of device
acquisition.

The recorder snapshots the working directory for each new part. A writable
local path, local file URI or the primary volume of the system external
storage provider can hold the only ASWF. The recorder requires a new empty,
seekable, lockable regular file. It stores the document URI, recording ID
and interrupted-write marker in private preferences. Readers of an active
document use positional reads on the existing descriptor. Opening and
closing an independent descriptor could release the process's POSIX lock.
The length and file identity are checked before appending and finalizing.
An uncertain write stops the file recorder and leaves the marker for recovery.
On a verified continuous return, the recorder checks identity and cumulative
state again under lock and resumes the same file. Explicit recovery of a
damaged or interrupted original still uses a separate copy.

Other providers and unavailable direct destinations use the private ASWF
as the recovery source. In this mode starting or resuming a part also
starts a background copy to a new document in the selected working folder.
The recorder provides the immutable prefix length and both checkpoint slots
after the baseline, each row and completion. The copy worker keeps the latest
pending snapshot and writes only the missing suffix and changed slots through
one seekable, locked descriptor. A slow provider can lag behind acquisition.
If live access fails, recording continues locally with a warning.

On stop, verification waits for the copy worker to close the descriptor.
The app validates the private recording and checks the external SHA-256.
If no live document was bound, it tries a whole-file copy. A failed check
leaves the local file pending. An explicit retry rechecks the bound URI and
creates a separate copy if the contents cannot be confirmed. It never
reopens the bound URI for writing after a restart.

On startup, interrupted local files can be viewed or explicitly recovered
to a new file. Recovery takes the SDK's exclusive lock range, copies the
source, validates the visible prefix and uses the SDK recovery operation on
the copy. It compares the final row identity before completing the copy.
Ambiguous tails or invalid rows prevent automatic repair. The original is
preserved. A closed private part can be resumed on a copy after the device,
calibration, cumulative counters and acquisition time match. A mismatch starts
a linked part. The series index keeps the part order and each verified
document URI, size, SHA-256 and device identity. Once no reader or writer
uses the local file, the app verifies both copies again before dropping
the private copy. Missing or changed documents leave the local recording
available for retry. Legacy publication flags alone never authorize deletion.

The resume menu lists compatible series for an idle source. Before dispatching
Start, a worker restores any missing parts from verified documents, checks
their digests, device identities and row sequences, then the input handler
rechecks the request, source, screen ownership and series order. Restored
files stay pinned until the recorder handles the first frame or cancels.
The service freezes the idle spectrum before Start and waits for the selected
source to report STATUS_CONNECTED_COLLECTING. Earlier DATA cannot start the
file writer. A failed Start or Stop with no accepted frames preserves the
previous explicit pause. A new Start still creates its own file.

When a deferred USB Stop cannot be matched because a serial is missing,
a collecting READY requires an explicit decision before recording. While
waiting, the service ignores data, Clear and Stop. Disconnect leaves the
instrument alone and acceptance adopts its spectrum.

The live writer publishes its checkpoint every 256 rows and on normal close.
With the optional early sync setting enabled, a new row after five minutes
without a checkpoint triggers another two-slot publication for mask 15.
The notification shows the time of the last confirmed row. Visible rows may
not yet be durable. The recorder reserves space for closing and estimates
write rate from actual file growth. Physical power-loss and battery tests
remain necessary before claiming a five-minute durability target.
