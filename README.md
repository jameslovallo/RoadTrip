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
- System media audio is captured with `MediaProjection` + `AudioPlaybackCaptureConfiguration`,
  played with `AudioTrack`, and exposed through a `MediaBrowserService` + `MediaSession` so
  Android Auto lists it as a media app and routes its audio.

The Shizuku helper handles display and input only. Audio capture uses normal app permissions
(`RECORD_AUDIO` plus user consent) and does not need Shizuku or root.

## Requirements

- Android 10 or newer (minSdk 29), including Android Auto on the phone.
- Shizuku installed and running (wireless debugging, adb, or root).
- A car head unit or the Android Auto Desktop Head Unit (DHU).
- To build: JDK 17, Gradle 9.6, and Android SDK Platform 37.1 + Build Tools 37.0.0.
- Android Auto must allow this unknown/development app. Use the usual Android Auto developer
  settings or a test track; this project does not automate that step.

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
2. On the **Permissions** card, tap the Shizuku button and approve the dialog. The helper
   binds automatically. Grant audio permission if asked. The card hides when both are done.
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
   apps are letterboxed.
6. Audio:
   - In the phone app, tap **Forward audio** and choose **All apps** or one app in the list.
   - Allow `RECORD_AUDIO` (and notifications on Android 13+) and screen capture when asked.
     Screen capture is used only to authorize audio capture.
   - Choosing one app also launches that app on the virtual display.
   - The foreground service captures audio from other apps with usages `media`, `game`, and
     `unknown` (or only the chosen app's UID), and plays it through `AudioTrack`. It does not
     request audio focus, so the source apps keep playing while they are mirrored.
   - In Android Auto, open the **RoadTrip** media app. The active session is titled
     **System audio** and supports play, pause, and stop. Android Auto routes the media stream.
   - Tap **Stop audio** in the phone app to stop.
7. Launching another app on the virtual display: while the Android Auto session is active,
   tap an app in the list in the phone app. Tap the star to add or remove a favorite.

## Architecture

```
Android Auto host Surface
        │
        ▼
MirrorScreen (NavigationTemplate + SurfaceCallback)
  │  visible area, touches                       ▲ audio route
  ▼                                              │
DisplayCompositor (EGL/GLES) ── draws viewport   AudioMirrorService
  ▲ input SurfaceTexture                         │ MediaBrowserService + MediaSession
  │                                              │
VirtualDisplayService (Shizuku, UID 2000)        ├─ AudioRecord (AudioPlaybackCapture)
  ├─ DisplayManager.createVirtualDisplay         └─ AudioTrack (USAGE_MEDIA)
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
  AA surface renderer with an explicit viewport.
- `app/src/main/java/dev/freebuff/cardisplay/auto/MirrorScreen.java` — Android Auto surface,
  resize debounce, touch mapping.
- `app/src/main/java/dev/freebuff/cardisplay/audio/AudioMirrorService.java` — audio capture,
  playback, MediaSession.
- `app/src/main/java/dev/freebuff/cardisplay/MainActivity.kt` — Compose entry point.
- `app/src/main/java/dev/freebuff/cardisplay/ui/HomeScreen.kt` — phone control state and
  flows: permissions, capture consent, app launch control.
- `app/src/main/java/dev/freebuff/cardisplay/ui/RoadTripScreen.kt` — Compose screen layout and
  status card.
- `app/src/main/java/dev/freebuff/cardisplay/ui/Sections.kt` — Compose control sections.
- `app/src/main/java/dev/freebuff/cardisplay/ui/RoadTripStatus.kt` — status snapshot for the UI.
- `app/src/main/java/dev/freebuff/cardisplay/ui/Theme.kt` — Material 3 Expressive theme.

The phone-side UI uses Kotlin, Jetpack Compose, and Material 3 Expressive
(`MaterialExpressiveTheme`, `MotionScheme.expressive()`, `ButtonGroup`, `ToggleButton`,
`LargeFlexibleTopAppBar`). The Android Auto screen stays on the Car App Library
`NavigationTemplate`, because the car host draws that UI, not the app.

Display flags follow scrcpy's new-display code: public, presentation, own-content-only,
supports-touch, destroy-content-on-removal; on Android 13+ also trusted, own display group,
always unlocked, touch feedback disabled, system decorations; on Android 14+ also own focus
and device display group. If a flag set is rejected, the helper retries with fewer flags.

## Limits and what is not verified

- The debug APK builds, but it was **not run on a phone, car head unit, or emulator** in the
  build environment. Runtime behavior is unverified. The phone UI was not viewed on a device
  or emulator either.
- Audio capture is unprivileged `MediaProjection` playback capture, not shell/root
  `REMOTE_SUBMIX`. It captures matching audio from all eligible apps, not only apps on the
  virtual display. DRM-protected audio, calls, and apps that disallow capture stay silent.
- Because source apps keep playing and are not muted, the same audio can be audible twice
  when the phone also routes the source to the same car output. Avoid this in a production
  version with a dedicated or muted submix.
- `RECORD_AUDIO` is required for `AudioPlaybackCapture`.
- Pinch and double-tap behavior depends on what the car host reports through
  `SurfaceCallback`; some hosts do not send all gestures.
- Direct `onClick` requires Car API 5. Older hosts may not send it.
- `MirrorCarAppService` returns `HostValidator.ALLOW_ALL_HOSTS_VALIDATOR` for prototyping.
  Restrict it before any real distribution.
- App launching uses `/system/bin/am start --display <id>`. OEM builds that restrict `am` or
  hidden APIs may need the hidden `ActivityTaskManager.startActivityAsUser` path instead.

Useful log tags:

```bash
adb logcat -s ShizukuManager VdUserService VdInputInjector MirrorScreen DisplayCompositor AudioMirrorService
```
