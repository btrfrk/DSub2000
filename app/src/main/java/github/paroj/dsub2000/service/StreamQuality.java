package github.paroj.dsub2000.service;

import android.content.Context;

import androidx.annotation.OptIn;
import androidx.media3.common.util.UnstableApi;

import github.paroj.dsub2000.domain.MusicDirectory;
import github.paroj.dsub2000.service.stream.StreamCache;
import github.paroj.dsub2000.util.Util;

/**
 * Picks the bit rate cap for the next track: the user's limit for the current network type,
 * lowered to what the network has recently sustained.
 */
@OptIn(markerClass = UnstableApi.class)
final class StreamQuality {
    /** Share of the measured throughput a stream may use; the rest absorbs fluctuation. */
    private static final double HEADROOM = 0.6;
    /** Above this the network is not the limit. */
    private static final int UNLIMITED_KBPS = 4000;
    /** Transcode rates, so cache keys repeat across tracks and sessions. */
    private static final int[] LADDER_KBPS = {320, 256, 192, 160, 128, 96, 64, 48, 32};

    private StreamQuality() {
    }

    /** Cap in kbps for {@code song}, 0 for none. */
    static int maxBitrate(Context context, MusicDirectory.Entry song) {
        int setting = Util.getMaxBitrate(context);
        long estimate = StreamCache.get(context).bandwidthMeter.getBitrateEstimate();
        return cap(setting, estimate);
    }

    /**
     * @param settingKbps the user's limit, 0 for none
     * @param estimateBps measured throughput, 0 or less if unknown
     */
    static int cap(int settingKbps, long estimateBps) {
        if (estimateBps <= 0) return settingKbps;
        int sustainable = (int) Math.min(Integer.MAX_VALUE, (long) (estimateBps * HEADROOM / 1000));
        if (sustainable >= UNLIMITED_KBPS) return settingKbps;
        int cap = settingKbps == 0 ? sustainable : Math.min(settingKbps, sustainable);
        if (cap >= LADDER_KBPS[0]) return cap;
        for (int rate : LADDER_KBPS) {
            if (rate <= cap) return rate;
        }
        return LADDER_KBPS[LADDER_KBPS.length - 1];
    }
}
