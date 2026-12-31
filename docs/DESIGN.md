# BT Keyboard + Trackpad: design spec, v2.1

Status: **approved by QA on 2026-12-31** (`docs/reviews/DESIGN_v2.1_QA.md`), with its four wording notes applied. Development builds from this and QA tests against it. Section 11 records how each finding was resolved. The game controller mode is in `docs/DESIGN_CONTROLLER.md`; its section 9 changes a few rules here. Earlier versions are in `docs/archive/`. Anything marked **[device]** can only be proven on real hardware.

## 1. Fixed choices

- Two Gradle modules. `:core` is pure Kotlin/JVM (package `com.btkeytrackpad.core`, no `android.*`), so it builds and tests **without the Android SDK**. `:app` is Android (package and applicationId `com.btkeytrackpad`).
- Kotlin, Views, one Activity, `minSdk 28`, `compileSdk 35`, `targetSdk 35`, no runtime dependencies beyond the Kotlin stdlib. Tests use JUnit 4.
- Permissions: `BLUETOOTH` and `BLUETOOTH_ADMIN` with `maxSdkVersion=30`; `BLUETOOTH_CONNECT` and `BLUETOOTH_ADVERTISE`. Nothing else (no INTERNET, location or scan). `uses-feature android.hardware.bluetooth required=true`. `allowBackup=false`.
- Typed text is never logged, saved or shown by the app.
- No foreground service: the app only needs HID while it is on screen.

## 2. HID

### 2.1 Registration
`BluetoothHidDeviceAppSdpSettings("BT Keyboard Trackpad", "Phone keyboard and trackpad", "btkeytrackpad", BluetoothHidDevice.SUBCLASS1_COMBO, HidDescriptor.BYTES)`. `registerApp(sdp, null, null, mainExecutor, callback)`: QoS null (defaults).

### 2.2 Report descriptor (exact bytes)
Report IDs must stay 1 = keyboard and 2 = mouse: Android's stack uses the same IDs for boot mode. X/Y stay 8-bit so the start of report 2 matches the boot mouse format.

```
05 01 09 06 A1 01 85 01            Generic Desktop, Keyboard, Application, Report ID 1
05 07 19 E0 29 E7 15 00 25 01      Key codes, modifiers E0..E7, logical 0..1
75 01 95 08 81 02                  8 x 1 bit, Input (Data,Var,Abs)
75 08 95 01 81 01                  reserved byte, Input (Const)
05 08 19 01 29 05 75 01 95 05 91 02   LEDs 1..5, Output (Data,Var,Abs)
75 03 95 01 91 01                  3 bits padding, Output (Const)
05 07 19 00 29 65 15 00 25 65      Key codes 00..65
75 08 95 06 81 00                  6 x 8 bit, Input (Data,Array)
C0
05 01 09 02 A1 01 85 02 09 01 A1 00   Generic Desktop, Mouse, Application, ID 2, Pointer, Physical
05 09 19 01 29 03 15 00 25 01 75 01 95 03 81 02   buttons 1..3
75 05 95 01 81 01                  5 bits padding
05 01 09 30 09 31 09 38 15 81 25 7F 75 08 95 03 81 06   X, Y, Wheel: -127..127, relative
05 0C 0A 38 02 15 81 25 7F 75 08 95 01 81 06   AC Pan (horizontal wheel), relative
C0 C0
```

### 2.3 Reports (payload passed to `sendReport(device, id, data)`, ID not included)
| ID | Bytes |
|---|---|
| 1 in, 8 bytes | `[modifiers, 0, k1..k6]`. Modifier bits: LCtrl 01, LShift 02, LAlt 04, LWin 08, RCtrl 10, RShift 20, RAlt(AltGr) 40, RWin 80. v1 only uses `k1` |
| 1 out, 1 byte | LEDs: bit0 NumLock, bit1 CapsLock, bit2 ScrollLock |
| 2 in, 5 bytes | `[buttons, dx, dy, wheel, pan]`. Buttons: 1 left, 2 right, 4 middle. dx+ right, dy+ down, wheel+ = scroll up, pan+ = scroll right |

### 2.4 Callbacks
- `onGetReport`: `replyReport` with the last sent input report for ID 1 or 2 (zeros if none), or the LED byte for output ID 1. Unknown ID: `reportError(ERROR_RSP_INVALID_RPT_ID)`. Feature type: `ERROR_RSP_UNSUPPORTED_REQ`.
- `onSetReport` (output, ID 1): parse LEDs, then `reportError(device, ERROR_RSP_SUCCESS)` (this is the handshake). `onInterruptData` ID 1: parse LEDs only.
- LED parsing: 1 byte = value; if 2 or more bytes and the first is `01`, use the second; empty = ignore.
- `onSetProtocol`: store the mode. In boot mode send only the first 3 bytes of report 2. Reset to report mode on disconnect.
- `HostLeds?` is `null` (unknown) from each connection until the first LED report.

### 2.5 Sending
- One `ReportScheduler`, ticked every **8 ms** on a dedicated `HandlerThread` while it has work. A tick sends at most one keyboard and one mouse report. No reports when idle.
- Keyboard: every key is a press frame followed by a release frame; never coalesced (16 ms per simple character).
- Mouse: consecutive moves (and consecutive scrolls) merge while queued. Values above 127 are split over ticks with nothing lost. Button changes are never merged and keep their order relative to moves. A button-up is not sent until at least 24 ms (3 ticks) after its button-down was handed out, measured with `nowMs`, so a pause without ticks counts. If the button-down was retried, count from the last time it was handed out.
- Held modifiers: a change of the held modifiers is **one more entry in the keyboard queue**, in order. It sends one report with the new modifiers and no key. Keys queued before it go out with the old modifiers and keys after it with the new ones. Setting the value already requested adds nothing.
- Ordering fence: a button change waits for keyboard entries (keys and held-modifier changes) queued before it, and those wait for button changes queued before them. So "type, tap, type" and "lock Ctrl, click" arrive in order. The fence is evaluated at the start of the tick, so what was waiting goes out one tick later. Moves and scrolls are not fenced, but stay behind a button change that is waiting ahead of them.
- 32 ms after the keyboard queue drains, or after `releaseAll()`, send the current idle keyboard report (held modifiers, no key) once more. A new key before then restarts the wait. This cures a lost release.
- Send result: after each report from `tick`, `releaseAll` or `releaseMouse` the caller reports the result of `sendReport` with `onSendResult(id, ok)`, before the next tick. If it failed, that same report is handed out again on each of the next 3 ticks, and everything else for that ID (and whatever the fence ties to it) waits. A success resets the count. When the third retry fails too, `onSendResult` returns `GIVE_UP`: the caller runs `InputSession.releaseAll()` (section 5).
- Zero reports: a failed report of `releaseAll`/`releaseMouse` stays **pending** and is handed out on every tick, because otherwise a key could stay pressed on the laptop. While one is pending, `keys`, `setHeldModifiers`, `move`, `scroll` and `button` are dropped, so nothing piles up to land later. It ends in one of three ways:
  - It succeeds: `onSendResult` returns `RECOVERED` (once, when no zero report is pending any more), and the caller runs `InputSession.releaseAll()` on the main thread, so that the phone forgets the input that was dropped.
  - It still fails at a tick 2000 ms or more after the first tick that resent it: `onSendResult` returns `STALLED` (once). The caller calls `clear()` and delivers `ConnEvent.SendStalled`: the link counts as lost (3.4).
  - The link is lost: `clear()`.
  A zero report that succeeds at the first try returns `NONE`, and never returns `GIVE_UP`.
- `releaseAll()`: clear queues, held modifiers and buttons, then send zero reports for both IDs immediately. Called on `onPause`, window focus loss, after a failed send as above, before disconnect and before unregister. Touch cancel does the same for the mouse only. On disconnect, clear without sending.
- Long queues are accepted in v1: pasting 1000 characters takes about 16 s, and a click made meanwhile (and moves after that click) waits for it. Leaving the app drops what is still queued.

## 3. Connection

