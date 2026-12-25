#!/data/data/com.termux/files/usr/bin/bash
# Started by termux-usb (from obd.sh) with the USB device in TERMUX_USB_FD.
eval "set -- $OBD_ARGS"
cd "$OBD_HOME" || exit 1
exec python obd_logger.py --usb-fd "$TERMUX_USB_FD" "$@" <"$OBD_TTY" >"$OBD_TTY" 2>&1
