# Android TV Room Ambilight (Philips WiZ / Hue / Home Assistant)

Real-time ambient room lighting companion and launcher Cinema Stage bridge for Android TV / Google TV 14.

## Features

- **Philips WiZ Direct Local UDP (`38899/udp`)**:
  - 2-pass LAN discovery with automatic smart-plug filtering (`SOCKET`/`PLUG`).
  - Optional 32-hex `HMAC-SHA256` (`sigTs`/`hmac`) support alongside Open Local UDP mode.
  - Full `255` peak chromatic scaling + `85–100%` WiZ dimming (no muddy pastel averaging).
  - Switches bulbs smoothly to **2700 K Warm Glow** (`temp: 2700, dimming: 65`) when sync is turned off.
- **Philips Hue Bridge & Home Assistant**:
  - Hue Bridge discovery (meethue + local SSDP) and REST v1 pairing.
  - Home Assistant REST API (`light.turn_on` RGB + 2700 K warm fallback).
- **Per-Bulb Spatial Zones (`[LEFT]`, `[RIGHT]`, `[CENTER]`)**:
  - Assign left-side (`0–44%` screen width) and right-side (`56–100%` screen width) room bulbs directly from the TV UI or via `ConfigProvider` JSON.
- **Low-Latency IPC & Frame Pipeline**:
  - Direct one-way Android `Binder` (`io.github.cleanyourtv.ambilight.IAmbience`, `FLAG_ONEWAY`) eliminating OS background broadcast delays.
  - Dedicated off-UI-thread `takeScreenshot()` sampler paced to Android's `336 ms` cadence with `105 ms` UDP throttle and instant scene-cut snapping.
- **Remote Shortcut & Status Overlay**:
  - Maps the Google TV remote Live TV key (`KEYCODE_GUIDE`, `172`) to toggle Ambilight ON/OFF from anywhere (`AmbilightService` + `ToggleActivity` Android 14 fallback) with a frosted `TYPE_ACCESSIBILITY_OVERLAY` status pill (`AmbiencePopup`).

## Project Structure

- `app/` — Standalone `io.github.cleanyourtv.ambilight` Android TV app & foreground sync service (`MainActivity`, `AmbilightService`, `LightBackend`, `AmbilightConfig`, `ConfigProvider`, `ToggleActivity`).
- `launcher-bridge/` — Launcher-side Ambilight components (`CinemaPalette`, `CinemaStageView`, `AmbiencePopup`) and IPC contract notes (`launcher-bridge/README.md`).

## Build

Requires Android SDK Platform 34 (`ANDROID_HOME`) and JDK 17 (`JAVA_HOME`):

```powershell
.\gradlew.bat assembleRelease --no-daemon
```

Output APK: `app/build/outputs/apk/release/app-release.apk`.

## Push Config via ADB (`ConfigProvider`)

```bash
adb shell content write --uri content://io.github.cleanyourtv.ambilight.config/config.json < config.json
```

Example `config.json`:

```json
{
  "mode": "wiz",
  "lights": ["192.168.1.18", "192.168.1.19"],
  "zones": {
    "192.168.1.18": "L",
    "192.168.1.19": "R"
  },
  "max_brightness": 100,
  "enabled": true
}
```
