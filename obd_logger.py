#!/usr/bin/env python3
"""
obd_logger.py - read-only OBD-II logger for ELM327-type adapters (tested design target:
Vgate vLinker FS USB on a 2016 Ford EcoSport 1.5 Ti-VCT, HS-CAN 500 kbps).

Runs on Windows, Linux and Raspberry Pi. Only dependency: pyserial
    pip install pyserial
On an Android phone it runs in Termux with one-tap buttons: see android/README.md.

Commands
    python obd_logger.py ports                     list serial ports
    python obd_logger.py info                      adapter, voltage, VIN, readiness monitors, fault codes
                                                   (saved to logs/info-<date>-<time>.txt)
    python obd_logger.py log [--duration 600]      log all supported engine values to CSV (Ctrl+C to stop)
    python obd_logger.py mode06                    on-board test results (catalyst, O2 sensors, misfire counts)
                                                   (saved to logs/mode06-<date>-<time>.txt)
    python obd_logger.py scan --ecu 7E1 --start 0000 --end FFFF
                                                   read-only discovery of Ford extra data IDs (service 0x22)

Common options: --port COM5 or /dev/ttyUSB0 (auto-detected if omitted), --baud 115200
                --usb-fd N (Android: USB device handed over by termux-usb; set by android/obd.sh)

SAFETY: this tool only ever sends read services (01, 03, 06, 07, 09, 0A, 22) plus adapter AT
commands. It never clears codes, writes, resets modules or opens diagnostic sessions.
Close FORScan before running it: only one program can use the adapter at a time.
"""
import argparse
import contextlib
import csv
import ctypes
import io
import json
import os
import re
import sys
import time
from datetime import datetime

try:
    import serial
except ImportError:
    sys.exit("pyserial is missing: run  pip install pyserial")
try:
    with contextlib.redirect_stderr(io.StringIO()):    # it prints a warning on Android
        from serial.tools import list_ports
except ImportError:          # Android: pyserial can't list ports there, and the USB link doesn't need it
    list_ports = None


def comports():
    return list_ports.comports() if list_ports else []

ALLOWED_SERVICES = {0x01, 0x03, 0x06, 0x07, 0x09, 0x0A, 0x22}

# --------------------------------------------------------------------------- PID table
# pid: (name, unit, byte_count, decode(bytes) -> value)
def _u16(d):
    return d[0] * 256 + d[1]

PIDS = {
    0x04: ("LOAD", "%", 1, lambda d: d[0] * 100 / 255),
    0x05: ("ECT", "C", 1, lambda d: d[0] - 40),
    0x06: ("STFT1", "%", 1, lambda d: (d[0] - 128) * 100 / 128),
    0x07: ("LTFT1", "%", 1, lambda d: (d[0] - 128) * 100 / 128),
    0x0B: ("MAP", "kPa", 1, lambda d: d[0]),
    0x0C: ("RPM", "rpm", 2, lambda d: _u16(d) / 4),
    0x0D: ("SPEED", "km/h", 1, lambda d: d[0]),
    0x0E: ("SPARKADV", "deg", 1, lambda d: d[0] / 2 - 64),
    0x0F: ("IAT", "C", 1, lambda d: d[0] - 40),
    0x10: ("MAF", "g/s", 2, lambda d: _u16(d) / 100),
    0x11: ("TP", "%", 1, lambda d: d[0] * 100 / 255),
    0x14: ("O2S11", "V", 2, lambda d: d[0] / 200),
    0x15: ("O2S12", "V", 2, lambda d: d[0] / 200),
    0x1F: ("RUNTIME", "s", 2, _u16),
    0x21: ("DIST_MIL", "km", 2, _u16),
    0x2C: ("EGR_CMD", "%", 1, lambda d: d[0] * 100 / 255),
    0x2E: ("EVAP_PURGE", "%", 1, lambda d: d[0] * 100 / 255),
    0x2F: ("FUEL_LEVEL", "%", 1, lambda d: d[0] * 100 / 255),
    0x30: ("WARMUPS", "", 1, lambda d: d[0]),
    0x31: ("DIST_CLR", "km", 2, _u16),
    0x33: ("BARO", "kPa", 1, lambda d: d[0]),
    0x3C: ("CAT_TEMP11", "C", 2, lambda d: _u16(d) / 10 - 40),
    0x42: ("MODULE_V", "V", 2, lambda d: _u16(d) / 1000),
    0x43: ("ABS_LOAD", "%", 2, lambda d: _u16(d) * 100 / 255),
    0x44: ("LAMBDA_CMD", "", 2, lambda d: _u16(d) * 2 / 65536),
    0x45: ("TP_REL", "%", 1, lambda d: d[0] * 100 / 255),
    0x46: ("AMBIENT", "C", 1, lambda d: d[0] - 40),
    0x47: ("TP_B", "%", 1, lambda d: d[0] * 100 / 255),
    0x49: ("APP_D", "%", 1, lambda d: d[0] * 100 / 255),
    0x4A: ("APP_E", "%", 1, lambda d: d[0] * 100 / 255),
    0x4C: ("TAC_CMD", "%", 1, lambda d: d[0] * 100 / 255),
    0x5C: ("OIL_TEMP", "C", 1, lambda d: d[0] - 40),
}
# Byte length of every PID we might see in a multi-PID reply (needed to split it)
# Slow-changing values: read every 10th cycle so the fast ones update more often
SLOW = {0x1F, 0x21, 0x30, 0x31, 0x33, 0x2F, 0x46, 0x42, 0x2E, 0x2C, 0x3C, 0x5C}
EXTRA_LEN = {0x01: 4, 0x03: 2, 0x13: 1, 0x1C: 1, 0x41: 4}

