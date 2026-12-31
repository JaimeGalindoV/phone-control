# BT Keyboard + Trackpad: design spec, v1

Status: decided. Development builds from this and QA tests against it. Anything marked **[device]** can only be proven on real hardware.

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
- Mouse: consecutive moves (and consecutive scrolls) merge while queued. Values above 127 are split over ticks with nothing lost. Button changes are never merged and keep their order relative to moves. A button-down is held at least 3 ticks before its button-up.
- Ordering fence: a button change waits for keys queued before it, and keys wait for button changes queued before them. So "type, tap, type" arrives in order.
- 32 ms after the keyboard queue drains, send the current idle keyboard report once more. This cures a lost release.
- If `sendReport` returns false, retry the same report on the next 3 ticks, then `releaseAll()`.
- `releaseAll()`: clear queues, held modifiers and buttons, then send zero reports for both IDs immediately. Called on `onPause`, window focus loss, touch cancel (mouse only), before disconnect and before unregister. On disconnect, clear without sending.

## 3. Connection

### 3.1 Lifecycle
- `onStart`: if permission is granted and Bluetooth is on, get the HID proxy and `registerApp`. `onStop`: `releaseAll`, `disconnect`, `unregisterApp`, close proxy. Android itself unregisters apps that are not visible.
- System dialogs (permission, discoverable, pairing) only pause the Activity, so registration survives. Do not unregister in `onPause`.
- `registerApp` returns false or no `onAppStatusChanged(registered=true)` within 2 s: retry after 300, 800 and 2000 ms, then BUSY.
- If the proxy does not arrive within 5 s, or `getProfileProxy` returns false while Bluetooth is on: UNSUPPORTED.
- Unexpected `onAppStatusChanged(false)` while started: go to STARTING and register again.
- `FLAG_KEEP_SCREEN_ON` only while CONNECTED.
- Receiver (registered in `onStart`): adapter state, bond state, scan mode. Use `RECEIVER_EXPORTED` on API 33+ (these are protected system broadcasts sent by the Bluetooth process).

### 3.2 First pairing: one tap in the app
1. The person opens the app and taps **Connect my laptop**.
2. API 31+: one system permission dialog ("Nearby devices" covers both permissions). API 28-30: none.
3. System dialog `ACTION_REQUEST_DISCOVERABLE`, 300 s. It also turns Bluetooth on, so there is no separate enable step. Launch it after registration if Bluetooth is already on; if it is off, launch it at once and register on `STATE_ON`.
4. Only when registered **and** discoverable, show the laptop steps with the phone's real Bluetooth name.
5. The person adds the phone in Windows and accepts the code on both devices.
6. On `BOND_BONDED`, remember the device and wait 3 s for Windows to connect. If it has not, call `connect(device)`. CONNECTED opens the keyboard by itself. Nothing to press.

The laptop learns the keyboard service **when it pairs**. A phone paired before the app was registered must be removed in Windows and paired again. The setup screen says so up front whenever the phone already has a bonded computer.

### 3.3 Choosing the laptop
- Any device that reaches CONNECTED becomes the remembered one (address + name in `SharedPreferences`). Next launch connects to it without a tap.
- `bondedComputers` = bonded devices with major class COMPUTER. On SETUP, each is offered as "Try NAME". Never auto-connect to one that was not remembered.
- Menu > **Change laptop**: disconnect, forget the remembered device (the Android bond is kept), go to SETUP.
- `onVirtualCableUnplug`, or `BOND_NONE` for the remembered device: forget it and go to SETUP with notice S-REMOVED.

