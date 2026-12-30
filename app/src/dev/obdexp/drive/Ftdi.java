package dev.obdexp.drive;

import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;

import java.io.IOException;

/**
 * The vLinker FS has an FTDI USB-serial chip. This is the small part of the FTDI driver the
 * logger needs, through Android's USB host API (the same steps as FtdiUsb in obd_logger.py).
 */
final class Ftdi {
    static final int FTDI_VENDOR = 0x0403;

    private final UsbDeviceConnection conn;
    private final UsbInterface intf;
    private final UsbEndpoint in, out;
    private final int mps;
    private final byte[] pkt;
    private byte[] pending = new byte[0];
    final String name;

    Ftdi(UsbManager mgr, UsbDevice dev) throws IOException {
        name = String.format("%04x:%04x %s", dev.getVendorId(), dev.getProductId(),
                dev.getProductName() == null ? "" : dev.getProductName()).trim();
        intf = dev.getInterface(0);
        UsbEndpoint i = null, o = null;
        for (int k = 0; k < intf.getEndpointCount(); k++) {
            UsbEndpoint ep = intf.getEndpoint(k);
            if (ep.getType() != UsbConstants.USB_ENDPOINT_XFER_BULK) continue;
            if (ep.getDirection() == UsbConstants.USB_DIR_IN) i = ep; else o = ep;
        }
        if (i == null || o == null) throw new IOException("USB device " + name + " has no serial endpoints");
        in = i;
        out = o;
        mps = in.getMaxPacketSize() > 2 ? in.getMaxPacketSize() : 64;
        pkt = new byte[mps * 8];
        conn = mgr.openDevice(dev);
        if (conn == null) throw new IOException("could not open the USB device (permission?)");
        if (!conn.claimInterface(intf, true)) {
            conn.close();
            throw new IOException("could not claim the USB interface. Close other OBD apps, then replug the adapter.");
        }
        // reset, DTR+RTS on, no flow control, 8N1, 2 ms latency, purge RX and TX
        int[][] setup = {{0, 0}, {1, 0x0303}, {2, 0}, {4, 0x0008}, {9, 2}, {0, 1}, {0, 2}};
        for (int[] s : setup) ctrl(s[0], s[1], 0);
    }

    private void ctrl(int req, int value, int index) throws IOException {
        if (conn.controlTransfer(0x40, req, value, index, null, 0, 1000) < 0)
            throw new IOException("could not configure the adapter (request " + req + ")");
    }

    /** FTDI baud-rate code for FT232R / FT-X chips (3 MHz base clock, 1/8 fractions). */
    static int divisor(int baud) {
        int eighths = Math.round(3000000f * 8 / baud);
        if (eighths <= 8) return 0;
        if (eighths <= 12) return 1;
        int whole = eighths / 8, frac = eighths % 8;
        int[] code = {0, 3, 2, 4, 1, 5, 6, 7};
        return whole | (code[frac] << 14);
    }

    void setBaud(int baud) throws IOException {
        int div = divisor(baud);
        ctrl(3, div & 0xFFFF, div >>> 16);
    }

    /** Times the buffer-clear request failed and was worked around (seen through some USB-C hubs). */
    volatile int purgeFails;

    /**
     * Clear old input before a command. Through some hubs this small control request fails now and
     * then while the adapter is still connected and working; then retry once, else just read and
     * discard what's waiting. A real unplug still shows up, because the write that follows fails.
     */
    void purge() {
        pending = new byte[0];
        if (conn.controlTransfer(0x40, 0, 1, 0, null, 0, 300) >= 0) return;
        purgeFails++;
        if (conn.controlTransfer(0x40, 0, 1, 0, null, 0, 300) >= 0) return;
        long end = System.currentTimeMillis() + 60;
        while (System.currentTimeMillis() < end && conn.bulkTransfer(in, pkt, pkt.length, 20) > 2) {
            // discard
        }
    }

    void write(byte[] data) throws IOException {
        int sent = 0;
        while (sent < data.length) {
            int n = conn.bulkTransfer(out, data, sent, data.length - sent, 1000);
            if (n < 0) throw new IOException("write to the adapter failed (unplugged?)");
            sent += n;
        }
    }

    /** Read whatever arrives within timeoutMs. Every USB packet starts with 2 FTDI status bytes. */
    int read(byte[] dst, int timeoutMs) {
        long end = System.currentTimeMillis() + timeoutMs;
        while (pending.length == 0) {
            long left = end - System.currentTimeMillis();
            if (left <= 0) break;
            int got = conn.bulkTransfer(in, pkt, pkt.length, (int) Math.max(1, left));
            if (got <= 2) continue;
            byte[] data = new byte[got];
            int n = 0;
            for (int p = 0; p < got; p += mps) {
                int len = Math.min(mps, got - p) - 2;
                if (len > 0) {
                    System.arraycopy(pkt, p + 2, data, n, len);
                    n += len;
                }
            }
            byte[] joined = new byte[pending.length + n];
            System.arraycopy(pending, 0, joined, 0, pending.length);
            System.arraycopy(data, 0, joined, pending.length, n);
            pending = joined;
        }
        int n = Math.min(dst.length, pending.length);
        System.arraycopy(pending, 0, dst, 0, n);
        byte[] rest = new byte[pending.length - n];
        System.arraycopy(pending, n, rest, 0, rest.length);
        pending = rest;
        return n;
    }

    void close() {
        try {
            conn.releaseInterface(intf);
        } catch (Exception ignored) {
        }
        conn.close();
    }
}