MID_NAMES = {
    0x01: "O2 sensor B1S1", 0x02: "O2 sensor B1S2", 0x21: "Catalyst B1",
    0x31: "EGR", 0x35: "VVT B1", 0x39: "EVAP 0.150in", 0x3A: "EVAP 0.090in", 0x3B: "EVAP 0.040in",
    0x3C: "EVAP 0.020in", 0x3D: "Purge flow", 0x41: "O2 heater B1S1", 0x42: "O2 heater B1S2",
    0x81: "Fuel system B1", 0xA1: "Misfire general", 0xA2: "Misfire cyl 1",
    0xA3: "Misfire cyl 2", 0xA4: "Misfire cyl 3", 0xA5: "Misfire cyl 4",
}


class AdapterError(Exception):
    pass


class Tee:
    """Send printed output to the screen and to a report file at the same time."""

    def __init__(self, screen, f):
        self.screen, self.f = screen, f

    def write(self, text):
        self.screen.write(text)
        self.f.write(text)
        self.f.flush()

    def flush(self):
        self.screen.flush()
        self.f.flush()


def run_saved(func, args):
    """Run info/mode06 and keep a copy of the output in <outdir>/<cmd>-<date>-<time>.txt"""
    os.makedirs(args.outdir, exist_ok=True)
    now = datetime.now()
    path = os.path.join(args.outdir, f"{args.cmd}-{now:%Y%m%d-%H%M%S}.txt")
    screen = sys.stdout
    with open(path, "w", encoding="utf-8") as f:
        sys.stdout = Tee(screen, f)
        try:
            print(f"{args.cmd} report, {now:%Y-%m-%d %H:%M:%S}")
            func(args)
        except SystemExit as e:            # e.g. adapter not found: keep the reason in the file
            f.write(f"{e}\n")
            raise
        finally:
            sys.stdout = screen
    print(f"\nSaved to {path}")