### 3.4 Phases and transitions
| Phase | Enter when | Leaves on |
|---|---|---|
| UNSUPPORTED | no adapter / no HID proxy | button Retry → STARTING |
| SETUP | no remembered laptop, not pairing | Connect tap → sets `pairingWanted`, then NEED_PERMISSION, WAITING_LAPTOP or STARTING; "Try NAME" → CONNECTING |
| NEED_PERMISSION | permission missing and a laptop is remembered or pairing is wanted | granted → STARTING (or discoverable request if BT is off and pairing); denied → stays, button asks again; permanently denied → button opens app settings |
| BT_OFF | BT off, laptop remembered, not pairing | STATE_ON → STARTING. Button: `ACTION_REQUEST_ENABLE` |
| STARTING | proxy + register in progress | registered → CONNECTING if remembered; discoverable request if `pairingWanted`; else SETUP |
| BUSY | registration failed after retries | button Retry → STARTING |
| WAITING_LAPTOP | registered and discoverable | bonded → CONNECTING after 3 s; host connects → CONNECTED; 300 s over, dialog refused or Cancel → SETUP (`pairingWanted=false`) |
| CONNECTING | connect requested | connected → CONNECTED; 3 failed attempts → UNREACHABLE |
| UNREACHABLE | attempts used up | background retry every 10 s while visible; host connects → CONNECTED; buttons Try again / Pair again |
| CONNECTED | `STATE_CONNECTED` | link lost → CONNECTING |

- An attempt fails when `connect()` returns false, on `STATE_DISCONNECTED`, or after 8 s. Wait 1 s, then 3 s, between attempts.
- `STATE_CONNECTED` is accepted from any phase in which the app is registered. A second host while CONNECTED is ignored.
- Bluetooth turned off: BT_OFF if a laptop is remembered, otherwise SETUP. If `pairingWanted`, wait in STARTING.
- Without a remembered laptop, first launch shows SETUP before asking for anything.
- "Pair again" → SETUP with `pairingWanted` and the remove-first text shown.

### 3.5 On-screen copy
Default resources are English; `values-es` is Spanish. `%1$s` is the laptop's or phone's name.

| Key | English | Spanish |
|---|---|---|
| setup title | Use this phone as your laptop's keyboard and trackpad | Usa este teléfono como teclado y trackpad de tu laptop |
| setup body | Nothing to install on the laptop. | No hay que instalar nada en la laptop. |
| setup button | Connect my laptop | Conectar mi laptop |
| already paired | This phone is already paired with %1$s. In Windows, open Bluetooth settings and remove this phone first. Then tap Connect my laptop. | Este teléfono ya está vinculado con %1$s. En Windows, abre la configuración de Bluetooth y quita este teléfono primero. Luego toca Conectar mi laptop. |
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

Full Windows paths, for help text and QA. Add: Win 11 Settings > Bluetooth & devices > Add device > Bluetooth; Win 10 Settings > Devices > Bluetooth & other devices > Add Bluetooth or other device > Bluetooth. Remove: Win 11 Bluetooth & devices > View more devices > ⋮ next to the phone > Remove device; Win 10 select the phone > Remove device.

## 4. Characters to keys

### 4.1 Rules
1. The app layout must equal the layout selected **in Windows** (not what is printed on the keys). Default from the phone locale: `es-ES` → ES_ES; any other `es` → ES_LATAM; everything else → US. The status bar shows it as a chip (`US`, `LATAM`, `ES`). One tap opens the three choices plus **Type a test line**, which sends `ñ Ñ á ü ¿? ¡! @ # / ( ) [ ] { }` so a mismatch is visible at once.
2. `\n` → Enter 28, `\t` → Tab 2B, space and U+00A0 → 2C. `\r` is ignored.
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
- Hold LAlt (04), tap keypad `0` then the three decimal digits of the CP1252 byte, release LAlt. Keypad 1..9 = 59..61, 0 = 62. LAlt stays set in every frame between digits. Example ñ = Alt 0 2 4 1.
- CP1252 bytes A0-FF equal U+00A0-00FF. Bytes 80-9F: 80 €, 82 ‚, 83 ƒ, 84 „, 85 …, 86 †, 87 ‡, 88 ˆ, 89 ‰, 8A Š, 8B ‹, 8C Œ, 8E Ž, 91 ‘, 92 ’, 93 “, 94 ”, 95 •, 96 –, 97 —, 98 ˜, 99 ™, 9A š, 9B ›, 9C œ, 9E ž, 9F Ÿ. ASCII uses its own code.
- NumLock: if the LED state is known and off, tap NumLock (53) first and **leave it on**; treat it as on until the next LED report. If it is unknown, send the digits without toggling. **[device]**

