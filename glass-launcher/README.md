# Glass Launcher

An Android home-screen launcher with an iOS-style "liquid glass" look, built for
Android 13+ (tested target: Samsung Galaxy S24, One UI). Kotlin + Jetpack Compose.

## Get the APK without a PC

Every push builds the APK on GitHub Actions:
**Actions → "Build Glass Launcher APK" → latest run → Artifacts → `GlassLauncher-apk`**
(download on your phone, unzip, tap `GlassLauncher.apk`). You can also start a build
by hand with **Run workflow**.

All builds are signed with the same key (`keystore/glass-debug.jks`), so a newer APK
installs straight over an older one and keeps your layout.

## How the glass works

* Android 13+ won't let apps read the system wallpaper's pixels, so Glass has its own
  wallpaper picker (system Photo Picker, no storage permission). The launcher draws
  that wallpaper itself and the glass samples the very same bitmap, so the two can
  never drift apart. Two blur levels (computed once per wallpaper at 1/4 resolution)
  are mixed per material.
* Every glass element is one **AGSL RuntimeShader** (`res/raw/glass*.agsl`):
  continuous (squircle) corners; refraction that lives in the bezel and scales with
  the bezel, not the size; colour dispersion only at the rim; frost; adaptive tint;
  a lit rim line with a dimmer opposite glint and a darker edge; an ambient shadow;
  and touch light while pressed. App icons are drawn *inside* the glass body (one
  piece of glass, no inner tile).
* Three materials (Apple's rule: full lensing only on the functional layer): Regular
  (dock, icons, buttons, menus' lift), Lite (things sitting on glass), Frosted
  (sheets, drawer, menus).
* Toggle, slider and segmented thumbs turn into real magnifying lenses while you drag
  them (a second shader run as a RenderEffect), and the segment droplet merges
  between positions like liquid.
* Every look parameter comes from one **Clear ↔ Tinted** slider plus Appearance and
  the two accessibility switches (`glass/GlassTokens.kt`).
* Motion uses iOS-style springs (response/bounce). The light follows tilt via the
  game rotation vector; the sensor is only registered while Home is on screen and
  slows right down when the phone is still.

## Battery and Power Saving

* Each glass surface renders into its own offscreen GPU layer. The shader runs only
  when that surface moves or its inputs change; otherwise the GPU reuses the cached
  texture. When nothing moves, nothing is drawn at all.
* **Power Saving does not change the look.** (Earlier versions swapped in a cheap
  frosted look; see `docs/AUDIT.md`.) If you want that trade-off back, it's an opt-in
  switch in Settings → Advanced → Diagnostics.
* `scripts/powersave_diff.sh` proves it: screenshot, Power Saving on, screenshot,
  pixel diff (needs adb + ImageMagick on a computer).
* No services, wakelocks or polling. The app list loads once and reloads only on
  `LauncherApps` package added/removed/changed callbacks.
* Per-frame values (positions, scales, sheet progress) are read in layout/draw lambdas
  only, so animation never triggers recomposition.

## Using it

* **Swipe up**: app drawer (glass search + A–Z list; drag the A–Z strip and a glass
  bubble shows the letter). Swipe down at the top of the list to close it.
* **Swipe down** on Home, or tap the **Search** capsule above the dock: search.
  (Settings can switch swipe-down to the notification shade.)
* **Long-press an icon**: glass menu with the app's shortcuts, Edit Home Screen, App
  Info, Remove from Home, Delete App. Keep moving your finger instead to pick the
  icon up and drag it (into or out of the dock, max 4).
* **Long-press empty space**: edit mode (icons jiggle). Tap **−** to remove from Home
  (the app stays installed). Tap empty space or **Done** to finish.
* **Long-press an app in the drawer**: shortcuts, Add to Home Screen, Add to Dock, App
  Info, Delete App.
* **Settings**: Glass (live preview, Clear ↔ Tinted, Appearance, Motion highlights,
  Reduce transparency, Increase contrast), App icons (Default / Dark / Clear /
  Tinted, tint colours picked from your wallpaper, size, labels), Home Screen,
  Wallpaper, Home app, and Advanced → **Glass Lab** (every parameter live) and
  **Diagnostics** (renderer, Power Saving state, frame timing, alignment and test
  grid checks).

## Building locally

```
cd glass-launcher
./gradlew assembleRelease      # app/build/outputs/apk/release/app-release.apk
./gradlew testDebugUnitTest    # headless UI smoke test (Robolectric)
```