# --------------------------------------------------------------------------- adapter
class ELM:
    def __init__(self, port, baud, verbose=False, link=None):
        self.verbose = verbose
        self.ser = link or serial.Serial(port, baud, timeout=0.05)
        self.header = None

    def close(self):
        try:
            self.ser.close()
        except Exception:
            pass

    def raw(self, cmd, timeout=5.0):
        """Send one line and wait for the '>' prompt. Return the reply text without it.
        Waiting for the prompt (instead of a short fixed delay) keeps a slow reply from
        leaking into the next command's answer."""
        self.ser.reset_input_buffer()
        self.ser.write((cmd + "\r").encode("ascii"))
        buf = b""
        end = time.time() + timeout
        while time.time() < end:
            chunk = self.ser.read(256)
            if chunk:
                buf += chunk
                if b">" in buf:
                    break
        text = buf.decode("ascii", "replace").replace(">", "")
        if self.verbose:
            print(f"  >> {cmd!r:20} << {text.strip()!r}")
        return text

    def lines(self, cmd, timeout=5.0):
        out = []
        for ln in re.split(r"[\r\n]+", self.raw(cmd, timeout)):
            ln = ln.strip().replace(" ", "")
            if ln and ln.upper() != cmd.upper().replace(" ", ""):
                out.append(ln.upper())
        return out

    def init(self):
        self.raw("ATZ", timeout=3)
        time.sleep(0.5)
        for c in ("ATE0", "ATL0", "ATS0", "ATH1", "ATCAF1", "ATAT1", "ATSP6"):
            self.raw(c)
        self.raw("0100", timeout=10)   # first request may print SEARCHING...; let it finish
        ident = " ".join(self.lines("ATI"))
        volts = " ".join(self.lines("ATRV"))
        return ident, volts

    def set_ecu(self, tx):
        """Address requests to one module (e.g. 7E0 engine, 7E1 gearbox) and only listen to it."""
        tx = tx.upper()
        if self.header == tx:
            return
        rx = "%03X" % (int(tx, 16) + 8)
        self.raw("ATSH" + tx)
        self.raw("ATCRA" + rx)
        self.header = tx

    def request(self, hexreq, timeout=5.0):
        """Send a diagnostic request, return {sender: payload bytes} with ISO-TP frames joined."""
        svc = int(hexreq[:2], 16)
        if svc not in ALLOWED_SERVICES:
            raise AdapterError(f"refusing to send service {svc:02X}: not a read-only service")
        frames = {}
        for ln in self.lines(hexreq, timeout):
            if not re.fullmatch(r"[0-9A-F]{3}[0-9A-F]+", ln) or len(ln) < 5:
                if any(k in ln for k in ("NODATA", "ERROR", "UNABLE", "STOPPED", "CANERROR", "BUFFERFULL")):
                    continue
                continue
            frames.setdefault(ln[:3], []).append(bytes.fromhex(ln[3:] if len(ln[3:]) % 2 == 0 else ln[3:-1]))
        out = {}
        for sender, fr in frames.items():
            payload = _join_isotp(fr)
            if payload:
                out[sender] = payload
        return out

    def first(self, hexreq, timeout=5.0):
        r = self.request(hexreq, timeout)
        return next(iter(r.values()), None)


def _join_isotp(frames):
    if not frames:
        return b""
    f0 = frames[0]
    pci = f0[0] >> 4
    if pci == 0:                                   # single frame
        n = f0[0] & 0x0F
        return f0[1:1 + n]
    if pci == 1:                                   # first frame + consecutive frames
        n = ((f0[0] & 0x0F) << 8) | f0[1]
        data = bytearray(f0[2:])
        for f in sorted(frames[1:], key=lambda x: x[0] & 0x0F) if len(frames) <= 16 else frames[1:]:
            if f[0] >> 4 == 2:
                data += f[1:]
        return bytes(data[:n])
    return b""


# --------------------------------------------------------------------------- Android USB link
class _DevDesc(ctypes.Structure):
    _fields_ = [("bLength", ctypes.c_uint8), ("bDescriptorType", ctypes.c_uint8),
                ("bcdUSB", ctypes.c_uint16), ("bDeviceClass", ctypes.c_uint8),
                ("bDeviceSubClass", ctypes.c_uint8), ("bDeviceProtocol", ctypes.c_uint8),
                ("bMaxPacketSize0", ctypes.c_uint8), ("idVendor", ctypes.c_uint16),
                ("idProduct", ctypes.c_uint16), ("bcdDevice", ctypes.c_uint16),
                ("iManufacturer", ctypes.c_uint8), ("iProduct", ctypes.c_uint8),
                ("iSerialNumber", ctypes.c_uint8), ("bNumConfigurations", ctypes.c_uint8)]


