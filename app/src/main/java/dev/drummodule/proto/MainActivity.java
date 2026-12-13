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
    private PlayAlongPanel playAlong;

    private Spinner audioSpinner, burstSpinner, midiSpinner, kitSpinner;
    private EditText noteField;
    private TextView statusView, statsView, diagView, lastHitView, mappingsView;
    private Spinner kitNoteSpinner;
    private long lastHitCount = -1;
    private int lastPadNote = -1;
    private final int[] noteMap = new int[128];
    // Hi-hat splits: pad note -> {open kit note, closed kit note}, chosen by pedal (CC4).
    private final java.util.TreeMap<Integer, int[]> hhSplits = new java.util.TreeMap<>();
    // CC maps: incoming CC -> {target CC, invert 0/1}.
    private final java.util.TreeMap<Integer, int[]> ccMaps = new java.util.TreeMap<>();
    private static final String PREF_MAP = "noteMap";
    private static final String PREF_SPLITS = "hhSplits";
    private static final String PREF_CCMAP = "ccMap";
    private static final String PREF_PRESET = "presetName";
    private Spinner presetSpinner;
    private TextView presetInfoView, learnPromptView, learnSummaryView;
    private Button learnStartButton, learnSkipButton, learnNextButton;
    private LearnWizard learn;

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
                        status("MIDI device removed");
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
        // First run of a build with presets: start from the xD3 preset (Andy's kit).
        if (!getSharedPreferences(PREFS, MODE_PRIVATE).contains(PREF_PRESET)) applyPreset(MidiPresets.DEFAULT);
        presetSpinner.setSelection(MidiPresets.ALL.indexOf(currentPresetOrDefault()));

        startAudio();
        if (!midiChoices.isEmpty()) connectMidi();

        String lastKit = getSharedPreferences(PREFS, MODE_PRIVATE).getString(PREF_KIT, null);
        if (lastKit != null && new File(lastKit).isFile()) loadKit(new File(lastKit));

        // Keep the engine (MIDI, kit, direct USB, play-along) running while
        // YouTube or another app is in front. Must start while we're visible.
        DrumService.onQuit = this::finish;
        try {
            startForegroundService(DrumService.intent(this, DrumService.ACTION_KEEP_ALIVE));
        } catch (RuntimeException e) {
            DrumService.serviceStatus = "Could not start the background service: " + e;
        }

        ui.post(statsTick);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        playAlong.onRequestPermissionsResult(requestCode, permissions, grantResults);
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
        playAlong.shutdown();
        // Leaving the app (Back, or Quit in the notification) stops everything,
        // including play-along capture and the background service.
        DrumService.onQuit = null;
        stopService(new Intent(this, DrumService.class));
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
            statsView.setText("Background: " + DrumService.serviceStatus + "\nOutput: " + actualOutputLabel() + "\nMIDI in: " + midi + "\n" + NativeEngine.stats());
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
        if (ownedByUsbDriver(choice.info)) {
            // Opening it through Android would take the MIDI interface away from the driver.
            status("That interface's MIDI is being read by the direct USB driver already");
            return;
        }
        disconnectMidi();
        status("Opening " + choice.label + "...");
        midiManager.openDevice(choice.info, device -> {
            if (device == null) {
                status("Could not open MIDI device");
                return;
            }
            if (ownedByUsbDriver(choice.info)) {
                // Direct USB started while Android was still opening the port.
                try {
                    device.close();
                } catch (Exception ignored) {
                }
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

    @SuppressWarnings("deprecation")
    private static android.hardware.usb.UsbDevice usbDeviceOf(MidiDeviceInfo info) {
        try {
            return (android.hardware.usb.UsbDevice) info.getProperties().getParcelable(MidiDeviceInfo.PROPERTY_USB_DEVICE);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** True if the MIDI device is (or may be) the given USB device. Unknown counts as yes for USB MIDI. */
    private static boolean isSameUsbDevice(MidiDeviceInfo info, android.hardware.usb.UsbDevice device) {
        if (info.getType() != MidiDeviceInfo.TYPE_USB) return false;
        android.hardware.usb.UsbDevice d = usbDeviceOf(info);
        return d == null || device == null || d.getDeviceName().equals(device.getDeviceName());
    }

    /** True if the direct USB driver is reading this MIDI device, so Android must leave it alone. */
    private boolean ownedByUsbDriver(MidiDeviceInfo info) {
        android.hardware.usb.UsbDevice owner = usbPanel == null ? null : usbPanel.midiOwnerDevice();
        return owner != null && isSameUsbDevice(info, owner);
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
        if (playAlong.onActivityResult(requestCode, resultCode, data)) return;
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

            @Override
            public void releaseAndroidMidi(android.hardware.usb.UsbDevice device) {
                if (openMidiDevice != null && isSameUsbDevice(openMidiDevice.getInfo(), device)) disconnectMidi();
            }

            @Override
            public void restoreAndroidMidi() {
                refreshMidiDevices();
                if (openMidiDevice == null && !midiChoices.isEmpty()) connectMidi();
            }
        });
        root.addView(usbPanel.view());

        root.addView(header("Play-along (YouTube etc.)"));
        playAlong = new PlayAlongPanel(this);
        root.addView(playAlong.view());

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

        root.addView(header("Module preset"));
        TextView presetHint = new TextView(this);
        presetHint.setText("Translate your drum module's default notes to the General MIDI notes most SFZ kits use. "
                + "Applying a preset replaces the pad mapping below.");
        presetHint.setTextSize(12);
        root.addView(presetHint);
        presetSpinner = new Spinner(this);
        presetSpinner.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, MidiPresets.ALL));
        presetSpinner.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> parent, View view, int position, long id) {
                showPresetInfo(MidiPresets.ALL.get(position));
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> parent) {}
        });
        root.addView(presetSpinner);
        root.addView(button("Apply preset", v -> applyPreset(MidiPresets.ALL.get(presetSpinner.getSelectedItemPosition()))));
        presetInfoView = new TextView(this);
        presetInfoView.setTextSize(11);
        presetInfoView.setTextIsSelectable(true);
        root.addView(presetInfoView);

        root.addView(header("Learn my module"));
        TextView learnHint = new TextView(this);
        learnHint.setText("For modules with no published note map (such as the ATV xD3): the app asks you to "
                + "hit each pad zone in turn and builds the mapping from what your module actually sends. "
                + "Skip any zone your kit doesn't have.");
        learnHint.setTextSize(12);
        root.addView(learnHint);
        learnPromptView = new TextView(this);
        learnPromptView.setTextSize(18);
        learnPromptView.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(learnPromptView);
        LinearLayout learnRow = row();
        learnStartButton = button("Start", v -> startLearn());
        learnNextButton = button("Next", v -> learnNext());
        learnSkipButton = button("Skip", v -> learnSkip());
        learnRow.addView(learnStartButton);
        learnRow.addView(learnNextButton);
        learnRow.addView(learnSkipButton);
        learnRow.addView(button("Cancel", v -> cancelLearn()));
        root.addView(learnRow);
        learnSummaryView = new TextView(this);
        learnSummaryView.setTypeface(Typeface.MONOSPACE);
        learnSummaryView.setTextSize(11);
        learnSummaryView.setTextIsSelectable(true);
        root.addView(learnSummaryView);
        root.addView(button("Copy learned map", v -> copyLearnSummary()));
        showLearnState();

        root.addView(header("Pad mapping"));
        TextView mapHint = new TextView(this);
        mapHint.setText("Fine-tune: hit a pad, pick the kit sound it should play, then tap Map.");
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
        if (learn != null) learn.tick(hit, NativeEngine.lastCc());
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
        if (hhSplits.remove(lastPadNote) != null) NativeEngine.setHiHatSplit(lastPadNote, -1, -1);
        saveMappings();
        lastHitView.setText("Last pad hit: note " + lastPadNote + " plays " + GmDrums.label(kitNote));
        status("Pad note " + lastPadNote + " now plays " + GmDrums.label(kitNote));
    }

    private void clearMappings() {
        for (int i = 0; i < 128; i++) noteMap[i] = i;
        hhSplits.clear();
        ccMaps.clear();
        pushMappingsToEngine();
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().remove(PREF_PRESET).apply();
        saveMappings();
    }

    private void pushMappingsToEngine() {
        NativeEngine.resetNoteMap();
        NativeEngine.resetCcMap();
        for (int i = 0; i < 128; i++) if (noteMap[i] != i) NativeEngine.setNoteMap(i, noteMap[i]);
        for (java.util.Map.Entry<Integer, int[]> e : hhSplits.entrySet())
            NativeEngine.setHiHatSplit(e.getKey(), e.getValue()[0], e.getValue()[1]);
        for (java.util.Map.Entry<Integer, int[]> e : ccMaps.entrySet())
            NativeEngine.setCcMap(e.getKey(), e.getValue()[0], e.getValue()[1] != 0);
    }

    // ------------------------------------------------------------------ presets

    private void showPresetInfo(MidiPresets.Preset p) {
        if (p.zones.isEmpty()) {
            presetInfoView.setText("Clears all mapping: every pad plays its own note number.");
            return;
        }
        StringBuilder sb = new StringBuilder("Source: ").append(p.source).append('\n');
        for (MidiPresets.Zone z : p.zones) {
            sb.append(z.label).append(": ").append(z.padNote).append(" -> ").append(GmDrums.label(z.kitNote));
            if (z.closedKitNote >= 0) sb.append(" / closed ").append(GmDrums.label(z.closedKitNote));
            sb.append('\n');
        }
        presetInfoView.setText(sb.toString().trim());
    }

    private MidiPresets.Preset currentPresetOrDefault() {
        String name = getSharedPreferences(PREFS, MODE_PRIVATE).getString(PREF_PRESET, null);
        for (MidiPresets.Preset p : MidiPresets.ALL) if (p.name.equals(name)) return p;
        return MidiPresets.DEFAULT;
    }

    private void applyPreset(MidiPresets.Preset p) {
        for (int i = 0; i < 128; i++) noteMap[i] = i;
        hhSplits.clear();
        ccMaps.clear();
        for (MidiPresets.Zone z : p.zones) {
            if (z.closedKitNote >= 0) hhSplits.put(z.padNote, new int[] { z.kitNote, z.closedKitNote });
            else noteMap[z.padNote] = z.kitNote;
        }
        pushMappingsToEngine();
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(PREF_PRESET, p.name).apply();
        saveMappings();
        status("Applied preset: " + p.name);
    }

    // ------------------------------------------------------------------ learn wizard

    private void startLearn() {
        learn = new LearnWizard(NativeEngine.lastHit()[0], NativeEngine.lastCc()[0]);
        learnSummaryView.setText("");
        showLearnState();
    }

    private void learnNext() {
        if (learn != null) {
            learn.next();
            afterLearnStep();
        }
    }

    private void learnSkip() {
        if (learn != null) {
            learn.skip();
            afterLearnStep();
        }
    }

    private void cancelLearn() {
        learn = null;
        showLearnState();
    }

    private void afterLearnStep() {
        if (learn != null && learn.done()) finishLearn();
        else showLearnState();
    }

    private void showLearnState() {
        boolean on = learn != null;
        learnStartButton.setText(on ? "Restart" : "Start");
        learnNextButton.setEnabled(on && learn.current().isPedal());
        learnSkipButton.setEnabled(on);
        learnPromptView.setText(on ? learn.promptText() : "");
    }

    private void finishLearn() {
        LearnWizard.Result r = learn.build();
        learn = null;
        for (int i = 0; i < 128; i++) noteMap[i] = i;
        hhSplits.clear();
        ccMaps.clear();
        for (java.util.Map.Entry<Integer, Integer> e : r.notes.entrySet()) noteMap[e.getKey()] = e.getValue();
        hhSplits.putAll(r.splits);
        if (r.pedalCc >= 0 && (r.pedalCc != 4 || r.invert)) ccMaps.put(r.pedalCc, new int[] { 4, r.invert ? 1 : 0 });
        pushMappingsToEngine();
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(PREF_PRESET, "Learned").apply();
        saveMappings();
        learnSummaryView.setText(r.summary);
        showLearnState();
        status("Learned map applied");
    }

    private void copyLearnSummary() {
        CharSequence text = learnSummaryView.getText();
        if (text.length() == 0) {
            status("Nothing learned yet");
            return;
        }
        android.content.ClipboardManager cm = getSystemService(android.content.ClipboardManager.class);
        cm.setPrimaryClip(android.content.ClipData.newPlainText("Learned MIDI map", text));
        status("Copied learned map");
    }

    private final class LearnWizard {
        private final long startHits;
        private long seenHits, seenCcs;
        private long ignoreUntil;
        private int index;
        // Raw note learned for each step (-1 = skipped), and pedal CC value at that hit.
        private final int[] notes = new int[LearnSteps.ALL.size()];
        private final int[] pedalAt = new int[LearnSteps.ALL.size()];
        private final java.util.Map<Integer, int[]> ccRange = new java.util.HashMap<>();
        private int pedalCc = -1;

        LearnWizard(long hitCount, long ccCount) {
            startHits = hitCount;
            seenHits = hitCount;
            seenCcs = ccCount;
            java.util.Arrays.fill(notes, -1);
            java.util.Arrays.fill(pedalAt, -1);
            ignoreUntil = android.os.SystemClock.uptimeMillis() + 300;
        }

        LearnSteps.Step current() {
            return LearnSteps.ALL.get(index);
        }

        boolean done() {
            return index >= LearnSteps.ALL.size();
        }

        String promptText() {
            if (done()) return "";
            LearnSteps.Step s = current();
            String head = "Step " + (index + 1) + " of " + LearnSteps.ALL.size() + ": ";
            if (s.isPedal()) {
                String seen = ccRange.isEmpty() ? "no CC seen yet" : "seen: " + describeCcRange();
                return head + s.prompt + "\n(" + seen + ")";
            }
            return head + s.prompt;
        }

        private String describeCcRange() {
            StringBuilder sb = new StringBuilder();
            for (java.util.Map.Entry<Integer, int[]> e : ccRange.entrySet()) {
                if (sb.length() > 0) sb.append(", ");
                sb.append("CC").append(e.getKey()).append(' ').append(e.getValue()[0]).append('-').append(e.getValue()[1]);
            }
            return sb.toString();
        }

        void tick(long[] hit, long[] cc) {
            if (done()) return;
            if (current().isPedal()) {
                if (cc[0] != seenCcs && cc[1] >= 0) {
                    seenCcs = cc[0];
                    int[] mm = ccRange.get((int) cc[1]);
                    if (mm == null) ccRange.put((int) cc[1], new int[] { (int) cc[2], (int) cc[2] });
                    else {
                        mm[0] = Math.min(mm[0], (int) cc[2]);
                        mm[1] = Math.max(mm[1], (int) cc[2]);
                    }
                    learnPromptView.setText(promptText());
                }
                return;
            }
            if (hit[0] == seenHits || hit[1] < 0) return;
            seenHits = hit[0];
            if (android.os.SystemClock.uptimeMillis() < ignoreUntil) return; // double hit / bleed
            notes[index] = (int) hit[1];
            pedalAt[index] = pedalCc >= 0 ? NativeEngine.ccValue(pedalCc) : -1;
            advance();
            afterLearnStep();
        }

        void next() {
            if (current().isPedal()) {
                int best = -1, bestRange = 0;
                for (java.util.Map.Entry<Integer, int[]> e : ccRange.entrySet()) {
                    int range = e.getValue()[1] - e.getValue()[0];
                    if (range > bestRange) {
                        bestRange = range;
                        best = e.getKey();
                    }
                }
                pedalCc = best;
            }
            advance();
        }

        void skip() {
            advance();
        }

        private void advance() {
            index++;
            ignoreUntil = android.os.SystemClock.uptimeMillis() + 700;
        }

        final class Result {
            final java.util.TreeMap<Integer, Integer> notes = new java.util.TreeMap<>();
            final java.util.TreeMap<Integer, int[]> splits = new java.util.TreeMap<>();
            int pedalCc = -1;
            boolean invert;
            String summary;
        }

        Result build() {
            Result r = new Result();
            r.pedalCc = pedalCc;
            StringBuilder sb = new StringBuilder("Learned MIDI map\n");
            if (pedalCc >= 0) {
                int[] mm = ccRange.get(pedalCc);
                sb.append("Hi-hat pedal: CC").append(pedalCc)
                        .append(" (range seen ").append(mm[0]).append('-').append(mm[1]).append(")\n");
            } else {
                sb.append("Hi-hat pedal: no CC seen (or skipped)\n");
            }
            java.util.List<String> warnings = new java.util.ArrayList<>();
            for (int i = 0; i < notes.length; i++) {
                LearnSteps.Step s = LearnSteps.ALL.get(i);
                if (s.isPedal()) continue;
                sb.append(s.prompt).append(": ");
                if (notes[i] < 0) {
                    sb.append("skipped\n");
                    continue;
                }
                sb.append("note ").append(notes[i]);
                if (pedalAt[i] >= 0) sb.append(" (pedal CC=").append(pedalAt[i]).append(')');
                sb.append('\n');
            }
            // Hi-hat open/closed pairs.
            java.util.Set<Integer> handled = new java.util.HashSet<>();
            for (int[] pair : LearnSteps.HH_PAIRS) {
                int o = notes[pair[0]], c = notes[pair[1]];
                LearnSteps.Step os = LearnSteps.ALL.get(pair[0]), cs = LearnSteps.ALL.get(pair[1]);
                if (o >= 0 && c >= 0 && o == c) {
                    if (pedalCc >= 0) {
                        r.splits.put(o, new int[] { os.kitNote, cs.kitNote });
                        handled.add(o);
                        int ov = pedalAt[pair[0]], cv = pedalAt[pair[1]];
                        if (ov >= 0 && cv >= 0 && ov > cv) r.invert = true;
                    } else {
                        warnings.add("Note " + o + " is sent for both open and closed hi-hat, but no pedal CC "
                                + "was learned, so it always plays closed.");
                        r.notes.put(o, cs.kitNote);
                        handled.add(o);
                    }
                }
            }
            for (int i = 0; i < notes.length; i++) {
                int n = notes[i];
                if (n < 0 || handled.contains(n)) continue;
                int target = LearnSteps.ALL.get(i).kitNote;
                Integer prev = r.notes.get(n);
                if (prev != null && prev != target) {
                    warnings.add("Note " + n + " was hit for two different zones; it plays "
                            + GmDrums.label(prev) + ".");
                    continue;
                }
                r.notes.put(n, target);
            }
            sb.append("\nResulting map:\n");
            for (java.util.Map.Entry<Integer, Integer> e : r.notes.entrySet())
                sb.append("  ").append(e.getKey()).append(" -> ").append(GmDrums.label(e.getValue())).append('\n');
            for (java.util.Map.Entry<Integer, int[]> e : r.splits.entrySet())
                sb.append("  ").append(e.getKey()).append(" -> open ").append(e.getValue()[0])
                        .append(" / closed ").append(e.getValue()[1]).append(" by pedal\n");
            if (pedalCc >= 0 && (pedalCc != 4 || r.invert))
                sb.append("  CC").append(pedalCc).append(" -> CC4").append(r.invert ? " (inverted)" : "").append('\n');
            for (String w : warnings) sb.append("Note: ").append(w).append('\n');
            r.summary = sb.toString().trim();
            return r;
        }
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
        hhSplits.clear();
        for (int[] v : parseTriples(getSharedPreferences(PREFS, MODE_PRIVATE).getString(PREF_SPLITS, "")))
            hhSplits.put(v[0], new int[] { v[1], v[2] });
        ccMaps.clear();
        for (int[] v : parseTriples(getSharedPreferences(PREFS, MODE_PRIVATE).getString(PREF_CCMAP, "")))
            ccMaps.put(v[0], new int[] { v[1], v[2] });
        pushMappingsToEngine();
        showMappings();
    }

    private static List<int[]> parseTriples(String saved) {
        List<int[]> out = new ArrayList<>();
        for (String item : saved.split(",")) {
            String[] f = item.split(":");
            if (f.length != 3) continue;
            try {
                int[] v = { Integer.parseInt(f[0]), Integer.parseInt(f[1]), Integer.parseInt(f[2]) };
                if (v[0] >= 0 && v[0] < 128 && v[1] >= 0 && v[1] < 128 && v[2] >= 0 && v[2] < 128) out.add(v);
            } catch (NumberFormatException ignored) {
            }
        }
        return out;
    }

    private static String joinTriples(java.util.Map<Integer, int[]> m) {
        StringBuilder sb = new StringBuilder();
        for (java.util.Map.Entry<Integer, int[]> e : m.entrySet()) {
            if (sb.length() > 0) sb.append(',');
            sb.append(e.getKey()).append(':').append(e.getValue()[0]).append(':').append(e.getValue()[1]);
        }
        return sb.toString();
    }

    private void saveMappings() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 128; i++) {
            if (noteMap[i] == i) continue;
            if (sb.length() > 0) sb.append(',');
            sb.append(i).append(':').append(noteMap[i]);
        }
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString(PREF_MAP, sb.toString())
                .putString(PREF_SPLITS, joinTriples(hhSplits))
                .putString(PREF_CCMAP, joinTriples(ccMaps))
                .apply();
        showMappings();
    }

    private void showMappings() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 128; i++) {
            if (noteMap[i] == i) continue;
            sb.append("pad ").append(i).append(" -> ").append(GmDrums.label(noteMap[i])).append('\n');
        }
        for (java.util.Map.Entry<Integer, int[]> e : hhSplits.entrySet())
            sb.append("pad ").append(e.getKey()).append(" -> ").append(GmDrums.label(e.getValue()[0]))
                    .append(" when pedal open, ").append(GmDrums.label(e.getValue()[1])).append(" when closed\n");
        for (java.util.Map.Entry<Integer, int[]> e : ccMaps.entrySet())
            sb.append("CC").append(e.getKey()).append(" -> CC").append(e.getValue()[0])
                    .append(e.getValue()[1] != 0 ? " (inverted)" : "").append('\n');
        String preset = getSharedPreferences(PREFS, MODE_PRIVATE).getString(PREF_PRESET, null);
        String head = preset == null ? "" : "Based on: " + preset + "\n";
        mappingsView.setText(sb.length() == 0 ? head + "No mappings: pads play their own note numbers."
                : head + sb.toString().trim());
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
