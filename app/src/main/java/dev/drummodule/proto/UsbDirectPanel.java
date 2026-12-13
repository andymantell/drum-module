package dev.drummodule.proto;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Typeface;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbManager;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * "Direct USB audio" section of the screen. Opens a USB audio interface through
 * UsbManager and hands its file descriptor to the native driver, which streams
 * to the device itself instead of going through Android's audio stack.
 */
final class UsbDirectPanel {
    interface Host {
        void status(String message);

        /** Called when direct USB stops or fails, so normal Android audio can resume. */
        void resumeSystemAudio();
    }

    private static final String ACTION_PERMISSION = "dev.drummodule.proto.USB_PERMISSION";
    private static final int[] URB_MICROS = {500, 1000, 2000, 4000};
    private static final int[] RATES = {48000, 44100, 96000};

    private final Activity activity;
    private final Host host;
    private final UsbManager usb;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final LinearLayout root;
    private final Spinner deviceSpinner, rateSpinner, urbSpinner, queueSpinner, pairSpinner;
    private final CheckBox directMidiBox;
    private final TextView reportView;
    private final List<UsbDevice> devices = new ArrayList<>();

    private UsbDeviceConnection connection;
    private String activeName = "";
    private boolean pendingProbeOnly;
    private boolean receiverRegistered;