### 3.1 Lifecycle
- `onStart`: if a laptop is remembered, permission is granted and Bluetooth is on, get the HID proxy and `registerApp`. Without a remembered laptop, show SETUP and register only after a tap. `onStop`: `releaseAll`, `disconnect`, `unregisterApp`, close proxy. Android itself unregisters apps that are not visible.
- System dialogs (permission, discoverable, pairing) only pause the Activity, so registration survives. Do not unregister in `onPause`.
- `registerApp` returns false or no `onAppStatusChanged(registered=true)` within 2 s: retry after 300, 800 and 2000 ms, then BUSY.
- If the proxy does not arrive within 5 s, or `getProfileProxy` returns false while Bluetooth is on: UNSUPPORTED.
- Unexpected `onAppStatusChanged(false)` while started: if pairing or a laptop is wanted, go to STARTING and register again (REGISTER_TIMEOUT). Otherwise only note it.
- `FLAG_KEEP_SCREEN_ON` while `ConnState.keepScreenOn`: WAITING_LAPTOP, CONNECTING, CONNECTED, and STARTING with `pairingWanted`. If the screen slept during pairing, `onStop` would unregister the keyboard and Windows would pair without it. Not in UNREACHABLE, which can last forever.
- Receiver (registered in `onStart`): adapter state and bond state. **Not** scan mode: that broadcast needs `BLUETOOTH_SCAN` since Android 12. The end of visibility is timed by the app (3.2). Use `RECEIVER_EXPORTED` on API 33+ (these are protected system broadcasts sent by the Bluetooth process).

### 3.2 First pairing: one tap in the app
1. The person opens the app and taps **Connect my laptop**.
2. API 31+: one system permission dialog ("Nearby devices" covers both permissions). API 28-30: none.
3. System dialog `ACTION_REQUEST_DISCOVERABLE`, 300 s. It also turns Bluetooth on, so there is no separate enable step. Launch it after registration if Bluetooth is already on; if it is off, launch it at once and register on `STATE_ON`. It is requested once per tap on Connect. Its result gives the seconds of visibility, which start `TimerId.DISCOVERABLE`; the countdown on screen uses the same start time.
4. Only when registered **and** discoverable, show the laptop steps with the phone's real Bluetooth name.
5. The person adds the phone in Windows and accepts the code on both devices.
6. On `BOND_BONDED` while WAITING_LAPTOP, pairing is over: show CONNECTING and wait 3 s for Windows to connect. If it has not, call `connect(device)`. The laptop is remembered only when it reaches CONNECTED. `:app` reports the bond only if the device's major class is COMPUTER, UNCATEGORIZED or unknown, so headphones are never tried. CONNECTED opens the keyboard by itself. Nothing to press.

The laptop learns the keyboard service **when it pairs**. A phone paired before the app was registered must be removed in Windows and paired again. The setup screen says so up front whenever the phone already has a bonded computer.

Cancel, or the end of the 300 s, stops the pairing in the app. Android may keep the phone visible until its own time ends, and the next tap on Connect asks for visibility again.

### 3.3 Choosing the laptop
- An accepted laptop that reaches CONNECTED becomes the remembered one (address + name in `SharedPreferences`), and only then. Next launch connects to it without a tap.
- **Who may connect.** `HostConnected` is accepted only if the app is registered and the host is the remembered one, the current `target`, or `pairingWanted` is true. Any other host gets `Disconnect(host)` and changes nothing; that includes a second host while CONNECTED. The current target reported again while CONNECTED is ignored. So after Change laptop, the old one cannot come back by itself, even after restarting the app. While pairing, any computer is accepted, because the person may reconnect an existing pairing from Windows.
- `bondedComputers` = bonded devices with major class COMPUTER. On SETUP, each is offered as "Try NAME". Never auto-connect to one that was not remembered.
- Menu > **Change laptop** (enabled when there is a remembered laptop or a target, in any phase): disconnect if CONNECTED or CONNECTING, forget the remembered device (the Android bond is kept), go to SETUP.
- `onVirtualCableUnplug`, or `BOND_NONE`, arrive as `Unbonded`. For the remembered device: forget it and go to SETUP with notice S-REMOVED. For a target that was never remembered: SETUP without notice. For any other device: only drop it from `bondedComputers`.

### 3.4 Phases and transitions

Invariant: `pairingWanted` implies no `remembered` and no `target`. `goal` = pairing if `pairingWanted`, else the host `target ?: remembered`, else none.

**`proceed`** is the one rule that picks the phase when the app starts, a tap sets a goal, or a condition is met. The first row that applies wins. `Started` without a Bluetooth adapter goes to UNSUPPORTED instead. Row 5 does not emit a second `Register` while a registration is in progress (STARTING, Bluetooth already on, not registered).

**BUSY and UNSUPPORTED** are left only by: Retry (`registerTries=0`, then `proceed`, counting as a tap), `Started` (`proceed`, so coming back to the app tries again), Bluetooth turned off or on, permission lost, a late `Registered(true)` (`proceed`), and whatever ends the goal (Change laptop, `Unbonded`, a refused dialog, DISCOVERABLE). Any other event only updates the state.

| # | Condition | Phase | Effects |
|---|---|---|---|
| 1 | no goal | SETUP | |
| 2 | no permission | NEED_PERMISSION | `RequestPermission` only if a tap on Connect, Try or Retry caused it and it is not blocked |
| 3 | BT off, pairing | STARTING | `RequestDiscoverable` if `discoverable` is OFF, then REQUESTED |
| 4 | BT off, host | BT_OFF | `RequestEnableBt` only if caused by a tap on Try or Retry |
| 5 | not registered | STARTING | `Register`, PROXY_TIMEOUT |
| 6 | pairing, `discoverable` not ON | STARTING | `RequestDiscoverable` if OFF, then REQUESTED |
| 7 | pairing, ON | WAITING_LAPTOP | |
| 8 | host | CONNECTING, `target` = host, attempt 1 | `Connect`, CONNECT_TIMEOUT |

| Phase | Shown when | Leaves on |
|---|---|---|
| UNSUPPORTED | no adapter / no HID proxy | Retry → `proceed` |
| SETUP | no goal | Connect tap → `pairingWanted`, `proceed`; "Try NAME" → `target`, `proceed` |
| NEED_PERMISSION | row 2 | granted → `proceed`; denied → stays, button asks again; permanently denied → button opens app settings |
| BT_OFF | row 4, or BT turned off with a laptop remembered | STATE_ON → `proceed`. Button: `RequestEnableBt` |
| STARTING | rows 3, 5, 6 | registered or discoverable → `proceed`; registration failed after retries → BUSY; no proxy → UNSUPPORTED |
| BUSY | registration failed after retries | Retry → `proceed` with fresh retries |
| WAITING_LAPTOP | row 7 | bonded → CONNECTING with BOND_GRACE; host connects → CONNECTED; DISCOVERABLE timer or Cancel → SETUP |
| CONNECTING | row 8, or just bonded | connected → CONNECTED; 3 failed attempts → UNREACHABLE |
| UNREACHABLE | attempts used up | host connects → CONNECTED; Try again → CONNECTING, attempt 1; Pair again → SETUP |
| CONNECTED | accepted `HostConnected` | link lost → CONNECTING, attempt 1 |

