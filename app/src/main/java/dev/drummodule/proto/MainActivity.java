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
import android.widget.FrameLayout;
import android.view.Gravity;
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
    private TakesPanel takesPanel;
    private ClickTab clickTab;
    private LoopsTab loopsTab;
    private long loopHitCount = -1;
    private FxTab fxTab;
    private MixTab mixTab;
    private int lastOutputChannels = -1;
    private PlayAlongTransport playAlongTransport;
    private SongPlayer songPlayer;

    private Spinner audioSpinner, burstSpinner, midiSpinner;
    private EditText noteField;
    private TextView statsView, diagView, lastHitView, mappingsView;
    private Spinner kitNoteSpinner;
    private long lastHitCount = -1;
    private int lastPadNote = -1;
    private final int[] noteMap = new int[128];
    /**
     * The loaded kit's translation from the app's pad notes to its own notes
     * (store kits whose layout differs, e.g. AVL tom 1 = 45). Applied after the
     * module preset, so it works whichever module is plugged in.
     */
    private int[] kitNoteMap = KitInstaller.noteMapFor(null);
    /** The loaded kit's own note map, before the player's swaps (long-press a pad on Play). */
    private int[] kitDefaultNoteMap = KitInstaller.noteMapFor(null);
    private java.util.TreeMap<Integer, Integer> kitSwaps = new java.util.TreeMap<>();
    /** The loaded store kit's half-open hi-hat note (KitCatalog.Kit.halfOpenHat), -1 = none. */
    private int kitHalfOpenHat = -1;
    /** The loaded store kit's second hi-hat openness CC {cc, highIsOpen} (KitCatalog.Kit.hatAltCc). */
    private int[] kitHatAltCc = { -1, 1 };
    /** Loaded kit's synthesised hi-hat model (assets/hats/<name>.hat), or null. */
    private String kitSynthHat;
    /** Loaded kit's hybrid hi-hat model (assets/hats/<name>.hyb), or null. */
    private String kitHybridHat;
    private static final String HYBRID = "hybrid:"; // prefix of a hi-hat choice that is the kit's hybrid
    private static final String PREF_SYNTH_HAT = "synthHat:"; // + kit path -> boolean (before models could be borrowed)
    private static final String PREF_SYNTH_HAT_ID = "synthHatId:"; // + kit path -> model asset name, "" = kit's own recordings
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
        // Phones stay portrait (manifest). Tablets and unfolded foldables may
        // rotate; Play has a landscape layout for them. (Android 16+ ignores the
        // portrait lock on these screens anyway for apps targeting API 36.)
        if (getResources().getConfiguration().smallestScreenWidthDp >= 600) {
            setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_USER);
        }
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

        // A plugged-in USB audio interface is the main output; phone audio is
        // the fallback when there is none.
        if (!usbPanel.autoStartIfPresent()) startAudio();
        if (!midiChoices.isEmpty() && usbPanel.midiOwnerDevice() == null) connectMidi();

        refreshPadAvailability();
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
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        // Android opened us for a USB interface that was just plugged in (and
        // has thereby given permission to use it).
        if (android.hardware.usb.UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(intent.getAction()))
            usbPanel.onUsbChanged(false);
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
        ui.removeCallbacks(hitTick);
        disconnectMidi();
        usbPanel.shutdown();
        playAlong.shutdown();
        clickTab.shutdown();
        if (loopsTab != null) loopsTab.shutdown();
        mixTab.shutdown();
        playAlongTransport.shutdown();
        if (takesPanel != null) takesPanel.shutdown();
        songPlayer.shutdown();
        if (kitStore != null) kitStore.shutdown();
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
            String stats = NativeEngine.stats();
            statsView.setText("Last message: " + lastStatus + "\nBackground: " + DrumService.serviceStatus + "\nOutput: " + actualOutputLabel() + "\nMIDI in: " + midi + "\n" + stats);
            updateChip(stats);
            updateTopBar();
            int outCh = NativeEngine.outputChannels();
            if (outCh != lastOutputChannels) {
                lastOutputChannels = outCh;
                mixTab.onOutputChanged();
            }
            ui.postDelayed(this, 250);
        }
    };

    // Pad flashes need more than the 4 Hz stats tick. Only while visible.
    private boolean hitTickRunning, chipDotLit;
    private final Runnable hitTick = new Runnable() {
        @Override
        public void run() {
            updateLastHit();
            updateLoopFlashes();
            updateLoadElapsed();
            if (currentTab == TAB_SETUP && setupPage == SETUP_VELOCITY) velocityPanel.tick();
            if (currentTab == TAB_SETUP && setupPage == SETUP_HIHAT) hiHatPanel.tick();
            boolean lit = android.os.SystemClock.uptimeMillis() < midiDotUntil;
            if (lit != chipDotLit) {
                chipDotLit = lit;
                chipDot.setBackground(dot(lit ? Skin.SIGNAL : Skin.PAPER));
            }
            ui.postDelayed(this, 16);
        }
    };

    @Override
    protected void onStart() {
        super.onStart();
        // Store downloads carry on while we're away; show where they are now.
        if (kitStore != null) kitStore.refresh();
        if (!hitTickRunning) {
            hitTickRunning = true;
            ui.post(hitTick);
        }
    }

    @Override
    protected void onStop() {
        ui.removeCallbacks(hitTick);
        hitTickRunning = false;
        super.onStop();
    }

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
        if (ok && usbPanel != null && usbPanel.speakerBlocked() && isPhoneSpeaker(NativeEngine.currentDeviceId())) {
            // A USB interface is plugged in: never fall back to the phone's own speaker.
            NativeEngine.stopAudio();
            status("USB interface plugged in: phone speaker muted");
            return;
        }
        status(ok ? "Audio started on " + currentOutputLabel : "Audio failed to start (see logcat tag DrumEngine)");
    }

    private boolean isPhoneSpeaker(int deviceId) {
        for (AudioDeviceInfo d : audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            if (d.getId() != deviceId) continue;
            int t = d.getType();
            return t == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER || t == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
                    || t == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE;
        }
        return false;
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
            status("The direct USB driver is already reading that interface's MIDI");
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

    private File irsDir() {
        File dir = getExternalFilesDir("irs");
        if (dir != null && !dir.isDirectory()) dir.mkdirs();
        return dir;
    }

    private File kitsDir() {
        File dir = getExternalFilesDir("kits");
        if (dir != null && !dir.isDirectory()) dir.mkdirs();
        return dir;
    }

    private void refreshKits() {
        kits.clear();
        File root = kitsDir();
        if (root != null) kits.addAll(KitImporter.findSfzFiles(root));
        kitList.removeAllViews();
        for (File f : kits) kitList.addView(kitRow(f, root.toURI().relativize(f.toURI()).getPath()));
        if (kitStore != null) kitStore.refresh();
        if (kits.isEmpty()) {
            TextView empty = Skin.hint(this, "No kits yet: get one from the Store, or import a kit folder.");
            empty.setBackground(Skin.rounded(Skin.CARD, Skin.RULE, 1, 8));
            empty.setPadding(Skin.dp(14), Skin.dp(14), Skin.dp(14), Skin.dp(14));
            kitList.addView(empty);
        }
    }

    private void loadKit(File sfz) {
        status("Loading " + sfz.getName() + "…");
        final int seq = ++loadSeq;
        showKitLoading(sfz);
        worker.execute(() -> {
            String err = NativeEngine.loadSfz(sfz.getAbsolutePath());
            ui.post(() -> {
                // A newer load queued behind this one keeps the loading display up.
                if (err == null) {
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(PREF_KIT, sfz.getAbsolutePath()).apply();
                    loadedKitPath = sfz.getAbsolutePath();
                    kitDefaultNoteMap = KitInstaller.noteMapFor(sfz);
                    kitHalfOpenHat = KitInstaller.halfOpenHatFor(sfz);
                    kitHatAltCc = KitInstaller.hatAltCcFor(sfz);
                    kitSynthHat = KitInstaller.synthHatFor(sfz);
                    kitHybridHat = KitInstaller.hybridHatFor(sfz);
                    applySynthHat();
                    kitSwaps = KitSwaps.load(getSharedPreferences(PREFS, MODE_PRIVATE), loadedKitPath);
                    kitNoteMap = KitSwaps.apply(kitDefaultNoteMap, kitSwaps);
                    pushMappingsToEngine();
                    fxTab.onKitLoaded(loadedKitPath);
                    NativeEngine.setKitNoteChannels(MixerSettings.noteChannels(kitNoteMap));
                    mixTab.onKitLoaded(loadedKitPath);
                    status("Loaded " + sfz.getName());
                } else {
                    // The engine has no kit after a failed load.
                    loadedKitPath = null;
                    kitSynthHat = null;
                    kitHybridHat = null;
                    applySynthHat();
                    status("Load failed: " + err);
                }
                // A newer load queued behind this one keeps the loading display up.
                if (seq == loadSeq) showKitLoaded(sfz, err);
                refreshKits();
                updateTopBar();
            });
        });
    }

    /** The hi-hat model the loaded kit plays (assets/hats/<name>.hat), or null for its own recordings. */
    private String synthHatChoice() {
        if (loadedKitPath == null) return null;
        android.content.SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        String id = p.getString(PREF_SYNTH_HAT_ID + loadedKitPath, null);
        if (id == null) // the earlier tick box: the kit's own model
            return kitSynthHat != null && p.getBoolean(PREF_SYNTH_HAT + loadedKitPath, false) ? kitSynthHat : null;
        if (kitHybridHat != null && id.equals(HYBRID + kitHybridHat)) return id;
        for (String[] m : KitCatalog.HAT_MODELS) if (m[0].equals(id)) return id;
        return null;
    }

    /** Loads (or turns off) the synthesised hi-hat for the loaded kit, off the UI thread. */
    private void applySynthHat() {
        final String choice = synthHatChoice();
        final boolean hybrid = choice != null && choice.startsWith(HYBRID);
        final String asset = choice == null ? null
                : hybrid ? "hats/" + choice.substring(HYBRID.length()) + ".hyb" : "hats/" + choice + ".hat";
        final String kitDir = loadedKitPath != null ? new File(loadedKitPath).getParent() : null;
        worker.execute(() -> {
            byte[] data = null;
            if (asset != null) {
                try (java.io.InputStream in = getAssets().open(asset)) {
                    java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[65536];
                    for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                    data = out.toByteArray();
                } catch (java.io.IOException e) {
                    status("Hi-hat model failed: " + e.getMessage());
                    return;
                }
            }
            String err;
            if (hybrid && kitDir != null) {
                status("Preparing the hybrid hi-hat (recording this kit's hi-hat)...");
                NativeEngine.setSynthHat(null);
                err = NativeEngine.setHybridHat(data, kitDir);
            } else {
                NativeEngine.setHybridHat(null, null);
                err = NativeEngine.setSynthHat(data);
            }
            if (err != null) status("Hi-hat model failed: " + err);
            else if (asset != null) status(hybrid ? "Hybrid hi-hat on" : "Synthesised hi-hat on");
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
        if (takesPanel != null && takesPanel.onActivityResult(requestCode, resultCode, data)) return;
        if (songPlayer.onActivityResult(requestCode, resultCode, data)) return;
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
        // No status strip any more (Andy): the last message is in Setup >
        // Advanced > Debug, and failures pop up briefly so they aren't missed.
        lastStatus = s;
        String l = s.toLowerCase(java.util.Locale.ROOT);
        if (l.contains("fail") || l.contains("could not") || l.contains("error")) {
            android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_LONG).show();
        }
    }

    private String lastStatus = "";

    private ArrayAdapter<String> adapter(List<String> items) {
        ArrayAdapter<String> a = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, items);
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        return a;
    }

    private void buildUi() {
        Skin.init(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Skin.PAPER);

        root.addView(buildTopBar());
        root.addView(Skin.rule(this, 1.5f, Skin.INK));
        root.addView(buildLoadBanner());

        FrameLayout content = new FrameLayout(this);
        root.addView(content, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        root.addView(Skin.rule(this, 1.5f, Skin.INK));
        root.addView(buildTabBar());

        // Metronome: settings from prefs, pushed to the engine before audio starts.
        ClickSettings clickSettings = new ClickSettings(getSharedPreferences(PREFS, MODE_PRIVATE));
        clickSettings.applyAll();
        clickTab = new ClickTab(this, clickSettings);
        // Drum loops: through the kit, at the click's tempo; keep playing across tabs.
        loopsTab = new LoopsTab(this, new LoopSettings(getSharedPreferences(PREFS, MODE_PRIVATE)), clickTab);
        loopsTab.applyAll();
        songPlayer = new SongPlayer(this, clickTab);
        playAlongTransport = new PlayAlongTransport(this, clickTab, songPlayer);
        // Drum FX + master volume: defaults pushed now, each kit's own settings on load.
        IrCatalog.dir = irsDir(); // reverb spaces (impulse responses), see IrStorePanel
        FxSettings fxSettings = new FxSettings(getSharedPreferences(PREFS, MODE_PRIVATE));
        fxSettings.apply();
        fxTab = new FxTab(this, fxSettings);
        // Kit mixer (per kit, loaded with each kit) and output routing (global).
        MixerSettings mixerSettings = new MixerSettings(getSharedPreferences(PREFS, MODE_PRIVATE));
        mixerSettings.apply();
        RoutingSettings routingSettings = new RoutingSettings(getSharedPreferences(PREFS, MODE_PRIVATE));
        routingSettings.apply();
        mixTab = new MixTab(this, mixerSettings, routingSettings, fxTab, new MixTab.Host() {
            @Override
            public boolean usbRunning() {
                return usbPanel != null && usbPanel.isActive();
            }

            @Override
            public int usbStartedFor() {
                return usbPanel == null ? 0 : usbPanel.startedFor();
            }

            @Override
            public void restartUsb() {
                if (usbPanel != null) usbPanel.restart();
                mixTab.onOutputChanged();
            }

            @Override
            public void onMixPageChanged() {
                if (titleView != null) updateTopBar();
            }
        });
        fxTab.setMixer(mixerSettings, () -> mixTab.refreshStrips());
        // Velocity scaling (Setup > Velocity), pushed before MIDI connects.
        velocitySettings = new VelocitySettings(getSharedPreferences(PREFS, MODE_PRIVATE));
        velocitySettings.apply();

        // Panels other tabs need are created first, in the order the old screen made them.
        tabPages[TAB_SETUP] = page(buildSetupTab());
        tabPages[TAB_PLAY] = buildPlayTab();
        // Kits' Installed / Store / Import bar stays put while the list scrolls.
        kitsScroll = page(buildKitsTab());
        LinearLayout kitsFrame = new LinearLayout(this);
        kitsFrame.setOrientation(LinearLayout.VERTICAL);
        kitsSegBar.setPadding(Skin.dp(16), Skin.dp(12), Skin.dp(16), Skin.dp(2));
        kitsFrame.addView(kitsSegBar);
        kitsFrame.addView(kitsScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        tabPages[TAB_KITS] = kitsFrame;
        // Mix: Mixer / Effects / Outputs bar stays put while the page scrolls.
        LinearLayout mixCol = pageColumn();
        mixTab.buildPages(mixCol);
        LinearLayout mixFrame = new LinearLayout(this);
        mixFrame.setOrientation(LinearLayout.VERTICAL);
        FrameLayout mixSegBar = new FrameLayout(this);
        mixSegBar.setBackgroundColor(Skin.PAPER);
        mixSegBar.setPadding(Skin.dp(16), Skin.dp(12), Skin.dp(16), Skin.dp(2));
        mixSegBar.addView(mixTab.buildSegBar());
        mixFrame.addView(mixSegBar);
        mixFrame.addView(page(mixCol), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        tabPages[TAB_FX] = mixFrame;
        LinearLayout clickCol = pageColumn();
        clickTab.buildPage(clickCol);
        tabPages[TAB_CLICK] = page(clickCol);
        LinearLayout loopsCol = pageColumn();
        loopsTab.buildPage(loopsCol);
        tabPages[TAB_LOOPS] = page(loopsCol);
        for (View p : tabPages) content.addView(p, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        showTab(TAB_PLAY);

        // targetSdk 35+ draws edge-to-edge, so keep content clear of the status
        // bar, navigation bar and camera cutout ourselves.
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            Insets bars = insets.getInsets(WindowInsets.Type.systemBars()
                    | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return WindowInsets.CONSUMED;
        });
        setContentView(root);
    }

    // ------------------------------------------------------------------ shell

    private static final int TAB_PLAY = 0, TAB_KITS = 1, TAB_FX = 2, TAB_LOOPS = 3, TAB_CLICK = 4, TAB_SETUP = 5;
    private static final String[] TAB_NAMES = { "Play", "Kits", "Mix", "Loops", "Click", "Setup" };
    private static final String[] TAB_TITLES = { "", "Kits", "Effects", "Drum loops", "Metronome", "Setup" };
    private final View[] tabPages = new View[6];
    private final View[] tabMarks = new View[6];
    private final TextView[] tabLabels = new TextView[6], tabNums = new TextView[6];
    private int currentTab = TAB_PLAY;
    private TextView titleView, subtitleView, chipText;
    private View chipDot;
    private long midiDotUntil;

    private View buildTopBar() {
        LinearLayout bar = Skin.row(this, 10);
        bar.setGravity(Gravity.BOTTOM);
        bar.setPadding(Skin.dp(16), Skin.dp(16), Skin.dp(16), Skin.dp(12));
        LinearLayout titles = Skin.column(this, 3);
        subtitleView = Skin.label(this, "");
        subtitleView.setLetterSpacing(0.06f);
        Skin.ellipsize(subtitleView);
        titleView = Skin.heading(this, "", 26);
        titleView.setLetterSpacing(-0.03f);
        Skin.ellipsize(titleView);
        titles.addView(subtitleView);
        titles.addView(titleView);
        // Play: which kit (download or imported folder) the program comes from.
        kitTagline = Skin.text(this, "", 12, Skin.regular, Skin.MUTED);
        Skin.ellipsize(kitTagline);
        kitTagline.setVisibility(View.GONE);
        titles.addView(kitTagline);
        bar.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        LinearLayout chip = Skin.row(this, 7);
        // Plain status text with a chevron (Andy: shouldn't look like a button),
        // still tappable; a light well shows while pressed.
        chip.setPadding(Skin.dp(6), 0, Skin.dp(2), 0);
        chip.setMinimumHeight(Skin.dp(36));
        android.graphics.drawable.StateListDrawable bg = new android.graphics.drawable.StateListDrawable();
        bg.addState(new int[] { android.R.attr.state_pressed }, Skin.rounded(Skin.WELL, 0, 0, 6));
        bg.addState(new int[] {}, Skin.rounded(0, 0, 0, 6));
        chip.setBackground(bg);
        chip.setClickable(true);
        chip.setContentDescription("Audio and MIDI status. Opens Setup.");
        chip.setOnClickListener(v -> {
            showTab(TAB_SETUP);
            showSetupPage(SETUP_MAIN);
        });
        chipDot = new View(this);
        chipDot.setBackground(dot(Skin.PAPER));
        chip.addView(chipDot, new LinearLayout.LayoutParams(Skin.dp(9), Skin.dp(9)));
        chipText = Skin.label(this, "");
        chipText.setTextColor(Skin.INK);
        chipText.setLetterSpacing(0.04f);
        chip.addView(chipText);
        TextView chevron = Skin.text(this, "\u203A", 20, Skin.regular, Skin.MUTED);
        chevron.setIncludeFontPadding(false);
        chip.addView(chevron);
        bar.addView(chip, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Skin.dp(36)));
        return bar;
    }

    private static android.graphics.drawable.GradientDrawable dot(int color) {
        android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
        d.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        d.setColor(color);
        d.setStroke(1, 0x59000000);
        return d;
    }

    private View buildTabBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(Skin.dp(8), 0, Skin.dp(8), Skin.dp(6));
        for (int i = 0; i < TAB_NAMES.length; i++) {
            final int tab = i;
            FrameLayout cell = new FrameLayout(this);
            cell.setMinimumHeight(Skin.dp(58));
            cell.setClickable(true);
            cell.setContentDescription(TAB_NAMES[i] + " tab");
            cell.setOnClickListener(v -> {
                showTab(tab);
                if (tab == TAB_SETUP) showSetupPage(SETUP_MAIN);
            });
            View mark = new View(this);
            mark.setBackground(Skin.rounded(Skin.SIGNAL, 0, 0, 0));
            FrameLayout.LayoutParams mlp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Skin.dp(5));
            mlp.rightMargin = Skin.dp(6);
            cell.addView(mark, mlp);
            LinearLayout texts = Skin.column(this, 2);
            texts.setPadding(Skin.dp(8), 0, 0, 0);
            tabNums[i] = Skin.text(this, "0" + (i + 1), 10, Skin.mono, Skin.MUTED);
            tabLabels[i] = Skin.text(this, TAB_NAMES[i], 14, Skin.regular, Skin.MUTED);
            texts.addView(tabNums[i]);
            texts.addView(tabLabels[i]);
            cell.addView(texts, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL));
            tabMarks[i] = mark;
            bar.addView(cell, new LinearLayout.LayoutParams(0, Skin.dp(58), 1));
        }
        return bar;
    }

    private void showTab(int tab) {
        currentTab = tab;
        for (int i = 0; i < TAB_NAMES.length; i++) {
            boolean on = i == tab;
            tabPages[i].setVisibility(on ? View.VISIBLE : View.GONE);
            tabMarks[i].setVisibility(on ? View.VISIBLE : View.INVISIBLE);
            tabLabels[i].setTypeface(on ? Skin.heavy : Skin.regular);
            tabLabels[i].setTextColor(on ? Skin.INK : Skin.MUTED);
            tabNums[i].setTextColor(on ? Skin.INK : Skin.MUTED);
            tabLabels[i].setSelected(on);
        }
        mixTab.setVisible(tab == TAB_FX);
        loopsTab.setVisible(tab == TAB_LOOPS);
        updateTopBar();
    }

    private TextView kitTagline;

    private void updateTopBar() {
        String kitPath = loadingKitPath != null ? loadingKitPath : loadedKitPath;
        String tag = currentTab == TAB_PLAY && kitPath != null ? KitImporter.sourceName(new File(kitPath), kitsDir()) : null;
        kitTagline.setText(tag == null ? "" : tag);
        kitTagline.setVisibility(tag == null ? View.GONE : View.VISIBLE);
        String title;
        if (currentTab == TAB_PLAY) title = loadingKitPath != null ? KitImporter.displayName(new File(loadingKitPath)) : loadedKitName();
        else if (currentTab == TAB_SETUP) title = SETUP_TITLES[setupPage];
        else if (currentTab == TAB_FX) title = mixTab.title();
        else title = TAB_TITLES[currentTab];
        titleView.setText(title);
        if (currentTab == TAB_PLAY && loadingKitPath != null) {
            subtitleView.setText("LOADING KIT\u2026 AUDIO MUTED");
        } else if (currentTab == TAB_PLAY) {
            subtitleView.setText(("MIDI in · " + midiInName()).toUpperCase(java.util.Locale.ROOT));
        } else {
            subtitleView.setText(actualOutputLabel().toUpperCase(java.util.Locale.ROOT));
        }
    }

    private String midiInName() {
        if (usbPanel != null && usbPanel.midiOwnerDevice() != null && NativeEngine.usbMidiActive())
            return usbPanel.activeName() + " (direct USB)";
        if (openMidiDevice == null) return "none";
        return openMidiDevice.getInfo().getProperties().getString(MidiDeviceInfo.PROPERTY_NAME, "?");
    }

    private String loadedKitName() {
        if (loadedKitPath == null) return "No kit loaded";
        return KitImporter.displayName(new File(loadedKitPath));
    }

    /** Status chip: where audio goes and the one latency number we can actually measure there. */
    private void updateChip(String stats) {
        String where, lat = null;
        if (usbPanel != null && usbPanel.isActive()) {
            where = "USB direct";
            String v = between(stats, "queued = ", " ms output buffer");
            if (v != null) lat = "buf " + v + " ms";
        } else {
            int id = NativeEngine.currentDeviceId();
            AudioDeviceInfo dev = null;
            for (AudioDeviceInfo d : audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) if (d.getId() == id) dev = d;
            if (id < 0) where = usbPanel != null && usbPanel.speakerBlocked() ? "USB not running" : "Stopped";
            else if (dev == null) where = "Android";
            else if (isUsb(dev)) where = "Android USB";
            else if (dev.getType() == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) where = "Speaker";
            else if (dev.getType() == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                    || dev.getType() == AudioDeviceInfo.TYPE_WIRED_HEADSET) where = "Headphones";
            else if (dev.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) where = "Bluetooth";
            else where = "Android";
            String v = between(stats, "Oboe estimate): ", " ms");
            if (v != null && id >= 0) lat = "out " + v + " ms";
        }
        chipText.setText((lat == null ? where : where + " · " + lat).toUpperCase(java.util.Locale.ROOT));
    }

    private static String between(String s, String a, String b) {
        int i = s.indexOf(a);
        if (i < 0) return null;
        int j = s.indexOf(b, i + a.length());
        if (j < 0 || j - i - a.length() > 8) return null;
        return s.substring(i + a.length(), j);
    }

    private ScrollView page(View content) {
        ScrollView s = new ScrollView(this);
        s.setFillViewport(true);
        s.setVerticalScrollBarEnabled(false);
        s.addView(content);
        return s;
    }

    private LinearLayout pageColumn() {
        LinearLayout l = Skin.column(this, 14);
        l.setPadding(Skin.dp(16), Skin.dp(12), Skin.dp(16), Skin.dp(20));
        return l;
    }

    /** A label with its content right under it. */
    private LinearLayout section(String label, View... views) {
        LinearLayout l = Skin.column(this, 6);
        l.addView(Skin.label(this, label));
        for (View v : views) l.addView(v);
        return l;
    }

    private View placeholder(String title, String text) {
        LinearLayout col = pageColumn();
        LinearLayout card = Skin.card(this);
        card.addView(Skin.label(this, "Not built yet"));
        card.addView(Skin.heading(this, title, 17));
        card.addView(Skin.hint(this, text));
        col.addView(card);
        return col;
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (currentTab == TAB_SETUP && setupPage != SETUP_MAIN) {
            showSetupPage(SETUP_MAIN);
        } else if (currentTab != TAB_PLAY) {
            showTab(TAB_PLAY);
        } else {
            super.onBackPressed();
        }
    }

    // ------------------------------------------------------------------ Play tab

    private PadStageView stage;
    private TextView lastHitText;
    private Skin.Meter velMeter;

    // ------------------------------------------------------------------ kit loading display

    private int loadSeq;
    private long loadStartMs;
    private int lastElapsedTenths = -1;
    private boolean[] kitKeys;
    private LinearLayout loadBanner, stageOverlay;
    private TextView bannerLabel, bannerName, bannerTime, overlayName;
    private Skin.SweepBar bannerBar;
    private final Runnable hideBanner = () -> loadBanner.setVisibility(View.GONE);

    /** Band under the top bar, on every tab, while a kit loads (and briefly after). */
    private View buildLoadBanner() {
        loadBanner = Skin.column(this, 0);
        loadBanner.setBackgroundColor(Skin.INK);
        LinearLayout row = Skin.row(this, 10);
        row.setPadding(Skin.dp(16), Skin.dp(10), Skin.dp(16), Skin.dp(9));
        bannerLabel = Skin.label(this, "Loading kit");
        bannerLabel.setTextColor(0xFFB9B8B2);
        bannerName = Skin.text(this, "", 14, Skin.semi, Skin.PAPER);
        Skin.ellipsize(bannerName);
        bannerTime = Skin.text(this, "", 11, Skin.mono, Skin.PAPER);
        row.addView(bannerLabel);
        row.addView(bannerName, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row.addView(bannerTime);
        loadBanner.addView(row);
        bannerBar = new Skin.SweepBar(this, 0xFF3A3A36);
        loadBanner.addView(bannerBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Skin.dp(4)));
        loadBanner.setVisibility(View.GONE);
        loadBanner.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        loadBanner.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        return loadBanner;
    }

    /** Card over the dimmed pad stage while a kit loads. */
    private LinearLayout buildStageOverlay() {
        LinearLayout card = Skin.column(this, 8);
        card.setBackground(Skin.rounded(Skin.CARD, Skin.INK, 1.5f, 8));
        card.setPadding(Skin.dp(18), Skin.dp(14), Skin.dp(18), Skin.dp(16));
        card.setElevation(Skin.dpf(4));
        card.addView(Skin.label(this, "Loading kit"));
        overlayName = Skin.heading(this, "", 20);
        overlayName.setMaxWidth(Skin.dp(260));
        Skin.ellipsize(overlayName);
        card.addView(overlayName);
        card.addView(new Skin.SweepBar(this, Skin.TRACK),
                new LinearLayout.LayoutParams(Skin.dp(220), Skin.dp(6)));
        card.addView(Skin.hint(this, "Pads are silent until it's ready."));
        card.setVisibility(View.GONE);
        return card;
    }

    private void showKitLoading(File sfz) {
        loadingKitPath = sfz.getAbsolutePath();
        loadStartMs = android.os.SystemClock.uptimeMillis();
        lastElapsedTenths = -1;
        String name = KitImporter.displayName(sfz);
        ui.removeCallbacks(hideBanner);
        loadBanner.setBackgroundColor(Skin.INK);
        bannerLabel.setText("LOADING KIT");
        bannerLabel.setTextColor(0xFFB9B8B2);
        bannerName.setText(name);
        bannerTime.setText("0.0 s");
        bannerBar.setVisibility(View.VISIBLE);
        loadBanner.setVisibility(View.VISIBLE);
        loadBanner.setContentDescription("Loading kit " + name);
        overlayName.setText(name);
        stageOverlay.setVisibility(View.VISIBLE);
        stage.setDimmed(true);
        refreshKits();
        updateTopBar();
    }

    private void showKitLoaded(File sfz, String err) {
        loadingKitPath = null;
        float secs = (android.os.SystemClock.uptimeMillis() - loadStartMs) / 1000f;
        stageOverlay.setVisibility(View.GONE);
        stage.setDimmed(false);
        refreshPadAvailability();
        updateTopBar();
        bannerBar.setVisibility(View.GONE);
        bannerTime.setText(String.format(java.util.Locale.ROOT, "%.1f s", secs));
        if (err == null) {
            bannerLabel.setText("KIT LOADED");
            bannerName.setText(KitImporter.displayName(sfz));
            loadBanner.setContentDescription("Kit loaded: " + KitImporter.displayName(sfz));
            ui.postDelayed(hideBanner, 2500);
        } else {
            loadBanner.setBackgroundColor(Skin.SIGNAL);
            bannerLabel.setText("LOAD FAILED");
            bannerLabel.setTextColor(Skin.PAPER);
            bannerName.setText(err);
            loadBanner.setContentDescription("Kit failed to load: " + err);
            ui.postDelayed(hideBanner, 8000);
        }
    }

    private void updateLoadElapsed() {
        if (loadingKitPath == null) return;
        int tenths = (int) ((android.os.SystemClock.uptimeMillis() - loadStartMs) / 100);
        if (tenths == lastElapsedTenths) return;
        lastElapsedTenths = tenths;
        bannerTime.setText(String.format(java.util.Locale.ROOT, "%.1f s", tenths / 10f));
    }

    /** Greys out the drums the loaded kit has no samples for. */
    private void refreshPadAvailability() {
        boolean[] keys = NativeEngine.kitKeys();
        boolean any = false;
        for (boolean k : keys) any |= k;
        // A loaded kit whose regions all span every key tells us nothing: show all pads.
        kitKeys = any || loadedKitPath == null ? keys : null;
        stage.setKitKeys(kitKeys, kitNoteMap);
        java.util.Set<String> swapped = new java.util.HashSet<>();
        if (loadedKitPath != null)
            for (PadStageView.Pad p : PadStageView.PADS) if (KitSwaps.padSwapped(kitSwaps, p.id)) swapped.add(p.id);
        stage.setSwapped(swapped);
        if (loopsTab != null) loopsTab.onKit(kitKeys, kitNoteMap);
        if (mixTab != null) mixTab.refreshAvailability();
    }

    // Play is laid out two ways: phone (and tablet portrait) stacks the kit over
    // the cards and scrolls; a wide landscape screen puts the kit, sized to the
    // height, on the left and the cards in a side panel on the right.
    private FrameLayout playHost;
    private View playStage;
    private LinearLayout playCards;
    private Boolean playWide;

    /** Wide landscape: a tablet or unfolded foldable held sideways. */
    private boolean playShouldBeWide(android.content.res.Configuration c) {
        return c.screenWidthDp > c.screenHeightDp && c.screenWidthDp >= 720;
    }

    private void applyPlayLayout(boolean wide) {
        if (playWide != null && playWide == wide) return;
        playWide = wide;
        playHost.removeAllViews();
        for (View v : new View[] { playStage, playCards }) {
            if (v.getParent() != null) ((ViewGroup) v.getParent()).removeView(v);
        }
        if (wide) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(Skin.dp(16), Skin.dp(12), Skin.dp(8), Skin.dp(12));
            // The stage keeps its 358:332 shape and fits the height; it centres itself.
            row.addView(playStage, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
            playCards.setPadding(Skin.dp(8), 0, Skin.dp(8), Skin.dp(8));
            ScrollView side = page(playCards);
            LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(Skin.dp(340), ViewGroup.LayoutParams.MATCH_PARENT);
            sp.leftMargin = Skin.dp(8);
            row.addView(side, sp);
            playHost.addView(row);
        } else {
            LinearLayout col = pageColumn();
            col.addView(playStage, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            playCards.setPadding(0, 0, 0, 0);
            col.addView(playCards);
            playHost.addView(page(col));
        }
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        if (playHost != null) applyPlayLayout(playShouldBeWide(c));
    }

    private View buildPlayTab() {
        LinearLayout col = Skin.column(this, 14);
        stage = new PadStageView(this);
        stage.setListener(p -> {
            if (!p.available) {
                showLastHit(p.name + " \u00B7 no sample in this kit", 0);
                return;
            }
            // App (GM) note for this pad, then the loaded kit's own note for it.
            int note = PadStageView.playableNote(p, kitKeys, kitNoteMap);
            NativeEngine.testHit(kitNote(note), 100);
            showLastHit(p.name + " \u00B7 tapped \u00B7 kit note " + kitNote(note), 100);
        });
        stage.setLongPressListener(this::showSwapSheet);
        FrameLayout stageFrame = new FrameLayout(this);
        stageFrame.addView(stage, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        stageOverlay = buildStageOverlay();
        stageFrame.addView(stageOverlay, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        playStage = stageFrame;

        LinearLayout strip = Skin.row(this, 12);
        strip.setBackground(Skin.rounded(Skin.CARD, Skin.RULE, 1, 8));
        strip.setPadding(Skin.dp(14), Skin.dp(10), Skin.dp(14), Skin.dp(10));
        LinearLayout texts = Skin.column(this, 1);
        texts.addView(Skin.label(this, "Last hit"));
        lastHitText = Skin.text(this, "Hit a pad (or tap one here)", 14, Skin.semi, Skin.INK);
        Skin.ellipsize(lastHitText);
        texts.addView(lastHitText);
        strip.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        velMeter = new Skin.Meter(this);
        velMeter.setContentDescription("Velocity");
        strip.addView(velMeter, new LinearLayout.LayoutParams(Skin.dp(110), Skin.dp(8)));
        col.addView(strip);

        // Quick strip: metronome + play-along, as in the mockup.
        LinearLayout quick = Skin.row(this, 10);
        quick.setGravity(Gravity.TOP);
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        quick.addView(clickTab.buildQuickCard(), half);
        quick.addView(playAlongTransport.buildQuickCard(this::showPlayAlongOptions),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        col.addView(quick);
        col.addView(loopsTab.buildQuickCard(() -> showTab(TAB_LOOPS)));
        // Record what you play (drums, click, play-along as separate parts) and play it back.
        takesPanel = new TakesPanel(this, getSharedPreferences(PREFS, MODE_PRIVATE), new TakesPanel.Host() {
            @Override public String kitPath() { return loadedKitPath; }
            @Override public String kitName() { return loadedKitPath != null ? loadedKitName() : null; }
        });
        col.addView(takesPanel.buildCard());
        col.addView(fxTab.buildMasterRow());

        // Capture controls and sources live in the play-along sheet, opened
        // from the quick card's options button.
        playAlong = new PlayAlongPanel(this, songPlayer);
        playCards = col;
        playHost = new FrameLayout(this);
        applyPlayLayout(playShouldBeWide(getResources().getConfiguration()));
        return playHost;
    }

    /** The quick strip's options button: the play-along sheet. */
    private void showPlayAlongOptions() {
        playAlong.openSheet();
    }

    private void showLastHit(String text, long velocity) {
        lastHitText.setText(text);
        velMeter.set(velocity / 127f);
    }

    // ------------------------------------------------------------------ Kits tab

    private LinearLayout kitList;
    private String loadedKitPath, loadingKitPath;

    private KitStorePanel kitStore;
    private final View[] kitsPages = new View[4];
    private final Button[] kitsChips = new Button[4];
    private static final int KITS_INSTALLED = 0, KITS_STORE = 1, KITS_PAID = 2, KITS_IMPORT = 3;

    private FrameLayout kitsSegBar;
    private ScrollView kitsScroll;

    private View buildKitsTab() {
        LinearLayout col = pageColumn();

        // Installed / Store / Paid / Import.
        LinearLayout seg = new LinearLayout(this);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        seg.setBackground(Skin.rounded(Skin.CARD, Skin.CARD, 0, 6));
        seg.setPadding(Skin.dp(4), Skin.dp(4), Skin.dp(4), Skin.dp(4));
        String[] names = { "Installed", "Store", "Paid", "Import" };
        for (int i = 0; i < names.length; i++) {
            final int page = i;
            Button b = new Button(this);
            b.setText(names[i]);
            b.setAllCaps(false);
            b.setTypeface(Skin.semi);
            b.setTextSize(14);
            b.setMinHeight(Skin.dp(40));
            b.setMinimumHeight(Skin.dp(40));
            b.setStateListAnimator(null);
            b.setOnClickListener(v -> showKitsPage(page));
            kitsChips[i] = b;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Skin.dp(40), 1);
            if (i > 0) lp.leftMargin = Skin.dp(4);
            seg.addView(b, lp);
        }
        kitsSegBar = new FrameLayout(this);
        kitsSegBar.setBackgroundColor(Skin.PAPER);
        kitsSegBar.addView(seg);

        kitList = Skin.column(this, 8);
        LinearLayout installed = Skin.column(this, 8);
        installed.addView(kitList);
        installed.addView(Skin.hint(this, "Tap to load. Long-press to remove."));
        kitsPages[KITS_INSTALLED] = installed;

        KitStorePanel.Host storeHost = new KitStorePanel.Host() {
            @Override public File kitsDir() { return MainActivity.this.kitsDir(); }
            @Override public String loadedKitPath() { return loadedKitPath; }
            @Override public void kitsChanged() { refreshKits(); }
            @Override public void loadAndPlay(File sfz) {
                loadKit(sfz);
                showTab(TAB_PLAY);
            }
            @Override public void status(String message) { MainActivity.this.status(message); }
        };
        kitStore = new KitStorePanel(this, storeHost);
        kitsPages[KITS_STORE] = kitStore.view();
        kitsPages[KITS_PAID] = new PaidKitsPanel(this, storeHost).view();
        kitStore.upgradeInstalled();

        LinearLayout imp = Skin.column(this, 8);
        imp.addView(Skin.navRow(this, "Import from phone storage",
                "A folder with an .sfz file and its samples", false, v -> pickFolder()));
        imp.addView(Skin.button(this, "Rescan kits folder", v -> refreshKits()),
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        imp.addView(Skin.hint(this, "Kits folder: " + kitsDir()));
        kitsPages[KITS_IMPORT] = imp;

        for (View p : kitsPages) col.addView(p);
        showKitsPage(KITS_INSTALLED);
        return col;
    }

    private void showKitsPage(int p) {
        for (int i = 0; i < kitsPages.length; i++) {
            boolean on = i == p;
            kitsPages[i].setVisibility(on ? View.VISIBLE : View.GONE);
            kitsChips[i].setBackground(Skin.rounded(on ? Skin.INK : 0, 0, 0, 5));
            kitsChips[i].setTextColor(on ? Skin.PAPER : Skin.INK);
        }
        if (p == KITS_STORE && kitStore != null) kitStore.refresh();
        if (kitsScroll != null) kitsScroll.scrollTo(0, 0);
    }

    /** Listed kits whose .sfz is f or lies under folder f. */
    private List<File> kitsUnder(File f) {
        List<File> out = new ArrayList<>();
        String prefix = f.getAbsolutePath() + File.separator;
        for (File k : kits) if (k.equals(f) || k.getAbsolutePath().startsWith(prefix)) out.add(k);
        return out;
    }

    /**
     * What to delete to remove one kit: the biggest folder that holds this kit
     * and no other listed kit, below the kits folder. An import of a parent
     * folder with several kits in it then loses only the chosen kit's folder.
     * Kits that share one folder (e.g. Salamander's per-drum .sfz) go together.
     * A loose .sfz in the kits folder itself is deleted on its own.
     */
    private File removalUnitOf(File sfz) {
        File root = kitsDir();
        if (root == null) return null;
        File d = sfz.getParentFile();
        if (d == null) return null;
        if (d.equals(root)) return sfz;
        while (d.getParentFile() != null && !d.getParentFile().equals(root)
                && kitsUnder(d.getParentFile()).size() == kitsUnder(d).size()) {
            d = d.getParentFile();
        }
        File p = d;
        while (p != null && !p.equals(root)) p = p.getParentFile();
        return p == null ? null : d; // never outside the kits folder
    }

    private void confirmRemoveKit(File sfz) {
        File unit = removalUnitOf(sfz);
        if (unit == null) return;
        List<File> all = unit.isDirectory() ? kitsUnder(unit) : java.util.Collections.singletonList(sfz);
        boolean fromStore = KitInstaller.readManifest(unit) != null;
        String name = KitImporter.displayName(sfz);
        android.app.AlertDialog.Builder b = new android.app.AlertDialog.Builder(this)
                .setTitle("Remove " + name + "?")
                .setNegativeButton("Cancel", null);
        if (all.size() > 1) {
            // Several kits share these samples (e.g. Salamander's full kit and its
            // per-drum kits): offer just this one, or the whole download/folder.
            StringBuilder msg = new StringBuilder();
            msg.append(fromStore ? "This download has " : "This folder has ").append(all.size()).append(" kits:");
            for (File k : all) msg.append("\n• ").append(KitImporter.displayName(k));
            msg.append("\n\nRemove this one: removes ").append(name).append(" from the list (the other kits share its samples).");
            msg.append("\nRemove all: deletes the ").append(fromStore ? "download" : "folder \"" + unit.getName() + "\"")
                    .append(" and its samples.");
            msg.append(fromStore ? "\n\nThe Store can bring it back without downloading again."
                    : "\n\nYour original folder isn't touched.");
            appendUnloadNote(msg, all);
            b.setMessage(msg)
                    .setNeutralButton("Remove this one", (d, w) -> removeKits(java.util.Collections.singletonList(sfz), () -> {
                        if (fromStore) KitInstaller.hideEntry(unit, sfz);
                        else KitInstaller.deleteTree(sfz);
                    }, name))
                    .setPositiveButton("Remove all " + all.size(), (d, w) ->
                            removeKits(all, () -> KitInstaller.deleteTree(unit), unit.getName()));
        } else {
            StringBuilder msg = new StringBuilder();
            if (unit.isDirectory()) msg.append("Deletes the folder \"").append(unit.getName()).append("\" and its samples from the app.");
            else msg.append("Deletes ").append(unit.getName()).append(" from the app. Samples next to it in the kits folder stay.");
            msg.append(fromStore ? "\n\nYou can download it again from the Store."
                    : "\n\nYour original folder isn't touched.");
            appendUnloadNote(msg, all);
            b.setMessage(msg).setPositiveButton("Remove", (d, w) ->
                    removeKits(all, () -> KitInstaller.deleteTree(unit), unit.getName()));
        }
        b.show();
    }

    private void appendUnloadNote(StringBuilder msg, List<File> kitsThatMayGo) {
        if (loadedKitPath != null && kitsThatMayGo.contains(new File(loadedKitPath))) {
            msg.append("\n\nThe loaded kit is unloaded first; pads stay silent until you load another.");
        }
    }

    /** Unloads the loaded kit if it is among `going`, then runs `delete` on the worker and refreshes. */
    private void removeKits(List<File> going, Runnable delete, String what) {
        boolean unloads = loadedKitPath != null && going.contains(new File(loadedKitPath));
        status("Removing " + what + "...");
        for (File k : going) KitSwaps.forget(getSharedPreferences(PREFS, MODE_PRIVATE), k.getAbsolutePath());
        if (unloads) {
            loadedKitPath = null;
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().remove(PREF_KIT).apply();
        }
        worker.execute(() -> {
            if (unloads) unloadKit();
            delete.run();
            ui.post(() -> {
                status("Removed " + what);
                if (unloads) refreshPadAvailability();
                refreshKits();
                updateTopBar();
            });
        });
    }

    /** Swaps in an empty kit so the engine lets go of the files we're about to delete. Worker thread. */
    private void unloadKit() {
        try {
            File empty = new File(getCacheDir(), "empty.sfz");
            try (java.io.FileOutputStream o = new java.io.FileOutputStream(empty)) {
                o.write("// no kit loaded\n".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            }
            NativeEngine.loadSfz(empty.getAbsolutePath());
            NativeEngine.setSynthHat(null);
            NativeEngine.setHybridHat(null, null);
        } catch (Exception ignored) {
        }
    }

    private View kitRow(File sfz, String relPath) {
        boolean loaded = sfz.getAbsolutePath().equals(loadedKitPath);
        boolean loading = sfz.getAbsolutePath().equals(loadingKitPath);
        LinearLayout r = Skin.row(this, 12);
        r.setPadding(Skin.dp(14), Skin.dp(12), Skin.dp(14), Skin.dp(12));
        r.setMinimumHeight(Skin.dp(64));
        android.graphics.drawable.StateListDrawable bg = new android.graphics.drawable.StateListDrawable();
        bg.addState(new int[] { android.R.attr.state_pressed }, Skin.rounded(Skin.WELL, Skin.RULE, 1.5f, 8));
        bg.addState(new int[] {}, Skin.rounded(Skin.CARD, loading ? Skin.SIGNAL : loaded ? Skin.INK : Skin.RULE,
                loading ? 2.5f : 1.5f, 8));
        r.setBackground(bg);
        r.setClickable(true);
        r.setOnClickListener(v -> loadKit(sfz));
        r.setOnLongClickListener(v -> {
            confirmRemoveKit(sfz);
            return true;
        });
        LinearLayout texts = Skin.column(this, 2);
        String name = KitImporter.displayName(sfz);
        TextView n = Skin.text(this, name, 14, Skin.semi, Skin.INK);
        Skin.ellipsize(n);
        TextView m = Skin.hint(this, relPath);
        Skin.ellipsize(m);
        texts.addView(n);
        String hat = KitInstaller.hatLabelFor(sfz);
        if (!hat.isEmpty()) {
            TextView h = Skin.text(this, hat, 12, Skin.regular, Skin.BODY2);
            Skin.ellipsize(h);
            texts.addView(h);
        }
        texts.addView(m);
        if (loading) {
            Skin.SweepBar bar = new Skin.SweepBar(this, Skin.TRACK);
            texts.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Skin.dp(4)));
        }
        r.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        r.addView(Skin.text(this, loading ? "Loading…" : loaded ? "Loaded" : "Load", 12, Skin.semi,
                loaded || loading ? Skin.SIGNAL : Skin.MUTED));
        return r;
    }

    // ------------------------------------------------------------------ Setup tab

    private static final int SETUP_MAIN = 0, SETUP_MAPPING = 1, SETUP_LEARN = 2, SETUP_ADVANCED = 3, SETUP_VELOCITY = 4,
            SETUP_HIHAT = 5;
    private static final String[] SETUP_TITLES = { "Setup", "Pad mapping", "Learn my module", "Advanced", "Velocity",
            "Hi-hat pedal" };
    private final View[] setupPages = new View[6];
    private int setupPage = SETUP_MAIN;
    private TextView presetNavSub;
    private VelocitySettings velocitySettings;
    private VelocityPanel velocityPanel;
    private HiHatSettings hiHatSettings;
    private HiHatPanel hiHatPanel;

    private HiHatSettings hiHat() {
        if (hiHatSettings == null) hiHatSettings = new HiHatSettings(getSharedPreferences(PREFS, MODE_PRIVATE));
        return hiHatSettings;
    }

    private void showSetupPage(int p) {
        setupPage = p;
        for (int i = 0; i < setupPages.length; i++) setupPages[i].setVisibility(i == p ? View.VISIBLE : View.GONE);
        if (tabPages[TAB_SETUP] != null) tabPages[TAB_SETUP].scrollTo(0, 0);
        if (p == SETUP_VELOCITY) velocityPanel.onShown();
        if (p == SETUP_HIHAT) hiHatPanel.onShown();
        updateTopBar();
    }

    private View buildSetupTab() {
        FrameLayout frame = new FrameLayout(this);
        setupPages[SETUP_MAIN] = buildSetupMain();
        setupPages[SETUP_MAPPING] = buildSetupMapping();
        setupPages[SETUP_LEARN] = buildSetupLearn();
        setupPages[SETUP_ADVANCED] = buildSetupAdvanced();
        setupPages[SETUP_VELOCITY] = buildSetupVelocity();
        setupPages[SETUP_HIHAT] = buildSetupHiHat();
        for (View v : setupPages) frame.addView(v);
        for (int i = 0; i < setupPages.length; i++) setupPages[i].setVisibility(i == SETUP_MAIN ? View.VISIBLE : View.GONE);
        return frame;
    }

    private View buildSetupMain() {
        LinearLayout col = pageColumn();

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
            public void resumeSystemAudioIfStopped() {
                if (!usbPanel.isActive() && NativeEngine.currentDeviceId() < 0) resumeSystemAudio();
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
        }, getSharedPreferences(PREFS, MODE_PRIVATE));
        LinearLayout audio = Skin.card(this);
        View usbSummary = usbPanel.summaryView();
        Skin.styleTree(usbSummary);
        audio.addView(usbSummary);
        col.addView(section("Audio output", audio));

        LinearLayout midi = Skin.card(this);
        midiSpinner = new Spinner(this);
        midi.addView(midiSpinner);
        LinearLayout midiRow = Skin.row(this, 8);
        midiRow.addView(button("Connect", v -> connectMidi()));
        midi.addView(midiRow);
        midi.addView(Skin.hint(this, "Only needed if pads don't come in through the USB interface's MIDI."));
        col.addView(section("MIDI input", midi));

        LinearLayout mapNav = Skin.navRow(this, "Pad mapping", "Preset: none", false, v -> showSetupPage(SETUP_MAPPING));
        presetNavSub = mapNav.findViewWithTag("sub");
        col.addView(section("Pads", mapNav,
                Skin.navRow(this, "Learn my module", "Hit each pad when asked to record its notes", false,
                        v -> showSetupPage(SETUP_LEARN)),
                Skin.navRow(this, "Velocity check", "Check your soft-to-hard range against the kit",
                        false, v -> showSetupPage(SETUP_VELOCITY)),
                Skin.navRow(this, "Hi-hat pedal", "Calibrate open and closed",
                        false, v -> showSetupPage(SETUP_HIHAT))));
        col.addView(Skin.navRow(this, "Advanced: latency, phone audio, debug", null, true,
                v -> showSetupPage(SETUP_ADVANCED)));
        return col;
    }

    private View buildSetupMapping() {
        LinearLayout col = pageColumn();
        col.addView(Skin.backLink(this, "Setup", v -> showSetupPage(SETUP_MAIN)));

        LinearLayout preset = Skin.card(this);
        preset.addView(Skin.hint(this, "Maps your module's notes to the General MIDI notes most kits use. "
                + "Replaces the mapping below."));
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
        preset.addView(presetSpinner);
        preset.addView(Skin.primary(button("Apply preset", v -> applyPreset(MidiPresets.ALL.get(presetSpinner.getSelectedItemPosition())))));
        presetInfoView = Skin.readout(this);
        preset.addView(presetInfoView);
        col.addView(section("Module preset", preset));

        LinearLayout map = Skin.card(this);
        map.addView(Skin.hint(this, "Fine-tune: hit a pad, pick the kit sound it should play, then tap Map."));
        lastHitView = Skin.text(this, "Last pad hit: none yet", 14, Skin.semi, Skin.INK);
        map.addView(lastHitView);
        kitNoteSpinner = new Spinner(this);
        List<String> noteLabels = new ArrayList<>();
        for (int n = 0; n < 128; n++) noteLabels.add(GmDrums.label(n));
        kitNoteSpinner.setAdapter(adapter(noteLabels));
        map.addView(kitNoteSpinner);
        LinearLayout mapRow = Skin.row(this, 8);
        mapRow.addView(Skin.primary(button("Map", v -> mapLastHit())));
        mapRow.addView(button("Preview", v -> NativeEngine.testHit(kitNote(kitNoteSpinner.getSelectedItemPosition()), 100)));
        mapRow.addView(Skin.outline(button("Clear all", v -> clearMappings())));
        map.addView(mapRow);
        mappingsView = Skin.readout(this);
        map.addView(mappingsView);
        col.addView(section("Pad mapping", map));
        return col;
    }

    private View buildSetupLearn() {
        LinearLayout col = pageColumn();
        col.addView(Skin.backLink(this, "Setup", v -> showSetupPage(SETUP_MAIN)));
        col.addView(Skin.hint(this, "Hit each zone when asked and the app maps what your module sends. "
                + "Skip any zone you don't have."));
        learnPromptView = Skin.heading(this, "", 24);
        learnPromptView.setGravity(Gravity.CENTER_HORIZONTAL);
        learnPromptView.setPadding(0, Skin.dp(12), 0, Skin.dp(12));
        col.addView(learnPromptView);
        learnStartButton = Skin.primary(button("Start", v -> startLearn()));
        col.addView(learnStartButton);
        LinearLayout learnRow = Skin.row(this, 8);
        learnNextButton = button("Next", v -> learnNext());
        learnSkipButton = button("Skip", v -> learnSkip());
        Button cancel = Skin.outline(button("Cancel", v -> cancelLearn()));
        for (Button b : new Button[] { learnNextButton, learnSkipButton, cancel })
            learnRow.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        col.addView(learnRow);
        learnSummaryView = Skin.readout(this);
        col.addView(learnSummaryView);
        col.addView(button("Copy learned map", v -> copyLearnSummary()));
        showLearnState();
        return col;
    }

    private View buildSetupVelocity() {
        LinearLayout col = pageColumn();
        col.addView(Skin.backLink(this, "Setup", v -> showSetupPage(SETUP_MAIN)));
        velocityPanel = new VelocityPanel(this, new VelocityPanel.Host() {
            @Override
            public int kitNoteFor(int padNote) {
                int[] split = hhSplits.get(padNote);
                return split != null ? split[0] : noteMap[padNote & 0x7F];
            }

            @Override
            public int sfzKeyFor(int padNote) {
                return kitNote(kitNoteFor(padNote));
            }

            @Override
            public void status(String message) {
                MainActivity.this.status(message);
            }
        }, velocitySettings);
        velocityPanel.buildPage(col);
        return col;
    }

    private View buildSetupHiHat() {
        LinearLayout col = pageColumn();
        col.addView(Skin.backLink(this, "Setup", v -> showSetupPage(SETUP_MAIN)));
        hiHatPanel = new HiHatPanel(this, new HiHatPanel.Host() {
            @Override
            public int mappedPedalCc() {
                for (java.util.Map.Entry<Integer, int[]> e : ccMaps.entrySet())
                    if (e.getValue()[0] == 4) return e.getKey();
                return 4;
            }

            @Override
            public boolean mappedPedalInverted() {
                for (java.util.Map.Entry<Integer, int[]> e : ccMaps.entrySet())
                    if (e.getValue()[0] == 4) return e.getValue()[1] != 0;
                return false;
            }

            @Override
            public java.util.Map<Integer, int[]> hiHatSplits() {
                return hhSplits;
            }

            @Override
            public int appNoteFor(int padNote) {
                return noteMap[padNote & 0x7F];
            }

            @Override
            public int kitNote(int appNote) {
                return MainActivity.this.kitNote(appNote);
            }

            @Override
            public int halfOpenKitNote() {
                return hiHatHalfNote();
            }

            @Override
            public void apply() {
                hiHat().apply(MainActivity.this.kitNote(HiHatSettings.SPLASH_APP_NOTE));
            }

            @Override
            public void status(String message) {
                MainActivity.this.status(message);
            }
        }, hiHat());
        hiHatPanel.buildPage(col);
        return col;
    }

    private View buildSetupAdvanced() {
        LinearLayout col = pageColumn();
        col.addView(Skin.backLink(this, "Setup", v -> showSetupPage(SETUP_MAIN)));

        LinearLayout usb = Skin.card(this);
        View usbView = usbPanel.view();
        Skin.styleTree(usbView);
        usb.addView(usbView);
        col.addView(section("USB audio interface", usb));

        LinearLayout audio = Skin.card(this);
        audio.addView(Skin.hint(this, "Used when no USB audio interface is plugged in."));
        audioSpinner = new Spinner(this);
        audio.addView(audioSpinner);
        LinearLayout audioRow = Skin.row(this, 8);
        audioRow.addView(Skin.text(this, "Buffer (bursts)", 13, Skin.regular, Skin.BODY2));
        burstSpinner = new Spinner(this);
        List<String> bursts = new ArrayList<>();
        for (int i = 1; i <= 8; i++) bursts.add(String.valueOf(i));
        burstSpinner.setAdapter(adapter(bursts));
        burstSpinner.setSelection(1); // 2 bursts: Google's recommended starting point
        audioRow.addView(burstSpinner);
        audioRow.addView(button("Apply", v -> NativeEngine.setBufferBursts(burstSpinner.getSelectedItemPosition() + 1)));
        audio.addView(audioRow);
        audio.addView(button("Restart on selected output", v -> startAudio()));
        col.addView(section("Phone audio (Android)", audio));

        LinearLayout test = Skin.card(this);
        LinearLayout testRow = Skin.row(this, 8);
        testRow.addView(Skin.text(this, "Note", 13, Skin.regular, Skin.BODY2));
        noteField = new EditText(this);
        noteField.setInputType(InputType.TYPE_CLASS_NUMBER);
        noteField.setText("38");
        noteField.setEms(3);
        noteField.setTypeface(Skin.mono);
        testRow.addView(noteField);
        testRow.addView(button("Test hit", v -> NativeEngine.testHit(parseNote(), 100)));
        testRow.addView(button("Reset stats", v -> NativeEngine.resetStats()));
        test.addView(testRow);
        android.widget.CheckBox click = new android.widget.CheckBox(this);
        click.setText("Latency click: pads play a click instead of the kit");
        click.setOnCheckedChangeListener((b, on) -> NativeEngine.setClickMode(on));
        Skin.styleTree(click);
        test.addView(click);
        col.addView(section("Test", test));

        statsView = Skin.readout(this);
        col.addView(section("Debug", statsView));

        diagView = Skin.readout(this);
        col.addView(section("USB diagnostics",
                Skin.outline(button("Show what Android sees on USB", v -> showUsbDiagnostics())), diagView));
        return col;
    }

    // ------------------------------------------------------------------ pad mapping

    /** Pads flash for drum-loop notes too, so you can see the kit playing. */
    private void updateLoopFlashes() {
        if (currentTab != TAB_PLAY) {
            loopHitCount = -1;
            return;
        }
        long[] h = NativeEngine.loopHitsSince(loopHitCount < 0 ? Long.MAX_VALUE : loopHitCount);
        if (loopHitCount >= 0) for (int i = 1; i < h.length; i++) stage.flashKitNote((int) h[i]);
        loopHitCount = h[0];
    }

    private void updateLastHit() {
        long[] hit = NativeEngine.lastHit();
        if (learn != null) learn.tick(hit, NativeEngine.lastCc());
        if (hit[0] == lastHitCount || hit[1] < 0) return;
        lastHitCount = hit[0];
        lastPadNote = (int) hit[1];
        int[] split = hhSplits.get(lastPadNote);
        int kitNote = split != null ? split[1] : noteMap[lastPadNote];
        stage.flashKitNote(kitNote);
        midiDotUntil = android.os.SystemClock.uptimeMillis() + 120;
        PadStageView.Pad pad = PadStageView.padForKitNote(kitNote);
        showLastHit((pad != null ? pad.name : GmDrums.label(kitNote)) + " \u00B7 note " + lastPadNote
                + " \u00B7 vel " + hit[2], hit[2]);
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
        if (hhSplits.remove(lastPadNote) != null) NativeEngine.setHiHatSplit(lastPadNote, -1, -1);
        NativeEngine.setNoteMap(lastPadNote, kitNoteMap[kitNote]);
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

    // ------------------------------------------------------------------ pad sound swaps

    /** Long-press on a Play pad: pick which of the loaded kit's sounds it plays. */
    private void showSwapSheet(PadStageView.Pad pad) {
        if (loadedKitPath == null || loadingKitPath != null) {
            android.widget.Toast.makeText(this, loadingKitPath != null ? "Wait for the kit to load"
                    : "Load a kit first", android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        android.app.Dialog d = SwapSheet.show(this, new SwapSheet.Host() {
            @Override
            public int[] kitDefaults() {
                return kitDefaultNoteMap;
            }

            @Override
            public java.util.TreeMap<Integer, Integer> kitSwaps() {
                return kitSwaps;
            }

            @Override
            public void swapsChanged() {
                applyKitSwaps();
            }

            @Override
            public String kitName() {
                return KitImporter.displayName(new File(loadedKitPath));
            }

            @Override
            public String[][] synthHats() {
                java.util.List<String[]> out = new java.util.ArrayList<>();
                if (kitHybridHat != null)
                    out.add(new String[] { HYBRID + kitHybridHat, "Hybrid: this kit's recordings, reshaped" });
                for (String[] m : KitCatalog.HAT_MODELS)
                    if (m[0].equals(kitSynthHat)) out.add(new String[] { m[0], "Synthesised: " + m[1] + " (this kit)" });
                for (String[] m : KitCatalog.HAT_MODELS)
                    if (!m[0].equals(kitSynthHat)) out.add(new String[] { m[0], "Synthesised: " + m[1] });
                return out.toArray(new String[0][]);
            }

            @Override
            public String synthHat() {
                return synthHatChoice();
            }

            @Override
            public void setSynthHat(String assetName) {
                if (loadedKitPath == null) return;
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                        .putString(PREF_SYNTH_HAT_ID + loadedKitPath, assetName == null ? "" : assetName).apply();
                applySynthHat();
            }
        }, pad);
        if (d == null) android.widget.Toast.makeText(this, "This kit has no separate sounds to swap",
                android.widget.Toast.LENGTH_SHORT).show();
    }

    /** Saves the swaps and re-applies the kit's note map everywhere it is used. */
    private void applyKitSwaps() {
        KitSwaps.save(getSharedPreferences(PREFS, MODE_PRIVATE), loadedKitPath, kitSwaps);
        kitNoteMap = KitSwaps.apply(kitDefaultNoteMap, kitSwaps);
        pushMappingsToEngine();
        NativeEngine.setKitNoteChannels(MixerSettings.noteChannels(kitNoteMap));
        refreshPadAvailability();
    }

    /**
     * Kit note for the half-open band between open and closed, or -1. Only for
     * kits that name one (SM Drums' loose hat), and not once the player has
     * swapped the hi-hat's open or closed sound for something else.
     */
    private int hiHatHalfNote() {
        if (hiHatSwapped()) return -1;
        return kitHalfOpenHat;
    }

    /** The hi-hat's open or closed sound differs from the kit's own (a swap that isn't a no-op). */
    private boolean hiHatSwapped() {
        return kitNote(42) != kitDefaultNoteMap[42] || kitNote(46) != kitDefaultNoteMap[46];
    }

    /** The loaded kit's note for one of the app's pad notes. */
    private int kitNote(int appNote) {
        return appNote >= 0 && appNote < 128 ? kitNoteMap[appNote] : appNote;
    }

    /**
     * Cymbal choke group of one of the app's pad notes (0 = the pad chokes only
     * its own kit note). Every module preset maps into one layout where a
     * cymbal's bow and edge share a note (crash 49, crash 2 57, ride 51), so
     * only the ride needs a group: grabbing it also stops a ringing bell (53).
     */
    static int chokeGroup(int appNote) {
        return appNote == 51 || appNote == 53 ? 1 : 0;
    }

    private void pushMappingsToEngine() {
        NativeEngine.resetNoteMap();
        NativeEngine.resetCcMap();
        for (int i = 0; i < 128; i++) {
            int kit = kitNote(noteMap[i]);
            if (kit != i) NativeEngine.setNoteMap(i, kit);
            if (!hhSplits.containsKey(i)) {
                int group = chokeGroup(noteMap[i]);
                if (group != 0) NativeEngine.setChokeGroup(i, group);
            }
        }
        for (java.util.Map.Entry<Integer, int[]> e : hhSplits.entrySet())
            NativeEngine.setHiHatSplit(e.getKey(), kitNote(e.getValue()[0]), kitNote(e.getValue()[1]));
        NativeEngine.setHiHatHalfNote(hiHatHalfNote());
        // Salamander's semi-open hats sit on its closed key; a swapped hi-hat
        // sound may not be that key any more.
        boolean hatSwapped = hiHatSwapped();
        NativeEngine.setHiHatAltCc(hatSwapped ? -1 : kitHatAltCc[0], kitHatAltCc[1] != 0);
        for (java.util.Map.Entry<Integer, int[]> e : ccMaps.entrySet())
            NativeEngine.setCcMap(e.getKey(), e.getValue()[0], e.getValue()[1] != 0);
        // Hi-hat pedal calibration and splash (Setup > Hi-hat pedal); the splash note follows the kit.
        hiHat().apply(kitNote(HiHatSettings.SPLASH_APP_NOTE));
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
        if (presetNavSub != null) presetNavSub.setText("Preset: " + (preset == null ? "none" : preset));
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
        b.setOnClickListener(l);
        return Skin.secondary(b);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
