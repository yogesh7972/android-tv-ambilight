# Launcher Bridge & Cinema Stage

The files in this directory are the launcher-side Ambilight components designed to stay free of `INTERNET` permissions while streaming screen colors to `io.github.cleanyourtv.ambilight`:

- `CinemaPalette.java` — Extracts a 3-color harmonic aura (`primary`, `secondary`, `accent`) for the Home UI plus 12-bucket dominant Left (`0–44%`) and Right (`56–100%`) room colors (`fromRoomFrame` / `punchUp`).
- `CinemaStageView.java` — Animated Home backdrop rendering a 3-color glowing aura and drifting projector light motes.
- `AmbiencePopup.java` — Frosted `TYPE_ACCESSIBILITY_OVERLAY` pill shown over foreground apps on Ambilight state updates.

## IPC Contract (`com.gathin.tvhome` <-> `io.github.cleanyourtv.ambilight`)

- **Enable / Pace Sampling**: Broadcast `com.gathin.tvhome.ACTION_SET_AMBILIGHT` (`boolean enabled`, `long intervalMs`) -> launcher `AccessibilityService`.
- **Reconnect Query**: Launcher sends `com.gathin.tvhome.ACTION_QUERY_AMBILIGHT` on connect -> `AmbilightService` replies with current `ACTION_SET_AMBILIGHT`.
- **Fast Color Frame & Remote Toggle**: One-way `Binder` (`io.github.cleanyourtv.ambilight.IAmbience`):
  - `TX_AMBIENCE` (`FIRST_CALL_TRANSACTION`): writes 5 ints (`primary`, `secondary`, `accent`, `left`, `right`).
  - `TX_TOGGLE` (`FIRST_CALL_TRANSACTION + 1`): toggles sync ON/OFF (with `2700 K` Warm Glow on OFF).
  - Fallback broadcast: `com.gathin.tvhome.ACTION_AMBIENCE` (`FLAG_RECEIVER_FOREGROUND`).
- **Status Popup**: `AmbilightService` broadcasts `com.gathin.tvhome.ACTION_AMBILIGHT_POPUP` (`boolean on`, `int dotColor`, `String title`, `String subtitle`) -> `AmbiencePopup`.
