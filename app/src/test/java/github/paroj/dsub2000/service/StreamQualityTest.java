package github.paroj.dsub2000.service;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class StreamQualityTest {
    @Test
    public void fastNetworkKeepsTheUserSetting() {
        assertEquals(0, StreamQuality.cap(0, 50_000_000));
        assertEquals(192, StreamQuality.cap(192, 50_000_000));
    }

    @Test
    public void unknownThroughputKeepsTheUserSetting() {
        assertEquals(0, StreamQuality.cap(0, 0));
        assertEquals(320, StreamQuality.cap(320, -1));
    }

    @Test
    public void moderateNetworkCapsOriginalsButNotBelowTheLadder() {
        // 2 Mbit/s sustains 1.2 Mbit/s: FLAC above that gets transcoded, 1200 stays the cap.
        assertEquals(1200, StreamQuality.cap(0, 2_000_000));
        assertEquals(320, StreamQuality.cap(320, 2_000_000));
    }

    @Test
    public void slowNetworkSnapsToTheLadder() {
        assertEquals(128, StreamQuality.cap(0, 250_000));
        assertEquals(96, StreamQuality.cap(96, 250_000));
        assertEquals(32, StreamQuality.cap(0, 20_000));
    }
}
