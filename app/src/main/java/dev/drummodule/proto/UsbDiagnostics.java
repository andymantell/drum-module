package dev.drummodule.proto;

import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;

import java.util.Arrays;

/**
 * Plain-text report of what Android sees on USB, to work out why an interface's
 * audio or MIDI isn't showing up. Listing USB devices needs no permission.
 */
final class UsbDiagnostics {
    private UsbDiagnostics() {}

    static String report(UsbManager usb, AudioManager audio) {
        StringBuilder sb = new StringBuilder();
        sb.append("== USB devices (UsbManager) ==\n");
        if (usb == null || usb.getDeviceList().isEmpty()) {
            sb.append("(none: phone isn't acting as USB host, or nothing attached)\n");
        } else {
            for (UsbDevice d : usb.getDeviceList().values()) {
                sb.append(String.format("%s  VID:PID %04x:%04x  class %d\n",
                        safeName(d), d.getVendorId(), d.getProductId(), d.getDeviceClass()));
                for (int i = 0; i < d.getInterfaceCount(); i++) {
                    UsbInterface itf = d.getInterface(i);
                    sb.append(String.format("  if %d alt %d: %s, %d endpoints\n",
                            itf.getId(), itf.getAlternateSetting(),
                            describe(itf.getInterfaceClass(), itf.getInterfaceSubclass(),
                                    itf.getInterfaceProtocol()),
                            itf.getEndpointCount()));
                }
            }
        }
        sb.append("\n== Audio outputs (AudioManager) ==\n");
        appendAudio(sb, audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS));
        sb.append("\n== Audio inputs (AudioManager) ==\n");
        appendAudio(sb, audio.getDevices(AudioManager.GET_DEVICES_INPUTS));
        return sb.toString();
    }

    private static void appendAudio(StringBuilder sb, AudioDeviceInfo[] devices) {
        for (AudioDeviceInfo d : devices) {
            sb.append(String.format("id %d  %s  type %d  ch %s  rates %s\n",
                    d.getId(), d.getProductName(), d.getType(),
                    Arrays.toString(d.getChannelCounts()), Arrays.toString(d.getSampleRates())));
        }
    }

    private static String safeName(UsbDevice d) {
        try {
            String m = d.getManufacturerName();
            String p = d.getProductName();
            return (m == null ? "" : m + " ") + (p == null ? d.getDeviceName() : p);
        } catch (SecurityException e) {
            return d.getDeviceName();
        }
    }

    private static String describe(int cls, int sub, int proto) {
        if (cls == 1) { // USB audio class
            String version = proto == 0x20 ? "UAC2" : proto == 0x30 ? "UAC3" : "UAC1";
            switch (sub) {
                case 1: return "Audio control (" + version + ")";
                case 2: return "Audio streaming (" + version + ")";
                case 3: return "MIDI streaming";
                default: return "Audio subclass " + sub;
            }
        }
        if (cls == 0xFF) return "Vendor-specific (no class driver)";
        return String.format("class %d sub %d proto %d", cls, sub, proto);
    }
}