## 5. Capturing the phone's keyboard

- `KeyCaptureView` is an invisible, focusable custom `View` (1 dp, not GONE) with `onCheckIsTextEditor() = true`. Its `CaptureInputConnection` extends `BaseInputConnection(view, true)` over one `Editable` **owned by the view**, so calls on an old connection still reach the same buffer.
- Suggestions on (default): `TYPE_CLASS_TEXT | TYPE_TEXT_FLAG_MULTI_LINE`. No capitalisation flags. Menu switch **Exact typing** (for passwords and commands): `TYPE_CLASS_TEXT | TYPE_TEXT_VARIATION_VISIBLE_PASSWORD | TYPE_TEXT_FLAG_NO_SUGGESTIONS`.
- `imeOptions`: `IME_ACTION_NONE | IME_FLAG_NO_ENTER_ACTION | IME_FLAG_NO_EXTRACT_UI | IME_FLAG_NO_FULLSCREEN | IME_FLAG_NO_PERSONALIZED_LEARNING`. The learning flag is a request; the keyboard app decides.
- Latency: composing text is sent **as it changes**, not when committed. Autocorrect and suggestions then fix the laptop's text with backspaces.
- After each call outside a batch (count `beginBatchEdit`/`endBatchEdit` depth), pass the buffer text and collapsed caret to `TextMirror.update`, send the returned ops, then call `imm.updateSelection` with selection and composing region. A non-collapsed selection does not move the laptop's caret by itself.

