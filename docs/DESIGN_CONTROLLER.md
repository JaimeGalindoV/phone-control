# Game controller mode: design spec, v1.2

Status: **v1.2 approved by QA on 2026-12-31** (`docs/reviews/DESIGN_CONTROLLER_v1.2_QA.md`). Section 11 records how the findings on v1 were resolved. Adds a second mode to the app of `DESIGN.md` v2.1, which stays valid except for the changes listed in section 9. References such as "D 2.5" are to that document. **[device]** = can only be proven on real hardware.

> **Update, 2026-12-31:** Jaime's test showed that Steam does not take this controller's inputs, and Jaime now accepts a program on the laptop, so decision 1.3 no longer holds. Section 2 is right only for the classic Bluetooth API this design uses. The way to a native Xbox identity is in `DESIGN_XBOX_TEST.md`, approved by QA for building a test app. Nothing else in v1.2 changes.

## 1. Decisions

1. **One app, two modes**: Keyboard (what exists today) and Controller. Not a second app: Android lets only one app at a time act as a Bluetooth input device (the BUSY case of D 3), and the laptop sees one phone with one pairing. A second app would compete for both, and the pairing made for one would lack the other's functions.
2. **The laptop always sees keyboard + mouse + controller.** All three are in one HID descriptor, in both modes. Switching mode only changes the phone's screen, so it is instant and never needs a new pairing.
3. **Bluetooth only, nothing installed on the laptop.** Jaime chose this on 2026-12-31: the target is games started from Steam. What that means for games is in section 2.
4. **Keyboard mode does not change.** `ReportScheduler`, `InputSession` and reports 1 and 2 stay as they are. The existing pairing keeps working for keyboard mode after the update; only Controller mode needs one new pairing (section 4).

## 2. What Windows and games see

The phone appears in Windows as a **generic game controller**, not as an Xbox controller. Android's API lets an app set name, description, provider, subclass and descriptor, but not the vendor and product ID that Windows uses to load the Xbox driver ([Android](https://developer.android.com/reference/android/bluetooth/BluetoothHidDeviceAppSdpSettings), [Windows](https://learn.microsoft.com/en-us/windows-hardware/drivers/bluetooth/installing-a-bluetooth-device)).