def _load_libusb():
    names = ["libusb-1.0.so", os.path.join(os.environ.get("PREFIX", ""), "lib", "libusb-1.0.so")]
    for name in names:
        try:
            lib = ctypes.CDLL(name)
            break
        except OSError:
            pass
    else:
        sys.exit("libusb is missing: in Termux run  pkg install libusb")
    P, I, U8, U16, UI = ctypes.c_void_p, ctypes.c_int, ctypes.c_uint8, ctypes.c_uint16, ctypes.c_uint
    for fn, res, argt in (
            ("libusb_set_option", I, [P, I]),
            ("libusb_init", I, [ctypes.POINTER(P)]),
            ("libusb_wrap_sys_device", I, [P, ctypes.c_ssize_t, ctypes.POINTER(P)]),
            ("libusb_get_device", P, [P]),
            ("libusb_get_device_descriptor", I, [P, ctypes.POINTER(_DevDesc)]),
            ("libusb_get_max_packet_size", I, [P, U8]),
            ("libusb_get_string_descriptor_ascii", I, [P, U8, ctypes.c_char_p, I]),
            ("libusb_set_auto_detach_kernel_driver", I, [P, I]),
            ("libusb_claim_interface", I, [P, I]),
            ("libusb_release_interface", I, [P, I]),
            ("libusb_close", None, [P]),
            ("libusb_exit", None, [P]),
            ("libusb_control_transfer", I, [P, U8, U8, U16, U16, ctypes.c_char_p, U16, UI]),
            ("libusb_bulk_transfer", I, [P, U8, ctypes.c_char_p, I, ctypes.POINTER(I), UI]),
            ("libusb_error_name", ctypes.c_char_p, [I])):
        f = getattr(lib, fn)
        f.restype, f.argtypes = res, argt
    return lib


def ftdi_divisor(baud):
    """FTDI baud-rate code for FT232R / FT-X chips (3 MHz base clock, 1/8 fractions)."""
    eighths = round(3000000 * 8 / baud)
    if eighths <= 8:
        return 0                                   # 3 Mbaud
    if eighths <= 12:
        return 1                                   # 2 Mbaud
    whole, frac = divmod(eighths, 8)
    return whole | ((0, 3, 2, 4, 1, 5, 6, 7)[frac] << 14)


class FtdiUsb:
    """The vLinker FS has an FTDI USB-serial chip. Android apps can't open /dev/ttyUSB*, but
    termux-usb hands over the USB device itself, so this does the small part of the FTDI driver
    we need through libusb. It offers the same calls ELM makes on serial.Serial."""
    EP_IN, EP_OUT = 0x81, 0x02

    def __init__(self, fd, timeout=0.05):
        self.timeout = timeout
        self.buf = b""
        self.lib = lib = _load_libusb()
        self.ctx, self.h = ctypes.c_void_p(), ctypes.c_void_p()
        lib.libusb_set_option(None, 2)             # NO_DEVICE_DISCOVERY: needed without root
        self._check(lib.libusb_init(ctypes.byref(self.ctx)), "start libusb")
        self._check(lib.libusb_wrap_sys_device(self.ctx, fd, ctypes.byref(self.h)), "open the USB device")
        dev = lib.libusb_get_device(self.h)
        d = _DevDesc()
        lib.libusb_get_device_descriptor(dev, ctypes.byref(d))
        name = ctypes.create_string_buffer(64)
        n = lib.libusb_get_string_descriptor_ascii(self.h, d.iProduct, name, 64) if d.iProduct else 0
        self.name = f"{d.idVendor:04x}:{d.idProduct:04x} {name.value[:max(n, 0)].decode('ascii', 'replace')}".strip()
        if d.idVendor != 0x0403:
            print(f"Warning: USB device {self.name} is not an FTDI chip; this link may not work.")
        self.mps = lib.libusb_get_max_packet_size(dev, self.EP_IN)
        if self.mps <= 2:
            self.mps = 64
        lib.libusb_set_auto_detach_kernel_driver(self.h, 1)
        self._check(lib.libusb_claim_interface(self.h, 0), "claim the USB interface")
        self.claimed = True
        for req, val in ((0, 0), (1, 0x0303), (2, 0), (4, 0x0008), (9, 2), (0, 1), (0, 2)):
            self._ctrl(req, val)   # reset, DTR+RTS on, no flow control, 8N1, 2 ms latency, purge

    def _check(self, rc, what):
        if rc < 0:
            err = self.lib.libusb_error_name(rc).decode()
            raise serial.SerialException(f"could not {what}: {err}")
        return rc

    def _ctrl(self, req, value, index=0):
        self._check(self.lib.libusb_control_transfer(self.h, 0x40, req, value, index, None, 0, 1000),
                    f"configure the adapter (request {req})")

    def set_baud(self, baud):
        div = ftdi_divisor(baud)
        self._ctrl(3, div & 0xFFFF, div >> 16)

    def _pull(self, ms):
        """One bulk read. Every USB packet starts with 2 FTDI status bytes: drop them."""
        size = self.mps * 4
        raw = ctypes.create_string_buffer(size)
        got = ctypes.c_int(0)
        rc = self.lib.libusb_bulk_transfer(self.h, self.EP_IN, raw, size, ctypes.byref(got), max(1, int(ms)))
        if rc < 0 and rc != -7:                    # -7 = timeout, data so far is still valid
            self._check(rc, "read from the adapter")
        data = raw.raw[:got.value]
        self.buf += b"".join(data[i + 2:i + self.mps] for i in range(0, len(data), self.mps))

    def read(self, size=1):
        end = time.time() + self.timeout
        while not self.buf:
            left = end - time.time()
            if left <= 0:
                break
            self._pull(left * 1000)
        out, self.buf = self.buf[:size], self.buf[size:]
        return out

    def write(self, data):
        sent = 0
        while sent < len(data):
            got = ctypes.c_int(0)
            chunk = bytes(data[sent:])
            rc = self.lib.libusb_bulk_transfer(self.h, self.EP_OUT, chunk, len(chunk), ctypes.byref(got), 1000)
            if rc < 0:
                self._check(rc, "write to the adapter")
            sent += got.value
        return sent

    def reset_input_buffer(self):
        self._ctrl(0, 1)
        self.buf = b""

    def close(self):
        if not self.h:
            return
        if getattr(self, "claimed", False):
            self.lib.libusb_release_interface(self.h, 0)
        self.lib.libusb_close(self.h)
        self.lib.libusb_exit(self.ctx)
        self.h = None


