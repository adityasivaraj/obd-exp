# Drive Coach (Android app)

A standalone Android app for the vLinker FS. It records each drive (engine values plus GPS) and then
analyses it: the route on a map, which stretches were efficient and which weren't, why, and what to
change. It doesn't need Termux: it talks to the adapter's FTDI chip directly through Android's USB host
API, using the same read-only logic as `obd_logger.py`.

## What it does
- **Drive tab:** one Start button, or it starts by itself when you plug in the adapter. While driving it
  shows speed, current and trip km/L, fuel used and cost, RPM, coolant, pedal and coasting distance, a
  live map, and coaching hints ("Easy on the pedal", "Coasting: no fuel", "Stopped for 2 min: switch
  off…"). Recording continues with the screen off or another app in front. It stops and saves by itself
  when the engine is switched off or the adapter is unplugged, or from the notification's **Stop** button.
- **YouTube Music:** the Open button plus play/pause/previous/next controls on the Drive tab. Settings can
  open YouTube Music automatically when a drive starts.
- **Trips tab:** every drive with distance, time, km/L, cost and a 0–100 score, plus totals.
- **Drive report:**
  - The route on a map, coloured green (efficient), amber (average) or red (inefficient). Hard
    acceleration, hard braking, long idles, high revs and fast cruising are marked on it.
  - An efficiency ribbon along the distance, for logs without GPS.
  - **Where fuel was lost:** the worst stretches, how much extra each used, the causes (idling, hard
    acceleration, braking, uneven speed, revs, speed, stop-and-go, climbs, cold engine) and a tip for each.
  - **Best stretches,** and **How to improve,** ranked by the fuel each change would have saved.
  - A chart of speed, km/L, RPM or L/h, an event list, and engine notes (fuel trim, charging voltage,
    coolant, tank level).
- **Health tab:** the `info` and `mode06` checks: check-engine light, fault codes with descriptions,
  readiness self-tests, battery and on-board test results. Saved as `info-*.txt` and `mode06-*.txt`.
- **Settings:** fuel blend (E20/E10/E0), fuel price, car weight, auto-start, music on start, keep the
  screen on, and import of older CSV logs.

## Install / update (from the PC, phone on USB debugging)
```powershell
powershell -ExecutionPolicy Bypass -File app\build.ps1 -Install
```
This builds `app/build/drive-coach.apk` and installs it. No Gradle needed: it uses the Android SDK and
Android Studio's built-in JDK. Run without `-Install` to only build; the APK can then be copied to the
phone and opened there.

First run on the phone:
1. Plug in the adapter. Android asks which app should open the USB device: choose **Drive Coach** and
   **Always**. That also gives it USB permission, so later drives start without questions.
2. At the first Start, allow **location** ("While using the app") for the map, and **notifications**
   for the recording notification. Without location it still records, just without a map.
3. Recommended: Settings > Apps > Drive Coach > Battery > **Unrestricted**, so Samsung never pauses a
   long recording.

## Files
Drives are saved in **Documents/OBD** on the phone as `obd-<date>-<time>.csv`. They have the same columns
as `obd_logger.py` plus `LAT, LON, GPS_ALT, GPS_SPEED, GPS_ACC`, so the PC tools and the existing
`adb pull` command keep working. Android keeps each app's files in that folder separate: the app
doesn't see files the Termux buttons saved there. To analyse those, use **Import** on the Trips tab
(or in Settings) and pick them.

The analysis page also works on the PC: open `app/assets/index.html` in Chrome or Edge and pick CSV
files. That gives no recording and no map tiles from `file://`, but the full analysis.

## How the analysis works
- **Fuel:** fuel (g/s) = MAF ÷ 14.7 × (1 + (STFT1 + LTFT1)/100) ÷ LAMBDA_CMD, converted to litres with
  the density of the chosen blend. When you lift off, the engine cuts fuel completely (STFT1 = 0, front
  O2 ≈ 0 V, pedal released), and that time counts as zero fuel. On the logs so far this gives 6–12 km/L
  in town.
- **Stretches:** the drive is cut into pieces of 250 m–1 km, depending on its length. Each piece's fuel is
  compared with what a smooth driver gets in a 1.5 L petrol automatic SUV at the same average moving
  speed, adjusted for:
  - the energy content of the fuel
  - normal short stops
  - climbs and descents (GPS altitude)
  - a cold engine

  ≥ 95% of that expectation = efficient, 75–95% = average, below 75% = inefficient. Neighbouring pieces
  with the same rating are joined into stretches.
- **Causes and savings:**
  - Hard acceleration: ≥ 0.2 g or more than 55% pedal.
  - Hard braking: ≤ −0.25 g. The saving is half the kinetic energy thrown away.
  - Uneven speed: positive kinetic energy per metre above what traffic needs.
  - Idling: stops over 1 minute.
  - High revs: above 3,000 rpm.
  - Fast cruising: above 90 km/h, using the air-drag increase over 85 km/h.
- **Score:** how close the whole drive came to that expectation, minus a little per harsh event per 10 km.
  The engine's fuel trim (FINDINGS F1) is reported under Engine; it isn't counted against your driving.

The thresholds and reference curve are at the top of `assets/analysis.js`.

## Code
| File | What it is |
|---|---|
| `src/.../Ftdi.java` | FTDI USB-serial driver (port of `FtdiUsb` in `obd_logger.py`) |
| `src/.../Elm.java`, `Obd.java` | ELM327 protocol and PID table (read-only allowlist: 01 03 06 07 09 0A 22) |
| `src/.../DriveService.java` | Foreground service that records OBD + GPS to CSV and computes live trip numbers |
| `src/.../HealthCheck.java` | `info` + `mode06` |
| `src/.../MainActivity.java` | WebView host, permissions, USB permission, import, YouTube Music, media keys |
| `assets/analysis.js` | The drive analysis (plain JS, also runs in Node for testing) |
| `assets/app.js`, `index.html`, `app.css` | The interface |
| `assets/vendor/leaflet.*` | Leaflet 1.9.4 for the maps (tiles © OpenStreetMap) |
