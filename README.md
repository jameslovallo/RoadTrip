# RoadTrip — Shizuku virtual display for Android Auto

RoadTrip is an Android app that prototypes this path:

- A Shizuku UserService runs as shell UID 2000 and creates an independent, trusted public
  `VirtualDisplay`.
- An Android Auto `NavigationTemplate` receives a drawing `Surface` through `SurfaceCallback`.
- An OpenGL compositor renders the virtual display output into the visible area of that
  surface. When the car host changes the visible area, the virtual display resizes
  automatically after a 150 ms debounce.
- Touch events on the car surface are mapped to virtual-display pixels and injected with
  hidden `InputManager` APIs.

## Requirements

- Android 10 or newer (minSdk 29), including Android Auto on the phone.
- Shizuku installed and running (wireless debugging, adb, or root).
- A car head unit or the Android Auto Desktop Head Unit (DHU).
- To build: JDK 17, Gradle 9.6, and Android SDK Platform 37.1 + Build Tools 37.0.0.
- Android Auto on a real head unit may deny sideloaded Car App Library apps. Use the
  **Updates** card to install RoadTrip with Play Store installer metadata through Shizuku,
  or use a developer head unit.

## Build

This repository does not include the Gradle wrapper JAR. Create the wrapper once with
Gradle 9.6, or call Gradle directly:

```bash
cd RoadTrip
gradle wrapper --gradle-version 9.6.0
./gradlew assembleDebug
```

Or:

```bash
cd RoadTrip
gradle assembleDebug
```

Output:

```
app/build/outputs/apk/debug/app-debug.apk
```

Install on the phone:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

The local Gradle build uses version name `1.0.0` and version code `1` by default. You can
override them with `-PversionName=... -PversionCode=...`.

## Releases

The `Release` GitHub Actions workflow (`.github/workflows/release.yml`) runs on every push to
`main`:

- It reads the latest `v*` tag. If there is no tag yet, the version is `1.0.0`. Otherwise it
  adds `0.0.1` to the latest version: `1.0.0`, `1.0.1`, `1.0.2`, and so on.
- It builds the release APK with that version name. The version code is
  `major * 10000 + minor * 100 + patch`.
- It creates the tag `v<version>` and a GitHub release titled `RoadTrip <version>`. The APK
  is attached as `RoadTrip-<version>.apk`.
- It uses the workflow `GITHUB_TOKEN` with `contents: write` permission to create the tag and
  release.

Release APKs are signed with these repository secrets:

- `RELEASE_KEYSTORE_BASE64` — Base64 of the keystore file.
- `STORE_PASSWORD` — Keystore password.
- `KEY_PASSWORD` — Key password.
- `KEY_ALIAS` — Optional. The workflow finds the first private key alias when it is not set.

If `RELEASE_KEYSTORE_BASE64` is not set, the workflow signs with a new debug key on the
hosted runner. Without fixed signing secrets, a new release cannot install over an older
release. Uninstall the old app first, or add the release keystore.

## Use

1. Start Shizuku, then open **RoadTrip** on the phone.
2. Onboarding: a guided setup screen starts with **Reinstall RoadTrip**. The screen first
   asks you to start Shizuku, then to allow Shizuku access. Tap **Reinstall**, then confirm
   the system installer dialog. The app restarts with Play Store installer metadata. The
   second step connects the Shizuku helper automatically and the onboarding screen hides
   when it is connected. If Shizuku stops later, the **Permissions** card shows the needed
   button again. The **Updates** card shows **Update RoadTrip** when a newer GitHub release
   exists and no card when the version is current. An update downloads the latest release
   and checks its signature first.
3. Open the **RoadTrip** navigation entry in Android Auto. The helper creates a virtual
   display and launches HOME on it. If HOME cannot start, it launches Settings as a
   fallback.
4. Touch forwarding:
   - **Tap**: tap the screen. The tap location also becomes the drag anchor.
   - **Drag**: tap a start point, then drag. If there is no anchor, the drag starts at the
     center of the display. A zero-distance scroll event lifts the finger.
   - **Fling**: sends a short swipe from the current anchor.
   - **Pinch**: sends a two-finger pinch. The fingers lift 300 ms after the last scale event.
   - **Double tap**: a host double tap reported as scale factor `2.0` sends two taps.
   - On some head units, touch pan/zoom needs the map pan button that the template adds.
