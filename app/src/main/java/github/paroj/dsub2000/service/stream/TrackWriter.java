package github.paroj.dsub2000.service.stream;

import android.net.Uri;

import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.FileDataSource;
import androidx.media3.datasource.TransferListener;
import androidx.media3.datasource.cache.CacheDataSink;
import androidx.media3.datasource.cache.CacheDataSource;
import androidx.media3.datasource.cache.CacheWriter;

import java.io.IOException;
import java.io.InterruptedIOException;

/**
 * The only component that downloads into the stream cache.
 *
 * <p>The player reads the cache and has a writer started wherever it misses data, so the
 * download follows seeks. A writer downloads one byte stream from a position to the end and
 * then fills the gap before it, or one time segment. {@link #run()} blocks the calling thread;
 * {@link #cancel()} stops it from any thread.
 */
@OptIn(markerClass = UnstableApi.class)
public final class TrackWriter {
    /** Seconds of audio per committed cache span: the player can read a span once it is committed. */
    private static final int SPAN_SECONDS = 2;
    private static final int MIN_SPAN_BYTES = 16 * 1024;
    private static final int MAX_SPAN_BYTES = 512 * 1024;

    private final StreamCache streamCache;
    private final TrackStore store;
    private final Rendition rendition;
    private final StreamConnector connector;
    @Nullable private final TransferListener transferListener;
    private final int fallbackBitRateKbps;
    private final long start;

    @Nullable private volatile StreamDataSource upstream;
    @Nullable private volatile CacheWriter cacheWriter;
    private volatile boolean canceled;
    private volatile boolean finished;
    private final java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
    private volatile String passKey;
    private volatile long passStart;
    private volatile long transferred;

    /**
     * @param start byte to start a byte stream at, or the start second of the segment to write
     */
    public TrackWriter(StreamCache streamCache, Rendition rendition, StreamConnector connector,
            @Nullable TransferListener transferListener, int fallbackBitRateKbps, long start) {
        this.streamCache = streamCache;
        this.store = new TrackStore(streamCache.cache, rendition);
        this.rendition = rendition;
        this.connector = connector;
        this.transferListener = transferListener;
        this.fallbackBitRateKbps = fallbackBitRateKbps;
        this.start = Math.max(0, start);
        this.passKey = rendition.isTimeAddressable() ? rendition.segmentKey((int) this.start) : rendition.cacheKey;
        this.passStart = rendition.isTimeAddressable() ? 0 : this.start;
    }

    /** Position a writer should start at to serve a player miss of {@code key} at {@code position}. */
    public static long startFor(Rendition rendition, String key, long position) {
        return rendition.isTimeAddressable() ? Math.max(0, rendition.segmentStart(key)) : position;
    }

    public Rendition rendition() {
        return rendition;
    }

    /** Downloads until the byte stream or the segment is completely cached. */
    public void run() throws IOException, InterruptedException {
        try {
            if (rendition.isTimeAddressable()) {
                writeSegment((int) start);
            } else {
                writeBytes();
            }
        } finally {
            finished = true;
            done.countDown();
        }
    }

    /**
     * Waits until a canceled writer has released the cache, so the next writer of the same
     * track neither blocks on its locks nor has its data removed by the old writer's cleanup.
     */
    public boolean awaitFinished(long timeoutMs) throws InterruptedException {
        return done.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS);
    }

    private void writeBytes() throws IOException, InterruptedException {
        String key = rendition.cacheKey;
        long length = store.contentLength(key);
        long from = length > 0 ? Math.min(start, length) : start;
        write(key, from, C.LENGTH_UNSET);
        if (from > 0) write(key, 0, from);
    }

    private void writeSegment(int startSeconds) throws IOException, InterruptedException {
        String key = rendition.segmentKey(startSeconds);
        if (store.isComplete(key)) return;
        // A partial segment from an earlier attempt can't be continued.
        store.removeSegment(startSeconds);
        boolean complete = false;
        try {
            write(key, 0, C.LENGTH_UNSET);
            if (startSeconds > 0 && streamCache.cache.getCachedBytes(key, 0, Long.MAX_VALUE) == 0) {
                // The server had nothing from here: the segment starts past the real end.
                // (An empty segment 0 is a failure, not an empty track.)
                store.markEmptySegment(startSeconds);
            }
            complete = store.isComplete(key);
        } finally {
            if (!complete) store.removeSegment(startSeconds);
        }
        if (!complete) throw new IOException("Segment " + key + " ended incomplete");
    }

    private void write(String key, long position, long length) throws IOException, InterruptedException {
        if (canceled) throw new InterruptedException("Canceled");
        StreamDataSource source = new StreamDataSource(rendition, connector);
        if (transferListener != null) source.addTransferListener(transferListener);
        passKey = key;
        passStart = position;
        upstream = source;
        CacheDataSource dataSource = new CacheDataSource(streamCache.cache, source, new FileDataSource(),
                new CacheDataSink(streamCache.cache, spanBytes()), CacheDataSource.FLAG_BLOCK_ON_CACHE, null);
        DataSpec spec = new DataSpec.Builder()
                .setUri(Uri.parse("subsonic-stream://" + Uri.encode(key)))
                .setKey(key)
                .setPosition(position)
                .setLength(length)
                // Commit in small spans so the player can read while the download runs.
                .setFlags(DataSpec.FLAG_ALLOW_CACHE_FRAGMENTATION)
                .build();
        CacheWriter writer = new CacheWriter(dataSource, spec, null, null);
        cacheWriter = writer;
        try {
            if (canceled) throw new InterruptedException("Canceled");
            writer.cache();
        } catch (IOException e) {
            // A read timeout is an InterruptedIOException too; only a cancel is a cancel.
            if (canceled || (e instanceof InterruptedIOException && Thread.currentThread().isInterrupted())) {
                throw new InterruptedException("Canceled");
            }
            throw e;
        } finally {
            cacheWriter = null;
            transferred += source.getBytesTransferred();
        }
    }

    /** Bytes downloaded by this writer, including the current request. */
    public long transferredBytes() {
        StreamDataSource source = upstream;
        return transferred + (source == null || finished ? 0 : source.getBytesTransferred());
    }

    /** Stops the download as soon as possible; {@link #run()} then throws. */
    public void cancel() {
        canceled = true;
        CacheWriter writer = cacheWriter;
        if (writer != null) writer.cancel();
        StreamDataSource source = upstream;
        if (source != null) source.cancel();
    }

    public boolean isCanceled() {
        return canceled;
    }

    public boolean isFinished() {
        return finished;
    }

    /**
     * Whether this writer will soon deliver {@code key} at {@code position}, so a reader missing
     * it should wait instead of restarting the download there.
     */
    public boolean covers(String key, long position) {
        if (canceled || finished || !key.equals(passKey)) return false;
        // A segment is only ever written from its start, so the writer serves all of it.
        if (rendition.isTimeAddressable()) return true;
        long from = passStart;
        long current = Math.max(from, position());
        return position >= from && position <= current + spanBytes() * 2;
    }

    /** Next byte the writer downloads, or where it starts while it connects. */
    public long position() {
        StreamDataSource source = upstream;
        long position = source == null ? C.POSITION_UNSET : source.getPosition();
        return position == C.POSITION_UNSET ? passStart : position;
    }

    private long spanBytes() {
        int kbps = rendition.bitRateKbps > 0 ? rendition.bitRateKbps : fallbackBitRateKbps;
        long bytes = kbps * 1000L / 8 * SPAN_SECONDS;
        return Math.max(MIN_SPAN_BYTES, Math.min(MAX_SPAN_BYTES, bytes));
    }
}
