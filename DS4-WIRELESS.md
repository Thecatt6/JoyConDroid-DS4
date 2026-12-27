# Experimental native DS4 → JoyConDroid → Switch bridge

## Architecture (2026-12-19)

The old raw L2CAP source transport is retained as historical source/test code,
but is no longer started by the DS4 option. Pair the DS4 normally in Android
settings; feed its Android InputDevice events into the existing Nintendo
Pro Controller state and unchanged Nintendo HID descriptor/report engine.

The A53-specific v4 dynamic RAM-overlay patch allows simultaneous Android
HID Host and HID Device. The generic HID Probe demonstrated both links and
successful input delivery to a Galaxy Tab A9+ after refreshing the tablet–phone
pairing (the old descriptor was cached). This is not a real Switch test.

## Protocol cross-check

- Nintendo uses Bluetooth Classic HID (L2CAP control / interrupt 0x11/0x13).
  Android BluetoothHidDevice handles the transport; the app passes report
  IDs separately from the report payload.
- ControllerType.PRO_CONTROLLER supplies the Nintendo HID descriptor, name,
  controller type 0x03 and Pro Controller SPI EEPROM resource.
- InputHandler sends a lightweight 0x3f handshake then periodic 0x30
  reports (48-byte payload, 12-bit sticks, button bits, battery and IMU fields).
- OutputHandler consumes 0x01 rumble/subcommand reports and 0x10 rumble-only
  reports. SubCommand handlers cover device information 0x02, mode 0x03,
  SPI read 0x10, player lights 0x30, IMU enable 0x40 and vibration 0x48.
  Subcommand replies use 0x21 (48-byte payload).
- Companion sets the Bluetooth class of device to allow Switch pairing.
  The phone's real Bluetooth MAC is still needed in JoyConDroid settings
  for the Nintendo device-information handshake; this is not a receiver MAC.

Sources:
- https://github.com/dekuNukem/Nintendo_Switch_Reverse_Engineering/blob/master/bluetooth_hid_notes.md
- https://github.com/dekuNukem/Nintendo_Switch_Reverse_Engineering/blob/master/bluetooth_hid_subcommands_notes.md
- https://github.com/TeamJCD/JoyConDroidDocs/blob/main/guides/connecting-to-your-switch.md
- https://github.com/TeamJCD/JoyConDroidDocs/blob/main/other-guides/joy-con-droid-companion.md
- https://developer.android.com/reference/android/bluetooth/BluetoothHidDevice

## Build and tests

    ./gradlew :app:assembleDebug -x checkstyle
    bash tools/ds4-smoke-test.sh

The "DS4 debug APK" workflow builds the same APK for every pull request and
publishes it as an artifact. Its signing key is kept in the Actions cache; if
that expires, the next APK installs only after uninstalling the old one.

The smoke script checks raw fixtures (historical), native button/axis/neutral
fixtures, and the actual compiled Nintendo 0x30 encoder when app classes exist.
It does not emulate a full Switch negotiation or test real Bluetooth.

## Device test

1. Keep Companion and the verified v4 dynamic RAM overlay active on the tested
   A536BXXSPGZK2 firmware. Do not run HID Probe and JoyConDroid at the same time.
2. Pair DS4 in phone settings, keep it connected. In JoyConDroid choose
   Pro Controller / DualShock 4 wireless (native HID, v4 experimental),
   select the bonded DS4 and the desired mapping.
3. Save the phone MAC, not the tablet or controller MAC, in JoyConDroid.
4. When a Switch is available, open Change Grip/Order and follow the original
   JoyConDroid pairing flow. V4 routes unsolicited incoming HID based on
   the native HIDD peer record; its first-pairing lifecycle is still unverified.
   The service requests outgoing HID on a Nintendo Switch bond / known peer.
5. Keep the Activity visible, or turn on background input (see below); move both sticks, press and release buttons,
   check D-pad, triggers and disconnect/reconnect. Logs:
   adb logcat -s JCD-NativeDs4 BluetoothControllerService

## Background and screen off

Android gives gamepad events only to the window in front, and none with the
screen off, where each DS4 button also wakes the phone. The "Background and
screen off" button on the DS4 screen therefore reads the controller another way:

- The service starts `Ds4RootReader` from the app's own APK as root
  (`su`, `app_process`). It opens the DS4 nodes in `/dev/input` and takes them
  exclusively (EVIOCGRAB), so the DS4 no longer controls or wakes the phone.
  JoyConDroid needs root for this: KernelSU > Superuser.
- Motion, battery, vibration and RGB still use Android's InputDevice APIs, now
  from the foreground service. Whether Samsung keeps them working with the
  screen off is not verified.
- A partial wake lock keeps the CPU on for the whole DS4 session while
  background input is on, including while the DS4 is still connecting.
  This uses battery: use "Stop DS4" on the DS4 screen to disconnect when done
  (the notification channel is silent by design and may not be tappable).

