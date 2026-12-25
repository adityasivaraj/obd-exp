#!/data/data/com.termux/files/usr/bin/bash
# Stop button: the same as Ctrl+C, so a log or scan saves its file before it exits.
if pkill -INT -f "obd_logger\.py"; then
    termux-toast "OBD: stopping, file is being saved"
else
    termux-toast "OBD: nothing is running"
fi