# --------------------------------------------------------------------------- helpers
def find_port():
    ports = list(comports())
    if not ports:
        return None
    def score(p):
        s = f"{p.description} {p.manufacturer} {p.hwid}".lower()
        return (("0403" in s or "ftdi" in s) * 4 + ("vlinker" in s or "vgate" in s) * 4
                + ("usb" in s) * 1 + ("ttyusb" in p.device.lower()) * 2)
    return max(ports, key=score).device


def _bauds(args):
    return [args.baud] + [b for b in (115200, 38400, 500000, 2000000) if b != args.baud]


def connect_usb(args):
    try:
        link = FtdiUsb(args.usb_fd)
    except serial.SerialException as e:
        sys.exit(f"USB adapter: {e}\n(Unplug and replug the adapter, then try again. "
                 "Close any other OBD app first.)")
    print("USB device:", link.name)
    for baud in _bauds(args):
        link.set_baud(baud)
        elm = ELM(None, baud, args.verbose, link=link)
        ident, volts = elm.init()
        if "ELM" in ident.upper() or "V" in volts.upper():
            print(f"Adapter on USB @ {baud}: {ident}   battery {volts}")
            return elm
    link.close()
    sys.exit("No ELM327-compatible reply over USB. Is the adapter plugged into the car?")


def connect(args):
    if args.usb_fd is not None:
        return connect_usb(args)
    port = args.port or find_port()
    if not port:
        sys.exit("No serial port found. Plug in the adapter, or pass --port (e.g. COM5 or /dev/ttyUSB0).")
    for baud in _bauds(args):
        try:
            elm = ELM(port, baud, args.verbose)
        except serial.SerialException as e:
            sys.exit(f"Cannot open {port}: {e}\n(Linux: add yourself to the 'dialout' group; "
                     "Windows: close FORScan first.)")
        ident, volts = elm.init()
        if "ELM" in ident.upper() or "V" in volts.upper():
            print(f"Adapter on {port} @ {baud}: {ident}   battery {volts}")
            return elm
        elm.close()
    sys.exit(f"No ELM327-compatible reply on {port}. Is the adapter plugged into the car?")