The reader ends, and Android gets the DS4 back, when the button is turned off,
on "Stop DS4", and when the service or the app process ends. If root is refused
or the reader fails, the setting turns itself off and the status line says why.
A DS4 that connects is taken after half a second with no button down; until
then, its buttons still reach Android.

Pairing the receiver again still needs the DS4 screen open. After a Nintendo
Switch disconnects, JoyConDroid removes its pairing as before, so background
input does not reconnect it by itself.

If background input still does not work, grant JoyConDroid root in
KernelSU > Superuser *before* pressing the button (and answer the prompt if
one appears), then open "DS4 feedback / report rate" > "Root/background
diagnostics". It shows the status line, the result of `su -c id`, and the
Companion files `/dev/btlinkmode` and `/dev/btaddr`. The same values are in
the log. Logs: `adb logcat -s JCD-NativeDs4 JCD-DS4-IO`.

The Switch link can drop when a HID report lands while the Bluetooth link is
renegotiating Sniff Mode. JoyConDroid therefore holds reports for 75 ms after
a link-mode change; the mode comes from `/dev/btlinkmode` (0=Active, 1=Hold,
2=Sniff, 3=Park), read directly in Java when `libjoycondroid_jni.so` is absent
(the module copies that library into the app at boot, so after installing an
APK update it is missing until the next reboot). If `/dev/btlinkmode` stays
empty on this phone, the Mode-Change hook found no target in Samsung's
Bluetooth library and the guard cannot run; lowering the report rate to
15 or 30/s in the diagnostics menu is the remaining lever.

The reader was tested with synthetic events over pipes, not yet on a
phone. Logs: `adb logcat -s JCD-NativeDs4 JCD-DS4-IO`.

## Collecting logs on the phone (Termux / LogFox, no PC)

`tools/collect-ds4-logs.sh` gathers everything used to diagnose the DS4
link (app tags `JCD-NativeDs4`, `JCD-DS4-IO`, `JCD-DS4-BOOT`,
`BluetoothControllerService`, the Android Bluetooth/HID keyword scan,
`dumpsys input`, `getevent -lp`, the patch module status and
`/dev/btlinkmode`/`/dev/btaddr`) into one text file:

```sh
# in Termux, as root:
tsu
sh /data/data/com.termux/files/home/collect-ds4-logs.sh watch   # clear, reproduce for 60 s, collect
# or, right after the fault happened:
sh /data/data/com.termux/files/home/collect-ds4-logs.sh
```

LogFox works too: allow root, filter by tag `JCD-NativeDs4`, reproduce the
fault, then save/share the log. With the logs, note the exact time of the
fault, whether background input was on, and whether the Switch was connected.

## DS4 disconnects and cannot reconnect to the phone

This is what stock Android does when the v4 overlay is **not** loaded:
registering a HID Device app disables HID Host, which drops a connected DS4,
and every later PS press is rejected because HID Device does not accept
gamepads. The registration belongs to the foreground service, so leaving the
screen is not enough; only releasing it gives the controller back.

The app now detects this and releases HID Device by itself:

- If `/dev/btlib64/libbluetooth_jni_orig.so` is readable and contains the exact
  unpatched A53 code, HID Device is not registered at all.
- Otherwise it is released when the DS4 is dropped by the registration, or
  links up briefly twice in a row without ever reaching HID Host.

Then, on the supported A53, it asks the patch module (0.2.0 or newer) to put the
patch back. **Bluetooth restarts, not the phone**; press PS once afterwards.
This needs root for JoyConDroid (KernelSU > Superuser) and runs one fixed
command, at most once per session unless "Repair now" is pressed. Without root
the module still repairs at every boot and soft reboot, and from its Action
button in KernelSU.

If the repair fails, the status line gives the reason and HID Device stays
released: PS reconnects the DS4 to the phone, "Resume DS4 input" shows details.
With an older build, force-stop JoyConDroid in Android settings, then press PS.

    adb shell 'su -c "sh /data/adb/modules/jcd_ds4_dual_role_a53/jcd-overlay.sh status"'
    adb shell 'su -c "cat /data/adb/modules/jcd_ds4_dual_role_a53/last-boot.log"'

Returning to the DS4 screen (for example from Bluetooth settings) keeps the
existing HID Device registration instead of releasing and repeating it.
This detection was verified against a model of the AOSP 16 stack, not yet on
the phone.

Intermittent failures ("works perfectly, then not at all") are usually state,
not a broken controller. Collect logs in both states (see the Termux/LogFox
section) and compare the module status (`loaded by Bluetooth=yes/no`). The
usual gates are: the patch is not loaded in the Bluetooth process this boot;
PS was pressed while HID Device was registered without the patch; the Switch
was already connected when the drop was detected, in which case the guard
only warns and does not release HID Device; or the app process was killed and
the sticky service restarted (the saved DS4 session is restored now, instead
of silently losing DS4 mode). Automatic HID Host reconnect requests while the
DS4 screen captures no longer stop after three tries.

