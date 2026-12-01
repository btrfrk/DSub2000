package github.paroj.dsub2000.service.stream;

import android.net.Uri;

import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.BaseDataSource;
import androidx.media3.datasource.DataSpec;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.HttpURLConnection;
import java.util.Locale;

/**
 * Network side of the stream cache: reads one {@link Rendition} from the server.
 *
 * <p>Byte streams honour any position through HTTP Range. A time segment can only be read
 * from its start, because every request runs a new transcode whose bytes differ.
 * Only the {@link TrackWriter} uses this source; the player reads the cache.
 */
@OptIn(markerClass = UnstableApi.class)
public final class StreamDataSource extends BaseDataSource {
    /** A time segment was asked for from the middle; only a new segment can serve it. */
    public static final class MidSegmentException extends IOException {
        MidSegmentException(String key, long position) {
            super("Cannot resume " + key + " at byte " + position);
        }
    }

    private final Rendition rendition;
    private final StreamConnector connector;
    @Nullable private volatile HttpURLConnection connection;
    @Nullable private InputStream input;
    @Nullable private DataSpec dataSpec;
    private long bytesRemaining;
    private volatile long position = C.POSITION_UNSET;
    private volatile boolean canceled;
    private volatile long transferred;

    public StreamDataSource(Rendition rendition, StreamConnector connector) {
        super(/* isNetwork= */ true);
        this.rendition = rendition;
        this.connector = connector;
    }

    @Override
    public long open(DataSpec dataSpec) throws IOException {
        if (canceled) throw new InterruptedIOException("Canceled");
        this.dataSpec = dataSpec;
        transferInitializing(dataSpec);
        int startSeconds = -1;
        if (rendition.isTimeAddressable()) {
            startSeconds = rendition.segmentStart(dataSpec.key == null ? "" : dataSpec.key);
            if (startSeconds < 0) throw new IOException("Not a segment of " + rendition + ": " + dataSpec.key);
            if (dataSpec.position != 0) throw new MidSegmentException(dataSpec.key, dataSpec.position);
        }
        HttpURLConnection connection = connector.connect(rendition, dataSpec.position, startSeconds);
        this.connection = connection;
        if (canceled) {
            connection.disconnect();
            throw new InterruptedIOException("Canceled");
        }
        int code = connection.getResponseCode();
        if (code != HttpURLConnection.HTTP_OK && code != HttpURLConnection.HTTP_PARTIAL) {
            connection.disconnect();
            throw new IOException("HTTP " + code + " for " + rendition);
        }
        String type = connection.getContentType();
        if (type != null) {
            String mime = type.toLowerCase(Locale.ROOT);
            if (mime.contains("xml") || mime.contains("json") || mime.startsWith("text/")) {
                connection.disconnect();
                throw new IOException("Server sent " + type + " instead of audio for " + rendition);
            }
        }
        // A transcode's length, if a server sends one at all, is an estimate.
        long length = rendition.isTimeAddressable() ? C.LENGTH_UNSET
                : connection.getHeaderFieldLong("Content-Length", C.LENGTH_UNSET);
        InputStream in = connection.getInputStream();
        if (code == HttpURLConnection.HTTP_OK && dataSpec.position > 0) {
            // The server ignored the Range header; skip to the requested byte.
            skipFully(in, dataSpec.position);
            if (length != C.LENGTH_UNSET) length -= dataSpec.position;
        }
        input = in;
        position = dataSpec.position;
        if (dataSpec.length != C.LENGTH_UNSET) {
            bytesRemaining = length == C.LENGTH_UNSET ? dataSpec.length : Math.min(length, dataSpec.length);
        } else {
            bytesRemaining = length;
        }
        transferStarted(dataSpec);
        return bytesRemaining;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
        if (length == 0) return 0;
        if (bytesRemaining == 0) return C.RESULT_END_OF_INPUT;
        InputStream in = input;
        if (in == null || canceled) throw new InterruptedIOException("Canceled");
        int toRead = bytesRemaining == C.LENGTH_UNSET ? length : (int) Math.min(length, bytesRemaining);
        int read = in.read(buffer, offset, toRead);
        if (read == -1) {
            if (bytesRemaining != C.LENGTH_UNSET) {
                throw new IOException("Stream ended " + bytesRemaining + " bytes early");
            }
            return C.RESULT_END_OF_INPUT;
        }
        if (bytesRemaining != C.LENGTH_UNSET) bytesRemaining -= read;
        position += read;
        transferred += read;
        bytesTransferred(read);
        return read;
    }

    @Nullable
    @Override
    public Uri getUri() {
        return dataSpec == null ? null : dataSpec.uri;
    }

    @Override
    public void close() throws IOException {
        InputStream in = input;
        HttpURLConnection current = connection;
        input = null;
        connection = null;
        boolean wasOpen = in != null;
        try {
            if (in != null) in.close();
        } catch (IOException ignored) {
            // The connection is dropped below either way.
        } finally {
            if (current != null) current.disconnect();
            if (wasOpen) transferEnded();
            dataSpec = null;
        }
    }

    /** Aborts a read blocked on the network; safe to call from any thread. */
    public void cancel() {
        canceled = true;
        HttpURLConnection current = connection;
        if (current != null) current.disconnect();
    }

    /** Bytes received so far. */
    public long getBytesTransferred() {
        return transferred;
    }

    /** Next byte this source will deliver, or {@link C#POSITION_UNSET} when closed. */
    public long getPosition() {
        return input == null ? C.POSITION_UNSET : position;
    }

    private static void skipFully(InputStream in, long count) throws IOException {
        byte[] scratch = new byte[16 * 1024];
        while (count > 0) {
            int read = in.read(scratch, 0, (int) Math.min(scratch.length, count));
            if (read == -1) throw new IOException("Stream ended before the requested position");
            count -= read;
        }
    }
}
