package dev.drummodule.proto;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class HiHatSettingsTest {
    @Test
    public void mapsOpenToZeroAndClosedTo127EitherWayRound() {
        assertEquals(0, HiHatSettings.map(10, 10, 110, HiHatSettings.CURVE_LINEAR));
        assertEquals(127, HiHatSettings.map(110, 10, 110, HiHatSettings.CURVE_LINEAR));
        assertEquals(0, HiHatSettings.map(0, 10, 110, HiHatSettings.CURVE_LINEAR)); // past the open stop
        assertEquals(127, HiHatSettings.map(127, 10, 110, HiHatSettings.CURVE_LINEAR)); // past the closed stop
        // A pedal that sends 127 open, 0 closed.
        assertEquals(0, HiHatSettings.map(127, 127, 0, HiHatSettings.CURVE_LINEAR));
        assertEquals(127, HiHatSettings.map(0, 127, 0, HiHatSettings.CURVE_LINEAR));
        assertEquals(64, HiHatSettings.map(63, 127, 0, HiHatSettings.CURVE_LINEAR));
    }

    @Test
    public void curvesBendTheMiddle() {
        int lin = HiHatSettings.map(64, 0, 127, HiHatSettings.CURVE_LINEAR);
        assertTrue(HiHatSettings.map(64, 0, 127, HiHatSettings.CURVE_LATE) < lin);
        assertTrue(HiHatSettings.map(64, 0, 127, HiHatSettings.CURVE_EARLY) > lin);
    }

    @Test
    public void travelForInvertsTheCurve() {
        HiHatSettings s = new HiHatSettings(null);
        for (int curve = 0; curve < 3; curve++) {
            s.curve = curve;
            s.openRaw = 0;
            s.closedRaw = 127;
            for (int cc4 : new int[] { 0, 30, 64, 100, 127 }) {
                int raw = (int) Math.round(s.travelFor(cc4) * 127);
                assertEquals("curve " + curve + " cc4 " + cc4, cc4, s.map(raw), 2);
            }
        }
    }

    @Test
    public void notCalibratedUntilCcAndDistinctStops() {
        HiHatSettings s = new HiHatSettings(null);
        assertFalse(s.calibrated());
        s.cc = 4;
        assertTrue(s.calibrated());
        s.openRaw = s.closedRaw = 50;
        assertFalse(s.calibrated());
    }
}
