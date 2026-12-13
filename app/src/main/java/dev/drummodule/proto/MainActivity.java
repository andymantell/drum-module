package dev.drummodule.proto;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.midi.MidiDevice;
import android.media.midi.MidiDeviceInfo;
import android.media.midi.MidiManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Prototype screen: pick audio output + MIDI input, load an SFZ kit, play it,
 * and watch latency / debug numbers.
 */
public class MainActivity extends Activity {
    private static final int REQ_PICK_FOLDER = 1;
    private static final String PREFS = "drum";
    private static final String PREF_KIT = "lastKit";

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();

    private AudioManager audioManager;
    private MidiManager midiManager;
    private MidiDevice openMidiDevice;
    private AudioDeviceInfo currentOutput;
    private String currentOutputLabel = "none";
    private boolean audioStartedOnce;
    private UsbDirectPanel usbPanel;

    private Spinner audioSpinner, burstSpinner, midiSpinner, kitSpinner;
    private EditText noteField;
    private TextView statusView, statsView, diagView, lastHitView, mappingsView;
    private Spinner kitNoteSpinner;
    private long lastHitCount = -1;
    private int lastPadNote = -1;
    private final int[] noteMap = new int[128];
    private static final String PREF_MAP = "noteMap";

    private final List<AudioDeviceInfo> audioDevices = new ArrayList<>();
    private final List<MidiPortChoice> midiChoices = new ArrayList<>();
    private final List<File> kits = new ArrayList<>();

    private static final class MidiPortChoice {
        final MidiDeviceInfo info;
        final int port;
        final String label;

        MidiPortChoice(MidiDeviceInfo info, int port, String label) {
            this.info = info;
            this.port = port;
            this.label = label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    // ------------------------------------------------------------------ lifecycle

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        audioManager = getSystemService(AudioManager.class);
        midiManager = getSystemService(MidiManager.class);
        buildUi();

        audioManager.registerAudioDeviceCallback(new AudioDeviceCallback() {
            @Override
            public void onAudioDevicesAdded(AudioDeviceInfo[] added) {
                boolean usbAdded = false;
                for (AudioDeviceInfo d : added) usbAdded |= isUsb(d);
                refreshAudioDevices(usbAdded);
                // When a USB interface is plugged in after launch, move to it.
                // (Not while the direct USB driver is running: that is a different interface.)
                if (usbAdded && audioStartedOnce && !isUsb(currentOutput) && !usbPanel.isActive()) startAudio();
            }

            @Override
            public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) {
                refreshAudioDevices();
            }
        }, ui);

        if (midiManager != null) {
            MidiManager.DeviceCallback cb = new MidiManager.DeviceCallback() {
                @Override
                public void onDeviceAdded(MidiDeviceInfo info) {
                    refreshMidiDevices();
                    if (openMidiDevice == null
                            || (info.getType() == MidiDeviceInfo.TYPE_USB && !isUsbMidiOpen())) {
                        connectMidi();
                    }
                }

                @Override
                public void onDeviceRemoved(MidiDeviceInfo info) {
                    if (openMidiDevice != null && openMidiDevice.getInfo().getId() == info.getId()) {
                        disconnectMidi();
                        status(usbPanel.isActive()
                                ? "MIDI device removed. If it was the USB interface, tick \"Also read this interface's MIDI directly\" and press Start again."
                                : "MIDI device removed");
                    }
                    refreshMidiDevices();
                }
            };
            if (Build.VERSION.SDK_INT >= 33) {
                midiManager.registerDeviceCallback(MidiManager.TRANSPORT_MIDI_BYTE_STREAM, getMainExecutor(), cb);
            } else {
                registerMidiCallbackLegacy(cb);
            }
        } else {
            status("This device reports no MIDI support (android.software.midi)");
        }

        refreshAudioDevices();
        refreshMidiDevices();
        refreshKits();
        loadMappings();

        startAudio();
        if (!midiChoices.isEmpty()) connectMidi();

        String lastKit = getSharedPreferences(PREFS, MODE_PRIVATE).getString(PREF_KIT, null);
        if (lastKit != null && new File(lastKit).isFile()) loadKit(new File(lastKit));

        ui.post(statsTick);
    }

    @SuppressWarnings("deprecation")
    private void registerMidiCallbackLegacy(MidiManager.DeviceCallback cb) {
        midiManager.registerDeviceCallback(cb, ui);
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacks(statsTick);
        disconnectMidi();
        usbPanel.shutdown();
        NativeEngine.stopAudio();
        worker.shutdown();
        super.onDestroy();
    }

