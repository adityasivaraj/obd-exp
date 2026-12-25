#!/data/data/com.termux/files/usr/bin/bash
# Run one obd_logger.py command on the USB adapter. The home-screen buttons call this; it also
# works by hand in Termux, e.g.   ~/obd-exp/android/obd.sh log --duration 300
#
# Android only lets an app reach a USB device through termux-usb, which asks for permission and
# then starts usb-callback.sh with the device handed over.

HERE="$(cd "$(dirname "$(readlink -f "$0")")/.." && pwd)"
OUT="${OBD_OUTDIR:-$HOME/storage/shared/Documents/OBD}"
CMD=ports                                   # first word that isn't an option, e.g. -v log -> log
for a in "$@"; do case "$a" in -*) ;; *) CMD="$a"; break ;; esac; done

finish() {
    termux-wake-unlock 2>/dev/null
    echo
    read -r -p "Press Enter to close. " _
    exit "${1:-0}"
}

# Ctrl+C reaches the logger directly (it saves and exits); this script must survive it to wait.
trap 'echo " stopping..."' INT

if ! command -v termux-usb >/dev/null; then
    echo "termux-usb is missing. Run  bash $HERE/android/setup.sh  first."
    finish 1
fi
if pgrep -f "obd_logger\.py" >/dev/null; then
    echo "Another OBD command is still running. Tap Stop first, or wait for it to finish."
    finish 1
fi

DEV="$(termux-usb -l | grep -o '/dev/bus/usb/[0-9]*/[0-9]*' | head -n 1)"
if [ -z "$DEV" ]; then
    echo "No USB device found."
    echo "Check that the USB-C adapter is in the phone and the vLinker is in the car's OBD port."
    finish 1
fi

ARGS=("$@")
[ ${#ARGS[@]} -eq 0 ] && ARGS=(ports)
if [ "$CMD" != "ports" ]; then
    if ! mkdir -p "$OUT" 2>/dev/null; then
        OUT="$HERE/logs"
        echo "Phone storage not available (run termux-setup-storage); saving in $OUT instead."
        mkdir -p "$OUT"
    fi
    ARGS+=(--outdir "$OUT")
fi
case "$CMD" in log|scan) termux-wake-lock ;; esac    # keep logging with the screen off

# termux-usb only shows a program's output once it ends, so the callback writes to this terminal.
export OBD_TTY="$(tty)"
export OBD_ARGS="$(printf '%q ' "${ARGS[@]}")"
export OBD_HOME="$HERE"
cd "$HERE" || finish 1
termux-usb -r -E -e "$HERE/android/usb-callback.sh" "$DEV"
status=$?

while pgrep -f "obd_logger\.py" >/dev/null; do sleep 0.3; done    # let it finish saving
[ "$CMD" != "ports" ] && echo "Files are in: $OUT"
finish "$status"