def supported_pids(elm):
    elm.set_ecu("7E0")
    sup = set()
    base = 0x00
    while base <= 0xC0:
        p = elm.first("01%02X" % base)
        if not p or p[0] != 0x41 or len(p) < 6:
            break
        bits = int.from_bytes(p[2:6], "big")
        for i in range(32):
            if bits & (1 << (31 - i)):
                sup.add(base + i + 1)
        if not (bits & 1):
            break
        base += 0x20
    return sup


def poll_mode01(elm, pids, batch):
    """Read several PIDs per request (CAN allows up to 6). Returns {pid: raw bytes}."""
    vals = {}
    for i in range(0, len(pids), batch):
        group = pids[i:i + batch]
        p = elm.first("01" + "".join("%02X" % x for x in group))
        if not p or p[0] != 0x41:
            continue
        j = 1
        while j < len(p):
            pid = p[j]
            n = PIDS[pid][2] if pid in PIDS else EXTRA_LEN.get(pid)
            if n is None or j + 1 + n > len(p):
                break
            vals[pid] = p[j + 1:j + 1 + n]
            j += 1 + n
    return vals


def safe_formula(expr, data):
    names = {k: (data[i] if i < len(data) else 0) for i, k in enumerate("ABCDEFGH")}
    return eval(expr, {"__builtins__": {}}, names)  # formula comes from your own config file


def load_custom(path):
    if not path or not os.path.exists(path):
        return []
    with open(path, encoding="utf-8") as f:
        items = json.load(f)
    return [x for x in items if not x.get("disabled")]


def dtc_text(b1, b2):
    return "PCBU"[b1 >> 6] + "%d%X%02X" % ((b1 >> 4) & 3, b1 & 0xF, b2)


def read_dtcs(elm, svc):
    p = elm.first("%02X" % svc, timeout=2)
    if not p or p[0] != svc + 0x40:
        return None
    body = p[2:] if len(p) % 2 == 0 else p[1:]    # CAN replies carry a count byte
    codes = [dtc_text(body[i], body[i + 1]) for i in range(0, len(body) - 1, 2)
             if body[i] or body[i + 1]]
    return codes


# --------------------------------------------------------------------------- commands
def cmd_ports(args):
    if args.usb_fd is not None:                    # Android: no serial ports, just test the adapter
        connect(args).close()
        print("Adapter OK.")
        return
    for p in comports():
        print(f"{p.device:15} {p.description}  [{p.hwid}]")
    print("auto-pick:", find_port())


def cmd_info(args):
    elm = connect(args)
    try:
        elm.set_ecu("7E0")
        vin = elm.first("0902", timeout=2)
        if vin and vin[0] == 0x49:
            print("VIN:", bytes(c for c in vin[3:] if 32 <= c < 127).decode())
        sup = supported_pids(elm)
        print("Supported mode-01 PIDs:", " ".join("%02X" % x for x in sorted(sup)))
        print("  known names:", ", ".join(PIDS[x][0] for x in sorted(sup) if x in PIDS))
        p = elm.first("0101")
        if p and p[0] == 0x41:
            a, b, c, d = p[2:6]
            print(f"\nCheck-engine light: {'ON' if a & 0x80 else 'off'}   stored emission codes: {a & 0x7F}")
            print("Readiness monitors (spark-ignition):")
            for bit, name in enumerate(("Misfire", "Fuel system", "Components")):
                if b & (1 << bit):
                    print(f"  {name:22} {'NOT complete' if b & (1 << (bit + 4)) else 'complete'}")
            for bit, name in enumerate(("Catalyst", "Heated catalyst", "EVAP system", "Secondary air",
                                        "A/C refrigerant", "O2 sensor", "O2 sensor heater", "EGR/VVT")):
                if c & (1 << bit):
                    print(f"  {name:22} {'NOT complete' if d & (1 << bit) else 'complete'}")
        for svc, label in ((0x03, "Stored"), (0x07, "Pending"), (0x0A, "Permanent")):
            codes = read_dtcs(elm, svc)
            print(f"{label} codes (engine):", "none" if codes == [] else (codes or "no reply"))
    finally:
        elm.close()


