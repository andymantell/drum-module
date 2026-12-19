package dev.drummodule.proto;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class PlayAlongLevelTest {
    @Test
    public void zeroOnTheFaderSitsTheTrackDownByTheReference() {
        assertEquals(0.1f, PlayAlongLevel.gain(0f), 1e-4f); // -20 dB
        assertEquals(1f, PlayAlongLevel.gain(PlayAlongLevel.MAX_DB), 1e-4f); // track's own level
        assertEquals(0f, PlayAlongLevel.gain(PlayAlongLevel.MIN_DB), 0f); // off
    }

    @Test
    public void oldPercentagesKeepTheirBalance() {
        assertEquals(20f, PlayAlongLevel.fromLegacyPercent(100), 0f); // unity
        assertEquals(-2f, PlayAlongLevel.fromLegacyPercent(8), 0f); // the balance found on hardware
        assertEquals(PlayAlongLevel.MAX_DB, PlayAlongLevel.fromLegacyPercent(150), 0f); // clamped
        assertEquals(PlayAlongLevel.MIN_DB, PlayAlongLevel.fromLegacyPercent(0), 0f);
        float g = PlayAlongLevel.gain(PlayAlongLevel.fromLegacyPercent(8));
        assertEquals(0.08f, g, 0.08f * 0.06f); // within the 0.5 dB step
    }

    @Test
    public void labels() {
        assertEquals("0 dB", PlayAlongLevel.text(0f));
        assertEquals("+6 dB", PlayAlongLevel.text(6f));
        assertEquals("-2.5 dB", PlayAlongLevel.text(-2.5f));
        assertEquals("Off", PlayAlongLevel.text(PlayAlongLevel.MIN_DB));
    }
}