`TextMirror.update(newText, newCaret)`:
1. Same text: `Left`/`Right` by the caret difference (gives Gboard's space-bar cursor slide).
2. Mirror caret at the old end and new caret at the new end: `p` = common prefix; `Backspace(old after p)`, `Insert(new after p)`.
3. Otherwise: `p` = common prefix, `s` = common suffix of what is left. Move to `old.length - s`, `Backspace` the old middle, `Insert` the new middle, move to `newCaret`.
4. Never split a surrogate pair. Counts are in code points the laptop actually received: skipped characters (emoji) count 0, checked with `Typable.isTypable`. Omit zero-count ops.

Special cases:
- `deleteSurroundingText(b, a)` asking for more than the buffer holds before the caret: delete what is there, then send the missing backspaces (max 32). The same applies to the CodePoints variant.
- Key events, from the IME or a hardware keyboard, on `ACTION_DOWN` including repeats: DEL edits the buffer or, if empty, sends Backspace. ENTER sends Enter. Tab, Esc, arrows, Home, End, PgUp/PgDn, Forward Del and F1-F12 send that key. Other keys with `unicodeChar != 0` insert that character. Ctrl/Alt/Meta held → chord. Volume, Back and Power are left to Android.
- `performEditorAction` → Enter.
- **Reset** (clear buffer and mirror, post `imm.restartInput`) after Enter, any special key or chord, any trackpad click, layout or typing-mode change, disconnect, and when the buffer passes 1000 characters with no composing region. Reset sends nothing.
- While not CONNECTED, input is dropped, never queued for later.

## 6. Trackpad gestures

Coordinates in dp, time in ms. Constants live in `GestureConfig`.

| Constant | Value | Use |
|---|---|---|
| TAP_MAX | 200 ms | one-finger tap duration |
| TAP_SLOP | 6 dp | movement allowed in a tap |
| LATE_SLOP | 1.5 dp | slop once TAP_MAX has passed, for precise small moves |
| DRAG_WINDOW | 180 ms | time after a tap to touch again |
| TWO_TAP_MAX | 300 ms | first finger down to last finger up |
| TWO_SLOP | 8 dp | per finger for a tap; centroid movement to start a scroll |
| V_NOTCH / H_NOTCH | 20 / 30 dp | finger travel per wheel step |

- **Move**: starts when the finger is past the slop. The slop distance is discarded, so there is no jump.
- **Click**: finger up within TAP_MAX and never past TAP_SLOP. Send left **down** immediately and left **up** after DRAG_WINDOW.
- **Double-click**: touching again inside the window and lifting as a tap sends up, down, then up after a new window.
- **Drag (in v1)**: touching again inside the window keeps the button down; moving drags; lifting sends up. If that second touch lasts longer than TAP_MAX without moving, the button is held until it lifts.
- **Right click**: two fingers, both within TWO_SLOP, all up within TWO_TAP_MAX, and the first finger had not begun moving. Send right down and up. No click on the left button.
- **Scroll**: two fingers, centroid past TWO_SLOP. Lock the axis at that moment: horizontal if `|dx| > 1.5·|dy|`, else vertical. Fractions of a step carry over. No momentum.
- Natural scroll (default): `wheel = +dy/20`, `pan = -dx/30`; content follows the fingers. Off: both signs flip.
- **2 → 1 fingers**: the remaining finger does nothing until all are up. If a second finger returns, scrolling resumes from a new baseline.
- **3 or more fingers**: ignored until all are up. A second finger during a drag releases the button, then counts as two fingers without a tap.
- **Second finger during the drag window**: send left up first, then handle as two fingers.
- **Cancel**: release any button and go idle.

Acceleration: `v` = distance/dt in dp/ms, smoothed `v = 0.5·v + 0.5·new` (the first sample sets it; `dt` is clamped to 1..50 ms). `gain = 1.2` for `v ≤ 0.05`, `3.2` for `v ≥ 1.0`, linear between. Output `delta · gain · sensitivity`, truncated toward zero, remainder carried per axis and cleared on finger up. Sensitivity: 0.5, 0.75, **1.0**, 1.5, 2.0.

## 7. Screen

Top to bottom inside the insets (dark theme only: background `#101418`, trackpad `#1B2127`, text `#E6EAEE`, accent `#7CC4FF`):
1. **Status bar, 48 dp**: state dot + laptop name; layout chip; menu ⋮ (Pointer speed, Natural scroll, Exact typing, Change laptop).
2. **Trackpad**: all remaining height. Hint text until the first successful gesture ever.
3. **Key row, 48 dp**: a pinned keyboard button at the left (shows or hides the phone keyboard), then a horizontally scrolling strip of keys at least 48 dp wide: Ctrl, Alt, Win, Esc, Tab, Shift, ←, ↓, ↑, →, Del.
4. The phone's keyboard.

- Modifier keys: tap = apply to the next key only (highlighted); tap again = off. Tapping Win again sends Win alone (Start menu). Long press (400 ms) = locked, really held on the laptop, underlined; tap unlocks. Clicks do not use up a one-shot modifier. Locked modifiers do apply to clicks.
- With a modifier active, the first inserted character becomes a chord: letters send the plain letter key plus the modifiers; other characters add their own Shift/AltGr. Characters without a single stroke are skipped with the notice. Then reset the buffer. Arrows and Del repeat when held: 400 ms, then every 50 ms.
- Other phases use the same screen with a centred panel (title, text, one primary button) in place of 2-4, and the keyboard hidden.
- Entering CONNECTED focuses `KeyCaptureView` and shows the keyboard. Trackpad touches never hide it.
- Insets: API 30+ `setDecorFitsSystemWindows(false)` and pad the root by `systemBars | displayCutout | ime`. API 28-29: default fitting with `adjustResize`. Take keyboard visibility from insets (API 30+) or from a root height change above 150 dp.
- Landscape works. The Activity handles orientation, size, keyboard and uiMode in `configChanges` (no recreation). If the trackpad would be under 96 dp high, hide the status bar first, then the key strip, but keep the keyboard button reachable.
- `systemGestureExclusionRects` on the trackpad's side edges (API 29+; Android honours 200 dp per edge). With the keyboard hidden, Back needs a second press within 2 s.
- Accessibility: labels on all controls; modifier state announced (`off`, `next key`, `locked`); the trackpad exposes the custom actions Left click and Right click, because TalkBack takes over touch gestures.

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
  fun text(s: String): Translation                                  // every tap = press frame + KeyFrame(0,0)
  fun key(usage: Int, mods: Int = 0, count: Int = 1): List<KeyFrame>
  fun chord(codePoint: Int, mods: Int): List<KeyFrame>? }           // null = no single stroke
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
  fun onTimeout(nowMs: Long): List<PointerAction> }                 // onTouch first applies an overdue deadline