5. Auto resizing: when Android Auto changes the visible and stable areas (split view,
   overlays, bars), the compositor viewport updates immediately and the virtual display is
   resized after the debounce. The display orientation is fixed to the host; portrait-only
   apps are letterboxed. While the mirror surface is active, RoadTrip holds a screen-bright
   wake lock for the phone display. The Shizuku helper holds a display-scoped screen wake
   lock, refreshes the virtual display's user activity every 4 s, and wakes its power group
   if it turns off. This matters on Android 16 and 17: an own-group virtual display has its
   own timeout (10 s from the lock screen), and a power group that is already asleep ignores
   a screen wake lock.
6. Launching another app on the virtual display: while the Android Auto session is active,
   tap an app in the list in the phone app. Tap the star to add or remove a favorite.
7. Trackpad: after the app opens on the virtual display, the phone shows a trackpad.
   Drag with one finger to move the pointer on the virtual display. The pointer on the car
   screen is the AOSP pointer arrow. It fades out 1.5 s after it stops moving and comes
   back on the next move or click. Tap to click. Press and hold a finger for 400 ms to
   hold the pointer button; keep holding to open a context menu, or drag to drag. Lift the
   finger to release. Drag with two fingers to scroll, or drag the rounded scroll bar beside
   the trackpad. Tap the Android back button below the scroll bar to send Back to the
   virtual display. Use the top bar arrow or the system back gesture to return to the app
   list.
8. Keyboard: when a text field on the virtual display gets focus, the keyboard opens on
   the phone's main screen, not on the virtual display. Keep the phone unlocked so the
   keyboard can show.
9. Vehicles: tap the car icon in the top bar on the right. The Vehicles screen lists the
   connected Android Auto sessions and the configured vehicles that are not connected now.
   Each card has a **Video delay** slider. The delay holds the mirrored video from 0 to
   1000 ms to match late audio, for example over Bluetooth. The app saves the delay and
   the name for each configured vehicle, and keeps showing it after the connection ends.
   Tap **Default app** on a saved vehicle card and pick an app. When that vehicle
   connects and the virtual display is created, the app opens on the virtual display.
   Pick **Home** to show the home screen. If the app cannot open, the home screen opens.
   Tap the trash icon on a vehicle card, then **Delete**, to remove the vehicle and its
   saved settings. If the vehicle is connected now, it stays as an unnamed connection
   until it disconnects. Use the top bar arrow or the system back gesture to close the
   screen. The screen slides    in and out from the right side. All screens use a fixed top
   bar and draw behind the transparent status bar. The home screen app list draws behind
   the bottom system bar; touches in that bar area do not scroll the list. Other screens
   keep scrollable content out of the bottom system gesture area.
10. Vehicle names and fallback: the app tries to identify the connected car in this order:
    the Bluetooth address of the connected car device (the app prefers a car audio
    device over headphones), then the car model from the Android Auto host
    (manufacturer and model, without the year). The app saves both the Bluetooth
    address and the model as aliases of one vehicle, so a later connection maps to the
    same vehicle when only one of them is available, and old duplicate entries are
    merged. If neither is available, the vehicle shows as "Android Auto" with a **Name**
    button. Tap **Name**, enter a name, and tap **Save**. This makes a saved vehicle. When
    another unnamed connection starts, tap **Name** and pick a saved vehicle from the
    list to apply its name and delay. Tap **Rename** on any vehicle card to change its
    name.

## Audio

Audio from apps on the virtual display plays through the phone's normal media output.
RoadTrip does not capture or forward audio.

An app can play audio in the background only if it has a visible activity or a media
foreground service. Browsers use a media service, so they keep playing when a display
sleeps. Stremio does not, so it goes silent when its activity is not visible. **Play in
Background** does not change this on Android 15 and newer. Keeping the virtual display on
keeps Stremio's player visible and its audio playing.

In Stremio, set **Internal player** to **Exo** and turn off **Audio Passthrough**. The VLC
player can stay silent on the virtual display. Audio Passthrough sends raw AC3/DTS to an
external receiver, and phones without that support play those streams with no sound.

## Architecture

```
Android Auto host Surface
        │
        ▼
MirrorScreen (NavigationTemplate + SurfaceCallback)
  │  visible area, touches
  ▼
DisplayCompositor (EGL/GLES) ── draws viewport
  ▲ input SurfaceTexture
  │
VirtualDisplayService (Shizuku, UID 2000)
  ├─ DisplayManager.createVirtualDisplay
  ├─ am start --display <id> ...
  └─ InputManager.injectInputEvent (display ID set)
```

