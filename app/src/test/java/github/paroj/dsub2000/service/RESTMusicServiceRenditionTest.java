package github.paroj.dsub2000.service;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.test.core.app.ApplicationProvider;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import github.paroj.dsub2000.domain.MusicDirectory;
import github.paroj.dsub2000.domain.ServerInfo;
import github.paroj.dsub2000.service.stream.Rendition;
import github.paroj.dsub2000.util.Constants;
import github.paroj.dsub2000.util.Util;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class RESTMusicServiceRenditionTest {
    private MockWebServer server;
    private Context context;

    @Before
    public void setUp() throws Exception {
        context = ApplicationProvider.getApplicationContext();
        server = new MockWebServer();
        server.start();
        SharedPreferences.Editor prefs = Util.getPreferences(context).edit();
        prefs.putInt(Constants.PREFERENCES_KEY_SERVER_COUNT, 1);
        prefs.putInt(Constants.PREFERENCES_KEY_SERVER_INSTANCE, 1);
        prefs.putString(Constants.PREFERENCES_KEY_SERVER_URL + 1, server.url("/").toString());
        prefs.putString(Constants.PREFERENCES_KEY_USERNAME + 1, "test");
        prefs.putString(Constants.PREFERENCES_KEY_PASSWORD + 1, "test");
        prefs.putBoolean(Constants.PREFERENCES_KEY_SERVER_ALLOW_INSECURE + 1, true);
        prefs.commit();
        new ServerInfo().saveServerInfo(context, 1, true);
    }

    @After
    public void tearDown() throws Exception {
        server.shutdown();
    }

    private static MusicDirectory.Entry song() {
        MusicDirectory.Entry song = new MusicDirectory.Entry();
        song.setId("song-1");
        song.setTitle("Track");
        song.setSuffix("flac");
        song.setBitRate(900);
        return song;
    }

    @Test
    public void transientFailureDoesNotDisableOpenSubsonicExtensions() throws Exception {
        AtomicBoolean failExtensions = new AtomicBoolean(true);
        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                String path = request.getPath() == null ? "" : request.getPath();
                if (path.contains("getOpenSubsonicExtensions")) {
                    if (failExtensions.get()) {
                        return new MockResponse().setResponseCode(500);
                    }
                    return new MockResponse().addHeader("Content-Type", "text/xml").setBody(
                            "<subsonic-response xmlns=\"http://subsonic.org/restapi\" status=\"ok\" "
                                    + "version=\"1.16.1\" openSubsonic=\"true\">"
                                    + "<openSubsonicExtensions name=\"transcoding\"><versions>1</versions></openSubsonicExtensions>"
                                    + "</subsonic-response>");
                }
                if (path.contains("getTranscodeDecision")) {
                    return new MockResponse().addHeader("Content-Type", "application/json").setBody(
                            "{\"subsonic-response\":{\"status\":\"ok\",\"version\":\"1.16.1\",\"transcodeDecision\":"
                                    + "{\"canDirectPlay\":true,\"canTranscode\":false,\"transcodeParams\":\"dp\","
                                    + "\"sourceStream\":{\"protocol\":\"http\",\"container\":\"flac\",\"codec\":\"flac\","
                                    + "\"audioBitrate\":900000}}}}");
                }
                return new MockResponse().setResponseCode(404);
            }
        });

        RESTMusicService service = new RESTMusicService();
        assertThrows(IOException.class, () -> service.getRendition(context, song(), 0));

        failExtensions.set(false);
        Rendition rendition = service.getRendition(context, song(), 0);
        assertEquals("getTranscodeStream", rendition.method);
        assertEquals(Rendition.Kind.BYTES, rendition.kind);
    }

    @Test
    public void missingExtensionsEndpointFallsBackAndRemembers() throws Exception {
        AtomicInteger extensionRequests = new AtomicInteger();
        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                String path = request.getPath() == null ? "" : request.getPath();
                if (path.contains("getOpenSubsonicExtensions")) {
                    extensionRequests.incrementAndGet();
                    return new MockResponse().setResponseCode(404);
                }
                return new MockResponse().setResponseCode(404);
            }
        });

        RESTMusicService service = new RESTMusicService();
        Rendition first = service.getRendition(context, song(), 0);
        Rendition second = service.getRendition(context, song(), 128);
        assertEquals("stream", first.method);
        assertEquals("stream", second.method);
        assertEquals(1, extensionRequests.get());
    }
}