- **Registration and visibility may finish in either order.** Each one only updates the state and calls `proceed`; WAITING_LAPTOP needs both. `discoverable` is `OFF`, `REQUESTED` (dialog open) or `ON`.
- **`DiscoverableResult`.** Refused: if pairing, `pairingWanted=false`, `discoverable=OFF`, SETUP, from any phase. Granted: `discoverable=ON`, start DISCOVERABLE, `proceed`. On some phones the dialog stops the Activity, and Android delivers the result after `onStart`; so a granted result with no remembered laptop and no target sets `pairingWanted=true` again. With a remembered laptop or a target, any result is ignored.
- **`HostConnected`, accepted**: phase CONNECTED, `target` and `remembered` = host, `pairingWanted=false`, `discoverable=OFF`, `attempt=0`, `retryPending=false`, `notice` and `removeFirstName` cleared, all timers cancelled, `Remember(host)`.
- **Ending the pairing**, for whatever reason (Cancel, refusal, DISCOVERABLE, `Bonded`, connection, Bluetooth off without the dialog open, `Stopped` outside NEED_PERMISSION), always sets `pairingWanted=false` and `discoverable=OFF` and cancels DISCOVERABLE. So the next Connect always asks for visibility.
- **DISCOVERABLE fires**: if `pairingWanted`, end pairing (SETUP) from any phase. `Bonded` and `HostConnected` cancel this timer.
- **`Bonded(host)`** counts only in WAITING_LAPTOP: `target=host`, `pairingWanted=false`, `discoverable=OFF`, phase CONNECTING with `attempt=0`, BOND_GRACE 3 s. When it fires: attempt 1. A `HostDisconnected` in CONNECTING at attempt 0 is ignored.
- **Attempts.** An attempt fails when `connect()` returns false, on `STATE_DISCONNECTED`, or after 8 s. The same failure reported twice counts once (`retryPending`). A late `STATE_DISCONNECTED` from an attempt that timed out may count against the next one; accepted, since it only reaches UNREACHABLE sooner. Wait 1 s, then 3 s, between attempts. In UNREACHABLE, call `Connect` every 10 s while visible, without changing phase and without the 8 s limit.
- **`SendStalled`** (only in CONNECTED, otherwise ignored): `Disconnect(target)`, phase CONNECTING with `attempt=1`, `retryPending=true`, CONNECT_RETRY 1 s, as if attempt 1 had just failed. The `STATE_DISCONNECTED` caused by that `Disconnect` therefore counts for nothing.
- **Leaving (`Stopped`)**: cancel all timers, disconnect if CONNECTED or CONNECTING, unregister, clear `target` and `discoverable`. `pairingWanted` survives only from NEED_PERMISSION, so coming back from app settings with the permission granted continues the pairing. From any other phase the person returns to SETUP and taps Connect again.
- **Bluetooth turned off**: cancel all timers, `registered=false`, `target=null`. Laptop remembered → BT_OFF. Pairing with the dialog open (`REQUESTED`) → phase STARTING, keep waiting for its result. Pairing otherwise → end pairing, SETUP, `discoverable=OFF`. No goal → SETUP. With no permission, stay in NEED_PERMISSION.
- **`Registered(true)`** sets `registered=true`, `registerTries=0`, `retryPending=false` and cancels the registration timers.
- **Unexpected unregister** (`Registered(false)` while registered): `registered=false`, `attempt=0`, `retryPending=false`, connection timers cancelled. With a goal, which is kept (an unremembered `target` too): STARTING, `Register`, REGISTER_TIMEOUT. Without one: the phase does not change. DISCOVERABLE keeps running.
- **Permission lost** (`PermissionResult(false, …)`): cancel all timers, `registered=false`, `target=null`, `discoverable=OFF`, then `proceed`.
- **Pair again**: `Forget`, `remembered` and `target` null, `pairingWanted=false`, `removeFirstName` = that laptop's name, SETUP. Nothing starts until the person taps Connect.
- `HostDisconnected` for an address that is not the target is ignored.
- `notice` and `removeFirstName` are cleared by Connect, Try, Change laptop and CONNECTED.
- `:app` keeps timers in one main-thread `Handler`: `StartTimer` replaces the timer with that ID and `CancelTimer` removes it for certain. The reducer also ignores a timer that does not fit the phase.

### 3.5 On-screen copy
Default resources are English; `values-es` is Spanish. `%1$s` is the laptop's name, except: waiting 3 = the phone's name; waiting foot = the time left as `m:ss`; can't type = the characters.

| Key | English | Spanish |
|---|---|---|
| app name (launcher) | BT Keyboard + Trackpad | Teclado y trackpad BT |
| setup title | Use this phone as your laptop's keyboard and trackpad | Usa este teléfono como teclado y trackpad de tu laptop |
| setup body | Nothing to install on the laptop. | No hay que instalar nada en la laptop. |
| setup button | Connect my laptop | Conectar mi laptop |
| already paired (names joined with ", "; shown when `removeFirstName` is set or `bondedComputers` is not empty) | This phone is already paired with %1$s. To pair that laptop again, first open Bluetooth settings in Windows and remove this phone. Then tap Connect my laptop. | Este teléfono ya está vinculado con %1$s. Para volver a vincular esa laptop, primero abre la configuración de Bluetooth en Windows y quita este teléfono. Luego toca Conectar mi laptop. |
| try button | Try %1$s | Probar con %1$s |
| permission | Allow Nearby devices so the app can use Bluetooth. / Allow / Open settings | Permite Dispositivos cercanos para que la app use Bluetooth. / Permitir / Abrir ajustes |
| bt off | Bluetooth is off. / Turn on | El Bluetooth está apagado. / Activar |
| starting | Getting ready… | Preparando… |
| waiting title | Now, on the laptop | Ahora, en la laptop |
| waiting 1 | Press Windows + R, type **ms-settings:bluetooth** and press Enter. | Presiona Windows + R, escribe **ms-settings:bluetooth** y presiona Enter. |
| waiting 2 | Choose Add device (Windows 10: Add Bluetooth or other device), then Bluetooth. | Elige Agregar dispositivo (Windows 10: Agregar Bluetooth u otro dispositivo) y luego Bluetooth. |
| waiting 3 | Pick **%1$s** and accept the code on both screens. | Elige **%1$s** y acepta el código en ambas pantallas. |
| waiting help | Phone not listed? In Windows 11, set Bluetooth devices discovery to Advanced. | ¿No aparece el teléfono? En Windows 11, cambia Detección de dispositivos Bluetooth a Avanzado. |
| waiting foot | Visible for %1$s / Cancel | Visible por %1$s / Cancelar |
| connecting | Connecting to %1$s… | Conectando con %1$s… |
| unreachable | Can't reach %1$s. Check that it's on and its Bluetooth is on. Still trying. | No se encuentra %1$s. Revisa que esté encendida y con Bluetooth activado. Seguimos intentando. |
| unreachable 2 | If this keeps happening, remove this phone in Windows, forget the laptop in the phone's Bluetooth settings, and pair again. | Si sigue pasando, quita este teléfono en Windows, olvida la laptop en los ajustes de Bluetooth del teléfono y vuelve a vincular. |
| buttons | Try again / Pair again / Retry | Intentar de nuevo / Volver a vincular / Reintentar |
| busy | Another app is using the phone as a Bluetooth keyboard. Close it and retry. | Otra app está usando el teléfono como teclado Bluetooth. Ciérrala y reintenta. |
| unsupported | This phone doesn't allow apps to act as a Bluetooth keyboard. | Este teléfono no permite que las apps funcionen como teclado Bluetooth. |
| S-REMOVED | %1$s removed this phone. Pair again to continue. | %1$s quitó este teléfono. Vuelve a vincularlo para continuar. |
| connected | %1$s | %1$s |
| trackpad hint | Tap to click · two fingers to scroll or right-click | Toca para hacer clic · dos dedos para desplazar o clic derecho |
| can't type | Can't type %1$s on the laptop | No se puede escribir %1$s en la laptop |
| exit | Go back again to close | Vuelve atrás otra vez para cerrar |
| menu | Pointer speed / Natural scroll / Exact typing / Change laptop | Velocidad del puntero / Desplazamiento natural / Escritura exacta / Cambiar laptop |
| exact typing help | No suggestions or autocorrect. For passwords and commands. | Sin sugerencias ni autocorrección. Para contraseñas y comandos. |
| speeds (0.5 to 2.0) | Very slow / Slow / Normal / Fast / Very fast | Muy lenta / Lenta / Normal / Rápida / Muy rápida |
| layout title | Keyboard layout selected in Windows | Distribución de teclado elegida en Windows |
| layout choices | US English / Spanish (Latin America) / Spanish (Spain) | Inglés (EE. UU.) / Español (Latinoamérica) / Español (España) |
| layout chip | US / LATAM / ES | US / LATAM / ES |
| test line | Type a test line | Escribir una línea de prueba |
| test line help | If it doesn't look like this on the laptop, choose another layout: %1$s | Si en la laptop no se ve así, elige otra distribución: %1$s |
| key row | Ctrl, Alt, Win, Esc, Tab, Shift, Del | Ctrl, Alt, Win, Esc, Tab, Shift, Supr |
| a11y arrows | Left / Down / Up / Right | Izquierda / Abajo / Arriba / Derecha |
| a11y Del | Forward delete | Suprimir |
| a11y modifier state | Off / Next key / Locked | Desactivado / Próxima tecla / Fijado |
| a11y keyboard button | Show keyboard / Hide keyboard | Mostrar teclado / Ocultar teclado |
| a11y layout chip | Keyboard layout: %1$s | Distribución de teclado: %1$s |
| a11y menu | More options | Más opciones |
| a11y trackpad | Trackpad | Trackpad |
| a11y trackpad actions | Left click / Right click | Clic izquierdo / Clic derecho |
| a11y state dot | Connected / Not connected | Conectado / Sin conexión |

