package github.paroj.dsub2000.service.stream;

import static androidx.media3.test.utils.robolectric.TestPlayerRunHelper.advance;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.net.Uri;

import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.database.StandaloneDatabaseProvider;
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor;
import androidx.media3.datasource.cache.SimpleCache;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter;
import androidx.media3.test.utils.FakeClock;
import androidx.media3.test.utils.robolectric.CapturingRenderersFactory;
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig;
import androidx.test.core.app.ApplicationProvider;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

@UnstableApi
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class StreamPlaybackTest {
    @Rule public final TemporaryFolder folder = new TemporaryFolder();
    @Rule public final ShadowMediaCodecConfig codecs = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs();

    private Context context;
    private StreamCache streamCache;
    private SimpleCache cache;
    private FixtureServer server;
    private final ExecutorService writerThread = Executors.newSingleThreadExecutor();
    private final AtomicReference<TrackWriter> writer = new AtomicReference<>();
    private final List<String> writerStarts = new ArrayList<>();

    @Before
    public void setUp() throws Exception {
        context = ApplicationProvider.getApplicationContext();
        StreamCache.NotifyingEvictor evictor =
                new StreamCache.NotifyingEvictor(new LeastRecentlyUsedCacheEvictor(Long.MAX_VALUE));
        cache = new SimpleCache(folder.newFolder("cache"), evictor, new StandaloneDatabaseProvider(context));
        streamCache = StreamCache.forTest(cache, evictor, new DefaultBandwidthMeter.Builder(context).build());
        server = new FixtureServer(FixtureServer.resource("sine20s.wav"), FixtureServer.resource("bear.opus"));
    }

    @After
    public void tearDown() throws Exception {
        TrackWriter current = writer.get();
        if (current != null) current.cancel();
        writerThread.shutdownNow();
        server.close();
        // Empty segments are remembered process-wide.
        new TrackStore(cache, time()).removeAll();
        cache.release();
    }

    private static Rendition bytes() {
        return new Rendition(Rendition.Kind.BYTES, "song/orig", "stream", new ArrayList<>(), new ArrayList<>(),
                null, null, 128);
    }

    private static Rendition time() {
        // A low bit rate keeps cache spans small relative to the one-second test clip.
        return new Rendition(Rendition.Kind.TIME, "song/opus96", "getTranscodeStream", new ArrayList<>(),
                new ArrayList<>(), "offset", "ogg", 16);
    }

    /** Mirrors the service: one writer, restarted wherever the player misses data. */
    private int kick(Rendition rendition, String key, long position) {
        if (Boolean.getBoolean("stream.debug")) System.out.println(System.currentTimeMillis() % 100000 + " kick " + key + " " + position);
        synchronized (writerStarts) {
            TrackWriter current = writer.get();
            if (current != null && current.covers(key, position)) return StreamPlayback.Kicker.WAIT;
            if (rendition.isTimeAddressable() && position > 0) return StreamPlayback.Kicker.SEGMENT_LOST;
            if (current != null) current.cancel();
            long start = TrackWriter.startFor(rendition, key, position);
            TrackWriter next = new TrackWriter(streamCache, rendition, server, null, 128, start);
            writer.set(next);
            writerStarts.add(key + ":" + start + " (miss at " + position + ")");
            writerThread.execute(() -> {
                try {
                    if (current != null) current.awaitFinished(10_000);
                    next.run();
                } catch (Exception e) {
                    // Canceled or failed; the player kicks again if it still needs data.
                    if (Boolean.getBoolean("stream.debug")) e.printStackTrace(System.out);
                }
            });
            return StreamPlayback.Kicker.WAIT;
        }
    }

    private ExoPlayer player(Rendition rendition, long durationUs) {
        FakeClock clock = new FakeClock(/* isAutoAdvancing= */ true);
        ExoPlayer player = new ExoPlayer.Builder(context, new CapturingRenderersFactory(context, clock))
                .setClock(clock)
                // Robolectric time runs ahead of the real network; don't call that stuck.
                .setStuckBufferingDetectionTimeoutMs(Integer.MAX_VALUE)
                .build();
        MediaItem item = new MediaItem.Builder().setUri(Uri.parse("subsonic-stream://test")).build();
        player.setMediaSource(StreamPlayback.createMediaSource(streamCache, rendition, item, durationUs,
                (key, position) -> kick(rendition, key, position)));
        if (Boolean.getBoolean("stream.debug")) {
            org.robolectric.shadows.ShadowLog.stream = System.out;
            player.addAnalyticsListener(new androidx.media3.exoplayer.util.EventLogger());
        }
        player.prepare();
        return player;
    }

    @Test
    public void byteStreamPlaysSeeksAndCompletes() throws Exception {
        server.throttleBytesPerSecond = 30_000;
        Rendition rendition = bytes();
        ExoPlayer player = player(rendition, C.TIME_UNSET);
        advance(player).ignoringNonFatalErrors().untilState(Player.STATE_READY);
        assertEquals(20_000, player.getDuration(), 50);

        player.seekTo(15_000);
        player.play();
        advance(player).ignoringNonFatalErrors().untilPositionAtLeast(16_000);
        assertTrue(player.isCurrentMediaItemSeekable());
        // The download moved to the seek target instead of continuing from the start.
        boolean restartedAtSeek = false;
        for (String request : server.requests) {
            if (request.startsWith("bytes ") && Long.parseLong(request.substring(6)) > 200_000) restartedAtSeek = true;
        }
        assertTrue("requests: " + server.requests + " writers: " + writerStarts, restartedAtSeek);

        advance(player).ignoringNonFatalErrors().untilState(Player.STATE_ENDED);
        player.release();
        waitForWriter();
        TrackStore store = new TrackStore(cache, rendition);
        assertTrue(store.isComplete());
        File exported = folder.newFile("export.wav");
        store.exportTo(exported);
        assertArrayEquals(server.file, Files.readAllBytes(exported.toPath()));
        List<long[]> ranges = store.availableRanges(20_000);
        assertEquals(1, ranges.size());
        assertEquals(0, ranges.get(0)[0]);
        assertEquals(20_000, ranges.get(0)[1]);
    }

    @Test
    public void transcodeSeeksToNewSegmentWithRealPositions() throws Exception {
        // Slow enough that segment 0 is still incomplete when the seek comes.
        server.throttleBytesPerSecond = 8_000;
        Rendition rendition = time();
        ExoPlayer player = player(rendition, 60 * C.MICROS_PER_SECOND);
        // Seek while still buffering: the test clip is shorter than the player's start buffer.
        awaitSeekable(player);
        assertEquals(60_000, player.getDuration());
        assertTrue(player.isCurrentMediaItemSeekable());
        player.seekTo(30_400);
        player.play();
        advance(player).ignoringNonFatalErrors().untilPositionAtLeast(30_600);
        assertTrue("writers: " + writerStarts, writerStarts.stream().anyMatch(w -> w.startsWith("song/opus96@30:30 ")));
        assertTrue("requests: " + server.requests, server.requests.contains("time offset=30"));
        // The clip ends a second into the segment; the "track" ends there.
        advance(player).ignoringNonFatalErrors().untilState(Player.STATE_ENDED);
        assertTrue(player.getCurrentPosition() >= 31_000);
        player.release();

        waitForWriter();
        TrackStore store = new TrackStore(cache, rendition);
        assertTrue(store.segments().get(30));
        // The abandoned segment 0 was removed: it can never be continued.
        assertFalse(store.segments().containsKey(0));
        assertFalse(store.isComplete());
        assertEquals(30, store.segmentStartFor(45 * C.MICROS_PER_SECOND));
        assertEquals(12, store.segmentStartFor(12_500_000));
        List<long[]> ranges = store.availableRanges(60_000);
        assertEquals(1, ranges.size());
        assertEquals(30_000, ranges.get(0)[0]);
        assertEquals(60_000, ranges.get(0)[1]);
    }

    @Test
    public void repeatedSeeksEndUpAtTheLastTarget() throws Exception {
        server.throttleBytesPerSecond = 8_000;
        Rendition rendition = time();
        ExoPlayer player = player(rendition, 60 * C.MICROS_PER_SECOND);
        awaitSeekable(player);
        player.seekTo(10_000);
        player.seekTo(20_000);
        player.seekTo(40_000);
        player.play();
        advance(player).ignoringNonFatalErrors().untilPositionAtLeast(40_500);
        player.release();
        assertTrue("writers: " + writerStarts, writerStarts.stream().anyMatch(w -> w.startsWith("song/opus96@40:40 ")));
    }

    @Test
    public void seekBackIntoCompleteSegmentReadsTheCache() throws Exception {
        Rendition rendition = time();
        new TrackWriter(streamCache, rendition, server, null, 16, 20).run();
        ExoPlayer player = player(rendition, 60 * C.MICROS_PER_SECOND);
        awaitSeekable(player);
        player.seekTo(20_500);
        player.play();
        advance(player).ignoringNonFatalErrors().untilState(Player.STATE_ENDED);
        player.release();
        // Segment 20 came from the cache; only segment 0 (start of playback) was requested.
        assertEquals("requests: " + server.requests, 1, server.requests.stream().filter(r -> r.contains("offset=20")).count());
    }

    @Test
    public void transcodeWithoutDurationPlaysThroughWithoutRestarting() throws Exception {
        server.throttleBytesPerSecond = 8_000;
        Rendition rendition = time();
        ExoPlayer player = player(rendition, C.TIME_UNSET);
        player.play();
        advance(player).ignoringNonFatalErrors().untilState(Player.STATE_ENDED);
        player.release();
        // Catching up with the writer never made the player start over.
        assertEquals("requests: " + server.requests, 1, server.requests.size());
    }

    @Test
    public void seekPastTheRealEndEndsTheTrack() throws Exception {
        server.endSeconds = 50;
        server.throttleBytesPerSecond = 8_000;
        Rendition rendition = time();
        ExoPlayer player = player(rendition, 60 * C.MICROS_PER_SECOND);
        awaitSeekable(player);
        player.seekTo(55_000);
        player.play();
        advance(player).ignoringNonFatalErrors().untilState(Player.STATE_ENDED);
        player.release();
        waitForWriter();
        assertTrue(new TrackStore(cache, rendition).segments().get(55));
        assertEquals("requests: " + server.requests, 1,
                server.requests.stream().filter(r -> r.contains("offset=55")).count());
    }

    @Test
    public void segmentFromZeroCompletesTheTrack() throws Exception {
        Rendition rendition = time();
        TrackWriter writer = new TrackWriter(streamCache, rendition, server, null, 96, 0);
        writer.run();
        TrackStore store = new TrackStore(cache, rendition);
        assertTrue(store.isComplete());
        File exported = folder.newFile("export.opus");
        store.exportTo(exported);
        assertArrayEquals(server.segment, Files.readAllBytes(exported.toPath()));
    }

    @Test
    public void canceledSegmentIsRemoved() throws Exception {
        server.throttleBytesPerSecond = 5_000;
        Rendition rendition = time();
        TrackWriter writer = new TrackWriter(streamCache, rendition, server, null, 96, 7);
        Thread thread = new Thread(() -> {
            try {
                writer.run();
            } catch (Exception ignored) {
                // Expected: canceled.
            }
        });
        thread.start();
        Thread.sleep(1500);
        writer.cancel();
        thread.join(5000);
        assertFalse(thread.isAlive());
        assertTrue(new TrackStore(cache, rendition).segments().isEmpty());
    }

    @Test
    public void clearDropsCachedDataAndEmptySegments() throws Exception {
        Rendition byteRendition = bytes();
        Rendition timeRendition = time();
        server.endSeconds = 50;
        new TrackWriter(streamCache, byteRendition, server, null, 128, 0).run();
        new TrackWriter(streamCache, timeRendition, server, null, 16, 55).run();
        assertTrue(new TrackStore(cache, byteRendition).isComplete());
        assertTrue(TrackStore.isEmptySegment(timeRendition.segmentKey(55)));

        streamCache.clear();

        assertTrue(cache.getKeys().isEmpty());
        assertFalse(TrackStore.isEmptySegment(timeRendition.segmentKey(55)));
    }

    /** Waits for the real timeline (from the seek map), still before the player is ready. */
    private static void awaitSeekable(ExoPlayer player) throws Exception {
        while (!player.isCurrentMediaItemSeekable()) {
            advance(player).ignoringNonFatalErrors().untilTimelineChanges();
        }
    }

    private void waitForWriter() throws InterruptedException {
        TrackWriter current = writer.get();
        long deadline = System.currentTimeMillis() + 30_000;
        while (current != null && !current.isFinished() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
    }
}