// PointerAccelerator.kt
data class IntDelta(val dx: Int, val dy: Int)
class PointerAccelerator { var sensitivity: Float; fun apply(dx: Float, dy: Float, dtMs: Long): IntDelta; fun reset() }
// ReportScheduler.kt     (not thread-safe: use it from one thread only)
class OutReport(val id: Int, val data: ByteArray)
class ReportScheduler {
  fun keys(frames: List<KeyFrame>); fun setHeldModifiers(mods: Int) // OR-ed into every keyboard report
  fun move(dx: Int, dy: Int); fun scroll(wheel: Int, pan: Int); fun button(button: Int, down: Boolean)
  fun tick(nowMs: Long): List<OutReport>; fun hasWork(): Boolean    // includes the pending 32 ms repeat
  fun releaseAll(): List<OutReport>; fun releaseMouse(): List<OutReport>; fun clear()
  fun lastReport(id: Int): ByteArray }
// Connection.kt
data class Host(val address: String, val name: String)
enum class Phase { UNSUPPORTED, SETUP, NEED_PERMISSION, BT_OFF, STARTING, BUSY, WAITING_LAPTOP, CONNECTING, UNREACHABLE, CONNECTED }
enum class Notice { REMOVED }
data class ConnState(val phase: Phase = Phase.SETUP, val started: Boolean = false, val permission: Boolean = false,
  val permissionBlocked: Boolean = false, val btOn: Boolean = false, val registered: Boolean = false, val pairingWanted: Boolean = false,
  val remembered: Host? = null, val target: Host? = null, val bondedComputers: List<Host> = emptyList(),
  val attempt: Int = 0, val registerTries: Int = 0, val removeFirst: Boolean = false,
  val notice: Notice? = null, val noticeName: String? = null)