In `test line help`, `%1$s` is the test line; in `a11y layout chip`, the layout choice. No other text may appear on screen or in a label.

Full Windows paths, for help text and QA. Add: Win 11 Settings > Bluetooth & devices > Add device > Bluetooth; Win 10 Settings > Devices > Bluetooth & other devices > Add Bluetooth or other device > Bluetooth. Remove: Win 11 Bluetooth & devices > View more devices > ⋮ next to the phone > Remove device; Win 10 select the phone > Remove device.

## 4. Characters to keys

### 4.1 Rules
1. The app layout must equal the layout selected **in Windows** (not what is printed on the keys). Default from the phone locale: `es-ES` → ES_ES; any other `es` → ES_LATAM; everything else → US. The status bar shows it as a chip (`US`, `LATAM`, `ES`). One tap opens the three choices plus **Type a test line**, which sends `ñ Ñ á ü ¿? ¡! @ # / ( ) [ ] { }` so a mismatch is visible at once.
2. `\n` → Enter 28, `\t` → Tab 2B, space and U+00A0 → 2C. `\r` is ignored: not sent, not reported as skipped, and counted as 0 by the text mirror. U+00A0 therefore arrives as a normal space, and comparisons must allow for it. Accents sent as separate combining characters (`a` + U+0301) are not joined in v1: the letter is typed and the accent is reported as skipped.
3. Letters a-z → 04..1D in all three layouts, Shift for capitals.
4. Characters in the table → one stroke. Base = no modifier, Shift = 02, AltGr = 40.
5. Dead keys (marked `†`): accented vowel = dead stroke, then the vowel stroke. The accent by itself = dead stroke, then Space.
6. Otherwise, if the character is in CP1252 → Alt code (4.4). Otherwise skip it and show "can't type" for 2 s (merge repeats).
7. Caps Lock: when `HostLeds.caps` is true, flip Shift for strokes flagged `letter` (a-z, ñ and ç, and the vowel after a dead key). Never flip digits, symbols, dead strokes or AltGr strokes. Unknown = off.

### 4.2 Tables (HID usage in hex; `–` = nothing typed by this app)

**US**
| Usage | Base | Shift | AltGr |
|---|---|---|---|
| 1E | `1` | `!` | – |
| 1F | `2` | `@` | – |
| 20 | `3` | `#` | – |
| 21 | `4` | `$` | – |
| 22 | `5` | `%` | – |
| 23 | `6` | `^` | – |
| 24 | `7` | `&` | – |
| 25 | `8` | `*` | – |
| 26 | `9` | `(` | – |
| 27 | `0` | `)` | – |
| 2D | `-` | `_` | – |
| 2E | `=` | `+` | – |
| 2F | `[` | `{` | – |
| 30 | `]` | `}` | – |
| 31 | `\` | `\|` | – |
| 33 | `;` | `:` | – |
| 34 | `'` | `"` | – |
| 35 | `` ` `` | `~` | – |
| 36 | `,` | `<` | – |
| 37 | `.` | `>` | – |
| 38 | `/` | `?` | – |

US has no dead keys. ñ, á, ¿, ¡ and the rest use Alt codes.

**ES_LATAM** (Windows "Latin American", 0000080A)
| Usage | Base | Shift | AltGr |
|---|---|---|---|
| 35 | `\|` | `°` | `¬` |
| 1E | `1` | `!` | – |
| 1F | `2` | `"` | – |
| 20 | `3` | `#` | – |
| 21 | `4` | `$` | – |
| 22 | `5` | `%` | – |
| 23 | `6` | `&` | – |
| 24 | `7` | `/` | – |
| 25 | `8` | `(` | – |
| 26 | `9` | `)` | – |
| 27 | `0` | `=` | – |
| 2D | `'` | `?` | `\` |
| 2E | `¿` | `¡` | – |
| 14 (Q) | `q` | `Q` | `@` |
| 2F | `´`† | `¨`† | – |
| 30 | `+` | `*` | `~` |
| 33 | `ñ` | `Ñ` | – |
| 34 | `{` | `[` | `^`† |
| 31 | `}` | `]` | `` ` ``† |
| 64 | `<` | `>` | – |
| 36 | `,` | `;` | – |
| 37 | `.` | `:` | – |
| 38 | `-` | `_` | – |

`€`, `ç`, `º`, `ª` and `·` use Alt codes here.

**ES_ES** (Windows "Spanish", 0000040A)
| Usage | Base | Shift | AltGr |
|---|---|---|---|
| 35 | `º` | `ª` | `\` |
| 1E | `1` | `!` | `\|` |
| 1F | `2` | `"` | `@` |
| 20 | `3` | `·` | `#` |
| 21 | `4` | `$` | – |
| 22 | `5` | `%` | – |
| 23 | `6` | `&` | `¬` |
| 24 | `7` | `/` | – |
| 25 | `8` | `(` | – |
| 26 | `9` | `)` | – |
| 27 | `0` | `=` | – |
| 2D | `'` | `?` | – |
| 2E | `¡` | `¿` | – |
| 08 (E) | `e` | `E` | `€` |
| 2F | `` ` ``† | `^`† | `[` |
| 30 | `+` | `*` | `]` |
| 33 | `ñ` | `Ñ` | – |
| 34 | `´`† | `¨`† | `{` |
| 31 | `ç` | `Ç` | `}` |
| 64 | `<` | `>` | – |
| 36 | `,` | `;` | – |
| 37 | `.` | `:` | – |
| 38 | `-` | `_` | – |

`~` in ES_ES uses Alt+0126 on purpose: AltGr+4 may or may not be a dead key, and the Alt code is right either way.

### 4.3 Dead-key results (both Spanish layouts)
Vowels only, both cases: `´` áéíóú, `` ` `` àèìòù, `^` âêîôû, `¨` äëïöü. Examples in ES_LATAM: á = `2F`, `04`; Á = `2F`, `Shift+04`; ü = `Shift+2F`, `18`; `^` = `AltGr+34`, `2C`. ý, ÿ, ã and õ use Alt codes.

### 4.4 Alt codes
- Hold LAlt (04), tap keypad `0` then the three decimal digits of the CP1252 byte, release LAlt. Keypad 1..9 = 59..61, 0 = 62. LAlt stays set in every frame between digits. The frames are exactly `(04,0)`, then `(04,digit) (04,0)` for each of the four digits, then `(0,0)`: 10 frames. Example ñ = Alt 0 2 4 1: `(04,0) (04,62)(04,0) (04,5A)(04,0) (04,5C)(04,0) (04,59)(04,0) (0,0)`.
- CP1252 bytes A0-FF equal U+00A0-00FF. Bytes 80-9F: 80 €, 82 ‚, 83 ƒ, 84 „, 85 …, 86 †, 87 ‡, 88 ˆ, 89 ‰, 8A Š, 8B ‹, 8C Œ, 8E Ž, 91 ‘, 92 ’, 93 “, 94 ”, 95 •, 96 –, 97 —, 98 ˜, 99 ™, 9A š, 9B ›, 9C œ, 9E ž, 9F Ÿ. ASCII uses its own code.
- NumLock: if the LED state is known and off, tap NumLock (53) first, `(0,53) (0,0)`, and **leave it on**; treat it as on until the next LED report or `releaseAll` (which may have dropped that tap). If it is unknown, send the digits without toggling. **[device]**

## 5. Capturing the phone's keyboard

