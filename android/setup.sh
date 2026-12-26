#!/data/data/com.termux/files/usr/bin/bash
# One-time setup on the phone, inside Termux:   bash ~/obd-exp/android/setup.sh
# Safe to run again (e.g. after moving the folder): it recreates the buttons.
set -e
HERE="$(cd "$(dirname "$(readlink -f "$0")")/.." && pwd)"

echo "== Updating Termux packages (new packages on an out-of-date Termux break, e.g. Python's pip)"
pkg upgrade -y -o Dpkg::Options::=--force-confdef -o Dpkg::Options::=--force-confold   # keep your configs

echo "== Installing Python, libusb and the Termux:API tools"
pkg install -y python libusb termux-api
pip install pyserial

chmod +x "$HERE"/android/*.sh

echo "== Creating the home-screen buttons (Termux:Widget)"
mkdir -p "$HOME/.shortcuts/tasks"
rm -f "$HOME"/.shortcuts/OBD* "$HOME"/.shortcuts/tasks/OBD*
button() {    # button <file> <obd.sh arguments...>
    local file="$1"; shift
    printf '#!/data/data/com.termux/files/usr/bin/bash\nexec %q %s\n' "$HERE/android/obd.sh" "$*" > "$file"
    chmod +x "$file"
}
button "$HOME/.shortcuts/OBD 1 Test adapter"  ports
button "$HOME/.shortcuts/OBD 2 Info"          info
button "$HOME/.shortcuts/OBD 3 Mode06"        mode06
button "$HOME/.shortcuts/OBD 4 Start log"     log
button "$HOME/.shortcuts/OBD 6 Gearbox scan"  scan --ecu 7E1
printf '#!/data/data/com.termux/files/usr/bin/bash\nexec %q\n' "$HERE/android/stop.sh" \
    > "$HOME/.shortcuts/tasks/OBD 5 Stop"
chmod +x "$HOME/.shortcuts/tasks/OBD 5 Stop"

if [ ! -d "$HOME/storage/shared" ]; then
    echo "== Asking for access to phone storage, so logs show up in My Files > Documents > OBD"
    termux-setup-storage || true
fi

echo
echo "Done. Now add the buttons: long-press the home screen > Widgets > Termux:Widget."
echo "Reports and logs will be saved in Documents/OBD on the phone."
