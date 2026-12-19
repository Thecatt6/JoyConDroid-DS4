# JoyConDroid-DS4 — experimental 0.1.0-alpha

An unofficial source fork of [TeamJCD/JoyConDroid](https://github.com/TeamJCD/JoyConDroid)
that bridges a paired DualShock 4 through an Android phone using Bluetooth HID
Host and HID Device simultaneously.

**Root required on the phone.** Tested on one Samsung Galaxy A53 5G
(SM-A536B, Android 16, firmware A536BXXSPGZK2) with JoyConDroid Companion 1.2.1.
Not endorsed by TeamJCD, Sony, Samsung or Nintendo. No physical Nintendo
Switch has been tested. The firmware patch is not portable to other builds.

DS4 → Bluetooth HID Host → Android JoyConDroid → Bluetooth HID Device → receiver

## What has been tested

On the earlier v4 experimental build, a non-root Galaxy Tab A9+ actually
received **3,088 Nintendo 0x30 reports, 257 0x3f reports and eight 0x21 replies**
via Bluetooth HCI. Seven requested subcommand types returned valid ACKs.
651 distinct full button/stick states, 1,617 distinct IMU payloads, and
62.6 reports/s observed. Standard Android input, bidirectional rumble,
and battery level were verified. These are one physical test, not a claim
of universal compatibility. The latest candidate adjusts the report timing,
adds optional stationary gyro bias calibration and improves reconnect
handling; those changes still require hardware retesting.

## Getting started

- [DS4 bridge setup and limitations](DS4-WIRELESS.md)
- [A53 local patch / KernelSU module generator](a53-patch/README.md)
- [Android and Linux test receiver](simulator/README.md)
- [Original JoyConDroid guide](https://joycondroid.gitbook.io)

Build from source as described in the bridge guide. No vendor firmware,
local Bluetooth captures, keystores, or built JoyConDroid APKs are
redistributed here. This fork preserves upstream attribution; the upstream
checkout has no explicit license file. No license is asserted for upstream
code or firmware. Check the upstream permissions before redistributing binaries.

## Status

Experimental alpha. The native v4 RAM patch and prototype app were tested
together; the late-start KernelSU helper, new calibration, first pairing
with a real Switch and firmware compatibility beyond the exact A53 build
remain unverified. Only enable the module when you can disable it and reboot.
