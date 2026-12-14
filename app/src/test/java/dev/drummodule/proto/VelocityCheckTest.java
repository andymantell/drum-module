package dev.drummodule.proto;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class VelocityCheckTest {
    private static final VelocityCheck.Ideal MULDJORD = VelocityCheck.idealFor(new int[] { 1, 26, 51, 77, 102 });

    @Test
    public void idealComesFromKitLayers() {
        assertTrue(MULDJORD.fromKit);
        assertEquals(25, MULDJORD.softTop);
        assertEquals(102, MULDJORD.hardFrom);
        VelocityCheck.Ideal none = VelocityCheck.idealFor(new int[] { 1 });
        assertFalse(none.fromKit);
        assertEquals(VelocityCheck.DEFAULT_SOFT_TOP, none.softTop);
        assertEquals(VelocityCheck.DEFAULT_HARD_FROM, none.hardFrom);
    }

    @Test
    public void defaultCurveIsIdentity() {
        VelocityCheck.Curve c = new VelocityCheck.Curve();
        for (int v = 1; v < 128; v++) assertEquals(v, c.map(v));
        assertEquals(0, c.map(0));
    }

    @Test
    public void curveStretchesAndIsMonotonic() {
        VelocityCheck.Curve c = new VelocityCheck.Curve();
        c.inLo = 40;
        c.inHi = 100;
        c.floor = 10;
        c.shape = -60;
        assertEquals(10, c.map(20));
        assertEquals(10, c.map(40));
        assertEquals(127, c.map(100));
        assertEquals(127, c.map(127));
        int prev = 0;
        for (int v = 1; v < 128; v++) {
            int m = c.map(v);
            assertTrue(m >= prev && m >= 1 && m <= 127);
            prev = m;
        }
        VelocityCheck.Curve d = VelocityCheck.Curve.decode(c.encode());
        assertEquals(c.encode(), d.encode());
    }

    @Test
    public void goodRun() {
        int[] run = { 8, 15, 22, 34, 45, 57, 66, 78, 88, 99, 109, 120 };
        VelocityCheck.Result r = VelocityCheck.assess(run, new VelocityCheck.Curve(), MULDJORD);
        assertEquals(VelocityCheck.Verdict.GOOD, r.verdict);
        assertNull(r.suggestion);
    }

    @Test
    public void clippingRunIsFlaggedAndOnlySoftEndSuggested() {
        int[] run = { 44, 52, 58, 63, 71, 77, 86, 92, 104, 118, 127, 127 };
        VelocityCheck.Result r = VelocityCheck.assess(run, new VelocityCheck.Curve(), MULDJORD);
        assertEquals(VelocityCheck.Verdict.CLIPPING, r.verdict);
        assertEquals(2, r.at127);
        assertNotNull(r.suggestion);
        assertEquals(44, r.suggestion.inLo);
        assertEquals(127, r.suggestion.inHi);
        // With the suggestion the softest hit lands in the kit's bottom layer.
        assertTrue(r.suggestion.map(44) <= MULDJORD.softTop);
    }

    @Test
    public void quietRunGetsStretched() {
        int[] run = { 5, 10, 16, 22, 30, 38, 45, 52, 60, 66, 72, 80 };
        VelocityCheck.Result r = VelocityCheck.assess(run, new VelocityCheck.Curve(), MULDJORD);
        assertEquals(VelocityCheck.Verdict.TOO_QUIET, r.verdict);
        assertNotNull(r.suggestion);
        assertEquals(127, r.suggestion.map(80));
        VelocityCheck.Result after = VelocityCheck.assess(run, r.suggestion, MULDJORD);
        assertEquals(VelocityCheck.Verdict.GOOD, after.verdict);
    }

    @Test
    public void unevenRun() {
        int[] run = { 90, 20, 110, 15, 60, 100, 10, 120, 30, 80, 25, 70 };
        VelocityCheck.Result r = VelocityCheck.assess(run, new VelocityCheck.Curve(), MULDJORD);
        assertEquals(VelocityCheck.Verdict.UNEVEN, r.verdict);
    }

    @Test
    public void tooFewHits() {
        VelocityCheck.Result r = VelocityCheck.assess(new int[] { 10, 20 }, new VelocityCheck.Curve(), MULDJORD);
        assertEquals(VelocityCheck.Verdict.NOT_ENOUGH, r.verdict);
    }
}
