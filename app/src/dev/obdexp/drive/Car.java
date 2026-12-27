package dev.obdexp.drive;

import android.Manifest;
import android.app.AutomaticZenRule;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.service.notification.Condition;
import android.service.notification.ZenPolicy;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Car connection and driving mode: notices the car's Bluetooth, opens car mode, and switches the app's
 * own "Driving" Do Not Disturb rule on and off (Android restores everything when the rule ends).
 */
public class Car extends BroadcastReceiver {
    static volatile boolean connected;
    private static final Uri ZEN_COND = Uri.parse("condition://dev.obdexp.drive/driving");

    @Override
    public void onReceive(Context c, Intent i) {
        String car = Store.prefs(c).getString("carBt", "");
        BluetoothDevice d = btExtra(i);
        if (car.isEmpty() || d == null) return;
        String addr;
        try {
            addr = d.getAddress();
        } catch (SecurityException e) {
            return;
        }
        if (!car.equalsIgnoreCase(addr)) return;
        boolean on = BluetoothDevice.ACTION_ACL_CONNECTED.equals(i.getAction());
        connected = on;
        MainActivity a = MainActivity.live;
        if (a != null) {
            a.carEvent(on);
            return;
        }
        if (!on || !Store.prefs(c).getBoolean("carAutoOpen", true)) return;
        Intent open = new Intent(c, MainActivity.class).putExtra("car", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (Settings.canDrawOverlays(c)) {         // "display over other apps" lets the app open itself
            try {
                c.startActivity(open);
                return;
            } catch (Exception ignored) {
            }
        }
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("car", "Car connected", NotificationManager.IMPORTANCE_HIGH));
        PendingIntent pi = PendingIntent.getActivity(c, 5, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        nm.notify(5, new Notification.Builder(c, "car").setSmallIcon(R.drawable.ic_stat).setContentTitle("Car connected")
                .setContentText("Tap to open car mode").setContentIntent(pi).setAutoCancel(true).build());
    }

    @SuppressWarnings("deprecation")
    private static BluetoothDevice btExtra(Intent i) {
        if (Build.VERSION.SDK_INT >= 33) return i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class);
        return i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
    }

    static boolean btAllowed(Context c) {
        return Build.VERSION.SDK_INT < 31 || c.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
    }

    /** Paired Bluetooth devices, to pick the car stereo; null without permission. */
    static String bonded(Context c) {
        if (!btAllowed(c)) return null;
        JSONArray a = new JSONArray();
        try {
            BluetoothAdapter ad = c.getSystemService(BluetoothManager.class).getAdapter();
            if (ad != null) for (BluetoothDevice d : ad.getBondedDevices())
                a.put(new JSONObject().put("name", d.getName() == null ? d.getAddress() : d.getName()).put("address", d.getAddress()));
        } catch (Exception ignored) {
        }
        return a.toString();
    }

    // ---------------------------------------------------------------- driving Do Not Disturb
    static boolean dndAllowed(Context c) {
        return c.getSystemService(NotificationManager.class).isNotificationPolicyAccessGranted();
    }

    /** Calls and messages from starred contacts and repeat callers still come through; alarms too. */
    static void driving(Context c, boolean on) {
        MediaListener.startDriving(on);
        if (Build.VERSION.SDK_INT < 29 || !dndAllowed(c)) return;
        if (on && !Store.prefs(c).getBoolean("dnd", true)) return;
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        try {
            String id = Store.prefs(c).getString("zenRule", null);
            if (id == null || nm.getAutomaticZenRule(id) == null) {
                if (!on) return;
                ZenPolicy pol = new ZenPolicy.Builder().allowCalls(ZenPolicy.PEOPLE_TYPE_STARRED).allowRepeatCallers(true)
                        .allowMessages(ZenPolicy.PEOPLE_TYPE_STARRED).allowAlarms(true).allowMedia(true).build();
                AutomaticZenRule r = Build.VERSION.SDK_INT >= 35
                        ? new AutomaticZenRule.Builder("Driving (Drive Assist)", ZEN_COND).setType(AutomaticZenRule.TYPE_DRIVING)
                        .setConfigurationActivity(new ComponentName(c, MainActivity.class)).setZenPolicy(pol)
                        .setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY).setEnabled(true).build()
                        : new AutomaticZenRule("Driving (Drive Assist)", null, new ComponentName(c, MainActivity.class),
                        ZEN_COND, pol, NotificationManager.INTERRUPTION_FILTER_PRIORITY, true);
                id = nm.addAutomaticZenRule(r);
                Store.prefs(c).edit().putString("zenRule", id).apply();
            }
            nm.setAutomaticZenRuleState(id, new Condition(ZEN_COND, "Driving", on ? Condition.STATE_TRUE : Condition.STATE_FALSE));
        } catch (Exception ignored) {
        }
    }
}