    private final Runnable statsTick = new Runnable() {
        @Override
        public void run() {
            String midi = openMidiDevice == null ? "none"
                    : openMidiDevice.getInfo().getProperties().getString(MidiDeviceInfo.PROPERTY_NAME, "?");
            updateLastHit();
            statsView.setText("Output: " + actualOutputLabel() + "\nMIDI in: " + midi + "\n" + NativeEngine.stats());
            ui.postDelayed(this, 250);
        }
    };

    // ------------------------------------------------------------------ audio

    private void refreshAudioDevices() {
        refreshAudioDevices(false);
    }

    /** Rebuilds the output list. Keeps the current pick unless preferUsb or it has gone. */
    private void refreshAudioDevices(boolean preferUsb) {
        int pos = audioSpinner.getSelectedItemPosition();
        int prevId = pos > 0 && pos < audioDevices.size() ? audioDevices.get(pos).getId() : -1;
        audioDevices.clear();
        List<String> labels = new ArrayList<>();
        labels.add("System default");
        audioDevices.add(null);
        for (AudioDeviceInfo d : audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            audioDevices.add(d);
            labels.add(d.getProductName() + " (" + audioTypeName(d.getType()) + ", id " + d.getId() + ")");
        }
        audioSpinner.setAdapter(adapter(labels));
        // Prefer a USB device when one is present.
        int pick = 0;
        for (int i = 1; i < audioDevices.size(); i++) {
            int t = audioDevices.get(i).getType();
            if (t == AudioDeviceInfo.TYPE_USB_DEVICE || t == AudioDeviceInfo.TYPE_USB_HEADSET) {
                pick = i;
                break;
            }
        }
        if (!preferUsb && prevId != -1) {
            for (int i = 1; i < audioDevices.size(); i++) {
                if (audioDevices.get(i).getId() == prevId) {
                    pick = i;
                    break;
                }
            }
        }
        audioSpinner.setSelection(pick);
    }

    private void startAudio() {
        // Direct USB and Android audio are either/or.
        if (usbPanel != null && usbPanel.isActive()) usbPanel.stop(false);
        int pos = audioSpinner.getSelectedItemPosition();
        AudioDeviceInfo dev = pos > 0 && pos < audioDevices.size() ? audioDevices.get(pos) : null;
        int bursts = burstSpinner.getSelectedItemPosition() + 1;
        boolean ok = NativeEngine.startAudio(dev == null ? 0 : dev.getId(), bursts);
        audioStartedOnce = true;
        currentOutput = dev;
        currentOutputLabel = dev == null ? "System default" : dev.getProductName() + " (" + audioTypeName(dev.getType()) + ")";
        status(ok ? "Audio started on " + currentOutputLabel : "Audio failed to start (see logcat tag DrumEngine)");
    }

    /** Names the device the stream is really on (it falls back to default if unplugged). */
    private String actualOutputLabel() {
        if (usbPanel != null && usbPanel.isActive()) return usbPanel.activeName() + " (direct USB)";
        int id = NativeEngine.currentDeviceId();
        if (id < 0) return "stopped";
        for (AudioDeviceInfo d : audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            if (d.getId() == id) return d.getProductName() + " (" + audioTypeName(d.getType()) + ")";
        }
        return currentOutputLabel + " (device id " + id + ")";
    }

    private static boolean isUsb(AudioDeviceInfo d) {
        return d != null && (d.getType() == AudioDeviceInfo.TYPE_USB_DEVICE
                || d.getType() == AudioDeviceInfo.TYPE_USB_HEADSET);
    }

    private static String audioTypeName(int type) {
        switch (type) {
            case AudioDeviceInfo.TYPE_USB_DEVICE: return "USB device";
            case AudioDeviceInfo.TYPE_USB_HEADSET: return "USB headset";
            case AudioDeviceInfo.TYPE_USB_ACCESSORY: return "USB accessory";
            case AudioDeviceInfo.TYPE_BUILTIN_SPEAKER: return "speaker";
            case AudioDeviceInfo.TYPE_BUILTIN_EARPIECE: return "earpiece";
            case AudioDeviceInfo.TYPE_WIRED_HEADPHONES: return "headphones";
            case AudioDeviceInfo.TYPE_WIRED_HEADSET: return "headset";
            case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP: return "Bluetooth (high latency)";
            default: return "type " + type;
        }
    }

    // ------------------------------------------------------------------ MIDI

