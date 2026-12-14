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
  wallpaper picker (system Photo Picker, no storage permission). The photo is decoded
  once at screen size, center-cropped and cached; a **1/4 resolution** copy is cached
  next to it and blurred in memory. That small image is all the glass ever samples.
* Glass surfaces are an **AGSL RuntimeShader**: a rounded-rect lens with a convex
  bevel that pulls background in from just outside its edge (refraction), splits
  R/G/B slightly at the rim (chromatic aberration), and adds a specular rim highlight.
* Icon presses use a second AGSL shader as a **RenderEffect** for a short jelly
  wobble, plus a spring squish to 0.92.
* All motion is `spring()` physics: press, release, wobble, reorder, jiggle, sheets.

## Battery

* Each glass surface renders into its own offscreen GPU layer. The shader runs only
  when that surface moves or its settings change; otherwise the GPU reuses the cached
  texture. When nothing moves, nothing is drawn at all.
* Battery Saver on → static frosted look (blurred bitmap, no shader, no wobble).
  Battery Saver is watched with a broadcast receiver that is only registered while the
  launcher is on screen.
* No services, wakelocks or polling. The app list loads once and reloads only on
  `LauncherApps` package added/removed/changed callbacks.
* Per-frame values (positions, scales, sheet progress) are read in layout/draw lambdas
  only, so animation never triggers recomposition.

## Using it

* **Swipe up**: app drawer (search + A–Z list; drag the A–Z strip to jump).
  Swipe down at the top of the list, or on the handle, to close it.
* **Swipe down** on home: notification shade.
* **Long-press an icon**: pick it up and drag it to rearrange, or drop it into or out of
  the dock (max 5). Releasing without moving enters edit mode: tap **−** to remove from
  Home (the app stays installed). Tap empty space or **Done** to finish.
* **Long-press empty space**: Edit Home Screen / Wallpaper / Settings.
* **Long-press an app in the drawer**: Add to Home / Add to Dock / App info / Uninstall.
* **Settings**: wallpaper, glass intensity (Off / Low / High), icon size, icon style
  (Color or Clear glass), labels, grid columns, default launcher.

## Building locally

```
cd glass-launcher
./gradlew assembleRelease      # app/build/outputs/apk/release/app-release.apk
./gradlew testDebugUnitTest    # headless UI smoke test (Robolectric)
```
