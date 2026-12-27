# Running the logger on an Android phone (one-tap buttons)

> For drive analysis (map, efficient/inefficient stretches, tips) use the **Drive Assist** app instead:
> [../app/README.md](../app/README.md). It needs no Termux. These buttons still work for the raw commands.

Tested design target: Samsung Galaxy S23, vLinker FS USB, USB-A to USB-C adapter (OTG). No root needed.
Android doesn't let apps open the adapter as a serial port. So the logger talks to its FTDI USB chip
directly, through Termux's `termux-usb`.

## One-time setup
1. Install **Termux**, **Termux:API** and **Termux:Widget**, all three from F-Droid
   (https://f-droid.org). Don't mix them with the Play Store versions: they won't work together.
2. Get the code into Termux, either way:
   - **From the PC over USB (adb)**, with USB debugging on. In PowerShell, from this project folder:
     ```powershell
     $adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
     & $adb shell mkdir -p /sdcard/Download/obd-exp/android
     & $adb push obd_logger.py README.md custom_dids.example.json /sdcard/Download/obd-exp/
     & $adb push android/. /sdcard/Download/obd-exp/android/
     ```
     Then in Termux (run `termux-setup-storage` first if Termux has never had storage access):
     ```
     cp -r /sdcard/Download/obd-exp ~/
     ```
     You can delete `Download/obd-exp` on the phone afterwards.
   - **From GitHub**, in Termux:
     ```
     pkg install -y git
     git clone https://github.com/adityasivaraj/obd-exp.git ~/obd-exp
     ```
     (If the repository is private, Git asks for your GitHub username and a personal access token.)
3. Run the setup in Termux. It first brings all Termux packages up to date (installing new packages on an
   out-of-date Termux breaks Python's pip). Your changed config files are kept. Then it installs Python,
   libusb and pyserial, creates the buttons and asks for storage access (tap Allow). The first run can take
   several minutes:
   ```
   bash ~/obd-exp/android/setup.sh
   ```
4. Add the buttons: long-press the home screen > **Widgets** > **Termux:Widget**, drag it onto the
   home screen. To get single buttons instead of a list, use the 1x1 "Termux shortcut" widget, once per button.
5. Recommended for long logs: Settings > Apps > Termux > Battery > **Unrestricted**. Without it,
   Samsung may pause Termux when the screen is off. Or, from the PC over adb:
   ```powershell
   & $adb shell dumpsys deviceidle whitelist +com.termux
   & $adb shell cmd appops set com.termux RUN_ANY_IN_BACKGROUND allow
   ```

## Buttons
| Button | Does | Saved in Documents/OBD as |
|---|---|---|
| OBD 1 Test adapter | Checks the phone can talk to the vLinker, shows battery voltage | (screen only) |
| OBD 2 Info | VIN, readiness monitors, fault codes | `info-<date>-<time>.txt` |
| OBD 3 Mode06 | On-board test results | `mode06-<date>-<time>.txt` |
| OBD 4 Start log | Logs all supported engine values until you stop it | `obd-<date>-<time>.csv` |
| OBD 5 Stop | Stops a running log or scan. The file is saved first | |
| OBD 6 Gearbox scan | Full read-only scan of the gearbox module (takes a long time) | `scan-7E1-...csv` |

Each button opens a Termux window with the output. Tap **Enter** to close it when it's done.
You can also stop a log in that window with **CTRL** (extra-keys row) then **C**, the same as on the PC.
Only one command can use the adapter at a time.

The first time, and usually after replugging, Android asks whether Termux:API may use the
USB device: tap **OK**.

## Getting the files onto the PC
Files are saved on the phone in **My Files > Internal storage > Documents > OBD**, with the same
timestamped names as on the PC. If Termux has no storage access they go to `~/obd-exp/logs` instead,
and the window says so. `info` files contain the VIN, so keep them out of anything you post publicly.

**Over adb (best):** connect the phone with USB debugging on, and in PowerShell from this project folder:
```powershell
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" pull /sdcard/Documents/OBD/. logs/
```
This copies the whole folder into `logs/`. Files already copied are overwritten with identical copies,
so it's safe to run after every drive.

**Without adb:** with the phone set to file transfer, open **This PC > Galaxy S23 > Internal storage >
Documents > OBD** in File Explorer and drag the files into `logs/`. Or select them in My Files and
share them with Quick Share or Google Drive.

## Updating the code on the phone
- Copied over adb: push the files again as in setup step 2, then in Termux
  `cp -r /sdcard/Download/obd-exp ~/` (overwrites the old files) and `bash ~/obd-exp/android/setup.sh`.
- Cloned from GitHub: `cd ~/obd-exp && git pull`, then `bash android/setup.sh`.

## Good to know
- The phone can't charge while the adapter is in its USB-C port. A long log uses some battery.
- Extra options work by hand in Termux, for example
  `~/obd-exp/android/obd.sh log --duration 300 --pids RPM,ECT,MAF,LTFT1,STFT1`
  or `~/obd-exp/android/obd.sh -v ports` to see every adapter exchange.
- "No USB device found": check both plugs. A USB-A to USB-C adapter must be an OTG adapter, which most are.
- "could not claim the USB interface": another app (Car Scanner, FORScan etc.) has the adapter.
  Close it, unplug and replug the adapter, and try again.