def cmd_mode06(args):
    elm = connect(args)
    try:
        elm.set_ecu("7E0")
        mids = []
        for base in range(0x00, 0x100, 0x20):
            p = elm.first("06%02X" % base, timeout=2)
            if not p or p[0] != 0x46 or len(p) < 5:
                break
            bits = int.from_bytes(p[2:6] if len(p) >= 6 else p[1:5], "big")
            mids += [base + i + 1 for i in range(32) if bits & (1 << (31 - i)) and (base + i + 1) % 0x20]
            if not bits & 1:
                break
        print("On-board test results (raw units; PASS = min <= value <= max;")
        print("  'not run' = value and limits all 0, 'no range' = min above max: the test hasn't run since codes were cleared)")
        print(f"{'MID':4} {'test':20} {'TID':4} {'unit':5} {'value':>7} {'min':>7} {'max':>7}  result")
        for mid in mids:
            p = elm.first("06%02X" % mid, timeout=2)
            if not p or p[0] != 0x46:
                continue
            body = p[1:]
            for k in range(0, len(body) - 8, 9):
                r = body[k:k + 9]
                if r[0] != mid:
                    continue
                v, lo, hi = _u16(r[3:5]), _u16(r[5:7]), _u16(r[7:9])
                if v == lo == hi == 0:
                    ok = "not run"
                elif lo > hi:
                    ok = "no range"
                else:
                    ok = "PASS" if lo <= v <= hi else "FAIL"
                print(f"{mid:02X}   {MID_NAMES.get(mid, ''):20} {r[1]:02X}   {r[2]:02X}    {v:7} {lo:7} {hi:7}  {ok}")
    finally:
        elm.close()


def cmd_log(args):
    elm = connect(args)
    custom = load_custom(args.custom)
    try:
        sup = supported_pids(elm)
        pids = [x for x in PIDS if x in sup]
        if args.pids:
            want = {s.strip().upper() for s in args.pids.split(",")}
            pids = [x for x in pids if PIDS[x][0] in want]
        if not pids and not custom:
            sys.exit("No supported PIDs found - is the ignition on?")
        # test whether the engine module answers multi-PID requests
        batch = args.batch
        if batch > 1 and len(pids) > 1 and len(poll_mode01(elm, pids[:2], 2)) < 2:
            batch = 1
        print(f"Logging {len(pids)} engine values (batch {batch}) + {len(custom)} custom values")
        cols = [f"{PIDS[x][0]}({PIDS[x][1]})" for x in pids] + \
               [f"{c['name']}({c.get('unit', '')})" for c in custom]
        os.makedirs(args.outdir, exist_ok=True)
        path = os.path.join(args.outdir, f"obd-{datetime.now():%Y%m%d-%H%M%S}.csv")
        f = open(path, "w", newline="", encoding="utf-8")
        w = csv.writer(f)
        w.writerow(["timestamp", "t(s)"] + cols)
        print("Writing", path, "- press Ctrl+C to stop")
        t0 = time.time()
        n = 0
        last_print = 0
        try:
            while True:
                now = time.time()
                if args.duration and now - t0 > args.duration:
                    break
                elm.set_ecu("7E0")
                cycle_pids = [x for x in pids if x not in SLOW or n % 10 == 0]
                raw = poll_mode01(elm, cycle_pids, batch)
                row = [datetime.now().isoformat(timespec="milliseconds"), round(now - t0, 3)]
                vals = {}
                for x in pids:
                    if x in raw:
                        try:
                            vals[x] = round(PIDS[x][3](raw[x]), 3)
                        except Exception:
                            vals[x] = ""
                    row.append(vals.get(x, ""))
                for c in custom:
                    elm.set_ecu(c.get("ecu", "7E0"))
                    p = elm.first("22" + c["did"])
                    v = ""
                    if p and p[0] == 0x62 and p[1:3].hex().upper() == c["did"].upper():
                        try:
                            v = round(safe_formula(c.get("formula", "A"), p[3:]), 3)
                        except Exception:
                            v = p[3:].hex()
                    row.append(v)
                w.writerow(row)
                n += 1
                if n % 20 == 0:
                    f.flush()
                if now - last_print > 1:
                    last_print = now
                    show = [(PIDS[x][0], vals.get(x)) for x in pids if PIDS[x][0] in
                            ("RPM", "ECT", "LTFT1", "STFT1", "O2S11", "O2S12", "MAF", "SPEED")]
                    print(f"\r{now - t0:7.1f}s {n / max(now - t0, 1e-3):4.1f} rows/s  " +
                          "  ".join(f"{k}={v}" for k, v in show), end="", flush=True)
        except KeyboardInterrupt:
            pass
        f.close()
        print(f"\nSaved {n} rows to {path}")
    finally:
        elm.close()


