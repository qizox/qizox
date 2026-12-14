#!/usr/bin/env bash
# Proves that Power Saving does not change how the glass looks.
#
# Needs: a phone with USB debugging on, `adb`, and ImageMagick (`compare`).
# Glass Launcher must be the Home app and showing the Home Screen.
# Turn "Motion highlights" off first (Settings > Glass) so the light can't
# move between the two shots.
#
# It takes a screenshot, turns Power Saving on, takes another, puts
# everything back, and counts differing pixels. Expect 0 (or a handful at
# the clock in the status bar if a minute ticks over).
set -euo pipefail

out="${1:-powersave_proof}"
mkdir -p "$out"

adb shell input keyevent KEYCODE_HOME
sleep 1.5

echo "Power Saving OFF: capturing..."
adb shell settings put global low_power 0
sleep 2
adb exec-out screencap -p > "$out/off.png"

echo "Power Saving ON: capturing..."
adb shell dumpsys battery unplug   # Power Saving can't turn on while charging
adb shell settings put global low_power 1
sleep 3
adb exec-out screencap -p > "$out/on.png"

echo "Restoring..."
adb shell settings put global low_power 0
adb shell dumpsys battery reset

# Ignore the status bar (clock, battery icon change in Power Saving).
h=$(identify -format '%h' "$out/off.png")
w=$(identify -format '%w' "$out/off.png")
bar=$(( h * 5 / 100 ))
convert "$out/off.png" -crop "${w}x$((h - bar))+0+${bar}" +repage "$out/off_body.png"
convert "$out/on.png" -crop "${w}x$((h - bar))+0+${bar}" +repage "$out/on_body.png"

diff=$(compare -metric AE -fuzz 1% "$out/off_body.png" "$out/on_body.png" "$out/diff.png" 2>&1 || true)
echo "Pixels that differ below the status bar: $diff"
echo "Images are in $out/ (diff.png marks any differences in red)."
if [ "$diff" = "0" ]; then
  echo "PASS: Power Saving leaves the glass unchanged."
else
  echo "CHECK: some pixels differ. Look at $out/diff.png."
fi
