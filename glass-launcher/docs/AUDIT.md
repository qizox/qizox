# Phase 0 audit (before the Liquid Glass rebuild)

## Stack
Kotlin 2.1, Jetpack Compose (BOM 2024.12.01 → UI 1.7.6), AGP 8.7.3, minSdk 33,
targetSdk 35. One activity (`MainActivity`, HOME + DEFAULT), one process, no
services. DataStore for settings and layout. No third-party UI libraries.

```
GlassApp            lazy repositories (settings, apps, icons, wallpaper)
data/               SettingsRepository, AppRepository (LauncherApps + callback),
                    IconCache (LRU), WallpaperRepository (own wallpaper, cached)
glass/              Glass.kt (GlassSurface / GlassDrawer / CoatDrawer),
                    GlassShaders.kt (AGSL: GLASS, COAT, WOBBLE)
ui/                 LauncherRoot, HomeScreen, AppTile, AppDrawer, SettingsScreen,
                    Motion (springs, SheetState), SystemState (power save, role)
```

## How the glass renderer works today
* The launcher draws its own wallpaper (`windowShowWallpaper=false`), so the
  glass and the background come from the same bitmap: alignment is exact.
* Each glass element is a `Spacer` with `CompositingStrategy.Offscreen` whose
  `drawBehind` paints one RuntimeShader rect. HWUI keeps the layer texture, so
  an idle home screen issues no frames and runs no shader.
* Inputs: the full-res wallpaper (`sharp`) and ONE 1/4-res box-blurred copy
  (`frost`). Blur radius was tied to the Off/Low/High setting.
* Shape: circular rounded rect. Lens: a "dome" bevel of 42% of the tile size
  with outward displacement and 3-tap dispersion over the whole bevel.

## Why it does not look like Liquid Glass (matches the teardown)
| Symptom | Cause in code |
|---|---|
| "Inner square" on every icon | Bevel = 0.42 × tile size, and the bevel zone gets +25% extra frost and a bottom-right shade, so the flat centre reads as a darker square. |
| Rainbow streak across icons/dock | Dispersion spread = 0.35 × refraction (≈14 px) across the whole 25 dp bevel: a thin bright line in the wallpaper is split into R/G/B over a wide band. |
| Grey hairline rim | Fallback paths draw a 1 dp 30% white stroke; shader rim is uniform-ish. |
| Circular corners | `RoundedCornerShape` + circular SDF everywhere. |
| Dock = pill holding dark tiles | Each dock icon is a full lens tile with its own dome on top of a lens platter (lens on lens). |
| Material settings | `Slider`/`Switch` from Material 3, flat segmented control, flat pills. |

## Power Saving root cause (Section 5.1 search results)
| Pattern | Hits |
|---|---|
| `isPowerSaveMode`, `ACTION_POWER_SAVE_MODE_CHANGED`, `PowerManager` | `ui/SystemState.kt` (`rememberPowerSaveMode`) |
| Visual path depending on it | **`ui/LauncherRoot.kt:136` `powerSave -> GlassMode.FROSTED`** — switches every surface to a static blurred bitmap + flat tint + grey stroke, no shader. Also shown in Settings ("Battery Saver is on…"). |
| `low_power`, thermal APIs | none |
| `isCrossWindowBlurEnabled`, `FLAG_BLUR_BEHIND`, `setBlurBehindRadius`, `setBackgroundBlurRadius` | none (no window blur is used at all) |
| `ANIMATOR_DURATION_SCALE`, `areAnimatorsEnabled` | none |
| Refresh-rate / FPS-adaptive quality, `Choreographer` | none; all motion is Compose springs (time-based), identical at 60 and 120 Hz |
| try/catch shader fallback | `GlassShaders.newGlass()` → FROSTED only when the driver rejects the shader; not power related |

**Root cause = cause #1 from the brief:** the app itself read
`PowerManager.isPowerSaveMode()` and dropped to the frosted fallback. It was a
deliberate battery measure from the original spec, now reversed.

**Fix (Phase 1):** rendering is a pure function of settings + backdrop +
accessibility. Power state only changes invisible work (tilt-sensor rate). An
opt-in Diagnostics switch "Reduce glass quality in Power Saving" (default off)
keeps the old behaviour for anyone who wants it. `scripts/powersave_diff.sh`
proves it with screencap + ImageMagick.

## Backdrop decision (Section 4.1a)
Keep drawing the wallpaper ourselves (option ii). Reasons: apps cannot read the
system wallpaper pixels on Android 13+ without broad permissions, One UI's
launcher-side parallax/zoom is not observable from a third-party launcher, and
drawing it ourselves gives pixel-perfect alignment by construction (the glass
samples the exact bitmap that is on screen). The picked photo is still set as
the system lock-screen wallpaper when asked.