def cmd_scan(args):
    elm = connect(args)
    try:
        elm.set_ecu(args.ecu)
        elm.raw("ATST19")              # ~100 ms reply timeout: unanswered IDs time out quickly
        start, end = int(args.start, 16), int(args.end, 16)
        os.makedirs(args.outdir, exist_ok=True)
        path = os.path.join(args.outdir, f"scan-{args.ecu}-{args.start}-{args.end}-{datetime.now():%Y%m%d-%H%M%S}.csv")
        found = 0
        t0 = time.time()
        with open(path, "w", newline="", encoding="utf-8") as f:
            w = csv.writer(f)
            w.writerow(["ecu", "did", "bytes", "hex"] + [f"read{i + 1}" for i in range(args.repeat - 1)])
            for did in range(start, end + 1):
                p = elm.first("22%04X" % did, timeout=3)
                if p and p[0] == 0x62 and _u16(p[1:3]) == did:
                    reads = [p[3:].hex().upper()]
                    for _ in range(args.repeat - 1):
                        q = elm.first("22%04X" % did, timeout=3)
                        reads.append(q[3:].hex().upper() if q and q[0] == 0x62 else "")
                    w.writerow([args.ecu, "%04X" % did, len(p) - 3] + reads)
                    found += 1
                    f.flush()
                if did % 64 == 0:
                    rate = (did - start + 1) / max(time.time() - t0, 1e-3)
                    left = (end - did) / max(rate, 1e-3)
                    print(f"\r{args.ecu} DID {did:04X}  found {found}  {rate:5.1f}/s  ~{left / 60:5.1f} min left",
                          end="", flush=True)
        print(f"\nDone: {found} IDs answered. Saved {path}")
    except KeyboardInterrupt:
        print("\nStopped.")
    finally:
        elm.close()


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--port")
    ap.add_argument("--baud", type=int, default=115200)
    ap.add_argument("-v", "--verbose", action="store_true", help="print every adapter exchange")
    env_fd = os.environ.get("TERMUX_USB_FD")
    ap.add_argument("--usb-fd", type=int, default=int(env_fd) if env_fd else None,
                    help="Android: USB file descriptor from termux-usb (android/obd.sh sets it)")
    sub = ap.add_subparsers(dest="cmd", required=True)
    sub.add_parser("ports")
    for name in ("info", "mode06"):
        rp = sub.add_parser(name)
        rp.add_argument("--outdir", default="logs", help="where the timestamped report is saved")
    lg = sub.add_parser("log")
    lg.add_argument("--duration", type=float, help="seconds (default: until Ctrl+C)")
    lg.add_argument("--pids", help="comma list of names to log, e.g. RPM,ECT,LTFT1 (default: all supported)")
    lg.add_argument("--batch", type=int, default=6, help="PIDs per request (1-6)")
    lg.add_argument("--custom", default="custom_dids.json", help="Ford extra values file (optional)")
    lg.add_argument("--outdir", default="logs")
    sc = sub.add_parser("scan")
    sc.add_argument("--ecu", default="7E1", help="7E0 engine, 7E1 gearbox")
    sc.add_argument("--start", default="0000")
    sc.add_argument("--end", default="FFFF")
    sc.add_argument("--repeat", type=int, default=2, help="reads per answering ID (to spot live values)")
    sc.add_argument("--outdir", default="logs")
    args = ap.parse_args()
    func = {"ports": cmd_ports, "info": cmd_info, "log": cmd_log, "mode06": cmd_mode06, "scan": cmd_scan}[args.cmd]
    try:
        if args.cmd in ("info", "mode06"):
            run_saved(func, args)
        else:
            func(args)
    except KeyboardInterrupt:                      # Ctrl+C or the Stop button during info/mode06
        sys.exit("\nStopped.")


if __name__ == "__main__":
    main()
