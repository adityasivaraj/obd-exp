# OBD logger (EcoSport + vLinker FS)

Read-only logger for ELM327-type adapters. Works on Windows, Linux and Raspberry Pi.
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
```
python obd_logger.py ports            # check the adapter is seen
python obd_logger.py info             # VIN, readiness monitors (incl. catalyst), engine fault codes
python obd_logger.py log              # log all supported engine values to logs/obd-<time>.csv, Ctrl+C to stop
python obd_logger.py log --duration 300 --pids RPM,ECT,MAF,LTFT1,STFT1,O2S11,O2S12,SPEED,LOAD
python obd_logger.py mode06           # on-board test results: catalyst, O2 sensors, misfire counts per cylinder
```
Add `--port COM5` (Windows) or `--port /dev/ttyUSB0` if auto-detect picks the wrong port,
and `-v` to see every adapter exchange when debugging.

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