Key source files:

- `app/src/main/aidl/dev/freebuff/cardisplay/IVirtualDisplayService.aidl` — helper interface.
- `app/src/main/java/dev/freebuff/cardisplay/VirtualDisplayService.java` — shell helper:
  display flags, resize, launch, IME policy.
- `app/src/main/java/dev/freebuff/cardisplay/ShellContext.java` — makes calls look like
  `com.android.shell`.
- `app/src/main/java/dev/freebuff/cardisplay/InputInjector.java` — touch, swipe, pinch
  injection into one display.
- `app/src/main/java/dev/freebuff/cardisplay/DisplayCompositor.java` — SurfaceTexture to
  AA surface renderer with an explicit viewport and a delayed video frame ring.
- `app/src/main/java/dev/freebuff/cardisplay/VehicleState.java` — connected Android Auto
  sessions, stable vehicle key aliases, saved per-vehicle video delay, default app,
  names, configured vehicles, and vehicle deletion.
- `app/src/main/java/dev/freebuff/cardisplay/auto/MirrorScreen.java` — Android Auto surface,
  resize debounce, touch mapping.
- `app/src/main/java/dev/freebuff/cardisplay/MainActivity.kt` — Compose entry point.
- `app/src/main/java/dev/freebuff/cardisplay/ui/HomeScreen.kt` — phone control state and
  flows: permissions and app launch control.
- `app/src/main/java/dev/freebuff/cardisplay/ui/RoadTripScreen.kt` — Compose screen layout and
  status card.
- `app/src/main/java/dev/freebuff/cardisplay/ui/Sections.kt` — Compose control sections.
- `app/src/main/java/dev/freebuff/cardisplay/ui/VehiclesScreen.kt` — Vehicles screen with
  one video delay slider per connected or configured vehicle.
- `app/src/main/java/dev/freebuff/cardisplay/ui/OnboardingScreen.kt` — guided setup
  steps for the reinstall and the Shizuku connection.
- `app/src/main/java/dev/freebuff/cardisplay/ui/RoadTripStatus.kt` — status snapshot for the UI.
- `app/src/main/java/dev/freebuff/cardisplay/ui/Theme.kt` — Material 3 Expressive theme.

The phone-side UI uses Kotlin, Jetpack Compose, and Material 3 Expressive
(`MaterialExpressiveTheme`, `MotionScheme.expressive()`, `ButtonGroup`, `ToggleButton`,
fixed `TopAppBar`). The Android Auto screen stays on the Car App Library
`NavigationTemplate`, because the car host draws that UI, not the app.

The video delay copies each captured frame into an offscreen GL texture with a capture
time. The render loop draws the newest frame whose capture time is at least the delay old.
Frames are stored at about 30 fps, so a 1000 ms delay uses about 32 textures.

Display flags follow scrcpy's new-display code: public, presentation, own-content-only,
supports-touch, destroy-content-on-removal; on Android 13+ also trusted, own display group,
always unlocked, touch feedback disabled; on Android 14+ also own focus and device display
group. The helper does not request system decorations, so the virtual display has no status
bar or navigation bar. If a flag set is rejected, the helper retries with fewer flags.

## Limits and what is not verified

- The debug APK builds, but it was **not run on a phone, car head unit, or emulator** in the
  build environment. Runtime behavior is unverified. The phone UI was not viewed on a device
  or emulator either.
- Pinch and double-tap behavior depends on what the car host reports through
  `SurfaceCallback`; some hosts do not send all gestures.
- Direct `onClick` requires Car API 5. Older hosts may not send it.
- `MirrorCarAppService` returns `HostValidator.ALLOW_ALL_HOSTS_VALIDATOR` for prototyping.
  Restrict it before any real distribution.
- App launching uses `/system/bin/am start --display <id>`. OEM builds that restrict `am` or
  hidden APIs may need the hidden `ActivityTaskManager.startActivityAsUser` path instead.
- Trusted install and self-update use hidden `ActivityTaskManager` APIs through Shizuku.
  Some OEM builds block this; a root install is the fallback.

Useful log tags:

```bash
adb logcat -s ShizukuManager VdUserService VdInputInjector MirrorScreen DisplayCompositor
```
