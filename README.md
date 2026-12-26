# OBD logger (EcoSport + vLinker FS)

Read-only logger for ELM327-type adapters. Works on Windows, Linux and Raspberry Pi, and on an
Android phone with one-tap buttons (see [android/README.md](android/README.md)).
Close FORScan first: only one program can use the adapter at a time.

## Setup
```
pip install pyserial
```
Linux / Raspberry Pi: the adapter appears as `/dev/ttyUSB0`. Give your user access once:
```
sudo usermod -aG dialout $USER     # then log out and back in
```

## Use (ignition on, ideally engine running)
Every command below except `ports` saves its own timestamped file in `logs/`. You don't need to add `> file.txt`.

| Command | What it does | Saved as |
|---|---|---|
| `python obd_logger.py ports` | Check the adapter is seen | (screen only) |
| `python obd_logger.py info` | VIN, readiness monitors (incl. catalyst), engine fault codes | `logs/info-<date>-<time>.txt` |
| `python obd_logger.py mode06` | On-board test results: catalyst, O2 sensors, misfire counts per cylinder | `logs/mode06-<date>-<time>.txt` |
| `python obd_logger.py log` | All supported engine values, Ctrl+C to stop | `logs/obd-<date>-<time>.csv` |

`info` and `mode06` print to the screen as well, and end with a `Saved to ...` line. If you don't see
that line, nothing was completed. `info` files contain the VIN, so remove it before sharing them publicly.

To log only some values for a fixed time:
```
python obd_logger.py log --duration 300 --pids RPM,ECT,MAF,LTFT1,STFT1,O2S11,O2S12,SPEED,LOAD
```
Add `--port COM5` (Windows) or `--port /dev/ttyUSB0` before the command name if auto-detect picks the
wrong port, and `-v` in the same place to see every adapter exchange when debugging:
`python obd_logger.py --port COM5 -v info`

### Routine for each drive
Only one command can use the adapter at a time, so run them one after another.
1. Before driving: `info`, then `mode06` (a few seconds each)
2. During the drive: `log`. Include about 5 minutes at a steady 60-80 km/h if you can.
3. After the drive, engine still warm and idling: Ctrl+C to stop `log`, then `mode06` again

### Current checks (fuel trim)
1. Run `info` and `mode06` with the engine warm.
2. Check the air filter and clean the airflow (MAF) sensor: MAF cleaner spray only, engine off, let it
   dry fully. Then `log` the same route again and compare LTFT1 + STFT1 with the earlier logs.
3. If the trim doesn't drop, have a workshop measure fuel pressure.
4. Note the date of each refuel and which petrol it was, so trim changes can be matched to it.
5. Run the gearbox scan below, in Park.

## Android phone
The same commands run on an Android phone (tested: Galaxy S23, vLinker FS over a USB-C OTG adapter)
as one-tap home-screen buttons. Setup, buttons and troubleshooting: [android/README.md](android/README.md).

The phone saves everything in **Documents/OBD**. To copy it into `logs/` here, connect the phone with
USB debugging on and run in PowerShell from this folder:
```powershell
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" pull /sdcard/Documents/OBD/. logs/
```
Without adb, drag the files from **This PC > Galaxy S23 > Internal storage > Documents > OBD** in
File Explorer, or share them from the phone with Quick Share or Google Drive.

## Ford extra values (gearbox etc.)
Standard OBD doesn't include the gearbox clutch data. To find it:
```
python obd_logger.py scan --ecu 7E1                    # gearbox module, full range, read-only (takes a while)
python obd_logger.py scan --ecu 7E1 --start 0000 --end 0FFF   # or in chunks
```
This only sends read requests (service 0x22). The output CSV lists every ID that answered,
read twice so changing (live) values stand out. Once we identify the meaning and formula of an ID,
copy `custom_dids.example.json` to `custom_dids.json`, add the entry, and `log` will record it.

Tip: in Park both clutches are open, so the clutch-slip values equal engine RPM.
An ID that tracks RPM in a TCM scan taken in Park is a clutch-slip candidate.

## Safety
The script refuses to send anything except read services (01, 03, 06, 07, 09, 0A, 22) and
adapter AT commands. It never clears codes, writes, resets modules or changes sessions.
