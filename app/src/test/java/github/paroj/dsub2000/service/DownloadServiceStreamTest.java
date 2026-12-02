package github.paroj.dsub2000.service;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Looper;

import androidx.test.core.app.ApplicationProvider;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;

import java.io.InputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import github.paroj.dsub2000.domain.MusicDirectory;
import github.paroj.dsub2000.domain.PlayerState;
import github.paroj.dsub2000.service.stream.StreamCache;
import github.paroj.dsub2000.service.stream.TrackStore;
import github.paroj.dsub2000.util.Constants;
import github.paroj.dsub2000.util.Util;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import okio.Buffer;

/**
 * Drives the real DownloadService against a mock OpenSubsonic server: a track that isn't
 * downloaded plays at once, seeks move the download, and the finished track lands in the
 * music cache.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class DownloadServiceStreamTest {
    private static final Pattern RANGE = Pattern.compile("bytes=(\\d+)-");

    private final MockWebServer server = new MockWebServer();
    private final List<String> requests = Collections.synchronizedList(new ArrayList<>());
    private byte[] wav;
    /** Track the mock server transcodes (time segments); others are sent as the original. */
    private static final String TRANSCODED_ID = "tr-2";
    private ServiceController<DownloadService> controller;
    private DownloadService service;

    @Before
    public void setUp() throws Exception {
        try (InputStream in = getClass().getResourceAsStream("/stream/sine20s.wav")) {
            wav = in.readAllBytes();
        }
        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                return respond(request);
            }
        });
        server.start();
        Context context = ApplicationProvider.getApplicationContext();
        SharedPreferences.Editor prefs = Util.getPreferences(context).edit();
        prefs.putInt(Constants.PREFERENCES_KEY_SERVER_COUNT, 1);
        prefs.putInt(Constants.PREFERENCES_KEY_SERVER_INSTANCE, 1);
        prefs.putString(Constants.PREFERENCES_KEY_SERVER_URL + 1, server.url("/").toString());
        prefs.putString(Constants.PREFERENCES_KEY_USERNAME + 1, "test");
        prefs.putString(Constants.PREFERENCES_KEY_PASSWORD + 1, "test");
        prefs.putBoolean(Constants.PREFERENCES_KEY_SERVER_ALLOW_INSECURE + 1, true);
        prefs.commit();
        if (Boolean.getBoolean("stream.debug")) org.robolectric.shadows.ShadowLog.stream = System.out;
        // Downloads are only scheduled with mounted storage.
        org.robolectric.shadows.ShadowEnvironment.setExternalStorageState(android.os.Environment.MEDIA_MOUNTED);
        controller = Robolectric.buildService(DownloadService.class).create();
        service = controller.get();
    }

    @After
    public void tearDown() throws Exception {
        if (controller != null) controller.destroy();
        server.shutdown();
    }

    private MockResponse respond(RecordedRequest request) {
        String path = request.getPath() == null ? "" : request.getPath();
        requests.add(path.replaceAll("[?].*", "") + (request.getHeader("Range") != null ? " " + request.getHeader("Range") : ""));
        if (path.contains("getOpenSubsonicExtensions")) {
            return xml("<openSubsonicExtensions name=\"transcoding\"><versions>1</versions></openSubsonicExtensions>");
        }
        boolean transcode = path.contains(TRANSCODED_ID);
        if (path.contains("getTranscodeDecision") && transcode) {
            return new MockResponse().addHeader("Content-Type", "application/json").setBody(
                    "{\"subsonic-response\":{\"status\":\"ok\",\"version\":\"1.16.1\",\"transcodeDecision\":"
                            + "{\"canDirectPlay\":false,\"canTranscode\":true,\"transcodeParams\":\"tc\","
                            + "\"transcodeStream\":{\"protocol\":\"http\",\"container\":\"wav\",\"codec\":\"pcm\","
                            + "\"audioBitrate\":128000}}}}");
        }
        if (path.contains("getTranscodeStream") && transcode) {
            // A live transcode: every start offset gets a fresh stream without a length.
            Matcher offset = Pattern.compile("offset=(\\d+)").matcher(path);
            requests.set(requests.size() - 1, "transcode " + (offset.find() ? offset.group(1) : "0"));
            return new MockResponse().addHeader("Content-Type", "audio/wav")
                    .setChunkedBody(new Buffer().write(wav), 8192)
                    .throttleBody(4_000, 100, TimeUnit.MILLISECONDS);
        }
        if (path.contains("getTranscodeDecision")) {
            return new MockResponse().addHeader("Content-Type", "application/json").setBody(
                    "{\"subsonic-response\":{\"status\":\"ok\",\"version\":\"1.16.1\",\"transcodeDecision\":"
                            + "{\"canDirectPlay\":true,\"canTranscode\":false,\"transcodeParams\":\"dp\","
                            + "\"sourceStream\":{\"protocol\":\"http\",\"container\":\"wav\",\"codec\":\"pcm\","
                            + "\"audioBitrate\":128000}}}}");
        }
        if (path.contains("getTranscodeStream")) {
            int from = 0;
            MockResponse response = new MockResponse().setResponseCode(200);
            String range = request.getHeader("Range");
            if (range != null) {
                Matcher m = RANGE.matcher(range);
                if (m.matches()) {
                    from = Integer.parseInt(m.group(1));
                    response.setResponseCode(206).addHeader("Content-Range",
                            "bytes " + from + "-" + (wav.length - 1) + "/" + wav.length);
                }
            }
            return response.addHeader("Content-Type", "audio/wav").addHeader("Accept-Ranges", "bytes")
                    .setBody(new Buffer().write(wav, from, wav.length - from))
                    .throttleBody(4_000, 100, TimeUnit.MILLISECONDS);
        }
        if (path.contains("getCoverArt")) {
            return new MockResponse().setResponseCode(404);
        }
        return xml("");
    }

    private static MockResponse xml(String body) {
        return new MockResponse().addHeader("Content-Type", "text/xml").setBody(
                "<subsonic-response xmlns=\"http://subsonic.org/restapi\" status=\"ok\" version=\"1.16.1\" "
                        + "type=\"gonic\" openSubsonic=\"true\">" + body + "</subsonic-response>");
    }

    private static MusicDirectory.Entry song() {
        MusicDirectory.Entry song = new MusicDirectory.Entry();
        song.setId("tr-1");
        song.setTitle("Sine");
        song.setArtist("Test");
        song.setAlbum("Fixtures");
        song.setParent("al-1");
        song.setSuffix("wav");
        song.setContentType("audio/wav");
        song.setBitRate(128);
        song.setDuration(20);
        song.setPath("Test/Fixtures/01 Sine.wav");
        return song;
    }

    private void await(String what, BooleanSupplier condition) throws Exception {
        long deadline = System.currentTimeMillis() + 30_000;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("Timed out waiting for " + what + "; state=" + service.getPlayerState()
                        + " position=" + service.getPlayerPosition() + " requests=" + requests);
            }
            shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS);
            Thread.sleep(20);
        }
    }

    @Test
    public void streamsOriginalsAndTranscodesWithSeeking() throws Exception {
        // Robolectric's MediaRouter shadow can't take a second service; one test covers both.
        originalPlaysWhileDownloadingSeeksAndCompletes();
        transcodeSeeksToNewSegment();
    }

    private void originalPlaysWhileDownloadingSeeksAndCompletes() throws Exception {
        MusicDirectory.Entry next = song();
        next.setId("tr-3");
        next.setTitle("Next");
        next.setPath("Test/Fixtures/03 Next.wav");
        MusicDirectory.Entry third = song();
        third.setId("tr-4");
        third.setTitle("Third");
        third.setPath("Test/Fixtures/04 Third.wav");
        List<MusicDirectory.Entry> songs = new ArrayList<>();
        songs.add(song());
        songs.add(next);
        songs.add(third);
        service.download(songs, false, true, false, false, 0, 0);
        await("playback", () -> service.getPlayerState() == PlayerState.STARTED);
        DownloadFile file = service.getCurrentPlaying();
        assertTrue("streams before the download completes", !file.isWorkDone());
        assertTrue(service.isSeekable());

        service.seekTo(15_000);
        await("playback past the seek target", () -> service.getPlayerPosition() >= 16_500);
        boolean movedDownload = false;
        for (String request : requests) {
            if (request.contains("getTranscodeStream") && request.contains("bytes=")) {
                long from = Long.parseLong(request.substring(request.indexOf("bytes=") + 6, request.length() - 1));
                if (from > 200_000) movedDownload = true;
            }
        }
        assertTrue("download moved to the seek target: " + requests, movedDownload);
        assertTrue("progress bar shows a gap before the seek target",
                service.getCurrentPlaying().getAvailableRanges(20_000).size() >= 1);

        // Robolectric's clock runs ahead of the throttled server; stay on this track.
        service.pause();
        await("complete file", file::isWorkDone);
        assertArrayEquals(wav, Files.readAllBytes(file.getCompleteFile().toPath()));
        assertEquals(1, file.getAvailableRanges(20_000).size());
        // The player's own download finishing doesn't stall downloading ahead.
        DownloadFile following = service.getSongs().get(1);
        await("next track preloaded", following::isWorkDone);
        DownloadFile preloaded = service.getSongs().get(2);
        await("third track preloaded", preloaded::isWorkDone);
        // A preloaded track not held by playback drops its stream cache copy after export.
        assertEquals(0L, new TrackStore(StreamCache.get(service).cache, preloaded.getRendition()).cachedBytes());
    }

    private void transcodeSeeksToNewSegment() throws Exception {
        MusicDirectory.Entry song = song();
        song.setId(TRANSCODED_ID);
        song.setTitle("Transcoded sine");
        song.setPath("Test/Fixtures/02 Sine.wav");
        song.setDuration(60);
        requests.clear();
        service.clear();
        service.download(Collections.singletonList(song), false, true, false, false, 0, 0);
        await("playback", () -> service.getPlayerState() == PlayerState.STARTED);
        assertTrue(service.isSeekable());
        service.seekTo(30_000);
        await("playback past the seek target", () -> service.getPlayerPosition() >= 31_500);
        assertTrue("a new segment started at the seek target: " + requests, requests.contains("transcode 30"));
        DownloadFile file = service.getCurrentPlaying();
        List<long[]> ranges = file.getAvailableRanges(60_000);
        long[] last = ranges.get(ranges.size() - 1);
        assertTrue("segment 30 shows as available: " + last[0], last[0] == 30_000);
        assertTrue("a seeked transcode never becomes a file", !file.isWorkDone());
    }
}