- `KeyCaptureView` is an invisible, focusable custom `View` (1 dp, not GONE) with `onCheckIsTextEditor() = true`. Its `CaptureInputConnection` extends `BaseInputConnection(view, true)` over one `Editable` **owned by the view**, so calls on an old connection still reach the same buffer.
- Suggestions on (default): `TYPE_CLASS_TEXT | TYPE_TEXT_FLAG_MULTI_LINE`. No capitalisation flags. Menu switch **Exact typing** (for passwords and commands): `TYPE_CLASS_TEXT | TYPE_TEXT_VARIATION_VISIBLE_PASSWORD | TYPE_TEXT_FLAG_NO_SUGGESTIONS`.
- `imeOptions`: `IME_ACTION_NONE | IME_FLAG_NO_ENTER_ACTION | IME_FLAG_NO_EXTRACT_UI | IME_FLAG_NO_FULLSCREEN | IME_FLAG_NO_PERSONALIZED_LEARNING`. The learning flag is a request; the keyboard app decides.
- Latency: composing text is sent **as it changes**, not when committed. Autocorrect and suggestions then fix the laptop's text with backspaces.
- After each call outside a batch (count `beginBatchEdit`/`endBatchEdit` depth), call `InputSession.onBuffer(text, caret, composing)`, which runs `TextMirror.update` and sends the ops, then call `imm.updateSelection` with selection and composing region. A change of selection only that leaves it non-collapsed does not call `onBuffer`, and so does not move the laptop's caret. If the text changed and the selection is not collapsed, `caret` is the selection's end.