    @SuppressWarnings("deprecation")
    private void refreshMidiDevices() {
        midiChoices.clear();
        if (midiManager != null) {
            Collection<MidiDeviceInfo> infos;
            if (Build.VERSION.SDK_INT >= 33) {
                infos = midiManager.getDevicesForTransport(MidiManager.TRANSPORT_MIDI_BYTE_STREAM);
            } else {
                infos = java.util.Arrays.asList(midiManager.getDevices());
            }
            for (MidiDeviceInfo info : infos) {
                String name = info.getProperties().getString(MidiDeviceInfo.PROPERTY_NAME, "MIDI device");
                name += " [" + midiTypeName(info.getType()) + "]";
                for (MidiDeviceInfo.PortInfo p : info.getPorts()) {
                    // TYPE_OUTPUT = data coming out of the device, i.e. into this app.
                    if (p.getType() != MidiDeviceInfo.PortInfo.TYPE_OUTPUT) continue;
                    String portName = p.getName() == null || p.getName().isEmpty() ? "" : " \"" + p.getName() + "\"";
                    midiChoices.add(new MidiPortChoice(info, p.getPortNumber(),
                            name + " - out port " + p.getPortNumber() + portName));
                }
            }
        }
        List<String> labels = new ArrayList<>();
        for (MidiPortChoice c : midiChoices) labels.add(c.label);
        if (labels.isEmpty()) labels.add("(no MIDI devices with an output port)");
        midiSpinner.setAdapter(adapter(labels));
        // Default to a USB device (e.g. the audio interface) over virtual ones.
        for (int i = 0; i < midiChoices.size(); i++) {
            if (midiChoices.get(i).info.getType() == MidiDeviceInfo.TYPE_USB) {
                midiSpinner.setSelection(i);
                break;
            }
        }
    }

    private void connectMidi() {
        int pos = midiSpinner.getSelectedItemPosition();
        if (midiManager == null || pos < 0 || pos >= midiChoices.size()) {
            status("No MIDI device to connect");
            return;
        }
        MidiPortChoice choice = midiChoices.get(pos);
        disconnectMidi();
        status("Opening " + choice.label + "...");
        midiManager.openDevice(choice.info, device -> {
            if (device == null) {
                status("Could not open MIDI device");
                return;
            }
            openMidiDevice = device;
            boolean ok = NativeEngine.openMidi(device, choice.port);
            status(ok ? "MIDI connected: " + choice.label : "Failed to open MIDI port");
        }, ui);
    }

    private static String midiTypeName(int type) {
        switch (type) {
            case MidiDeviceInfo.TYPE_USB: return "USB";
            case MidiDeviceInfo.TYPE_VIRTUAL: return "virtual/app";
            case MidiDeviceInfo.TYPE_BLUETOOTH: return "Bluetooth";
            default: return "type " + type;
        }
    }

    private boolean isUsbMidiOpen() {
        return openMidiDevice != null && openMidiDevice.getInfo().getType() == MidiDeviceInfo.TYPE_USB;
    }

    private void disconnectMidi() {
        NativeEngine.closeMidi();
        if (openMidiDevice != null) {
            try {
                openMidiDevice.close();
            } catch (Exception ignored) {
            }
            openMidiDevice = null;
        }
    }

    // ------------------------------------------------------------------ kits

    private File kitsDir() {
        File dir = getExternalFilesDir("kits");
        if (dir != null && !dir.isDirectory()) dir.mkdirs();
        return dir;
    }

    private void refreshKits() {
        kits.clear();
        File root = kitsDir();
        if (root != null) kits.addAll(KitImporter.findSfzFiles(root));
        List<String> labels = new ArrayList<>();
        for (File f : kits) labels.add(root.toURI().relativize(f.toURI()).getPath());
        if (labels.isEmpty()) labels.add("(no .sfz files yet: import a kit folder)");
        kitSpinner.setAdapter(adapter(labels));
    }

    private void loadKit(File sfz) {
        status("Loading " + sfz.getName() + "... (audio is muted while loading)");
        worker.execute(() -> {
            String err = NativeEngine.loadSfz(sfz.getAbsolutePath());
            ui.post(() -> {
                if (err == null) {
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(PREF_KIT, sfz.getAbsolutePath()).apply();
                    status("Loaded " + sfz.getName());
                } else {
                    status("Load failed: " + err);
                }
            });
        });
    }

