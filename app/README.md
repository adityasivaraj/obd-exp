# Drive Assist (Android app)

A standalone Android app for the vLinker FS. It records each drive (engine values plus GPS) and then
analyses it: the route on a map, which stretches were efficient and which weren't, why, and what to
change. It doesn't need Termux: it talks to the adapter's FTDI chip directly through Android's USB host
API, using the same read-only logic as `obd_logger.py`.

It also stands in for Android Auto in a car that doesn't have it: a **car mode** dashboard with the drive
numbers, Google Maps' next turn, music, calls, messages and voice, opened by itself when the phone
connects to the car stereo over Bluetooth.

## What it does
- **Drive tab:** one Start button, or it starts by itself when you plug in the adapter. While driving it
  shows speed, current and trip km/L, fuel used and cost (hidden as "₹ ···" until tapped), RPM, coolant, pedal and coasting distance, a
  live map, and coaching hints ("Easy on the pedal", "Coasting: no fuel", "Stopped for 2 min: switch
  off…"), plus the **gear** (worked out from RPM ÷ speed; "–" while changing gear or coasting).
  Recording continues with the screen off or another app in front. It stops and saves by itself when the
  engine is switched off; **End trip** (top of the drive card and in car mode; tap twice), the
  notification's **Stop** button or "end the trip" by voice stop it by hand. If the adapter drops out (a
  loose plug or a USB hub hiccup), it keeps waiting while the GPS shows you moving and carries on in
  the same file; it only saves and stops after a minute without the adapter and two minutes standing
  still.
- **Now playing:** the song, artist, album art and progress of YouTube Music (or whatever is playing), with
  play/pause, previous, next and a seek bar you can drag. It uses Android's media-session API, the one Android Auto
  and the lock screen use, so the buttons act on the player directly and show its real state. This
  needs **notification access** (the Allow button on the card); without it the buttons fall back to
  plain media keys, with no song info. Settings can open YouTube Music when a drive starts.
- **Google Maps:** a "Where to?" box and quick buttons (Home, Work, petrol pump, parking, CNG) that start
  Google Maps turn-by-turn navigation or a nearby search. While Maps navigates, its next turn, distance
  and ETA show on the Drive tab (read from Maps' notification, with the same notification access).
  Drive reports with GPS have **Open this route in Google Maps**. Apps can't embed or control Google
  Maps itself, so the app hands over to it; recording continues in the background.
- **Voice and Gemini:** the mic button understands these commands:

  | Say | Does |
  |---|---|
  | "navigate home", "take me to MG Road" | Starts Google Maps navigation |
  | "nearest petrol pump", "parking" | Searches nearby in Google Maps |
  | "play \<song / artist / playlist\>" | Plays it on YouTube Music |
  | "pause", "next", "previous" | Controls the music |
  | "start the drive", "stop the drive" | Starts or stops recording |
  | "how am I doing?" | Speaks the trip so far: distance, km/L and fuel used (never the cost) |
  | "call Amma", "call 98450 12345" | Finds the contact and calls after a 3-second countdown you can cancel |
  | "answer", "decline", "hang up" | Answers, declines or ends a call |
  | "read my messages" | Reads new messages aloud and marks them read |
  | "reply to Ravi saying on my way", or just "reply" | Replies by voice, after a 5-second countdown you can cancel |
  | "car mode", "exit car mode" | Opens or closes car mode |

  Anything else goes to Gemini as a question. The **Gemini** button opens Gemini, the phone's assistant,
  listening. When a drive ends, the app can speak a short summary (Settings).
- **Car mode** (the Car mode button on the Drive tab, or by itself, see below):
  - A full-screen dashboard in landscape or portrait: big speed, km/L right now with a colour bar, the
    coaching hint, trip average, fuel and cost; Google Maps' next turn (or "Where to?" by voice and quick
    buttons); and the now-playing card. A dock gives Phone, Messages, Maps, YouTube Music, the mic and Exit.
  - It shows over the lock screen and keeps the screen on.
  - Opening Google Maps from car mode puts a **music panel** along the bottom of Maps and a **floating
    mic** over it (see "While Google Maps is navigating" below).
  - **Calls:** an incoming call fills the screen with Answer and Decline; a bar with the caller, the
    timer and End stays on top during the call. The Phone panel has starred contacts and recent calls,
    and "Say a name".
  - **Messages:** WhatsApp, SMS, Telegram and other chat messages show as a banner and are read aloud
    (switch off in Settings). Reply by voice from the banner, the Messages panel or "reply to …". It uses
    the reply button the chat app puts in its notification, the same way Android Auto does, so it only
    works for apps that offer one (WhatsApp, Messages and Telegram do).
  - **Do Not Disturb:** while car mode is on, a "Driving" Do Not Disturb rule silences everything except
    starred contacts, repeat callers, alarms and media.
  - **Auto-reply** (off by default): one reply per chat per drive, never to groups, with your own text.
  - **Opens by itself:** pick the car stereo in Settings. When the phone connects to it, car mode opens
    (with "Display over other apps" allowed), or a "Car connected" notification appears to tap. Starting a
    drive also opens it (Settings). When the drive ends, car mode closes and the report opens; when the
    stereo disconnects and nothing is recording, car mode closes.