`TextMirror.update(newText, newCaret)`:
1. Same text: `Left`/`Right` by the caret difference (gives Gboard's space-bar cursor slide).
2. Mirror caret at the old end and new caret at the new end: `p` = common prefix; `Backspace(old after p)`, `Insert(new after p)`.
3. Otherwise: `p` = common prefix, `s` = common suffix of what is left. Move to `old.length - s`, `Backspace` the old middle, `Insert` the new middle, move to `newCaret`.
4. Never split a surrogate pair. Counts are in code points the laptop actually received: skipped characters (emoji) count 0, checked with `Typable.isTypable`. Omit zero-count ops.

**`InputSession`** (`:core`) holds every rule below, so all of it is tested on the JVM. `:app` only owns the `Editable`, forwards calls and carries out `InputUi`.

Special cases:
- `deleteSurroundingText(b, a)` asking for more than the buffer holds before the caret: delete what is there, call `onBuffer`, then `backspace(missing)` (max 32). Anything missing after the caret is ignored. The same applies to the CodePoints variant.
- **DEL** (from the IME or a hardware keyboard): call `backspaceKey(mods, selection)`, where `selection` says whether the buffer's selection is not collapsed. If it returns `true`, `:app` deletes the selection, or the code point before the caret, from the buffer and calls `onBuffer`. If `false`, it is already handled. It returns `true` only when connected, no modifier is active or passed, and there is a selection or text **before the caret**. With no selection and nothing before the caret (buffer empty, or caret at its start) it sends Backspace. With a modifier it sends the chord, such as Ctrl+Backspace, then Reset.
- Other key events, on `ACTION_DOWN` including repeats: ENTER, Tab, Esc, arrows, Home, End, PgUp/PgDn, Forward Del and F1-F12 → `specialKey`. Other keys with `unicodeChar != 0` insert that character in the buffer. Ctrl, Meta or left Alt held → `chord`; right Alt (AltGr) that yields a character is text, not a chord. Volume, Back and Power are left to Android. A key event that arrives inside a batch edit is handled after `onBuffer` has been called with the buffer as it is.
- `performEditorAction` → `specialKey(ENTER)`.
- **Reset** (clear buffer and mirror, post `imm.restartInput`) after: Enter, Tab or any special key; an inserted text containing `\n` or `\t` (after sending all of it); a chord or any input that used a modifier; tapping or locking a modifier key; any button press on the trackpad; the test line; a layout or typing-mode change; every `releaseAll`; connect and disconnect; and when the buffer passes 1000 characters with no composing region. Reset sends nothing, and does nothing if the phone's buffer is already empty, judged by the last text passed to `onBuffer` (a held arrow must not restart the keyboard 20 times a second), except on a typing-mode change, where `:app` always calls `restartInput`.
- **`InputSession.releaseAll()`** = `sink.releaseAll()` + modifiers off (also on screen) + gesture in progress forgotten + pointer remainder cleared + NumLock assumption dropped + Reset. The phone never believes in text, a button or a locked modifier that the laptop does not have. After losing focus, including opening a menu, locked modifiers are therefore off.
- Before any key is sent, `endTapWindow()` releases a button that was only waiting for the drag window (section 6), so typing right after a tap is never a drag. `tapModifier` and `lockModifier` call it too, before anything else, so the release never arrives with the new modifier held. A drag with the finger still down is not interrupted.
- While not CONNECTED, input is dropped, never queued for later: `onBuffer` leaves the mirror alone and asks for `resetBuffer` if the text is not empty.

**With a modifier active** (`latch.active()`, one-shot or locked). Tapping the modifier emptied the buffer, so the next change is only an insertion or a deletion:
- Ctrl, Alt or Win active (with or without Shift), one code point inserted: chord. Letters, capital or not, send the plain letter key plus the modifiers; other characters add their own Shift/AltGr; `\n`, `\t` and space send their key. No single stroke → skipped with the notice; the one-shot is used up all the same.
- The same with **more than one code point** (swipe typing, a suggestion, a paste): send nothing, keep the modifiers, Reset. A whole word must not become a shortcut plus loose text.
- **Only Shift** active: this is text. Letters are typed as their capital (`á` → `Á`, also when it takes two strokes or an Alt code), if that capital is one typable code point, otherwise unchanged. A character whose single stroke has no modifier gets Shift (`1` → `!`, Enter → Shift+Enter). Anything else is typed as it is. One-shot: only the first code point; locked: all. While locked, send `heldModifiers(0)` before the text and restore it after, because a held Shift would spoil dead keys, Alt codes and Caps Lock handling.
- Special keys, Backspace included, always take the active modifiers and use up the one-shot ones. A held key that repeats keeps the modifiers of its first press.

## 6. Trackpad gestures

Coordinates in dp, time in ms. Constants live in `GestureConfig`.

**Exact values.** A time `≤` its limit and a distance `≤` its slop are still a tap; only more than that is not. The deadline is due when `now >= deadline`, so a touch exactly DRAG_WINDOW after a tap is a new gesture. A scroll step is emitted on reaching the notch exactly. The late slop applies when more than TAP_MAX has passed since the finger went down. All slops are measured from where the finger went down.
**Crossing.** The event that crosses a slop, for moving, dragging or scrolling, sets a new baseline at its own position and emits nothing. Nothing of the slop is made up later.

| Constant | Value | Use |
|---|---|---|
| TAP_MAX | 200 ms | one-finger tap duration |
| TAP_SLOP | 6 dp | movement allowed in a tap |
| LATE_SLOP | 1.5 dp | slop once TAP_MAX has passed, for precise small moves |
| DRAG_WINDOW | 180 ms | time after a tap to touch again |
| TWO_TAP_MAX | 300 ms | first finger down to last finger up |
| TWO_SLOP | 8 dp | per finger for a tap; centroid movement to start a scroll |
| V_NOTCH / H_NOTCH | 20 / 30 dp | finger travel per wheel step |

- **Move**: starts when the finger is past the slop.
- **Click**: finger up within TAP_MAX and never past TAP_SLOP. Send left **down** immediately and left **up** after DRAG_WINDOW.
- **Double-click**: touching again inside the window and lifting as a tap sends up, down, then up after a new window.
- **Drag (in v1)**: touching again inside the window keeps the button down; moving drags; lifting sends up. The slops are the same as for Move. If that second touch lasts longer than TAP_MAX without moving, the button is held until it lifts.
- **Right click**: two fingers, both within TWO_SLOP, all up within TWO_TAP_MAX, and the first finger had not begun moving. Send right down and up. No click on the left button.
- **Scroll**: two fingers, centroid past TWO_SLOP. Lock the axis at that moment: horizontal if `|dx| > 1.5·|dy|`, else vertical. Fractions of a step carry over. No momentum.
- Natural scroll (default): `wheel = +dy/20`, `pan = -dx/30`; content follows the fingers. Off: both signs flip.
- **2 → 1 fingers**: the remaining finger does nothing until all are up. If a second finger returns, scrolling resumes at once from a new baseline, on the same axis and with the pending fraction. If the axis was not locked yet, TWO_SLOP applies again. It can no longer be a right click.
- **3 or more fingers**: ignored until all are up. A second finger during a drag releases the button, then counts as two fingers without a tap.
- **Second finger during the drag window**: send left up first, then handle as two fingers. It can still be a right click if the first finger is within its slop and has been down for no more than TAP_MAX.
- **Cancel**: release any button and go idle.

Acceleration: `v` = distance/dt in dp/ms, smoothed `v = 0.5·v + 0.5·new` (the first sample sets it; `dt` is clamped to 1..50 ms). `gain = 1.2` for `v ≤ 0.05`, `3.2` for `v ≥ 1.0`, linear between. Output `delta · gain · sensitivity`, truncated toward zero, remainder carried per axis. Remainder and speed are cleared when all fingers are up, on cancel and on `releaseAll`. Sensitivity: 0.5, 0.75, **1.0**, 1.5, 2.0.

## 7. Screen

Top to bottom inside the insets (dark theme only: background `#101418`, trackpad `#1B2127`, text `#E6EAEE`, accent `#7CC4FF`):
1. **Status bar, 48 dp**: state dot + laptop name; layout chip; menu ⋮ (Pointer speed, Natural scroll, Exact typing, Change laptop).
2. **Trackpad**: all remaining height. Hint text until the first successful gesture ever.
3. **Key row, 48 dp**: a pinned keyboard button at the left (shows or hides the phone keyboard), then a horizontally scrolling strip of keys at least 48 dp wide: Ctrl, Alt, Win, Esc, Tab, Shift, ←, ↓, ↑, →, Del. Del is forward delete (`Key.DELETE`, 4C), labelled Supr in Spanish.
4. The phone's keyboard.

- Modifier keys: tap = apply to the next key only (highlighted); tap again = off. Tapping Win again sends Win alone (Start menu). Long press (400 ms) = locked, really held on the laptop, underlined; tap unlocks. Clicks do not use up a one-shot modifier. Locked modifiers do apply to clicks.
- What a modifier does to typed characters and to the phone's own Backspace and Enter is in section 5. Arrows and Del repeat when held: 400 ms, then every 50 ms (`specialKey(…, repeat = true)`).
- Other phases use the same screen with a centred panel (title, text, one primary button) in place of 2-4, and the keyboard hidden.
- Entering CONNECTED focuses `KeyCaptureView` and shows the keyboard. Trackpad touches never hide it.
- Insets: API 30+ `setDecorFitsSystemWindows(false)` and pad the root by `systemBars | displayCutout | ime`. API 28-29: default fitting with `adjustResize`. Take keyboard visibility from insets (API 30+) or from a root height change above 150 dp.
- Landscape works. The Activity handles orientation, size, keyboard and uiMode in `configChanges` (no recreation). If the trackpad would be under 96 dp high, hide the status bar first, then the key strip, but keep the keyboard button reachable.
- `systemGestureExclusionRects` on the trackpad's side edges (API 29+; Android honours 200 dp per edge). With the keyboard hidden, Back needs a second press within 2 s.
- Accessibility: labels on all controls; modifier state announced (texts in 3.5); the trackpad exposes the custom actions Left click and Right click, because TalkBack takes over touch gestures.

## 8. Modules and boundaries

### 8.1 `:core` (`core/src/main/kotlin/com/btkeytrackpad/core/`, tests in `core/src/test/kotlin/…`)
```kotlin
// HidDescriptor.kt
object HidDescriptor { const val ID_KEYBOARD = 1; const val ID_MOUSE = 2; val BYTES: ByteArray }
// Hid.kt
object Mod { const val CTRL = 0x01; const val SHIFT = 0x02; const val ALT = 0x04; const val WIN = 0x08; const val ALTGR = 0x40 }
object Key { const val ENTER = 0x28; const val ESC = 0x29; const val BACKSPACE = 0x2A; const val TAB = 0x2B; const val SPACE = 0x2C
  const val F1 = 0x3A; const val HOME = 0x4A; const val PAGE_UP = 0x4B; const val DELETE = 0x4C; const val END = 0x4D
  const val PAGE_DOWN = 0x4E; const val RIGHT = 0x4F; const val LEFT = 0x50; const val DOWN = 0x51; const val UP = 0x52
  const val NUM_LOCK = 0x53; const val KP_1 = 0x59; const val KP_0 = 0x62 }   // F2..F12 = F1 + n
data class HostLeds(val num: Boolean, val caps: Boolean, val scroll: Boolean) {
  companion object { fun parse(data: ByteArray): HostLeds? } }
object Reports {
  fun keyboard(mods: Int, key: Int): ByteArray                                   // 8 bytes
  fun mouse(buttons: Int, dx: Int, dy: Int, wheel: Int, pan: Int): ByteArray }   // 5 bytes, clamps to ±127
// Layout.kt
enum class LayoutId { US, ES_LATAM, ES_ES; companion object { fun forLocale(language: String, country: String): LayoutId } }
data class KeyStroke(val mods: Int, val usage: Int, val letter: Boolean = false)
object Layouts { fun strokes(layout: LayoutId, codePoint: Int): List<KeyStroke>? }  // null = needs an Alt code or is untypable
object Cp1252 { fun byteOf(codePoint: Int): Int? }                                  // printable only
object Typable { fun isTypable(codePoint: Int): Boolean }                           // \n, \t or Cp1252; same for every layout
// TextTranslator.kt
data class KeyFrame(val mods: Int, val key: Int)                                    // key 0 = only modifiers held
data class Translation(val frames: List<KeyFrame>, val skipped: List<Int>)
class TextTranslator(var layout: LayoutId) {
  fun onLeds(leds: HostLeds?)                                       // null on disconnect
  fun text(s: String): Translation                                  // each stroke = press frame + KeyFrame(0,0); Alt codes as in 4.4
  fun key(usage: Int, mods: Int = 0, count: Int = 1): List<KeyFrame>
  fun chord(codePoint: Int, mods: Int): List<KeyFrame>?             // null = no single stroke
  fun shifted(codePoint: Int): Translation                          // one character with only Shift active (section 5)
  fun forgetNumLock() }                                             // back to the last LED report
// TextMirror.kt
sealed interface EditOp { data class Backspace(val n: Int) : EditOp; data class Insert(val text: String) : EditOp
  data class Left(val n: Int) : EditOp; data class Right(val n: Int) : EditOp }
class TextMirror(isTypable: (Int) -> Boolean = Typable::isTypable) {
  val text: String; val caret: Int                                  // UTF-16 index
  fun update(newText: String, newCaret: Int): List<EditOp>
  fun reset() }
// ModifierLatch.kt
enum class LatchState { OFF, ONCE, LOCKED }
class ModifierLatch { fun state(mod: Int): LatchState
  fun tap(mod: Int): Boolean                                        // true = caller sends the Win key alone
  fun longPress(mod: Int); fun active(): Int; fun locked(): Int; fun consumeOnce(); fun clear() }
// Gestures.kt
enum class TouchType { DOWN, POINTER_DOWN, MOVE, POINTER_UP, UP, CANCEL }
data class TouchPoint(val id: Int, val x: Float, val y: Float)      // dp
data class TouchEvent(val type: TouchType, val timeMs: Long, val points: List<TouchPoint>, val actionId: Int)
                                                                    // on *_UP, points still contains the lifted finger
sealed interface PointerAction { data class Move(val dx: Float, val dy: Float, val dtMs: Long) : PointerAction   // dp
  data class Scroll(val wheel: Int, val pan: Int) : PointerAction   // steps
  data class ButtonDown(val button: Int) : PointerAction; data class ButtonUp(val button: Int) : PointerAction }
data class GestureConfig(val tapMaxMs: Long = 200, val tapSlop: Float = 6f, val lateSlop: Float = 1.5f, val dragWindowMs: Long = 180,
  val twoTapMaxMs: Long = 300, val twoSlop: Float = 8f, val vNotch: Float = 20f, val hNotch: Float = 30f)
class GestureRecognizer(config: GestureConfig = GestureConfig()) { var naturalScroll: Boolean
  fun onTouch(e: TouchEvent): List<PointerAction>
  fun deadline(): Long?                                             // when to call onTimeout; null = none
  fun onTimeout(nowMs: Long): List<PointerAction>                   // onTouch first applies an overdue deadline
  fun endTapWindow(): List<PointerAction>                           // button up if only waiting for the drag window
  fun reset() }                                                     // forget the gesture; the rest of the touch is ignored
// PointerAccelerator.kt
data class IntDelta(val dx: Int, val dy: Int)
class PointerAccelerator { var sensitivity: Float; fun apply(dx: Float, dy: Float, dtMs: Long): IntDelta; fun reset() }
// ReportScheduler.kt     (not thread-safe: use it from one thread only)
class OutReport(val id: Int, val data: ByteArray)
enum class SendOutcome { NONE, GIVE_UP, RECOVERED, STALLED }
class ReportScheduler {
  fun keys(frames: List<KeyFrame>); fun setHeldModifiers(mods: Int) // queued in order; OR-ed into every report after it
  fun move(dx: Int, dy: Int); fun scroll(wheel: Int, pan: Int); fun button(button: Int, down: Boolean)
  fun tick(nowMs: Long): List<OutReport>; fun hasWork(): Boolean    // includes resends and the pending 32 ms repeat
  fun onSendResult(id: Int, ok: Boolean): SendOutcome               // after every report, see 2.5
  fun releaseAll(): List<OutReport>; fun releaseMouse(): List<OutReport>; fun clear()
  fun lastReport(id: Int): ByteArray }
// InputSession.kt        (one thread: main)
interface InputSink { fun keys(frames: List<KeyFrame>); fun heldModifiers(mods: Int); fun move(dx: Int, dy: Int); fun scroll(wheel: Int, pan: Int)
  fun button(button: Int, down: Boolean); fun releaseAll(); fun releaseMouse() }
interface InputUi { fun resetBuffer(); fun cantType(codePoints: List<Int>); fun modifiersChanged() }
class InputSession(layout: LayoutId, sink: InputSink, ui: InputUi, gestures: GestureConfig = GestureConfig()) {
  val connected: Boolean; var layout: LayoutId; var sensitivity: Float; var naturalScroll: Boolean
  fun onConnected(connected: Boolean); fun onLeds(leds: HostLeds?); fun releaseAll(); fun reset()
  fun onBuffer(text: String, caret: Int, composing: Boolean)
  fun backspaceKey(mods: Int = 0, selection: Boolean = false): Boolean // true = the app deletes from its buffer
  fun backspace(count: Int)                                         // beyond the buffer, max 32
  fun specialKey(usage: Int, mods: Int = 0, repeat: Boolean = false)
  fun chord(codePoint: Int, mods: Int)                              // hardware Ctrl/Alt/Meta held
  fun type(text: String)                                            // test line: turns modifiers off, types, Reset
  fun modifier(mod: Int): LatchState; fun tapModifier(mod: Int); fun lockModifier(mod: Int)
  fun onTouch(e: TouchEvent): Boolean                               // true = did something on the laptop (hides the hint)
  fun deadline(): Long?; fun onTimeout(nowMs: Long); fun click(button: Int) }
// Connection.kt
data class Host(val address: String, val name: String)
enum class Phase { UNSUPPORTED, SETUP, NEED_PERMISSION, BT_OFF, STARTING, BUSY, WAITING_LAPTOP, CONNECTING, UNREACHABLE, CONNECTED }
enum class Notice { REMOVED }
enum class Discoverable { OFF, REQUESTED, ON }
data class ConnState(val phase: Phase = Phase.SETUP, val started: Boolean = false, val permission: Boolean = false,
  val permissionBlocked: Boolean = false, val btOn: Boolean = false, val registered: Boolean = false, val pairingWanted: Boolean = false,
  val remembered: Host? = null, val target: Host? = null, val bondedComputers: List<Host> = emptyList(),
  val attempt: Int = 0, val registerTries: Int = 0, val retryPending: Boolean = false,
  val discoverable: Discoverable = Discoverable.OFF, val removeFirstName: String? = null,
  val notice: Notice? = null, val noticeName: String? = null) { val keepScreenOn: Boolean }
enum class TimerId { REGISTER_RETRY, REGISTER_TIMEOUT, PROXY_TIMEOUT, BOND_GRACE, CONNECT_TIMEOUT, CONNECT_RETRY, DISCOVERABLE }
sealed interface ConnEvent {
  data class Started(val hasAdapter: Boolean, val permission: Boolean, val btOn: Boolean, val remembered: Host?, val bondedComputers: List<Host>) : ConnEvent
  object Stopped : ConnEvent
  data class PermissionResult(val granted: Boolean, val blocked: Boolean) : ConnEvent
  data class BtChanged(val on: Boolean) : ConnEvent
  object ProfileUnavailable : ConnEvent                             // getProfileProxy returned false
  object ProxyReady : ConnEvent                                     // cancels PROXY_TIMEOUT, starts REGISTER_TIMEOUT
  data class Registered(val ok: Boolean) : ConnEvent                // false = registerApp failed or the app was unregistered
  data class DiscoverableResult(val granted: Boolean, val seconds: Int = 300) : ConnEvent   // the dialog's result code
  data class Bonded(val host: Host) : ConnEvent
  data class Unbonded(val address: String) : ConnEvent              // BOND_NONE or virtual cable unplug
  data class HostConnected(val host: Host) : ConnEvent
  data class HostDisconnected(val address: String) : ConnEvent      // also when connect() returned false
  object SendStalled : ConnEvent                                    // zero reports failed for 2 s
  data class BondedList(val computers: List<Host>) : ConnEvent
  data class TimerFired(val id: TimerId) : ConnEvent
  object ConnectTapped : ConnEvent; data class TryHostTapped(val host: Host) : ConnEvent
  object RetryTapped : ConnEvent; object PairAgainTapped : ConnEvent; object CancelTapped : ConnEvent; object ChangeLaptopTapped : ConnEvent }
sealed interface ConnEffect {
  object RequestPermission : ConnEffect; object OpenAppSettings : ConnEffect; object RequestEnableBt : ConnEffect
  object RequestDiscoverable : ConnEffect; object Register : ConnEffect; object Unregister : ConnEffect
  data class Connect(val host: Host) : ConnEffect; data class Disconnect(val host: Host) : ConnEffect
  data class Remember(val host: Host) : ConnEffect; object Forget : ConnEffect
  data class StartTimer(val id: TimerId, val ms: Long) : ConnEffect; data class CancelTimer(val id: TimerId) : ConnEffect }
data class Transition(val state: ConnState, val effects: List<ConnEffect>)
object ConnReducer { fun reduce(state: ConnState, event: ConnEvent): Transition }
```
Notes: `Register` means "get the proxy if needed, then registerApp". Every `Register` emitted by `proceed` starts PROXY_TIMEOUT (5 s); if `:app` already holds the proxy it posts `ProxyReady` after all effects of the current transition have run, never from inside them, and `ProxyReady` replaces that timer with REGISTER_TIMEOUT (2 s). It is ignored when PROXY_TIMEOUT cannot be running (no registration in progress, or `retryPending`). The timed retries and an unexpected unregister already have the proxy and start REGISTER_TIMEOUT directly. While `started` is false every event except `Started` is ignored. `RetryTapped` is the primary button in NEED_PERMISSION, BT_OFF, BUSY, UNSUPPORTED and UNREACHABLE; its effect depends on the phase.

### 8.2 `:app` (`app/src/main/kotlin/com/btkeytrackpad/`)
| Class | Job |
|---|---|
| `MainActivity` | lifecycle, permission and system dialogs, insets, renders `ConnState`, runs UI effects and timers, countdown |
| `HidController(context, listener)` | only class using `BluetoothHidDevice`: proxy, register, connect, callbacks, LED and get/set report, ignores callbacks that belong to an earlier registration, device class filter, sender thread that owns `ReportScheduler` and calls `onSendResult`. Implements `InputSink`. On GIVE_UP it clears the queue at once and asks the main thread for `InputSession.releaseAll()`; on RECOVERED it asks for the same; on STALLED it clears and delivers `SendStalled`. Delivers `ConnEvent` and `HostLeds?` on the main thread |
| `InputSession` | in `:core` (8.1); replaces the former `InputRouter`. Created by `MainActivity` on the main thread |
| `KeyCaptureView`, `CaptureInputConnection` | own the `Editable`; forward to `InputSession` and implement `resetBuffer` (section 5) |
| `TrackpadView` | MotionEvent (px) → `TouchEvent` (dp) → `InputSession.onTouch`; posts `deadline()`; exclusion rects; accessibility actions |
| `KeyRowView`, `SetupPanelView` | key row; all non-connected phases |
| `Prefs` | remembered host, layout, sensitivity, natural scroll, exact typing, hint seen |

Every Bluetooth call is wrapped for `SecurityException` (permission revoked) → `PermissionResult(false, false)`.

## 9. Out of scope for v1
Foreground service or background use; several laptops connected at once; BLE HID; momentum scrolling, pinch zoom, three-finger gestures; high-resolution wheel; middle click; media keys; US-International and other layouts; macOS/Linux tuning; emoji on the laptop; light theme; F-keys on the key row; clipboard sync; joining separate combining accents; cancelling a long paste (leaving the app does it).

## 10. Acceptance criteria
JVM = `:core` test; DEV = needs phone + laptop.

| AC | Criterion | How |
|---|---|---|
| AC-1 | Descriptor equals 2.2 byte for byte, parses with balanced collections; input 8 and 5 bytes, output 1 byte | JVM |
| AC-2 | Every table entry in 4.2 gives the listed usage and modifier in each layout; no character is mapped twice | JVM |
| AC-3 | Every printable ASCII character is typable in all three layouts | JVM |
| AC-4 | á é í ó ú ü ñ (both cases) ¿ ¡ @ # € produce the frames set by 4.1-4.4 in each layout | JVM |
| AC-5 | Caps Lock on flips only `letter` strokes | JVM |
| AC-6 | Alt codes: Alt held across all four digits, released at the end; NumLock tapped once when known off, not tapped when on or unknown | JVM |
| AC-7 | Text outside CP1252 is skipped and reported, and never miscounts later backspaces | JVM |
| AC-8 | TextMirror: replaying the ops on a simulated text field always gives the buffer's typable text and caret, including random edits | JVM |
| AC-9 | Backspace works with an empty buffer and with the caret at its start; Backspace beyond the buffer is sent (max 32); held Backspace repeats | JVM (`InputSession`) + DEV |
| AC-10 | Gestures follow section 6, at and on both sides of each threshold; typing right after a tap releases the button first | JVM |
| AC-11 | 2 → 1 fingers and slop crossing never move the cursor by a jump | JVM |
| AC-12 | Acceleration: remainder carried, slow and fast gains as set, direction kept | JVM |
| AC-13 | Scheduler: large moves split without loss, ordering fence holds, held-modifier changes keep their place among keys and clicks, 24 ms button hold, 32 ms repeat, every press has a release | JVM |
| AC-14 | `releaseAll` leaves both reports at zero and clears mirror, modifiers and gesture; nothing is stuck after leaving the app while holding or typing | JVM + DEV |
| AC-15 | Reducer follows 3.3 and 3.4 for each row and rule: registration and visibility in either order, visibility asked once per tap, retries, timeouts, Bluetooth off mid-session, removed bond, only allowed hosts accepted, a second pairing in the same session asks for visibility again, `keepScreenOn` | JVM |
| AC-16 | First pairing: at most one app tap and two system dialogs before the Windows steps, plus pairing acceptance | DEV |
| AC-17 | Relaunch with the laptop awake reaches CONNECTED without a tap, normally within 10 s | DEV |
| AC-18 | With Windows on the matching layout, the test line and a Spanish paragraph arrive exactly, via tapping and swipe typing | DEV |
| AC-19 | Trackpad moves, clicks, double-clicks, drags, right-clicks and scrolls in Windows | DEV |
| AC-20 | Keyboard and trackpad never overlap, portrait and landscape; the keyboard can be hidden and brought back with one tap | DEV |
| AC-21 | One-shot and locked modifiers follow sections 5 and 7: Ctrl+C, Alt+Tab, Win alone, Ctrl+Backspace, Shift+Enter, Shift with á; a word inserted with Ctrl active sends nothing | JVM (`InputSession`) + DEV |
| AC-22 | All 3.5 text exists in English and Spanish; controls are at least 48 dp and labelled | review |
| AC-23 | Manifest has only the permissions in section 1; typed text does not appear in logs | review |
| AC-24 | UNSUPPORTED, BUSY, BT_OFF, permission denied and UNREACHABLE each show their text and a working button | DEV / forced |
| AC-25 | A failed send is retried on 3 ticks and then releases everything; zero reports are resent on every tick, input is dropped meanwhile, and recovery, 2 s of failures and link loss end as set in 2.5 and 3.4 | JVM |
| AC-26 | The screen does not turn off during pairing; after Change laptop the old laptop does not reconnect by itself, also after restarting the app | JVM + DEV |

## 11. How the QA findings were resolved

"As proposed" means QA's proposal in `TEST_PLAN.md` section 3.

| Finding | Resolution | Where |
|---|---|---|
| G-01 | As proposed: no scan mode broadcast, `TimerId.DISCOVERABLE` with the seconds from the dialog. `DiscoverableEnded` removed | 3.1, 3.2, 8.1 |
| G-02 | One field `discoverable` (OFF/REQUESTED/ON) instead of two booleans, which could contradict each other. Refused → SETUP from any phase. All phase choices go through one rule, `proceed` | 3.4 |
| G-03 | As proposed, plus STARTING while pairing | 3.1 |
| G-04 | Different: instead of blocking one address, only the remembered, chosen or pairing laptop may connect. Survives a restart and needs no extra state. Limit: during a new pairing the old laptop could still connect | 3.3 |
| G-05 | As proposed | 2.5 |
| G-06 | As proposed with `onSendResult`; in addition the zero reports are resent for up to 2 s, then the link counts as lost | 2.5 |
| G-07 | As proposed: `InputSession` in `:core` | 5, 8 |
| G-08 | As proposed: 10 frames | 4.4 |
| G-09 | As proposed | 6 |
| G-10 | As proposed, and `backspaceKey` decides in `:core`. Tapping a modifier empties the buffer, and a whole word with Ctrl active sends nothing | 5 |
| G-11 | As proposed; also drops the NumLock assumption | 5 |
| G-12 | `Bonded` ends the pairing and cancels the timer, so there is no race. Class filter also lets through uncategorized and unknown devices | 3.2, 3.4 |
| G-13 | As proposed: remembered only on CONNECTED; Pair again waits for the tap; `pairingWanted` survives only from NEED_PERMISSION | 3.3, 3.4 |
| G-14 | Texts added, meaning of `%1$s` stated | 3.5 |
| G-15 | As proposed | 4.1, 9 |
| G-16 | As proposed: `endTapWindow()` | 5, 6 |
| G-17 | Accepted and documented | 2.5 |
| G-18 | Forward delete (4C), "Supr" in Spanish | 7 |

QA's review of v2, same numbers as in `docs/reviews/DESIGN_v2_QA.md`:

| Item | Resolution | Where |
|---|---|---|
| 1 | As proposed, plus one rule for every end of pairing | 3.4 |
| 2 | As proposed: Retry runs `proceed`, and the events that leave BUSY and UNSUPPORTED are listed | 3.4 |
| 3 | As proposed: `proceed` always starts PROXY_TIMEOUT | 3.4, 8.1 |
| 4 | As proposed: `Disconnect(host)`, state unchanged | 3.3 |
| 5 | As proposed, with `SendOutcome` and `SendStalled`; after a recovery the phone also forgets the dropped input | 2.5, 3.4, 8 |
| 6, 7, 8, 9, 11 | As proposed; for 7, `backspaceKey` also learns about a selection | 8.1, 5, 2.5, 5, 3.5 |
| 10 | Accepted and stated | 3.4 |

Choices in the existing `:core` (`docs/CORE_DECISIONS.md`) that this version **changes**: no registration on opening without a remembered laptop; `rejected` replaced by the rule in 3.3; `Bonded` goes to CONNECTING at once; Bluetooth off while pairing goes to SETUP unless the dialog is open; `removeFirst` becomes `removeFirstName`; button hold measured in time, not in ticks; `onSendResult` returns `SendOutcome`, and zero reports are resent (2.5); several characters with Ctrl, Alt or Win active send nothing; Shift with a character that already uses AltGr leaves it as is; Reset on tapping a modifier and on `\t`, and skipped if already empty; Retry in BUSY runs `proceed`; new `backspaceKey`, `SendStalled`, `repeat`, `shifted`, `forgetNumLock`, `keepScreenOn`. The rest of that list is accepted as written.
