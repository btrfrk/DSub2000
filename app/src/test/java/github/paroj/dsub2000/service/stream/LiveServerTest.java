package github.paroj.dsub2000.service.stream;

import static androidx.media3.test.utils.robolectric.TestPlayerRunHelper.advance;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import android.content.Context;
import android.net.Uri;

import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.database.StandaloneDatabaseProvider;
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor;
import androidx.media3.datasource.cache.SimpleCache;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter;
import androidx.media3.test.utils.FakeClock;
import androidx.media3.exoplayer.Renderer;
import androidx.media3.test.utils.FakeAudioRenderer;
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

import java.io.IOException;
import java.math.BigInteger;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Plays real tracks from a Gonic server. Opt-in: pass
 * {@code -Ddsub.liveServer=https://host|user|password|songId|durationSeconds}.
 */
@UnstableApi
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class LiveServerTest {
    @Rule public final TemporaryFolder folder = new TemporaryFolder();
    @Rule public final ShadowMediaCodecConfig codecs = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs();

    private String base;
    private String user;
    private String password;
    private String songId;
    private int durationSeconds;
    private SimpleCache cache;
    private StreamCache streamCache;
    private final ExecutorService writerThread = Executors.newSingleThreadExecutor();
    private final AtomicReference<TrackWriter> writer = new AtomicReference<>();
    private final List<String> requests = new ArrayList<>();

    @Before
    public void setUp() throws Exception {
        String config = System.getProperty("dsub.liveServer", "");
        assumeTrue("live server not configured", !config.isEmpty());
        String[] parts = config.split("\\|");
        base = parts[0];
        user = parts[1];
        password = parts[2];
        songId = parts[3];
        durationSeconds = Integer.parseInt(parts[4]);
        Context context = ApplicationProvider.getApplicationContext();
        StreamCache.NotifyingEvictor evictor =
                new StreamCache.NotifyingEvictor(new LeastRecentlyUsedCacheEvictor(Long.MAX_VALUE));
        cache = new SimpleCache(folder.newFolder("cache"), evictor, new StandaloneDatabaseProvider(context));
        streamCache = StreamCache.forTest(cache, evictor, new DefaultBandwidthMeter.Builder(context).build());
    }

    @After
    public void tearDown() {
        TrackWriter current = writer.get();
        if (current != null) current.cancel();
        writerThread.shutdownNow();
        if (cache != null) cache.release();
    }

    private String url(String method, String query) throws Exception {
        String salt = new BigInteger(64, new java.security.SecureRandom()).toString(16);
        byte[] digest = MessageDigest.getInstance("MD5").digest((password + salt).getBytes(StandardCharsets.UTF_8));
        String token = String.format("%032x", new BigInteger(1, digest));
        return base + "/rest/" + method + "?u=" + URLEncoder.encode(user, "UTF-8") + "&s=" + salt + "&t=" + token
                + "&v=1.16.1&c=dsub-test&f=json" + query;
    }

    private String transcodeParams(int maxBitRate) throws Exception {
        String body = "{\"name\":\"t\",\"platform\":\"Android\",\"maxAudioBitrate\":" + maxBitRate
                + ",\"maxTranscodingAudioBitrate\":" + maxBitRate
                + ",\"directPlayProfiles\":[{\"containers\":[\"flac\",\"mp3\"],\"audioCodecs\":[\"flac\",\"mp3\"],"
                + "\"protocols\":[\"http\"],\"maxAudioChannels\":8}],"
                + "\"transcodingProfiles\":[{\"container\":\"ogg\",\"audioCodec\":\"opus\",\"protocol\":\"http\","
                + "\"maxAudioChannels\":2}],\"codecProfiles\":[]}";
        HttpURLConnection c = (HttpURLConnection) new URL(url("getTranscodeDecision",
                "&mediaId=" + songId + "&mediaType=song")).openConnection();
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json");
        c.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8));
        String json = new String(c.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int i = json.indexOf("\"transcodeParams\":\"") + 19;
        return json.substring(i, json.indexOf('"', i));
    }

    private StreamConnector connector(String params) {
        return (rendition, bytePosition, startSeconds) -> {
            try {
                String query = "&mediaId=" + songId + "&mediaType=song&transcodeParams=" + params
                        + (rendition.isTimeAddressable() ? "&offset=" + startSeconds : "");
                HttpURLConnection c = (HttpURLConnection) new URL(url("getTranscodeStream", query)).openConnection();
                if (!rendition.isTimeAddressable() && bytePosition > 0) {
                    c.setRequestProperty("Range", "bytes=" + bytePosition + "-");
                }
                synchronized (requests) {
                    requests.add(rendition.isTimeAddressable() ? "offset " + startSeconds : "byte " + bytePosition);
                }
                c.getResponseCode();
                return c;
            } catch (IOException e) {
                throw e;
            } catch (Exception e) {
                throw new IOException(e);
            }
        };
    }

    private int kick(Rendition rendition, StreamConnector connector, String key, long position) {
        if (Boolean.getBoolean("stream.debug")) System.out.println(System.currentTimeMillis() % 100000 + " kick " + key + " " + position);
        synchronized (writer) {
            TrackWriter current = writer.get();
            if (current != null && current.covers(key, position)) return StreamPlayback.Kicker.WAIT;
            if (rendition.isTimeAddressable() && position > 0) return StreamPlayback.Kicker.SEGMENT_LOST;
            if (current != null) current.cancel();
            TrackWriter next = new TrackWriter(streamCache, rendition, connector, null, 96,
                    TrackWriter.startFor(rendition, key, position));
            writer.set(next);
            writerThread.execute(() -> {
                try {
                    if (current != null) current.awaitFinished(10_000);
                    next.run();
                } catch (Exception e) {
                    // The player kicks again where it still misses data.
                    if (Boolean.getBoolean("stream.debug")) e.printStackTrace(System.out);
                }
            });
            return StreamPlayback.Kicker.WAIT;
        }
    }

    private void playAndSeek(Rendition rendition, StreamConnector connector) throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        FakeClock clock = new FakeClock(/* isAutoAdvancing= */ true);
        // A fake renderer consumes samples by timestamp; Robolectric's codec shadows don't decode
        // real Opus streams.
        ExoPlayer player = new ExoPlayer.Builder(context, (handler, video, audio, text, metadata) ->
                        new Renderer[] {new FakeAudioRenderer(clock.createHandler(handler.getLooper(), null), audio)})
                .setClock(clock)
                // Robolectric time runs ahead of the real network; don't call that stuck.
                .setStuckBufferingDetectionTimeoutMs(Integer.MAX_VALUE)
                .build();
        if (Boolean.getBoolean("stream.debug")) {
            org.robolectric.shadows.ShadowLog.stream = System.out;
            player.addAnalyticsListener(new androidx.media3.exoplayer.util.EventLogger());
        }
        player.setMediaSource(StreamPlayback.createMediaSource(streamCache, rendition,
                new MediaItem.Builder().setUri(Uri.parse("subsonic-stream://live")).build(),
                durationSeconds * C.MICROS_PER_SECOND, (key, position) -> kick(rendition, connector, key, position)));
        player.prepare();
        player.play();
        advance(player).ignoringNonFatalErrors().untilPositionAtLeast(3_000);
        System.out.println("played 3s");
        assertEquals(durationSeconds * 1000L, player.getDuration(), 2_000);
        long target = durationSeconds * 1000L * 3 / 4;
        player.seekTo(target);
        System.out.println("seek " + target);
        advance(player).ignoringNonFatalErrors().untilPositionAtLeast(target + 3_000);
        assertTrue(player.getCurrentPosition() >= target + 3_000);
        player.seekTo(target / 3);
        advance(player).ignoringNonFatalErrors().untilPositionAtLeast(target / 3 + 2_000);
        player.release();
    }

    @Test
    public void transcodeSeeksFarIntoTheTrack() throws Exception {
        String params = transcodeParams(96_000);
        assertTrue(new String(Base64.getUrlDecoder().decode(params)).contains("opus"));
        Rendition rendition = new Rendition(Rendition.Kind.TIME, "live/" + songId + "/opus96", "getTranscodeStream",
                new ArrayList<>(), new ArrayList<>(), "offset", "ogg", 96);
        playAndSeek(rendition, connector(params));
        long target = durationSeconds * 3L / 4;
        assertTrue("requests: " + requests, requests.contains("offset " + target));
    }

    @Test
    public void originalSeeksFarIntoTheTrack() throws Exception {
        String params = transcodeParams(0);
        Rendition rendition = new Rendition(Rendition.Kind.BYTES, "live/" + songId + "/orig", "getTranscodeStream",
                new ArrayList<>(), new ArrayList<>(), null, null, 0);
        playAndSeek(rendition, connector(params));
        boolean jumped = false;
        for (String r : requests) if (r.startsWith("byte ") && Long.parseLong(r.substring(5)) > 1_000_000) jumped = true;
        assertTrue("requests: " + requests, jumped);
    }
}