enum class TimerId { REGISTER_RETRY, REGISTER_TIMEOUT, PROXY_TIMEOUT, BOND_GRACE, CONNECT_TIMEOUT, CONNECT_RETRY }
sealed interface ConnEvent {
  data class Started(val hasAdapter: Boolean, val permission: Boolean, val btOn: Boolean, val remembered: Host?, val bondedComputers: List<Host>) : ConnEvent
  object Stopped : ConnEvent
  data class PermissionResult(val granted: Boolean, val blocked: Boolean) : ConnEvent
  data class BtChanged(val on: Boolean) : ConnEvent
  object ProfileUnavailable : ConnEvent                             // getProfileProxy returned false
  object ProxyReady : ConnEvent                                     // cancels PROXY_TIMEOUT, starts REGISTER_TIMEOUT
  data class Registered(val ok: Boolean) : ConnEvent                // false = registerApp failed or the app was unregistered
  data class DiscoverableResult(val granted: Boolean) : ConnEvent
  object DiscoverableEnded : ConnEvent
  data class Bonded(val host: Host) : ConnEvent
  data class Unbonded(val address: String) : ConnEvent              // BOND_NONE or virtual cable unplug
  data class HostConnected(val host: Host) : ConnEvent
  data class HostDisconnected(val address: String) : ConnEvent      // also when connect() returned false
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
Notes: `Register` means "get the proxy if needed, then registerApp". The first `Register` after `Started` starts PROXY_TIMEOUT (5 s); `ProxyReady` replaces it with REGISTER_TIMEOUT (2 s); later retries start REGISTER_TIMEOUT directly. `RetryTapped` is the primary button in NEED_PERMISSION, BT_OFF, BUSY, UNSUPPORTED and UNREACHABLE; its effect depends on the phase.

### 8.2 `:app` (`app/src/main/kotlin/com/btkeytrackpad/`)
| Class | Job |
|---|---|
| `MainActivity` | lifecycle, permission and system dialogs, insets, renders `ConnState`, runs UI effects |
| `HidController(context, listener)` | only class using `BluetoothHidDevice`: proxy, register, connect, callbacks, LED and get/set report, sender thread that owns `ReportScheduler`. Delivers `ConnEvent` and `HostLeds?` on the main thread |
| `InputRouter` | main thread; joins `TextMirror`, `TextTranslator`, `ModifierLatch`, `PointerAccelerator` to `HidController`; drops input unless CONNECTED |
| `KeyCaptureView`, `CaptureInputConnection` | section 5 |
| `TrackpadView` | MotionEvent (px) → `TouchEvent` (dp); posts `deadline()`; exclusion rects; accessibility actions |
| `KeyRowView`, `SetupPanelView` | key row; all non-connected phases |
| `Prefs` | remembered host, layout, sensitivity, natural scroll, exact typing, hint seen |

Every Bluetooth call is wrapped for `SecurityException` (permission revoked) → `PermissionResult(false, false)`.

## 9. Out of scope for v1
Foreground service or background use; several laptops connected at once; BLE HID; momentum scrolling, pinch zoom, three-finger gestures; high-resolution wheel; middle click; media keys; US-International and other layouts; macOS/Linux tuning; emoji on the laptop; light theme; F-keys on the key row; clipboard sync.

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
| AC-9 | Backspace works with an empty buffer; held Backspace repeats | JVM + DEV |
| AC-10 | Gestures follow section 6, at and on both sides of each threshold | JVM |
| AC-11 | 2 → 1 fingers and slop crossing never move the cursor by a jump | JVM |
| AC-12 | Acceleration: remainder carried, slow and fast gains as set, direction kept | JVM |
| AC-13 | Scheduler: large moves split without loss, ordering fence holds, 3-tick button hold, 32 ms repeat, every press has a release | JVM |
| AC-14 | `releaseAll` leaves both reports at zero; nothing is stuck after leaving the app while holding or typing | JVM + DEV |
| AC-15 | Reducer follows 3.4 for each row, including retries, timeouts, Bluetooth off mid-session and removed bond | JVM |
| AC-16 | First pairing: at most one app tap and two system dialogs before the Windows steps, plus pairing acceptance | DEV |
| AC-17 | Relaunch with the laptop awake reaches CONNECTED without a tap, normally within 10 s | DEV |
| AC-18 | With Windows on the matching layout, the test line and a Spanish paragraph arrive exactly, via tapping and swipe typing | DEV |
| AC-19 | Trackpad moves, clicks, double-clicks, drags, right-clicks and scrolls in Windows | DEV |
| AC-20 | Keyboard and trackpad never overlap, portrait and landscape; the keyboard can be hidden and brought back with one tap | DEV |
| AC-21 | One-shot and locked modifiers work: Ctrl+C, Alt+Tab, Win alone | JVM + DEV |
| AC-22 | All 3.5 text exists in English and Spanish; controls are at least 48 dp and labelled | review |
| AC-23 | Manifest has only the permissions in section 1; typed text does not appear in logs | review |
| AC-24 | UNSUPPORTED, BUSY, BT_OFF, permission denied and UNREACHABLE each show their text and a working button | DEV / forced |