- **Trips tab:** every drive with distance, time, km/L, cost and a 0–100 score, plus totals.
- **Slope hint:** when you climb in a high gear (a GPS-measured slope of 4% or more over 150 m, under
  1,700 rpm, with the engine working), the app says "Climbing in a high gear. Move the lever to S", at
  most every 2 minutes; without GPS height it stays silent,
  and shows it as the coaching line. It runs in the recording service, so it works while Google Maps is in
  front. Reports list these climbs, with the extra fuel from the engine running rich. Switch: Settings > Slope hint.
- **Money stays hidden:** every amount spent (live, car mode, reports, trips, tips) shows as "₹ ···".
  Tap one to show all of them for 10 seconds; tap again to hide them sooner.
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
  screen on, car mode options, a list of permissions with Allow buttons, and import of older CSV logs.
- **Fuel price, updated automatically:** the app reads the petrol price from Business Today's daily price
  page for a city (`businesstoday.in/fuel-price/petrol-price-in-<city>-today`). In Settings:
  - **Update the price:** every day (default), every week, at the start of every drive, or only when you
    tap **Update now**. After a failed try it waits half an hour before trying again by itself.
  - **Price for:** leave it empty to use the city you're in. Android's geocoder (Google's location
    service) turns your position into a city name, and Business Today only sees that name. Or type a
    city, and your location isn't used at all.
  - Settings shows the current price, its city and date, and the last try if it failed (for example a
    misspelt city).

  Each update is kept, so every drive is costed at the price on its own day. A price you type in stays
  until the next update; pick "Only when I tap" to keep it.

## Install / update (from the PC, phone on USB debugging)
```powershell
powershell -ExecutionPolicy Bypass -File app\build.ps1 -Install
```
This builds `app/build/drive-assist.apk` and installs it. No Gradle needed: it uses the Android SDK and
Android Studio's built-in JDK. Run without `-Install` to only build; the APK can then be copied to the
phone and opened there.

First run on the phone:
1. Plug in the adapter. Android asks which app should open the USB device: choose **Drive Assist** and
   **Always**. That also gives it USB permission, so later drives start without questions.
2. At the first Start, allow **location** ("While using the app") for the map, and **notifications**
   for the recording notification. Without location it still records, just without a map.
3. On the music card, tap **Allow** and switch on notification access for Drive Assist. That gives the
   song info and direct controls, Google Maps' next turn, and chat messages and calls for car mode. The
   app reads media sessions, Maps' navigation notification, chat message notifications and the call
   notification. Messages are kept in memory only (the last 30, gone when the app closes) and nothing is
   sent anywhere; a reply goes through the chat app's own reply button, only when you send one (or with
   auto-reply switched on). If Android says it's a "restricted
   setting" (only after installing an APK from a file), go to Settings > Apps > Drive Assist > ⋮ >
   **Allow restricted settings** first.
4. Optional: set Home and Work in Settings for "navigate home" and the quick buttons.
5. For car mode, in Settings: pick the **car stereo** (allow "Nearby devices"), then go through the
   **Permissions** card: phone and contacts (calls), Do Not Disturb access, "Display over other apps"
   (car mode opening by itself, and the music panel over Maps) and the microphone (the floating mic).
6. Recommended: Settings > Apps > Drive Assist > Battery > **Unrestricted**, so Samsung never pauses a
   long recording.

## While Google Maps is navigating
**Recording carries on** in the background whatever is on screen; the notification shows it.

From car mode (the Maps button, a "Where to?" button, or "navigate to …"), Maps opens full screen and Drive
Assist adds two things on top of it. Settings > "While Google Maps is open" chooses this or the other two
layouts below.

