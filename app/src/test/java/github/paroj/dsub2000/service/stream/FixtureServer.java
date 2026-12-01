package github.paroj.dsub2000.service.stream;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import okio.Buffer;

/**
 * Local stand-in for the music server: {@code /bytes} serves a file with Range support,
 * {@code /time?offset=T} serves a fresh "transcode" of a fixed clip for every start time.
 */
final class FixtureServer implements StreamConnector, AutoCloseable {
    private static final Pattern RANGE = Pattern.compile("bytes=(\\d+)-(\\d*)");

    final byte[] file;
    final byte[] segment;
    final List<String> requests = Collections.synchronizedList(new ArrayList<>());
    /** Bytes per second each response is limited to; 0 means unlimited. */
    volatile int throttleBytesPerSecond;
    /** Start times at or after this get an empty transcode, like a seek past the real end. */
    volatile int endSeconds = Integer.MAX_VALUE;
    private final MockWebServer server = new MockWebServer();

    FixtureServer(byte[] file, byte[] segment) throws IOException {
        this.file = file;
        this.segment = segment;
        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                String path = request.getPath() == null ? "" : request.getPath();
                return path.startsWith("/bytes") ? serveBytes(request) : serveTime(path);
            }
        });
        server.start();
    }

    static byte[] resource(String name) throws IOException {
        try (InputStream in = FixtureServer.class.getResourceAsStream("/stream/" + name)) {
            if (in == null) throw new IOException("Missing test resource " + name);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
            return out.toByteArray();
        }
    }

    @Override
    public HttpURLConnection connect(Rendition rendition, long bytePosition, int startSeconds) throws IOException {
        HttpURLConnection connection;
        if (rendition.isTimeAddressable()) {
            connection = (HttpURLConnection) server.url("/time?offset=" + startSeconds).url().openConnection();
        } else {
            connection = (HttpURLConnection) server.url("/bytes").url().openConnection();
            if (bytePosition > 0) connection.setRequestProperty("Range", "bytes=" + bytePosition + "-");
        }
        connection.getResponseCode();
        return connection;
    }

    private MockResponse serveBytes(RecordedRequest request) {
        String range = request.getHeader("Range");
        int from = 0;
        int to = file.length - 1;
        MockResponse response = new MockResponse().setResponseCode(200);
        if (range != null) {
            Matcher m = RANGE.matcher(range);
            if (m.matches()) {
                from = Integer.parseInt(m.group(1));
                if (!m.group(2).isEmpty()) to = Integer.parseInt(m.group(2));
                response.setResponseCode(206)
                        .addHeader("Content-Range", "bytes " + from + "-" + to + "/" + file.length);
            }
        }
        requests.add("bytes " + from);
        Buffer body = new Buffer().write(file, from, to - from + 1);
        return throttle(response.addHeader("Accept-Ranges", "bytes").addHeader("Content-Type", "audio/wav")
                .setBody(body));
    }

    private MockResponse serveTime(String path) {
        String query = path.substring(path.indexOf('?') + 1);
        requests.add("time " + query);
        int offset = Integer.parseInt(query.substring(query.indexOf('=') + 1));
        byte[] body = offset >= endSeconds ? new byte[0] : segment;
        // A live transcode: no length, the body just ends.
        return throttle(new MockResponse().setResponseCode(200).addHeader("Content-Type", "audio/ogg")
                .setChunkedBody(new Buffer().write(body), 4096));
    }

    private MockResponse throttle(MockResponse response) {
        int rate = throttleBytesPerSecond;
        if (rate > 0) response.throttleBody(rate / 10, 100, TimeUnit.MILLISECONDS);
        return response;
    }

    @Override
    public void close() throws IOException {
        server.shutdown();
    }
}
