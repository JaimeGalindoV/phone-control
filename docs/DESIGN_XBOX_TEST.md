# Phone as a real Xbox controller: findings and test app, v1.2

Status: **v1.2 approved by QA on 2026-12-31** for building 0.2.0 (`reviews/DESIGN_XBOX_TEST_v1.2_QA.md`); v1.1 was built as 0.1.0. It corrects the link after Jaime's first device test: section 10 has the diagnosis and the list of changes; section 9 records how the findings on v1 were resolved. Answers Jaime's result of 2026-12-31: Windows and the Eden emulator read the controller of `DESIGN_CONTROLLER.md` v1.2, but its inputs cannot be selected in Steam. Jaime wants a native identity (Xbox, Switch Pro or PlayStation), will not publish the app, and accepts a program on the laptop. References: "C" = `DESIGN_CONTROLLER.md`, "D" = `DESIGN.md`. **[device]** = only provable on real hardware.

## 1. Correction to C 2
C 2 says the phone can only be a generic controller. That holds for the connection the app uses today (classic Bluetooth, `BluetoothHidDevice`): the API has no vendor or product ID. It misses a second way. Over **Bluetooth Low Energy** an app builds the whole HID device itself with a GATT server, including the PnP ID that carries vendor and product.

| Identity | Classic Bluetooth (today) | Bluetooth LE |
|---|---|---|
| **Xbox Series controller**, 045E:0B13 | No: the ID belongs to Android, and changing it needs root | **Possible in principle.** The real one is an LE device, and Windows has a driver for it: ["Bluetooth LE XINPUT compatible input device"](https://www.drivermax.com/Bluetooth-LE-XINPUT-compatible-input-device-Microsoft-BTHLEDevice-00001812-0000-1000-8000-00805f9b34fb-Dev-VID-02045e-PID-0b13-10_0_19041_3031-2023-05-08-4578644-driver.htm). It gives XInput to every game, not only in Steam |
| PlayStation 4 or 5 | No, same reason | Not worth trying: the real ones are classic devices with feature reports and checksums that programs check, and DS4Windows would still be needed |
| Switch Pro | No, same reason | No: a classic device whose own command exchange starts it |

**DS4Windows does not help with today's app**: it accepts controllers by a fixed list of vendor and product IDs ([its documentation](https://schmaldeo.github.io/DS4WindowsDocs/docs/supported-controllers/_print)), and the phone cannot have one of them over classic Bluetooth.

Evidence that Xbox over LE works:
- An ESP32 board that does exactly this (PnP ID 045E:0B13, the same report map) gets Microsoft's XInput driver on Windows 11 ([report](https://github.com/OpenstreamCo/OpenStreamMultiSeat/pull/136), [library](https://github.com/Mystfit/ESP32-BLE-CompositeHID)).
- Android apps can be an LE HID device without root ([library](https://github.com/kshoji/BLE-HID-Peripheral-for-Android)). In the Android source read (an older version), only reading other devices' HID is restricted, not offering one.

Not known: whether Android 17 on the Honor allows it, whether Windows takes the PnP ID from the phone, how it lives with the classic pairing of the same phone, and the delay. No source was found that proves the two halves together on a phone. A project with this exact aim, [ble-xbox-pad](https://github.com/a01316125aa/ble-xbox-pad), could not be read (fetch limit). So it is **tested first with a small separate app**, before changing the real one.

## 2. Is it only a Steam setting?
Possibly. Steam needs a button map for a controller whose ID it does not know. To try with the present app, no build needed:
1. Steam > Settings > Controller, with the phone connected in Controller mode. Is it listed? Turn on Steam Input for generic controllers if there is such a switch.
2. In Big Picture: Menu > Settings > Controller > Setup Device Inputs.
3. If it is not listed, or its inputs do nothing: close Steam and look in `config\config.vdf`, in Steam's folder, for `controller_blacklist` and `SDL_GamepadBind`. Emptying those values has [fixed this for others](https://steamcommunity.com/discussions/forum/1/3839928078008797204/). Keep a copy of the file first, and **put it back if nothing improves**: emptying `SDL_GamepadBind` also removes the button setups of other controllers.

The triggers rest at 0 rather than at the centre, which may confuse a setup screen. Do not change the app for that yet.

## 3. Plan
1. **Test app** (section 4). For Jaime it costs installing it, pairing the phone and, afterwards, probably pairing it again with the real app.
2. By its result (section 6): put the Xbox connection into the real app, or go to 3.
3. **Fallback without building anything: [x360ce](https://x360ce.com/) 4** on the laptop. It turns the present generic controller into a virtual Xbox 360 controller. It is maintained (4.34.14, December 2026), signed, and installs the ViGEmBus driver, which is [retired but keeps working](https://docs.nefarius.at/projects/ViGEm/End-of-Life/). It must stay open while playing. If a game reacts twice, it is seeing both the generic and the virtual controller; x360ce's optional HidHide step hides the generic one. Jaime can try it at any time, also before the test app.

| Laptop way | Works with today's app | To install | Verdict |
|---|---|---|---|
| Steam's own setup | Yes, if section 2 helps | Nothing | Try first |
| x360ce 4 | Yes | Program + ViGEmBus | **Recommended fallback** |
| DS4Windows | No | Program + ViGEmBus | Discarded |
| Own program | After writing it | Program + a virtual controller driver | Only if x360ce fails |
| Wi-Fi apps such as [PhonePad](https://phonepad.dynshift.com/) | Replaces our app | Program | Not needed |

## 4. The test app
Its own small app so that the working one is not touched: Gradle module `:xboxtest`, applicationId `com.btkeytrackpad.xboxtest`, name "Xbox test" / "Prueba Xbox", same minimum version, only the four permissions of D 1. It reuses `:core` (`PadState`, `PadLayout`, `ControllerSession`, `PadScheduler`) and `ControllerView`, copied or moved to a shared module as development prefers, without changing their behaviour in the real app.

### 4.1 Services, added in this order, each after `onServiceAdded` of the previous one
| Service | Characteristic | Properties / permission | Value |
|---|---|---|---|
| 1812 HID | 2A4A HID information | read / encrypted | `11 01 00 01` |
| | 2A4B report map | read / encrypted | 4.2 |
| | 2A4E protocol mode | read, write without response / encrypted | `01` |
| | 2A4C control point | write without response / encrypted | ignored |
| | 2A4D input report | read, notify / encrypted | last report, 4.3 |
| | – 2902 | read, write / encrypted | subscription |
| | – 2908 | read / encrypted | `01 01` |
| | 2A4D output report | read, write, write without response / encrypted | 8 bytes, only noted in the log (rumble) |
| | – 2908 | read / encrypted | `03 02` |
| 180A device information | 2A50 PnP ID | read / open | `02 5E 04 13 0B 09 05` (USB source, 045E, 0B13, version 0509) |
| 180F battery | 2A19 level | read, notify / encrypted, with 2902 | the phone's battery, 0..100 |

- No manufacturer or serial text. The visible name stays the phone's own.
- Reads honour `offset`: the map (283 bytes) is longer than one packet. `offset == size` answers empty; beyond it, `GATT_INVALID_OFFSET`. Every request that asks for a response gets one. Prepared writes are refused (`GATT_REQUEST_NOT_SUPPORTED`).

### 4.2 Report map (283 bytes, Xbox Series controller as published in the ESP32 library)
```
05 01 09 05 A1 01 85 01 09 01 A1 00 09 30 09 31 15 00 27 FF FF 00 00 95
02 75 10 81 02 C0 09 01 A1 00 09 32 09 35 15 00 27 FF FF 00 00 95 02 75
10 81 02 C0 05 02 09 C5 15 00 26 FF 03 95 01 75 0A 81 02 15 00 25 00 75
06 95 01 81 03 05 02 09 C4 15 00 26 FF 03 95 01 75 0A 81 02 15 00 25 00
75 06 95 01 81 03 05 01 09 39 15 01 25 08 35 00 46 3B 01 66 14 00 75 04
95 01 81 42 75 04 95 01 15 00 25 00 35 00 45 00 65 00 81 03 05 09 19 01
29 0F 15 00 25 01 75 01 95 0F 81 02 15 00 25 00 75 01 95 01 81 03 05 0C
0A B2 00 15 00 25 01 95 01 75 01 81 02 15 00 25 00 75 07 95 01 81 03 05
0F 09 21 85 03 A1 02 09 97 15 00 25 01 75 04 95 01 91 02 15 00 25 00 75
04 95 01 91 03 09 70 15 00 25 64 75 08 95 04 91 02 09 50 66 01 10 55 0E
15 00 26 FF 00 75 08 95 01 91 02 09 A7 15 00 26 FF 00 75 08 95 01 91 02
65 00 55 00 09 7C 15 00 26 FF 00 75 08 95 01 91 02 C0 C0
```
Input report 1 is 16 bytes, output report 3 is 8 bytes.

### 4.3 Input report from `PadState` (ID not included)
| Byte | Content |
|---|---|
| 0-7 | lx, ly, rx, ry: `value + 32768`, unsigned 16 bit, little-endian; right and down grow |
| 8-9, 10-11 | LT, RT: 0 or 1023 |
| 12 | hat, 0..8 as in C 3.2 |
| 13-14 | bits: A 0, B 1, X 3, Y 4, LB 6, RB 7, View 10, Menu 11, Guide 12, L3 13, R3 14 |
| 15 | Share: always 0 |

Neutral: `00 80 00 80 00 80 00 80 00 00 00 00 00 00 00 00`. It is a pure function in `:core`, `XboxReport.of(state): ByteArray`.

### 4.4 Advertising and connection
- Needs `isMultipleAdvertisementSupported` and a non-null `bluetoothLeAdvertiser`; if not, say so (result R3).
- Advertise after all services are added: connectable, low latency, high power, no time limit. Data: service 1812 only. Scan response: the phone's name. If that fails with `ADVERTISE_FAILED_DATA_TOO_LARGE`, the name does not fit: try once more without a scan response and say so in the list. Never ask for classic visibility.
- **Which device is the laptop**: the server also hears about the phone's other LE links, such as a watch. A connected device becomes the laptop only when it reads or writes any attribute of the HID service (a request refused for lack of encryption does not reach the app and does not count), or when it connects bonded and with a stored subscription. Only then: stop advertising and show "laptop connected". **Do not call `gattServer.connect`** (section 10). While there is a laptop, the HID requests of any other device are answered with `GATT_FAILURE`. Everything below, including `STALLED` and closing, acts only on the laptop; other devices are never connected, cancelled or shown. Advertising starts again when the laptop leaves.
- **Keep link** is a switch on the list, off by default and saved. Only when it is on, `gattServer.connect(device, true)` is called once per connection, after the laptop is bonded. `autoConnect` is `true`, never `false`. It is a second try without another build, in case Android drops the link by itself.
- **Answer first**: the response to the request that makes a device the laptop goes out before anything else that follows from it (stopping advertising, `connect`).
- **Every request that needs a response gets exactly one**, also when handling it throws: then `GATT_FAILURE`, and an event with the exception's class name. `IllegalStateException` is caught wherever `SecurityException` is (QA finding X-01).
- Reading encrypted values makes Windows start the pairing; Android shows its own dialog.
- **Subscription**: 2902 of the input report written with `01 00` stores it for that address; `00 00` deletes it, and so does `BOND_NONE`. Windows need not write it again after reconnecting to a bonded phone, so it is restored when that bonded device connects. **Ready to send** = laptop connected, bonded and subscribed; before that nothing goes to the scheduler, and on becoming ready one neutral report goes out.
- **Sending**: `PadScheduler` as in C 3.3. Its report format becomes a constructor parameter, a function from `PadState` to bytes, whose default is today's `toReport`; neutral and all comparisons use that same function. The test app passes `XboxReport.of`.
- **One notification in flight**: a tick asks the scheduler for a report only when none is in flight. `onNotificationSent` ends it and its status goes to `onSendResult`. A refusal by `notifyCharacteristicChanged` counts as failed at once; no callback within 500 ms counts as failed too and adds one to `expired`. While `expired` is above 0, the next callback only lowers it and counts for nothing else, so a late one is never taken for the next report. If that callback was really lost, sends keep failing and `STALLED` recovers the link. On API 33+ use the call that takes the value.
- **Releasing with one in flight**: `releaseAll()` must not reach the scheduler then, because the older report's callback would mark neutral as arrived. Only note that a release is pending, and keep later input behind it in order. When the callback or the timeout comes: first give that result to `onSendResult`, then call `releaseAll()`, send neutral as the new one in flight, and then pass on the input that waited. This holds for every release: the keyboard button, focus loss, `onPause` and `onStop`. It lives in one class, `NotifyGate`, in `:core`, with time as a parameter.
- `STALLED`: clear the scheduler, `NotifyGate` and `expired`, `cancelConnection` on the laptop, then advertise again. Any disconnection clears the same three.
- `onStart` opens the server. `onStop` releases as above, waits at most 100 ms in total for neutral to be confirmed, then cancels the laptop's connection, stops advertising and closes the server. The screen stays on meanwhile.
- **One activity**, with the same `configChanges` as the real app's. The list and the controller are two views of it, so turning the screen never recreates it, never calls `onStop` and never touches the server.
- The real app must be closed: only one of the two is used at a time.

### 4.5 Screen
Portrait: a list of checks, **Show controller** and **Copy report**. Show controller opens the screen of C 6 in landscape, without its ⋮ and with its keyboard button returning to the list.

The list, each line pending / OK / failed with its code and the seconds since start: LE available; each service added; advertising; laptop connected; paired; PnP ID read; report map read (with the bytes offered from the last offset and the MTU, or "MTU unknown": the app cannot know that it was read to its end, so it no longer says so); subscribed; reports sent and failed; reports per second; average and worst time until **Android** took a report (labelled so: it is not the delay to the laptop); late callbacks; rumble received. **Trace**: one event for each connection and disconnection (with `status`), each MTU change, each bond change, and each GATT request: read or write, the characteristic or descriptor (`2A4B`, `2A4D in 2902`...), offset, the status answered, the bytes offered and what `sendResponse` returned. Devices appear only as A, B, C in order of appearance. Equal consecutive events become one with a count. The first 200 events after each opening of the server are kept, and then the newest 100. The first line says whether Keep link is on.

**Show controller** is disabled, with "Available when the laptop is ready" under it, until the laptop is ready (4.4). If that is lost while the controller is showing, the line "The laptop is not receiving" appears at its top, and goes when it is ready again. Before, the controls were drawn but did nothing, without a reason.

The report also has the `instanceId` of every characteristic, for each time the server was opened: if they change, a failed reconnection may come from Windows remembering the old ones. **Copy report** puts the list, phone model, Android version and app version on the clipboard. It has no addresses, names or typed text.

Texts in English and Spanish as always. The steps of section 5 are shown under the list until the laptop connects.

## 5. Test with the phone and the laptop
Pairing over LE may replace or disturb the present pairing for keyboard and mouse. That is recovered by removing the phone in Windows and pairing with the real app again.
1. Close the real app. In Windows, remove the phone; in the phone's Bluetooth settings, forget the laptop.
2. **Leave the phone's Bluetooth settings**: while they are open, Windows may also find the phone as a classic device. Open Xbox test. In Windows: Add device > Bluetooth, choose the phone and accept the code on both. If Windows says it is paired but "laptop connected" stays pending for 30 seconds, it took the classic one: remove the phone in Windows and try again, up to twice.
3. Device Manager: is there "Bluetooth LE XINPUT compatible input device"? In Steam > Settings > Controller, does it appear as an Xbox controller?
4. Show controller: test every control in Steam's controller test, circle a stick quickly for 10 seconds and let go (the laptop must stop at once), then play 10 minutes. Does the stick lag more and more?
5. Leave the app and return, then turn the laptop's Bluetooth off and on: does it reconnect by itself?
6. Open the real app: does keyboard and mouse still connect? If not, pair it again and look whether Xbox test still works afterwards.
7. Copy report, and send it with the answers.

## 6. What each result leads to
| Result | Next |
|---|---|
| R1: steps 3 to 5 work, reconnecting included | Design the Xbox connection into the real app as the Controller mode, replacing report 3. How the two connections are switched depends on step 6 |
| R2: it pairs and works, but as a generic controller | Compare the report and Windows' hardware IDs once; if the PnP ID does not arrive, x360ce |
| R3: LE is not offered, a service is refused, or Windows cannot find or pair the phone after two tries | x360ce |
| R4: works, but a delay, growing lag or lost inputs spoil playing | x360ce, unless the report shows a cause we can fix |
| R5: works, but Windows cannot keep both pairings | Jaime decides between one pairing at a time in the app and x360ce |
| R6: anything else. For example: the XInput driver is there but no input arrives or a control is wrong; Device Manager shows an error; it does not reconnect; Windows sees it but Steam does not | Jaime sends the report, **one** corrected test build is made from it, and if that does not give R1, x360ce |

If several apply, the first of R3, R6, R2, R4, R5, R1 that fits decides.

## 7. Acceptance criteria
| AC | Criterion | How |
|---|---|---|
| X-1 | The map is the 283 bytes of 4.2, parses with balanced collections, input 16 and output 8 bytes | JVM |
| X-2 | `XboxReport.of` puts every field where 4.3 says, at both ends and at rest | JVM |
| X-3 | Services, permissions, values and order of 4.1; the map can be read in pieces of any size | build (fake GATT server) |
| X-4 | One notification in flight; refusal, failed status and 500 ms without callback count as failures; a late callback does not count for the next report. With a button held and a report in flight, a release ends with neutral sent and confirmed after it, for success, failure and timeout of the older one, and input made meanwhile goes out after neutral | JVM |
| X-5 | The subscription is restored for a bonded laptop, and deleted by `00 00` and with its bond; nothing is sent before bonding | build |
| X-6 | The copied report has no address, device name or typed text | review |
| X-7 | The real app's code behaves as before: all its tests pass, and its APK has no new service or permission | JVM + build |
| X-8 | Section 5, steps 2 to 7 | DEV |
| X-9 | With another device connected first, and one connecting later, advertising goes on until the laptop uses the HID service; `cancelConnection` is never called on the other device, nor `connect` with Keep link on | build |
| X-10 | Show controller, turning the phone and returning to the list keep the same activity and server, without `onStop` | build |
| X-11 | A phone name that does not fit: advertises without it and says so | build |
| X-13 | With Keep link off, `connect` is never called, in a complete walk: connect, bond, read everything, subscribe, send, drop, reconnect. With it on, once per connection, after bonding, with `autoConnect` true | build |
| X-14 | Each request that needs a response gets exactly one, also when its handling throws; the first HID one is answered before `stopAdvertising` and `connect` | build |
| X-15 | The trace shows each request with its answer, in order, and no address or name | build |
| X-16 | Show controller follows ready, and the line on the controller too | build |
| X-12 | `PadScheduler` with `XboxReport.of` passes the same scheduler tests as with its default | JVM |

## 8. Not in this version
Rumble, the Share button, a laptop program of our own, PlayStation or Switch identities, and changes to the real app.

## 9. QA findings on v1
Review: `reviews/DESIGN_XBOX_TEST_v1_QA.md`. All 13 accepted.

| # | Where |
|---|---|
| 1, 11 | 4.4 one in flight and releasing, `NotifyGate`; X-4 |
| 2 | 4.4 which device is the laptop; X-9. Any use of the HID service counts, not only 2902 |
| 3 | 4.4 one activity; X-10 |
| 4 | 6, R6 and the order between results |
| 5 | 4.5 label and reports per second; 5, step 4; R4 |
| 6 | 4.4 advertising; X-11 |
| 7 | 4.4 subscription; X-5 |
| 8 | 5, step 2 |
| 9 | 4.4 sending; X-12 |
| 10 | 4.5 `instanceId` |
| 12, 13 | 3 and 2 |

## 10. First device test (0.1.0, Honor MTN-NX3, Android 17) and v1.2
**What the report shows.** The phone offers the services, Windows finds it, pairs, and reads the Xbox PnP ID. So most of the doubts of section 1 are answered well. But Windows never subscribed, so nothing could be sent, and the controller on the screen did not react. Whether Steam sees it is still not known.

**Where it stops.** The two connections that nobody closed ended 30.4 s and 30.3 s after the laptop's first HID request (48.4 to 78.8 s, 96.3 to 126.6 s). 30 seconds is the time Bluetooth gives a GATT request to be answered before the link is dropped. So one answer very probably never reached the laptop, although the app answers all of them. ("Report map" pending proves little: 0.1.0 supposed an MTU of 23 when Android had not told it.)

**Probable cause: an error in this design.** v1.1 told the app to call `gattServer.connect(device, false)` as soon as the laptop made its first HID request.
- In [Android's source](https://android.googlesource.com/platform/system/bt/+/0e42408b91f9581f0177ce86fd1074fb825bad2b/btif/src/btif_gatt_server.cc) (an older version), a direct connection without a stated transport to a device that has both kinds of Bluetooth, as a laptop does, goes over **classic** Bluetooth, not LE. That opens a second link to the same laptop.
- Android's `GattService` (an older version too) chooses the link for an answer **by address only**. With two links, the answer can go out on the wrong one, and the laptop waits its 30 seconds.

This fits every line of the report, but it is not proven: Android 17's own source was not read, and 0.1.0 does not log single requests. That is why v1.2 also adds the trace.

**Changes** (agreed with QA's own diagnosis): no `connect`; answer first; the Keep link switch as a second try; the map line says only what is known; one answer for every request, whatever happens; the trace; Show controller only when it can work; criteria X-13 to X-16. Services, map, PnP ID, reports and `NotifyGate` do not change.

**Next.** This is R6, so 0.2.0 is **the one corrected build**. Repeat section 5 from step 1: removing the phone in Windows and the laptop in the phone is needed, because Windows may have kept the failed attempt. If "laptop subscribed" is not reached within a minute, copy the report, turn Keep link on, and repeat from step 1 once. If neither works, x360ce.
