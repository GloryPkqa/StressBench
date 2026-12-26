package com.pkqa.stressbench;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class WalkingGuideTest {
    @Test void clearRouteKeepsBearingAndLimitsLookahead() {
        var guide = new WalkingGuide(0, 1);
        int[] queries = {0};
        assertTrue(guide.update(0.5, 64, 0.5, (x, y, z) -> { queries[0]++; return y; }));
        assertEquals(0f, guide.heading());
        assertTrue(queries[0] > 0 && queries[0] <= 3);
    }

    @Test void turnBeforeCliffThenHoldDetourInsteadOfSnappingBack() {
        var guide = new WalkingGuide(0, 1);
        assertTrue(guide.update(0.5, 64, 0.5, (x,y,z) -> z >= 2 ? WalkingGuide.BLOCKED : y));
        float detour = guide.heading();
        assertNotEquals(0f, detour);
        assertTrue(guide.update(-0.5, 64, 0.5, (x,y,z) -> y));
        assertEquals(detour, guide.heading());
    }

    @Test void blockedPlayerChangesBearingEvenIfPointProbeLooksClear() {
        var guide = new WalkingGuide(0, 1);
        for (int i=0; i<6; i++) assertTrue(guide.update(0.5, 64, 0.5, (x,y,z) -> y));
        assertNotEquals(0f, guide.heading());
    }

    @Test void trappedProbeIsBoundedAndCanRecover() {
        var guide = new WalkingGuide(-45, 2);
        int[] attempts = {0};
        assertFalse(guide.update(0, 64, 0, (x,y,z) -> { attempts[0]++; return WalkingGuide.BLOCKED; }));
        assertTrue(attempts[0] <= 8);
        assertTrue(guide.update(0, 64, 0, (x,y,z) -> y));
    }
}
