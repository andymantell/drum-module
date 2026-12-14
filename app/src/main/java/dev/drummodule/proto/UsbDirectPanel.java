package dev.drummodule.proto;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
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
 * USB audio interface handling. This is the app's main audio path: when a USB
 * audio interface is plugged in, the app opens it through UsbManager and the
 * native driver streams to it directly (and reads its MIDI), bypassing
 * Android's audio stack. With no interface attached the app uses phone audio.
 *
 * Two views: summaryView() is the short status card on the Setup page,
 * view() holds the tuning controls and the driver report for Advanced.
 */
final class UsbDirectPanel {
    interface Host {
        void status(String message);

        /** Called when direct USB stops or fails, so normal Android audio can resume. */
        void resumeSystemAudio();

        /** The last interface was unplugged: start phone audio again if nothing is playing. */
        void resumeSystemAudioIfStopped();

        /**
         * The driver is about to read this device's MIDI itself: close the app's Android
         * MIDI port on it, so Android lets go of the MIDI interface.
         */
        void releaseAndroidMidi(UsbDevice device);

        /** The driver no longer reads MIDI: reconnect through Android. */
        void restoreAndroidMidi();
    }

    private static final String ACTION_PERMISSION = "dev.drummodule.proto.USB_PERMISSION";
    private static final int[] RATES = {48000, 44100, 96000};
    // One latency choice instead of separate block size and queue depth:
    // {microseconds of audio per block, blocks kept queued}.
    private static final String[] LATENCY_LABELS = {
        "Lowest (2 ms, may crackle)", "Low (4 ms)", "Safe (8 ms)", "Safest (16 ms)"};
    private static final int[][] LATENCY = {{1000, 2}, {1000, 4}, {2000, 4}, {4000, 4}};
    private static final int LATENCY_DEFAULT = 1;
    private static final String PREF_AUTO = "usbAuto", PREF_LATENCY = "usbLatency", PREF_RATE = "usbRate",
            PREF_MIDI = "usbMidi";

    private final Activity activity;
    private final Host host;
    private final UsbManager usb;
    private final SharedPreferences prefs;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final LinearLayout root, summary;
    private final TextView summaryText;
    private final Button summaryButton;
    private final Spinner deviceSpinner, rateSpinner, latencySpinner;
    /** Channels asked for when the running stream started (0 when not running). */
    private int startedFor;
    private final CheckBox autoBox, directMidiBox;
    private final TextView reportView;
    private final List<UsbDevice> devices = new ArrayList<>();

    private UsbDeviceConnection connection;
    private String activeName = "";
    private boolean pendingProbeOnly;
    private boolean receiversRegistered;
    private UsbDevice activeDevice;
    private boolean tookMidi;
    /** Device the user stopped by hand: don't auto-start it again until it is replugged. */
    private String pausedDevice;
    /** Hot-plugged device we are waiting to be given permission for. */
    private String awaitingPermission;
    private long awaitingUntil;
    private String lastFailure;