| Game | Result |
|---|---|
| Started from Steam, with Steam Input on for generic controllers | Works as an Xbox controller: Steam presents an emulated Xbox controller to the game ([Steam](https://partner.steamgames.com/doc/features/steam_controller/steam_input_gamepad_emulation_bestpractices)). The person maps the buttons once in Steam **[device]** |
| Accepts generic (DirectInput) controllers | Works, usually after assigning the buttons in the game |
| Accepts only Xbox (XInput) controllers, started outside Steam | Does not react: XInput does not recognise such devices ([Microsoft](https://learn.microsoft.com/en-us/windows/win32/xinput/xinput-and-directinput)). Adding the game to Steam as a non-Steam game may help; Store and Game Pass games often cannot be added that way **[device]** |

**Possible later step, not in this version:** a laptop program that reads report 3 and creates a virtual Xbox 360 controller. It needs a third-party driver. ViGEmBus, the usual one, is [retired](https://docs.nefarius.at/projects/ViGEm/End-of-Life/) though existing installs keep working; [VIIPER](https://alia5.github.io/VIIPER/stable) with the signed usbip-win2 driver is an alternative, and tools built on it are still experimental. The phone side of this design would not change.

## 3. HID

### 3.1 Descriptor
Appended after the last byte of D 2.2 (new length 134 + 98 = 232 bytes). The first 134 bytes must not change.
```
05 01 09 05 A1 01 85 03                    Generic Desktop, Game Pad, Application, Report ID 3
09 01 A1 00 09 30 09 31 09 32 09 35        Pointer, Physical; X, Y, Z, Rz (left stick, right stick)
16 01 80 26 FF 7F 75 10 95 04 81 02 C0     -32767..32767, 4 x 16 bit, Input (Data,Var,Abs)
09 33 09 34 15 00 26 FF 00 75 08 95 02 81 02   Rx, Ry = LT, RT: 0..255, 2 x 8 bit
09 39 15 01 25 08 35 00 46 3B 01 65 14 75 04 95 01 81 42   Hat 1..8, 0..315 degrees, 4 bit, null state
65 00 35 00 45 00 81 03                    unit and physical range back to none; 4 bits padding
05 09 19 01 29 0B 15 00 25 01 75 01 95 0B 81 02   buttons 1..11
75 05 95 01 81 03 C0                       5 bits padding
```
This is the axis arrangement of the PlayStation 4 controller (sticks on X, Y, Z, Rz and triggers on Rx, Ry), which Windows software knows well. Subclass stays `SUBCLASS1_COMBO`.

### 3.2 Report 3, input, 13 bytes
| Byte | Content |
|---|---|
| 0-1, 2-3 | left X, left Y; signed 16 bit, little-endian; right and **down** positive |
| 4-5, 6-7 | right X, right Y |
| 8, 9 | LT, RT: 0 or 255 |
| 10 | bits 0-3 hat: 0 none, 1 up, then clockwise to 8 up-left; bits 4-7 zero |
| 11, 12 | buttons, bit 0 of byte 11 first: A, B, X, Y, LB, RB, View, Menu, L3, R3, Guide; rest zero |

Neutral = 13 zero bytes. `onGetReport` input ID 3 answers with the last sent report. In boot mode report 3 is not sent, and `:app` reports it to the scheduler as sent (`onSendResult(true)`), so it never counts as a failure. No rumble: there is no output report.

### 3.3 Sending: `PadScheduler`
A controller is a state, not a list of events, so it has its own small scheduler on the same thread and 8 ms tick as `ReportScheduler`. A tick may send one report of each ID.
- **Sticks**: only the newest value counts; intermediate ones are dropped, never queued. No added delay.
- **Digital inputs** (11 buttons, LT, RT, hat) are never lost, so a quick tap is seen by games that read input 30 times a second: a press lasts at least 32 ms before its release goes out, and a release at least 16 ms before the next press of the same input. Both are counted from the tick of the **first report containing that change that was sent successfully**; later reports that repeat it, for example because a stick moves, do not restart the count. Each input has its own queue of pending changes, so one that waits delays neither the sticks nor other inputs. The hat waits only when returning to none, 32 ms after its last change of direction was first sent; going from one direction to another is immediate, and none lasts at least 16 ms.
- A report goes out only if it differs from the last one sent. 32 ms after the last change, the same report is sent once more.
- **Failed send**: the current state (not the old report) goes out on the next tick, without limit of retries. If sends keep failing for 2000 ms from the first failure, measured with the `nowMs` of the ticks, `onSendResult` returns `STALLED` once, and `:app` does the same as for the keyboard: clear both schedulers and deliver `SendStalled` (D 3.4). It never returns `GIVE_UP` or `RECOVERED`: the next good report always carries the whole truth.
- `releaseAll()` drops pending changes, sets neutral and returns the neutral report to send now. If that fails, the rule above resends it. `clear()` forgets everything without sending.

## 4. One new pairing for the controller

Windows learns the descriptor when it pairs and is not expected to read it again on reconnecting (D 3.2; the same behaviour is [reported by device makers](https://devzone.nordicsemi.com/f/nordic-q-a/124385/)). So a laptop paired with an older version of the app knows only keyboard and mouse.

- `Prefs.padLaptops`: address → version of the descriptor it paired with (`HidDescriptor.VERSION`, now 2; laptops from before are simply missing). `:app` writes it when `BOND_BONDED` arrives while `ConnState.registered`, and removes the address on `BOND_NONE`. "Not in the list" means missing or with an older version. The reducer does not know about it.
- In Controller mode, CONNECTED to a laptop **not** in the list, the panel "One more step" (texts in section 7) takes the place of the controller. This is evaluated again whenever the mode, the phase or the list changes, because `HostConnected` may arrive before `BOND_BONDED`. If the link drops while the panel is showing, it stays during CONNECTING too, so removing the phone in Windows first does not take the button away; UNREACHABLE has its own Pair again. It has two buttons:
  - **Pair again** → `PairAgainTapped`, which leads to SETUP. Its existing text (`removeFirstName`) says to remove the phone in Windows and then tap Connect. Controller mode is kept, so the controller opens when pairing ends.
  - **I already did this** → adds the laptop to the list and opens the controller. It covers pairings for which Android reports no bond change, and leaves no dead end. If it was tapped by mistake, "How to use it in games" also has a Pair again button (6.3).
- The keyboard/controller switch stays usable on this panel. Going back to Keyboard needs nothing.
- A person who installs the app and pairs for the first time with this version never sees the panel.

## 5. Modes

- `Mode { KEYBOARD, CONTROLLER }`, saved in `Prefs.mode`, default KEYBOARD. The app opens in the last mode used.
- **Choosing**: a two-part switch, keyboard icon | controller icon, in the status bar in every phase, so the mode can be chosen before or after connecting. The controller screen has no status bar; there a keyboard button returns.
- **Switching**: first `InputSession.releaseAll()` or `ControllerSession.releaseAll()` for the mode being left, then change the screen. The connection is not touched. On entering Controller, hide the phone keyboard and send one neutral report.
- On entering Keyboard while CONNECTED, focus `KeyCaptureView` and show the phone keyboard. In Controller mode the phone keyboard is never shown: not on connecting, nor on regaining focus.
- Only the current mode's session gets input. Focus loss, `onPause`, `Stopped` and disconnecting release both.
- While in Keyboard mode the laptop still lists a controller, always neutral. Harmless, but a game may show controller hints **[device]**.
- **Orientation**: `SENSOR_LANDSCAPE` when the mode is CONTROLLER, the laptop wanted (`target ?: remembered`) is in `padLaptops`, and the phase is STARTING, CONNECTING, UNREACHABLE or CONNECTED; otherwise the normal setting. So neither losing the link mid-game nor coming back to the app turns the screen, and a laptop that still needs the panel of section 4 never turns it sideways first.
- In CONNECTED with the controller showing: full screen, system bars hidden and shown for a moment by a swipe; content inside the display cutout's safe area; gesture exclusion on both side edges. Back needs a second press within 2 s, as in D 7. Screen on: as D 3.1.

## 6. Controller screen

### 6.1 Layout
Sizes in dp for a safe area of `W × H`. `k = min(W/640, H/360)`, at most 1.35. Every size, and every offset from an edge or from the centre, is multiplied by `k`. If `360·k < H`, the block is centred vertically. Below, `R` = from the right edge, `C` = from the centre line; `y` from the top of the block.

| Control | Position (centre) | Drawn | Touch area |
|---|---|---|---|
| LT, LB | x 60 and 156, y 36 | 88 × 48 | the same |
| RB, RT | R 156 and R 60, y 36 | 88 × 48 | the same |
| Keyboard button, ⋮ | C −28 and C +28, y 36 | 48 × 48 | the same |
| View, Guide, Menu | C −64, C, C +64, y 100 | radius 24 | radius 28 |
| Left stick | x 112, y 150 | radius 64 | x 16..200, y 76..232 |
| A, B, X, Y | group at R 112, y 150; each 46 from it: A down, B right, X left, Y up | radius 28 | radius 40 each; group 86 |
| D-pad | x 236, y 270 | radius 60 | radius 72 |
| Right stick | R 236, y 270 | radius 64 | radius 76 |
| L3, R3 | x 56 and R 56, y 262 | radius 24 | radius 28 |

A, B, X, Y in green, red, blue and yellow, always with their letter. Guide is a house icon; no Xbox logo or name. Pressed controls light up in the accent colour and a stick's knob follows the finger. If two touch areas overlap, the first of this order wins: buttons, A/B/X/Y group, D-pad, sticks.

### 6.2 Touch
Each finger belongs to the control it lands on until it lifts. Any number of fingers, one per stick and D-pad; a second one there is ignored. A finger that lands on nothing is ignored until it lifts. As in D 6, every limit below **includes its exact value**. All distances are multiplied by `k`.
- **Buttons, LB, RB, LT, RT, L3, R3**: pressed from touch to lift, also if the finger slides off. Triggers are all or nothing.
- **A/B/X/Y**: the pressed ones are all those with the finger within 40. Between two neighbours, both are pressed. Sliding from one to another changes the buttons without lifting.
- **D-pad**: nothing up to 12 from the centre; outside it, the nearest of 8 directions, changing as the finger slides, also beyond the edge. A direction boundary belongs to the clockwise side.
- **Sticks**: the stick's centre is **where the finger lands**, so nothing moves on touch. Near an edge of the safe area the centre is moved inwards just enough for 56 to fit, so full strength is always within reach; only there does the touch itself already move the stick. With `r = distance / (56·k)`: `r ≤ 0.08` gives 0; else strength `min(1, (r − 0.08) / 0.92)` in the finger's direction, times 32767, rounded to nearest. Full strength is kept while the finger is further away. Lifting centres it.
- **Stick click by double tap**: a touch of at most 200 ms that never left `r ≤ 0.08`, followed by another touch on the same stick within 250 ms of its lift, presses L3 (or R3) until that second touch lifts. The stick moves normally meanwhile. This allows running in games that need both.
- `CANCEL`, `releaseAll()`, a new `layout` and any `onConnected`: everything to neutral, and a pending double tap is forgotten; fingers still down are ignored until they lift.
- **Vibration on press** for every digital input that becomes pressed, and for each new D-pad direction (`performHapticFeedback`, no permission). Can be turned off; default on.

### 6.3 Menu ⋮
Vibration on press, How to use it in games, Change laptop. "How to use it in games" shows help 1 to 4 and a Pair again button, the same as in section 4. Opening it takes the focus, so everything is released.

### 6.4 Accessibility
Every control has a label. Playing by touch is not possible with TalkBack on; the switch, the menu and the panel are.

## 7. On-screen copy

| Key | English | Spanish |
|---|---|---|
| mode switch | Keyboard / Controller | Teclado / Control |
| step title | One more step for the controller | Un paso más para el control |
| step 1 | %1$s doesn't know yet that this phone is also a controller. You only do this once. | %1$s todavía no sabe que este teléfono también es un control. Solo se hace una vez. |
| step 2 | Tap Pair again and follow the steps. | Toca Volver a vincular y sigue los pasos. |
| step buttons | Pair again / I already did this | Volver a vincular / Ya lo hice |
| menu | Vibrate on press / How to use it in games / Change laptop | Vibrar al presionar / Cómo usarlo en juegos / Cambiar laptop |
| help 1 | Windows sees this phone as a generic game controller. | Windows ve este teléfono como un control de juegos genérico. |
| help 2 | In Steam: open Settings > Controller, turn on Steam Input for generic controllers, and set up the buttons the first time. Then start the game from Steam. | En Steam: abre Parámetros > Mando, activa Steam Input para mandos genéricos y configura los botones la primera vez. Luego inicia el juego desde Steam. |
| help 3 | Outside Steam, games that only accept Xbox controllers won't react to it. | Fuera de Steam, los juegos que solo aceptan controles de Xbox no responderán. |
| help 4 | If the laptop doesn't react to the controller at all, pair again. | Si la laptop no responde para nada al control, vuelve a vincular. |
| labels | Left trigger / Right trigger / Left bumper / Right bumper / Left stick / Right stick / Left stick click / Right stick click / Directional pad / View / Menu / Guide / Switch to keyboard | Gatillo izquierdo / Gatillo derecho / Botón superior izquierdo / Botón superior derecho / Palanca izquierda / Palanca derecha / Clic de palanca izquierda / Clic de palanca derecha / Cruceta / Vista / Menú / Guía / Cambiar a teclado |

`%1$s` = the laptop's name. On the controls: A, B, X, Y, LB, RB, LT, RT, L3, R3 in both languages. Steam's menu names must be checked on the laptop **[device]**.

## 8. Code

### 8.1 `:core`
```kotlin
// HidDescriptor: + const val ID_PAD = 3; const val VERSION = 2; BYTES = keyboard, mouse, controller
// Pad.kt
enum class PadButton { A, B, X, Y, LB, RB, VIEW, MENU, L3, R3, GUIDE }           // ordinal = bit
data class PadState(val lx: Int = 0, val ly: Int = 0, val rx: Int = 0, val ry: Int = 0,
  val lt: Boolean = false, val rt: Boolean = false, val hat: Int = 0, val buttons: Int = 0) {
  fun toReport(): ByteArray }                                                     // 13 bytes, axes clamped to ±32767
class PadScheduler {                                                              // hid thread
  fun submit(state: PadState); fun tick(nowMs: Long): OutReport?; fun hasWork(): Boolean
  fun onSendResult(ok: Boolean): SendOutcome                                      // NONE or STALLED; after tick and releaseAll
  fun releaseAll(): OutReport; fun clear(); fun lastReport(): ByteArray }
// PadLayout.kt
enum class PadControl { LT, LB, RB, RT, VIEW, GUIDE, MENU, L3, R3, FACE, DPAD, LEFT_STICK, RIGHT_STICK, KEYBOARD, MORE }
class PadLayout(val width: Float, val height: Float) { val k: Float
  fun center(c: PadControl): Pair<Float, Float>; fun faceCenter(b: PadButton): Pair<Float, Float>
  fun hit(x: Float, y: Float): PadControl? }
// ControllerSession.kt      (main thread; uses TouchEvent of D 8.1)
interface PadSink { fun pad(state: PadState); fun releasePad() }
interface PadUi { fun padChanged(state: PadState); fun pressed() }                // redraw; vibrate on a new digital press
class ControllerSession(sink: PadSink, ui: PadUi) { var layout: PadLayout         // setting it releases everything
  fun onConnected(connected: Boolean); fun onTouch(e: TouchEvent); fun releaseAll() }
```
Input is dropped while not connected. KEYBOARD and MORE are ordinary views drawn above; the session ignores touches on them.

### 8.2 `:app`
- `HidController` implements `PadSink`, owns `PadScheduler` beside `ReportScheduler`, runs both in the same tick, and calls `releaseAll()` / `clear()` on both when disconnecting, unregistering, losing the link and on STALLED from either. GIVE_UP and RECOVERED of `ReportScheduler` still affect only the keyboard and mouse (`InputSession.releaseAll()`), so they never let go of a controller button that the player holds.
- `ControllerView`: draws the controls, turns `MotionEvent` into `TouchEvent` (dp), shows `PadUi`. Fingers going down while others are held arrive as POINTER_DOWN in the same view, so all controls share this one view.
- `MainActivity`: mode switch, orientation, full screen, the "One more step" panel. `Prefs`: `mode`, `padLaptops`, `padVibration`.

## 9. Changes to DESIGN.md v2.1
| Where | Change |
|---|---|
| D 1 | Summary: the app has two modes; this document adds the second |
| D 2.2, 2.4 | Descriptor continues with 3.1 above; `onGetReport` knows ID 3 |
| D 3.4 | `PairAgainTapped` is also valid in CONNECTED and CONNECTING: it emits `Disconnect(target)` first, then does what it does today |
| D 7 | The status bar gets the mode switch, left of the layout chip. The chip shows only in Keyboard mode. "Entering CONNECTED focuses `KeyCaptureView` and shows the keyboard", and showing it again on regaining focus, apply only in Keyboard mode |
| D 9 | Added to out of scope: rumble, partly pressed triggers, moving or resizing controls, several controllers, motion aiming, a laptop program, sending keys from the controller |

## 10. Acceptance criteria
| AC | Criterion | How |
|---|---|---|
| C-1 | Bytes 0-133 of the descriptor are unchanged; the whole parses with balanced collections; report 3 is 13 bytes and ends on a byte boundary | JVM |
| C-2 | `toReport` puts every field where 3.2 says; neutral is 13 zeros; axes never exceed ±32767 | JVM |
| C-3 | `PadScheduler`: a press and release between two ticks still gives at least 32 ms pressed; double taps keep a release between them; a release goes out on time while a stick keeps moving; sticks are never delayed by a waiting button; nothing is sent when nothing changes, except the one repeat | JVM |
| C-4 | A failed send is followed by the current state; 2 s of failures give `STALLED` once; after `releaseAll` the last successful report is neutral | JVM |
| C-5 | `PadLayout`: at 640×360, 800×360, 915×412 and 960×600 every control is inside the area and no two drawn controls overlap | JVM |
| C-6 | Touch follows 6.2, at and on both sides of each limit: two sticks plus two buttons at once, A+B between them, sliding on the D-pad, floating stick centre, full strength in every direction from any landing point, double tap for L3 | JVM |
| C-7 | Random touches: once all fingers are up or cancelled, the state is neutral | JVM |
| C-8 | Switching mode, menu, focus loss and leaving the app release everything in both modes; connecting or regaining focus in Controller mode never shows the phone keyboard; returning to the app in Controller mode with a laptop in `padLaptops` keeps the screen sideways from STARTING to CONNECTED | JVM + build |
| C-9 | "One more step" appears only for a laptop not in `padLaptops`, goes away if `BOND_BONDED` arrives later, and stays if the link drops; both its buttons lead on; Keyboard mode stays available | build + DEV |
| C-10 | All existing tests of D 10 still pass; after updating, Keyboard mode works with the old pairing (test this first, before pairing again) | JVM + DEV |
| C-11 | Windows lists a game controller (`joy.cpl`), and every control moves the right axis or button there | DEV |
| C-12 | Every control is recognised in Steam's controller test, and 10 minutes of one Steam game that supports Xbox controllers pass without a wrong or missing input | DEV |
| C-13 | 10 minutes of play with both thumbs: no stuck input, no system gesture triggered, no annoying delay | DEV |
| C-14 | Texts exist in both languages; labels present; no new permission | review |

## 11. How the QA findings on v1 were resolved
Numbers as in `docs/reviews/DESIGN_CONTROLLER_v1_QA.md`.

| Item | Resolution |
|---|---|
| 1 | As proposed: Pair again comes first, and the panel stays if the link drops (4, 7) |
| 2 | As proposed: from the first successful report with the change (3.3) |
| 3 | As proposed (5, 9, C-8) |
| 4 | Different: the touch is accepted, and the stick's centre moves inwards so that full strength fits. Ignoring a thumb near the edge would feel broken (6.2) |
| 5 | As proposed: radius 40 (6.1) |
| 6, 7, 8 | As proposed (8.2, 6.2, 3.2) |
| 9 | As proposed: version stored, panel evaluated again (4) |
| 10 | As proposed: Pair again inside the help (6.3) |
| 11, 12 | As proposed; a new D-pad direction vibrates (6.2, 10) |

v1.2: reported by development while building v1.1. STARTING was missing from the orientation rule, so returning to the app could turn the screen upright and back; and a laptop awaiting the new pairing could turn it sideways before the panel.