**Music panel and mic** (the default):
- A slim **panel along the bottom**, only while Maps is navigating: album art, song and artist, Maps'
  ETA (the panel covers Maps' own ETA strip, so it shows it instead), previous / play-pause / next, and
  two buttons:
  - **Expand** (⤢): back to the full car-mode dashboard.
  - **Minimize** (⌄): the panel goes away so Maps has the whole screen; only the mic stays, with a small
    **▲** under it to bring the panel back.
- A **floating mic**: tap it and speak, without leaving Maps. It turns red while listening and shows what
  it heard. It takes the same commands as the mic in the app ("play …", "next", "navigate to …", "call …",
  "read my messages", "reply to …"; anything else goes to Gemini). Drag it anywhere; it remembers the spot
  and always stays fully on screen. What it heard shows in a small note above the panel.
  It needs the **Microphone** permission (Settings > Permissions); without it, the mic opens Drive Assist's
  usual voice screen.
- In landscape the panel starts minimized; ▲ opens it, half the screen wide, in the bottom corner.
- The mic appears whenever car mode is on and Drive Assist is in the background while Maps is navigating
  (or right after Drive Assist opened Maps or YouTube Music); the music panel only while Maps navigates.
  Both go away when you come back to Drive Assist.
- "Play …" opens YouTube Music to start the song; while navigating, Maps comes back to the front by itself
  a few seconds later.
- It needs "Display over other apps" (Settings > Permissions). Without it, the floating dashboard is used.

**Floating dashboard:** the dashboard shrinks to a picture-in-picture window over Maps: speed, km/L right
now (green, amber or red), the next turn and the song, with play/pause and next buttons. Tap the window,
then its expand button, to get the full car mode back. The window is too small for car mode's
Answer/Decline screen, so Android's own call pop-up appears.

**Split screen:** Android's split screen, Maps and Drive Assist side by side. Android doesn't let apps
resize or leave split screen, so use its divider for that.

**Outside car mode,** Maps simply comes to the front. Back in Drive Assist, the Drive tab shows Maps' next
turn, distance and ETA (read from Maps' notification).

**Speech:** Maps speaks its own directions. Drive Assist waits until Maps (or the Google Assistant) has
finished before it speaks, lowers the music while it talks, and if Maps starts an instruction in the
middle of a sentence, it stops and says that sentence again afterwards.

**Calls and messages:** new messages are read aloud as usual; their banner and Reply button are in the
full car mode (Expand), or reply with the floating mic ("reply to …"). For calls, Android's own call
pop-up appears over Maps; "answer" and "hang up" work from the floating mic.

## Power: phone charging while the vLinker is plugged in
The vLinker uses the phone's only USB-C port, so the phone doesn't charge, and car mode with GPS, Maps and
music drains it. A USB-C hub with **USB-PD pass-through** fixes that: it has a USB-C power input (from a
USB-C PD car charger, 20 W or more) and a USB-A data port for the vLinker, and the phone charges while it
talks to the adapter. Plain "Y" splitter cables without PD usually give either charging or data, not
both. Some hubs briefly drop the USB devices when the charger is plugged in or out; the app waits up to a
minute for the adapter to come back (usually about a second), so the drive continues. Tested: an Insignia NS-PU378CHM hub works
(USB-C PD in, vLinker on its USB-A port).

## Files
Drives are saved in **Documents/OBD** on the phone as `obd-<date>-<time>.csv`, with
`obd-<date>-<time>-events.txt` beside each one: a short log of moments the car didn't answer, what the
adapter replied, and any USB drop-outs and reconnects. They have the same columns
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
| `src/.../MainActivity.java` | WebView host, permissions, USB permission, import, Maps / music / voice / Gemini intents, car mode and the floating dashboard |
| `src/.../NavPanel.java`, `VoiceActivity.java` | The music panel and floating mic over Google Maps |
| `src/.../Speaker.java` | Speech that waits for Maps to finish and lowers the music |
| `src/.../MediaListener.java` | Notification access: media sessions, Google Maps' next turn, chat messages and replies, calls |
| `src/.../Car.java` | Car stereo Bluetooth connect/disconnect, and the driving Do Not Disturb rule |
| `src/.../Phone.java` | Contacts, favourites, recent calls, placing and answering calls |
| `src/.../FuelPrice.java` | The daily petrol price for your city |
| `assets/analysis.js` | The drive analysis (plain JS, also runs in Node for testing) |
| `assets/app.js`, `index.html`, `app.css` | The interface |
| `assets/leaflet.*` | Leaflet 1.9.4 for the maps (tiles © OpenStreetMap). Keep assets in `assets/` itself: the Windows build packs subfolders with a backslash the app can't load |