Excessive input delay has its own suspects. First check the rate actually
in use: "Root/background diagnostics" shows `Reports/s`, and 15/s alone adds
up to 66 ms of quantization (set it back to 60 in the same menu). The
link-mode guard now only holds reports around transitions to/from Sniff,
and suspends itself when the published mode flaps — `/dev/btlinkmode`
carries no link handle, so DS4 link changes look like Switch ones; each hold
is logged as "Skipping report, link mode unsettled", so `grep -c` on the
collected log counts them. In background mode, reports are absolute state:
only the newest queued report is applied, so a busy main thread cannot build
up a replay backlog. If the delay is also present in the foreground with the
rate at 60/s and few skipped reports, capture logs during play and compare.

Resume itself sends no Bluetooth disconnect. If its "Press PS or connect the
paired DS4" message appears, the DS4 was already gone before the tap. If the
DS4 was still connected and drops only at the tap, the cause is a different
one: collect `adb logcat -s JCD-NativeDs4 JCD-DS4-IO JCD-DS4-BOOT`.

## Remaining limitations

- No actual Switch handshake tested; the v4 dynamic overlay is firmware-specific,
  temporary, and must be applied again after reboot. Initial inbound connection
  before the HIDD peer has been selected may still require an additional fix.
- Native input mode uses Sony InputDevice identification; Android does not
  publicly associate every InputDevice with the Bluetooth MAC. Test one DS4 at
  a time. Without background input: foreground only; reset on focus loss,
  background and source removal.
- Native input covers buttons, D-pad and sticks/triggers. API 31+ device
  peripherals now request DS4 vibration, RGB lights, battery and input-device
  accelerometer/gyro (no phone sensor/vibrator fallback). Actual availability
  depends on Samsung's InputDevice implementation. IMU uses the latest sample
  repeated three times in standard mode, not motion-fidelity-equivalent to a
  real Pro Controller; quaternion mode and physical axis calibration remain
  unverified. RGB maps Nintendo player light to a color, not a Nintendo RGB
  command. Motor order is best-effort; rumble is an amplitude approximation.
  Touchpad events reaching the foreground activity are consumed, but the
  system cursor/global actions cannot be fully suppressed by this bridge.
- Reacquire input automatically on Android device addition. Up to three
  optional HID Host reconnect requests use the selected bonded address if
  the hidden method is accessible; no pairing reset, security-policy change
  or raw socket. Android 16 requires BLUETOOTH_PRIVILEGED for this request,
  so expect it to be denied and use PS / Bluetooth settings.
- Full reports default to 60/s for DS4 only, with nanosecond pacing and no catch-up bursts; select 15/30/60 per session from
  DS4 feedback / report rate. Physical latency/radio throughput unverified.
  0x3f now has Pro buttons, hat and four real 16-bit axes; mode switches
  stop/start full streaming and simple state changes are forwarded.
- Existing upstream pairing / short-report behaviour is not comprehensively
  verified. The tablet is not a Nintendo protocol simulator.

## Simulator mode (2026-12-19)

The DS4 controller screen now has a session-only "Switch simulator (test
receiver)" button. It explicitly allows a bonded tablet or Linux PC instead
of the Nintendo Switch name filter and enables tagged RX / TX trace logs.
On simulator disconnect the service does not delete the bond. Leave this
mode by closing the JoyConDroid service before the actual Switch test.
See `simulator/README.md` for the APK, trace verifier and hardware
limitations. The simulator does not replace a real first-pairing test.

## Peripheral and tablet receiver tests

Install the JoyConDroid debug APK and Switch-HID-Simulator-0.2.apk. Keep
the existing v4 overlay. On A53 choose the DS4 and the bonded tablet,
keep the Activity focused, and use the feedback menu for local rumble/RGB.
Monitor JCD-DS4-IO, JCD-NativeDs4 and JCD-SwitchSim. On tablet use report mode
0x3f to test normal Android gamepad input, then 0x30 to test Nintendo mode.
In full mode the descriptor labels 0x30 as vendor data; Android may not
deliver ordinary KeyEvent/MotionEvent. Enable IMU, select player light 2,
and request brief rumble in the simulator. Earlier v4 prototype hardware test passed with the tablet (see README). Retest the alpha candidate.
For proof from the receiving tablet see simulator/README.md.

## Alpha candidate follow-up

Use "Calibrate stationary gyroscope" from the feedback menu, with the
controller resting motionless for three seconds. The estimator rejects
large/variable angular velocities and insufficient samples; it only
subtracts stationary bias and clears on focus loss/disconnection.
It does not calibrate accelerometer orientation or gain. Test after
updating; new rate and calibration not yet physically verified.

The optional local module generator is documented in a53-patch/README.md.
No vendor firmware or personal captures are included in this repository.