    private final BroadcastReceiver permissionReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (!ACTION_PERMISSION.equals(intent.getAction())) return;
            UsbDevice device = selectedDevice();
            if (device != null && usb.hasPermission(device)) {
                open(device, pendingProbeOnly);
            } else {
                host.status("USB permission was not granted");
            }
        }
    };

    private final Runnable watchdog = new Runnable() {
        @Override
        public void run() {
            if (connection != null && NativeEngine.usbGone()) {
                String report = NativeEngine.usbReport();
                stop(false);
                reportView.setText(report);
                host.status("USB interface disconnected; back on Android audio");
                refreshDevices();
            }
            ui.postDelayed(this, 500);
        }
    };

    UsbDirectPanel(Activity activity, Host host) {
        this.activity = activity;
        this.host = host;
        this.usb = activity.getSystemService(UsbManager.class);

        root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);

        TextView title = new TextView(activity);
        title.setText("Direct USB audio (experimental)");
        title.setTextSize(16);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(0, dp(12), 0, dp(4));
        root.addView(title);

        TextView hint = new TextView(activity);
        hint.setText("Drives a USB audio interface from inside the app, bypassing Android audio. "
                + "For interfaces Android won't use, or for lower latency. Android asks for "
                + "permission the first time.");
        hint.setTextSize(12);
        root.addView(hint);

        deviceSpinner = new Spinner(activity);
        root.addView(deviceSpinner);

        LinearLayout row1 = row();
        row1.addView(label("Rate "));
        rateSpinner = spinner(new String[] {"48000", "44100", "96000"}, 0);
        row1.addView(rateSpinner);
        row1.addView(label(" Outputs "));
        String[] pairs = new String[16];
        for (int i = 0; i < pairs.length; i++) pairs[i] = (i * 2 + 1) + "-" + (i * 2 + 2);
        pairSpinner = spinner(pairs, 0);
        row1.addView(pairSpinner);
        root.addView(row1);

        LinearLayout row2 = row();
        row2.addView(label("Packet block (ms) "));
        urbSpinner = spinner(new String[] {"0.5", "1", "2", "4"}, 1);
        row2.addView(urbSpinner);
        row2.addView(label(" queued "));
        queueSpinner = spinner(new String[] {"2", "3", "4", "5", "6", "8"}, 2);
        row2.addView(queueSpinner);
        root.addView(row2);

        directMidiBox = new CheckBox(activity);
        directMidiBox.setText("Also read this interface's MIDI directly (use if the MIDI input "
                + "above stops working in direct mode; Android's MIDI port for it then stays "
                + "dead until you replug)");
        directMidiBox.setTextSize(12);
        root.addView(directMidiBox);

        LinearLayout row3 = row();
        row3.addView(button("Start", v -> start(false)));
        row3.addView(button("Stop", v -> {
            if (connection != null) {
                stop(true);
                host.status("Direct USB stopped; back on Android audio");
            }
        }));
        row3.addView(button("Probe", v -> start(true)));
        row3.addView(button("Rescan", v -> refreshDevices()));
        root.addView(row3);

        reportView = new TextView(activity);
        reportView.setTypeface(Typeface.MONOSPACE);
        reportView.setTextSize(11);
        reportView.setTextIsSelectable(true);
        root.addView(reportView);

        refreshDevices();
        ui.postDelayed(watchdog, 500);
    }

    View view() {
        return root;
    }

    boolean isActive() {
        return connection != null && NativeEngine.usbActive();
    }

    String activeName() {
        return activeName;
    }

    /** Lists attached devices that have a USB audio streaming interface. */
    void refreshDevices() {
        devices.clear();
        List<String> labels = new ArrayList<>();
        if (usb != null) {
            for (UsbDevice d : usb.getDeviceList().values()) {
                boolean audio = false;
                for (int i = 0; i < d.getInterfaceCount(); i++) {
                    audio |= d.getInterface(i).getInterfaceClass() == 1
                            && d.getInterface(i).getInterfaceSubclass() == 2;
                }
                if (!audio) continue;
                devices.add(d);
                labels.add(String.format("%s (%04x:%04x)", name(d), d.getVendorId(), d.getProductId()));
            }
        }
        if (labels.isEmpty()) labels.add("(no USB audio interface attached)");
        deviceSpinner.setAdapter(adapter(labels.toArray(new String[0])));
    }

    private UsbDevice selectedDevice() {
        int pos = deviceSpinner.getSelectedItemPosition();
        return pos >= 0 && pos < devices.size() ? devices.get(pos) : null;
    }

    private void start(boolean probeOnly) {
        UsbDevice device = selectedDevice();
        if (device == null) {
            refreshDevices();
            device = selectedDevice();
        }
        if (device == null) {
            host.status("No USB audio interface attached");
            return;
        }
        if (usb.hasPermission(device)) {
            open(device, probeOnly);
            return;
        }
        pendingProbeOnly = probeOnly;
        if (!receiverRegistered) {
            IntentFilter filter = new IntentFilter(ACTION_PERMISSION);
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                activity.registerReceiver(permissionReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiverLegacy(filter);
            }
            receiverRegistered = true;
        }
        Intent intent = new Intent(ACTION_PERMISSION).setPackage(activity.getPackageName());
        int flags = android.os.Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
        usb.requestPermission(device, PendingIntent.getBroadcast(activity, 0, intent, flags));
        host.status("Waiting for USB permission...");
    }

    @SuppressWarnings("UnspecifiedRegisterReceiverFlag")
    private void registerReceiverLegacy(IntentFilter filter) {
        activity.registerReceiver(permissionReceiver, filter);
    }

    private void open(UsbDevice device, boolean probeOnly) {
        if (connection != null) stop(false);
        UsbDeviceConnection conn;
        try {
            conn = usb.openDevice(device);
        } catch (RuntimeException e) {
            conn = null;
        }
        if (conn == null) {
            host.status("Android refused to open the USB device");
            return;
        }
        int rate = RATES[rateSpinner.getSelectedItemPosition()];
        int urbMicros = URB_MICROS[urbSpinner.getSelectedItemPosition()];
        int queued = Integer.parseInt((String) queueSpinner.getSelectedItem());
        int firstChannel = pairSpinner.getSelectedItemPosition() * 2;
        String report = NativeEngine.startUsbAudio(conn.getFileDescriptor(), conn.getRawDescriptors(),
                rate, urbMicros, queued, firstChannel, directMidiBox.isChecked(), probeOnly);
        reportView.setText(report);
        if (NativeEngine.usbActive()) {
            connection = conn;
            activeName = name(device);
            host.status("Direct USB audio running on " + activeName);
        } else {
            conn.close();
            if (probeOnly) {
                host.status("Probe done (nothing was changed)");
            } else {
                host.status("Direct USB failed to start: see the report below");
                host.resumeSystemAudio();
            }
        }
    }

    /** Stops streaming and closes the device. resume: restart normal Android audio. */
    void stop(boolean resume) {
        if (connection == null) return;
        NativeEngine.stopUsbAudio();
        reportView.setText(NativeEngine.usbReport());
        connection.close();
        connection = null;
        activeName = "";
        if (resume) {
            host.resumeSystemAudio();
        } else {
            // Give the kernel a moment to hand the interface back to Android.
            ui.postDelayed(host::resumeSystemAudio, 300);
        }
    }

    void shutdown() {
        ui.removeCallbacks(watchdog);
        if (connection != null) {
            NativeEngine.stopUsbAudio();
            connection.close();
            connection = null;
        }
        if (receiverRegistered) {
            activity.unregisterReceiver(permissionReceiver);
            receiverRegistered = false;
        }
    }

    // ------------------------------------------------------------------ helpers

    private static String name(UsbDevice d) {
        try {
            String p = d.getProductName();
            if (p != null && !p.isEmpty()) return p;
        } catch (SecurityException ignored) {
        }
        return d.getDeviceName();
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(activity);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return r;
    }

    private TextView label(String text) {
        TextView t = new TextView(activity);
        t.setText(text);
        return t;
    }

    private Button button(String text, View.OnClickListener l) {
        Button b = new Button(activity);
        b.setText(text);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        return b;
    }

    private ArrayAdapter<String> adapter(String[] items) {
        ArrayAdapter<String> a = new ArrayAdapter<>(activity, android.R.layout.simple_spinner_item, items);
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        return a;
    }

    private Spinner spinner(String[] items, int selected) {
        Spinner s = new Spinner(activity);
        s.setAdapter(adapter(items));
        s.setSelection(selected);
        return s;
    }

    private int dp(int v) {
        return Math.round(v * activity.getResources().getDisplayMetrics().density);
    }
}