    private void pickFolder() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        startActivityForResult(i, REQ_PICK_FOLDER);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_PICK_FOLDER || resultCode != RESULT_OK || data == null) return;
        Uri tree = data.getData();
        if (tree == null) return;
        File dest = kitsDir();
        status("Importing kit folder...");
        worker.execute(() -> {
            try {
                new KitImporter(getContentResolver(), msg -> ui.post(() -> status(msg))).importTree(tree, dest);
                ui.post(this::refreshKits);
            } catch (Exception e) {
                ui.post(() -> status("Import failed: " + e.getMessage()));
            }
        });
    }

    // ------------------------------------------------------------------ UI

    private void status(String s) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            ui.post(() -> status(s));
            return;
        }
        statusView.setText(s);
    }

    private ArrayAdapter<String> adapter(List<String> items) {
        ArrayAdapter<String> a = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, items);
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        return a;
    }

    private void buildUi() {
        int pad = dp(12);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText(R.string.app_name);
        title.setTextSize(22);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        root.addView(header("Audio output"));
        audioSpinner = new Spinner(this);
        root.addView(audioSpinner);
        LinearLayout audioRow = row();
        TextView burstLabel = new TextView(this);
        burstLabel.setText("Buffer (bursts): ");
        audioRow.addView(burstLabel);
        burstSpinner = new Spinner(this);
        List<String> bursts = new ArrayList<>();
        for (int i = 1; i <= 8; i++) bursts.add(String.valueOf(i));
        burstSpinner.setAdapter(adapter(bursts));
        burstSpinner.setSelection(1); // 2 bursts: Google's recommended starting point
        audioRow.addView(burstSpinner);
        audioRow.addView(button("Apply buffer", v -> NativeEngine.setBufferBursts(burstSpinner.getSelectedItemPosition() + 1)));
        root.addView(audioRow);
        root.addView(button("(Re)start audio on selected output", v -> startAudio()));

        usbPanel = new UsbDirectPanel(this, new UsbDirectPanel.Host() {
            @Override
            public void status(String message) {
                MainActivity.this.status(message);
            }

            @Override
            public void resumeSystemAudio() {
                refreshAudioDevices();
                startAudio();
            }
        });
        root.addView(usbPanel.view());

        root.addView(header("MIDI input"));
        midiSpinner = new Spinner(this);
        root.addView(midiSpinner);
        LinearLayout midiRow = row();
        midiRow.addView(button("Connect", v -> connectMidi()));
        midiRow.addView(button("Rescan", v -> refreshMidiDevices()));
        root.addView(midiRow);

        root.addView(header("SFZ kit"));
        kitSpinner = new Spinner(this);
        root.addView(kitSpinner);
        LinearLayout kitRow = row();
        kitRow.addView(button("Load", v -> {
            int pos = kitSpinner.getSelectedItemPosition();
            if (pos >= 0 && pos < kits.size()) loadKit(kits.get(pos));
        }));
        kitRow.addView(button("Import folder...", v -> pickFolder()));
        kitRow.addView(button("Rescan", v -> refreshKits()));
        root.addView(kitRow);
        TextView kitHint = new TextView(this);
        kitHint.setText("Kits live in " + kitsDir() + " (you can also adb push there).");
        kitHint.setTextSize(12);
        root.addView(kitHint);

        root.addView(header("Pad mapping"));
        TextView mapHint = new TextView(this);
        mapHint.setText("Hit a pad, pick the kit sound it should play, then tap Map.");
        mapHint.setTextSize(12);
        root.addView(mapHint);
        lastHitView = new TextView(this);
        lastHitView.setText("Last pad hit: none yet");
        root.addView(lastHitView);
        kitNoteSpinner = new Spinner(this);
        List<String> noteLabels = new ArrayList<>();
        for (int n = 0; n < 128; n++) noteLabels.add(GmDrums.label(n));
        kitNoteSpinner.setAdapter(adapter(noteLabels));
        root.addView(kitNoteSpinner);
        LinearLayout mapRow = row();
        mapRow.addView(button("Map", v -> mapLastHit()));
        mapRow.addView(button("Preview", v -> NativeEngine.testHit(kitNoteSpinner.getSelectedItemPosition(), 100)));
        mapRow.addView(button("Clear all", v -> clearMappings()));
        root.addView(mapRow);
        mappingsView = new TextView(this);
        mappingsView.setTextSize(12);
        root.addView(mappingsView);

        root.addView(header("Test"));
        LinearLayout testRow = row();
        TextView noteLabel = new TextView(this);
        noteLabel.setText("Note: ");
        testRow.addView(noteLabel);
        noteField = new EditText(this);
        noteField.setInputType(InputType.TYPE_CLASS_NUMBER);
        noteField.setText("38");
        noteField.setEms(3);
        testRow.addView(noteField);
        testRow.addView(button("Test hit", v -> NativeEngine.testHit(parseNote(), 100)));
        testRow.addView(button("Reset stats", v -> NativeEngine.resetStats()));
        root.addView(testRow);
        android.widget.CheckBox click = new android.widget.CheckBox(this);
        click.setText("Latency click: pads play a sharp click instead of the kit");
        click.setOnCheckedChangeListener((b, on) -> NativeEngine.setClickMode(on));
        root.addView(click);

        statusView = new TextView(this);
        statusView.setPadding(0, pad, 0, pad);
        root.addView(statusView);

        root.addView(header("Debug"));
        statsView = new TextView(this);
        statsView.setTypeface(Typeface.MONOSPACE);
        statsView.setTextSize(12);
        statsView.setTextIsSelectable(true);
        root.addView(statsView);

        root.addView(header("USB diagnostics"));
        root.addView(button("Show what Android sees on USB", v -> showUsbDiagnostics()));
        diagView = new TextView(this);
        diagView.setTypeface(Typeface.MONOSPACE);
        diagView.setTextSize(11);
        diagView.setTextIsSelectable(true);
        root.addView(diagView);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(root);
        // targetSdk 35+ draws edge-to-edge, so keep content clear of the status
        // bar, navigation bar and camera cutout ourselves.
        scroll.setOnApplyWindowInsetsListener((v, insets) -> {
            Insets bars = insets.getInsets(WindowInsets.Type.systemBars()
                    | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return WindowInsets.CONSUMED;
        });
        setContentView(scroll);
    }

    // ------------------------------------------------------------------ pad mapping

    private void updateLastHit() {
        long[] hit = NativeEngine.lastHit();
        if (hit[0] == lastHitCount || hit[1] < 0) return;
        lastHitCount = hit[0];
        lastPadNote = (int) hit[1];
        lastHitView.setText("Last pad hit: note " + lastPadNote + " (vel " + hit[2] + ") plays "
                + GmDrums.label(noteMap[lastPadNote]));
        kitNoteSpinner.setSelection(noteMap[lastPadNote]);
    }

    private void mapLastHit() {
        if (lastPadNote < 0) {
            status("Hit a pad first");
            return;
        }
        int kitNote = kitNoteSpinner.getSelectedItemPosition();
        noteMap[lastPadNote] = kitNote;
        NativeEngine.setNoteMap(lastPadNote, kitNote);
        saveMappings();
        lastHitView.setText("Last pad hit: note " + lastPadNote + " plays " + GmDrums.label(kitNote));
        status("Pad note " + lastPadNote + " now plays " + GmDrums.label(kitNote));
    }

    private void clearMappings() {
        for (int i = 0; i < 128; i++) noteMap[i] = i;
        NativeEngine.resetNoteMap();
        saveMappings();
    }

    private void loadMappings() {
        for (int i = 0; i < 128; i++) noteMap[i] = i;
        String saved = getSharedPreferences(PREFS, MODE_PRIVATE).getString(PREF_MAP, "");
        for (String pair : saved.split(",")) {
            String[] ft = pair.split(":");
            if (ft.length != 2) continue;
            try {
                int from = Integer.parseInt(ft[0]), to = Integer.parseInt(ft[1]);
                if (from >= 0 && from < 128 && to >= 0 && to < 128) noteMap[from] = to;
            } catch (NumberFormatException ignored) {
            }
        }
        NativeEngine.resetNoteMap();
        for (int i = 0; i < 128; i++) if (noteMap[i] != i) NativeEngine.setNoteMap(i, noteMap[i]);
        showMappings();
    }

    private void saveMappings() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 128; i++) {
            if (noteMap[i] == i) continue;
            if (sb.length() > 0) sb.append(',');
            sb.append(i).append(':').append(noteMap[i]);
        }
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(PREF_MAP, sb.toString()).apply();
        showMappings();
    }

    private void showMappings() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 128; i++) {
            if (noteMap[i] == i) continue;
            sb.append("pad ").append(i).append(" -> ").append(GmDrums.label(noteMap[i])).append('\n');
        }
        mappingsView.setText(sb.length() == 0 ? "No mappings: pads play their own note numbers." : sb.toString().trim());
    }

    private void showUsbDiagnostics() {
        diagView.setText(UsbDiagnostics.report(getSystemService(android.hardware.usb.UsbManager.class), audioManager));
    }

    private int parseNote() {
        try {
            return Math.max(0, Math.min(127, Integer.parseInt(noteField.getText().toString().trim())));
        } catch (NumberFormatException e) {
            return 38;
        }
    }

    private TextView header(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(16);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, dp(12), 0, dp(4));
        return t;
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return r;
    }

    private Button button(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        return b;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