    private final Runnable delayedResume = new Runnable() {
        @Override
        public void run() {
            if (connection == null) host.resumeSystemAudio();
        }
    };

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (ACTION_PERMISSION.equals(action)) {
                UsbDevice device = selectedDevice();
                if (device != null && usb.hasPermission(device)) {
                    open(device, pendingProbeOnly);
                } else {
                    lastFailure = "USB permission was not granted";
                    host.status(lastFailure);
                    host.resumeSystemAudio();
                }
            } else if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(action)) {
                onUsbChanged(false);
            } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(action)) {
                // Let the driver notice first if it was streaming to that device.
                ui.postDelayed(() -> onUsbChanged(false), 400);
            }
        }
    };

    /** Runs twice a second: unplug detection, permission arriving, status text. */
    private final Runnable watchdog = new Runnable() {
        @Override
        public void run() {
            if (connection != null && NativeEngine.usbGone()) {
                String report = NativeEngine.usbReport();
                stop(false);
                reportView.setText(report);
                host.status("USB interface unplugged; using phone audio");
                refreshDevices();
            }
            if (awaitingPermission != null && connection == null) {
                UsbDevice d = selectedDevice();
                if (d == null || !d.getDeviceName().equals(awaitingPermission)
                        || android.os.SystemClock.uptimeMillis() > awaitingUntil) {
                    awaitingPermission = null;
                } else if (usb.hasPermission(d)) {
                    awaitingPermission = null;
                    open(d, false);
                }
            }
            updateSummary();
            ui.postDelayed(this, 500);
        }
    };

    UsbDirectPanel(Activity activity, Host host, SharedPreferences prefs) {
        this.activity = activity;
        this.host = host;
        this.prefs = prefs;
        this.usb = activity.getSystemService(UsbManager.class);

        // --- Setup page summary ---
        summary = new LinearLayout(activity);
        summary.setOrientation(LinearLayout.VERTICAL);
        summaryText = new TextView(activity);
        summaryText.setTextSize(14);
        summary.addView(summaryText);
        summaryButton = button("Start", v -> start(false));
        summaryButton.setVisibility(View.GONE);
        summary.addView(summaryButton);

        // --- Advanced controls ---
        root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);

        autoBox = new CheckBox(activity);
        autoBox.setText("Use a USB audio interface automatically when it is plugged in "
                + "(and keep the phone speaker silent while it is)");
        autoBox.setTextSize(12);
        autoBox.setChecked(prefs.getBoolean(PREF_AUTO, true));
        autoBox.setOnCheckedChangeListener((b, on) -> {
            prefs.edit().putBoolean(PREF_AUTO, on).apply();
            if (on) {
                pausedDevice = null;
                onUsbChanged(true);
            } else {
                host.resumeSystemAudioIfStopped();
            }
        });
        root.addView(autoBox);

        deviceSpinner = new Spinner(activity);
        root.addView(deviceSpinner);

        LinearLayout row1 = row();
        row1.addView(label("Latency "));
        latencySpinner = spinner(LATENCY_LABELS, clamp(prefs.getInt(PREF_LATENCY, LATENCY_DEFAULT), LATENCY.length));
        row1.addView(latencySpinner);
        root.addView(row1);
        TextView latencyHint = new TextView(activity);
        latencyHint.setText("How much audio is queued ahead of the interface. Lower feels tighter; "
                + "if you hear crackles (Underruns in Debug counts up), pick the next one up. "
                + "Applies on the next Start.");
        latencyHint.setTextSize(12);
        root.addView(latencyHint);

        LinearLayout row2 = row();
        row2.addView(label("Rate "));
        rateSpinner = spinner(new String[] {"48000", "44100", "96000"}, clamp(prefs.getInt(PREF_RATE, 0), RATES.length));
        row2.addView(rateSpinner);
        root.addView(row2);
        TextView outputsHint = new TextView(activity);
        outputsHint.setText("Which outputs the drums, click and play-along use is set in Mix > Outputs.");
        outputsHint.setTextSize(12);
        root.addView(outputsHint);

        directMidiBox = new CheckBox(activity);
        directMidiBox.setText("Read the interface's MIDI input in the driver (untick to use the "
                + "MIDI input chosen on the Setup page for it instead)");
        directMidiBox.setTextSize(12);
        directMidiBox.setChecked(prefs.getBoolean(PREF_MIDI, true));
        root.addView(directMidiBox);

        LinearLayout row3 = row();
        row3.addView(button("Start", v -> start(false)));
        row3.addView(button("Stop", v -> stopByUser()));
        row3.addView(button("Probe", v -> start(true)));
        root.addView(row3);

        reportView = new TextView(activity);
        reportView.setTypeface(Typeface.MONOSPACE);
        reportView.setTextSize(11);
        reportView.setTextIsSelectable(true);
        root.addView(reportView);

        IntentFilter filter = new IntentFilter(ACTION_PERMISSION);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            // Not exported: only the system (USB events) and this app (the
            // permission result) can send to it.
            activity.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiverLegacy(filter);
        }
        receiversRegistered = true;

        refreshDevices();
        updateSummary();
        ui.postDelayed(watchdog, 500);
    }

    /** Short status card for the Setup page. */
    View summaryView() {
        return summary;
    }

    /** Tuning controls and driver report for the Advanced page. */
    View view() {
        return root;
    }

    boolean isActive() {
        return connection != null && NativeEngine.usbActive();
    }

    String activeName() {
        return activeName;
    }

    /**
     * True while a USB audio interface is attached and automatic use is on:
     * the app must then not play through the phone's own speaker.
     */
    boolean speakerBlocked() {
        return autoBox.isChecked() && hasAudioDevice();
    }

    /**
     * Called at launch. If an interface is attached and automatic use is on,
     * starts it (asking for permission if needed) and returns true: the
     * caller should then not start phone audio.
     */
    boolean autoStartIfPresent() {
        refreshDevices();
        if (!autoBox.isChecked() || selectedDevice() == null) return false;
        onUsbChanged(true);
        return true;
    }

    /**
     * A USB device was attached or detached, or the app was opened for one.
     * mayAsk: show Android's permission prompt ourselves if needed. On a
     * hot-plug Android shows its own "open Drum Module?" prompt, so there we
     * only wait for the permission to appear.
     */
    void onUsbChanged(boolean mayAsk) {
        refreshDevices();
        UsbDevice d = selectedDevice();
        if (d == null) {
            pausedDevice = null;
            awaitingPermission = null;
            lastFailure = null;
            if (connection == null) host.resumeSystemAudioIfStopped();
            updateSummary();
            return;
        }
        if (connection != null || !autoBox.isChecked() || d.getDeviceName().equals(pausedDevice)) {
            updateSummary();
            return;
        }
        if (usb.hasPermission(d)) {
            open(d, false);
        } else if (mayAsk) {
            start(false);
        } else {
            awaitingPermission = d.getDeviceName();
            awaitingUntil = android.os.SystemClock.uptimeMillis() + 120_000;
        }
        updateSummary();
    }

    private boolean hasAudioDevice() {
        if (usb == null) return false;
        for (UsbDevice d : usb.getDeviceList().values()) if (isAudio(d)) return true;
        return false;
    }

    private static boolean isAudio(UsbDevice d) {
        for (int i = 0; i < d.getInterfaceCount(); i++) {
            if (d.getInterface(i).getInterfaceClass() == 1 && d.getInterface(i).getInterfaceSubclass() == 2) return true;
        }
        return false;
    }

    /** Lists attached devices that have a USB audio streaming interface. */
    void refreshDevices() {
        UsbDevice previous = selectedDevice();
        devices.clear();
        List<String> labels = new ArrayList<>();
        int pick = 0;
        if (usb != null) {
            for (UsbDevice d : usb.getDeviceList().values()) {
                if (!isAudio(d)) continue;
                if (previous != null && previous.getDeviceName().equals(d.getDeviceName())) pick = devices.size();
                devices.add(d);
                labels.add(String.format("%s (%04x:%04x)", name(d), d.getVendorId(), d.getProductId()));
            }
        }
        if (labels.isEmpty()) labels.add("(no USB audio interface attached)");
        deviceSpinner.setAdapter(adapter(labels.toArray(new String[0])));
        deviceSpinner.setSelection(pick);
    }

    private UsbDevice selectedDevice() {
        int pos = deviceSpinner.getSelectedItemPosition();
        return pos >= 0 && pos < devices.size() ? devices.get(pos) : null;
    }

    private void updateSummary() {
        UsbDevice d = selectedDevice();
        String text, action = null;
        if (isActive()) {
            text = activeName + " is running" + (tookMidi ? ", with its MIDI input." : ".")
                    + " The phone speaker is off.";
        } else if (d == null) {
            text = "No USB audio interface plugged in. Using phone audio.";
        } else if (!autoBox.isChecked()) {
            text = name(d) + " is plugged in. Automatic use is switched off (Advanced).";
            action = "Start";
        } else if (!usb.hasPermission(d)) {
            text = name(d) + " is plugged in. Android needs your OK before the app can use it.";
            action = "Allow USB access";
        } else {
            text = name(d) + " is plugged in but not running"
                    + (lastFailure != null ? " (" + lastFailure + ")" : "")
                    + ". The phone speaker is kept silent.";
            action = "Start";
        }
        if (!text.contentEquals(summaryText.getText())) summaryText.setText(text);
        summaryButton.setVisibility(action == null ? View.GONE : View.VISIBLE);
        if (action != null && !action.contentEquals(summaryButton.getText())) summaryButton.setText(action);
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
        if (!probeOnly) pausedDevice = null;
        if (usb.hasPermission(device)) {
            open(device, probeOnly);
            return;
        }
        pendingProbeOnly = probeOnly;
        Intent intent = new Intent(ACTION_PERMISSION).setPackage(activity.getPackageName());
        int flags = android.os.Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
        usb.requestPermission(device, PendingIntent.getBroadcast(activity, 0, intent, flags));
        host.status("Waiting for USB permission...");
    }

    private void stopByUser() {
        if (connection == null) return;
        pausedDevice = activeDevice == null ? null : activeDevice.getDeviceName();
        lastFailure = "stopped by you";
        stop(true);
        host.status(speakerBlocked()
                ? "Direct USB stopped. The phone speaker stays off while the interface is plugged in."
                : "Direct USB stopped; using phone audio");
    }

    @SuppressWarnings("UnspecifiedRegisterReceiverFlag")
    private void registerReceiverLegacy(IntentFilter filter) {
        activity.registerReceiver(receiver, filter);
    }

    /** Channels the running stream was opened for (0 when not running). */
    int startedFor() {
        return connection != null ? startedFor : 0;
    }

    /** Restarts the running stream, e.g. so it opens more outputs for new routing. */
    void restart() {
        if (connection != null && activeDevice != null) open(activeDevice, false);
    }

    /** The USB device whose MIDI the driver is reading (Android must not open it), or null. */
    UsbDevice midiOwnerDevice() {
        return connection != null && tookMidi ? activeDevice : null;
    }

    private void open(UsbDevice device, boolean probeOnly) {
        // Restarting: close the old stream without falling back to Android audio.
        boolean hadMidi = connection != null && closeStream();
        ui.removeCallbacks(delayedResume);
        awaitingPermission = null;
        boolean wantMidi = directMidiBox.isChecked() && !probeOnly;
        if (wantMidi) host.releaseAndroidMidi(device);
        UsbDeviceConnection conn;
        try {
            conn = usb.openDevice(device);
        } catch (RuntimeException e) {
            conn = null;
        }
        if (conn == null) {
            lastFailure = "Android refused to open it";
            host.status("Android refused to open the USB device");
            if (wantMidi || hadMidi) host.restoreAndroidMidi();
            if (!probeOnly) host.resumeSystemAudio();
            return;
        }
        int latency = latencySpinner.getSelectedItemPosition();
        int rate = RATES[rateSpinner.getSelectedItemPosition()];
        // Open a playback format wide enough for the Mix > Outputs routing.
        int channels = NativeEngine.mixChannelsNeeded();
        prefs.edit().putInt(PREF_LATENCY, latency).putInt(PREF_RATE, rateSpinner.getSelectedItemPosition())
                .putBoolean(PREF_MIDI, directMidiBox.isChecked()).apply();
        String report = NativeEngine.startUsbAudio(conn.getFileDescriptor(), conn.getRawDescriptors(),
                rate, LATENCY[latency][0], LATENCY[latency][1], channels, wantMidi, probeOnly);
        reportView.setText(report);
        if (NativeEngine.usbActive()) {
            startedFor = channels;
            connection = conn;
            activeDevice = device;
            activeName = name(device);
            lastFailure = null;
            tookMidi = NativeEngine.usbMidiActive();
            if (wantMidi && !tookMidi) {
                host.status("USB audio running on " + activeName
                        + ", but the driver could not read its MIDI (see the report in Advanced); using Android MIDI");
                host.restoreAndroidMidi();
            } else {
                if (!tookMidi && hadMidi) host.restoreAndroidMidi();
                host.status("USB audio running on " + activeName + (tookMidi ? ", with its MIDI input" : ""));
            }
        } else {
            conn.close();
            if (wantMidi || hadMidi) host.restoreAndroidMidi();
            if (probeOnly) {
                host.status("Probe done (nothing was changed)");
            } else {
                lastFailure = "it failed to start, see the report in Advanced";
                host.status("USB audio failed to start: see the report in Setup > Advanced");
                host.resumeSystemAudio();
            }
        }
        updateSummary();
    }

    /**
     * Stops the native stream and closes the device. Does not touch Android audio or
     * MIDI. Returns true if the driver had been reading MIDI.
     */
    private boolean closeStream() {
        startedFor = 0;
        NativeEngine.stopUsbAudio();
        reportView.setText(NativeEngine.usbReport());
        connection.close();
        connection = null;
        activeDevice = null;
        activeName = "";
        boolean hadMidi = tookMidi;
        tookMidi = false;
        return hadMidi;
    }

    /** Stops streaming and closes the device. resume: restart normal Android audio. */
    void stop(boolean resume) {
        if (connection == null) return;
        if (closeStream()) host.restoreAndroidMidi();
        ui.removeCallbacks(delayedResume);
        if (resume) {
            host.resumeSystemAudio();
        } else {
            // Give the kernel a moment to hand the interface back to Android.
            // Cancelled if direct USB is started again in the meantime.
            ui.postDelayed(delayedResume, 300);
        }
        updateSummary();
    }

    void shutdown() {
        ui.removeCallbacksAndMessages(null);
        if (connection != null) {
            NativeEngine.stopUsbAudio();
            connection.close();
            connection = null;
        }
        if (receiversRegistered) {
            activity.unregisterReceiver(receiver);
            receiversRegistered = false;
        }
    }

    // ------------------------------------------------------------------ helpers

    private static int clamp(int v, int size) {
        return v < 0 || v >= size ? 0 : v;
    }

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
}
