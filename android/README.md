# Running the logger on an Android phone (one-tap buttons)

Tested design target: Samsung Galaxy S23, vLinker FS USB, USB-A to USB-C adapter (OTG). No root needed.
Android doesn't let apps open the adapter as a serial port. So the logger talks to its FTDI USB chip
directly, through Termux's `termux-usb`.

## One-time setup
1. Install **Termux**, **Termux:API** and **Termux:Widget**, all three from F-Droid
   (https://f-droid.org). Don't mix them with the Play Store versions: they won't work together.
2. Open Termux and get the code:
   ```
   pkg install -y git
   git clone https://github.com/adityasivaraj/obd-exp.git ~/obd-exp
   ```
   (If the repository is private, Git asks for your GitHub username and a personal access token.)
3. Run the setup. It installs Python, libusb and pyserial, creates the buttons and asks for storage access
   (tap Allow):
   ```
   bash ~/obd-exp/android/setup.sh
   ```
4. Add the buttons: long-press the home screen > **Widgets** > **Termux:Widget**, drag it onto the
   home screen. To get single buttons instead of a list, use the 1x1 "Termux shortcut" widget, once per button.
5. Recommended for long logs: Settings > Apps > Termux > Battery > **Unrestricted**. Without it,
   Samsung may pause Termux when the screen is off.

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

Files are in **My Files > Internal storage > Documents > OBD**. Copy them to the PC's `logs/` folder
to analyse or commit them. `info` files contain the VIN.

## Good to know
- The phone can't charge while the adapter is in its USB-C port. A long log uses some battery.
- To update the code later: `cd ~/obd-exp && git pull`, then `bash android/setup.sh` again.
- Extra options work by hand in Termux, for example
  `~/obd-exp/android/obd.sh log --duration 300 --pids RPM,ECT,MAF,LTFT1,STFT1`
  or `~/obd-exp/android/obd.sh -v ports` to see every adapter exchange.
- "No USB device found": check both plugs. A USB-A to USB-C adapter must be an OTG adapter, which most are.
- "could not claim the USB interface": another app (Car Scanner, FORScan etc.) has the adapter.
  Close it, unplug and replug the adapter, and try again.
