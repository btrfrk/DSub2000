package github.paroj.dsub2000.service.stream;

import android.net.Uri;

import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.BaseDataSource;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.FileDataSource;
import androidx.media3.datasource.TransferListener;
import androidx.media3.datasource.cache.CacheDataSource;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy;
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy;
import androidx.media3.extractor.DefaultExtractorsFactory;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ExtractorsFactory;
import androidx.media3.extractor.flac.FlacExtractor;
import androidx.media3.extractor.mp3.Mp3Extractor;
import androidx.media3.extractor.ogg.OggExtractor;
import androidx.media3.extractor.ts.AdtsExtractor;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Builds the player's view of a track that is not fully downloaded.
 *
 * <p>The player only reads the stream cache. Where data is missing, its upstream asks the
 * {@link Kicker} to have a {@link TrackWriter} download it, waits briefly for the data and
 * makes the player retry. So the player never downloads by itself, never mixes bytes of two
 * different transcodes, and its position decides where the download continues.
 */
@OptIn(markerClass = UnstableApi.class)
public final class StreamPlayback {
    /** How long one player load waits for the writer before retrying. */
    private static final long WAIT_FOR_DATA_MS = 500;

    /** Gets missing data downloaded. Called on the player's loading thread; must not block. */
    public interface Kicker {
        /**
         * The player needs {@code key} from {@code position}.
         *
         * @return true when a writer is or will be downloading it; false when it can't be
         *     downloaded, which fails playback
         */
        boolean requestData(String key, long position);
    }

    /** The player should retry the load: data was requested and may be there now. */
    public static final class DataPendingException extends IOException {
        DataPendingException(String key, long position) {
            super("Waiting for " + key + " at " + position);
        }
    }

    /** The data can't be downloaded; playback fails. */
    public static final class DataUnavailableException extends IOException {
        DataUnavailableException(String key, long position) {
            super("Cannot download " + key + " at " + position);
        }
    }

    private StreamPlayback() {
    }

    /**
     * Creates the media source for a track played from the stream cache.
     *
     * @param durationUs track duration from the server's metadata, or {@link C#TIME_UNSET}
     */
    public static MediaSource createMediaSource(StreamCache streamCache, Rendition rendition, MediaItem item,
            long durationUs, Kicker kicker) {
        TrackStore store = new TrackStore(streamCache.cache, rendition);
        DataSource.Factory cacheReader = () -> new CacheDataSource(streamCache.cache,
                new KickDataSource(streamCache, kicker), new FileDataSource(), /* cacheWriteDataSink= */ null,
                /* flags= */ 0, null);
        DataSource.Factory factory;
        ExtractorsFactory extractors;
        if (rendition.isTimeAddressable()) {
            factory = () -> new SegmentRoutingDataSource(rendition, cacheReader.createDataSource());
            Supplier<Extractor> inner = innerExtractor(rendition.container);
            extractors = () -> new Extractor[] {
                    new SegmentedExtractor(inner, durationUs, store::segmentStartFor)};
        } else {
            factory = () -> new KeyedDataSource(rendition.cacheKey, cacheReader.createDataSource());
            extractors = new DefaultExtractorsFactory();
        }
        return new ProgressiveMediaSource.Factory(factory, extractors)
                .setLoadErrorHandlingPolicy(new RetryPendingPolicy())
                .createMediaSource(item);
    }

    static Supplier<Extractor> innerExtractor(@Nullable String container) {
        String name = container == null ? "" : container.toLowerCase(Locale.ROOT);
        switch (name) {
            case "mp3":
            case "mpeg":
                return Mp3Extractor::new;
            case "flac":
                return FlacExtractor::new;
            case "aac":
            case "adts":
                return AdtsExtractor::new;
            default:
                return OggExtractor::new;
        }
    }

    /** Retries loads that wait for the writer; everything else is fatal and handled by the service. */
    static final class RetryPendingPolicy extends DefaultLoadErrorHandlingPolicy {
        @Override
        public long getRetryDelayMsFor(LoadErrorHandlingPolicy.LoadErrorInfo info) {
            for (Throwable t = info.exception; t != null; t = t.getCause()) {
                if (t instanceof DataPendingException) return 0;
            }
            return C.TIME_UNSET;
        }

        @Override
        public int getMinimumLoadableRetryCount(int dataType) {
            return Integer.MAX_VALUE;
        }
    }

    /**
     * The player's upstream: never reads the network, it gets the writer started and waits.
     * It throws in every case, so the cache source never continues from a different transcode.
     */
    static final class KickDataSource extends BaseDataSource {
        private final StreamCache streamCache;
        private final Kicker kicker;
        @Nullable private Uri uri;

        KickDataSource(StreamCache streamCache, Kicker kicker) {
            super(/* isNetwork= */ false);
            this.streamCache = streamCache;
            this.kicker = kicker;
        }

        @Override
        public long open(DataSpec dataSpec) throws IOException {
            uri = dataSpec.uri;
            String key = dataSpec.key;
            if (key == null) throw new IOException("No cache key for " + dataSpec.uri);
            if (!kicker.requestData(key, dataSpec.position)) {
                throw new DataUnavailableException(key, dataSpec.position);
            }
            try {
                streamCache.awaitData(key, dataSpec.position, WAIT_FOR_DATA_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException();
            }
            throw new DataPendingException(key, dataSpec.position);
        }

        @Override
        public int read(byte[] buffer, int offset, int length) {
            throw new IllegalStateException("Never opened");
        }

        @Nullable
        @Override
        public Uri getUri() {
            return uri;
        }

        @Override
        public void close() {
            uri = null;
        }
    }

    /** Sets the cache key of a byte stream on every request. */
    static final class KeyedDataSource extends ForwardingDataSource {
        private final String key;

        KeyedDataSource(String key, DataSource target) {
            super(target);
            this.key = key;
        }

        @Override
        public long open(DataSpec dataSpec) throws IOException {
            return openWhenAvailable(dataSpec.buildUpon().setKey(key).build());
        }
    }

    /**
     * Turns segment positions into a segment's cache key and byte. The length is never reported,
     * so extractors don't try to probe the end of a segment.
     */
    static final class SegmentRoutingDataSource extends ForwardingDataSource {
        private final Rendition rendition;

        SegmentRoutingDataSource(Rendition rendition, DataSource target) {
            super(target);
            this.rendition = rendition;
        }

        @Override
        public long open(DataSpec dataSpec) throws IOException {
            int start = SegmentedExtractor.segmentStart(dataSpec.position);
            long byteInSegment = SegmentedExtractor.byteInSegment(dataSpec.position);
            openWhenAvailable(dataSpec.buildUpon()
                    .setKey(rendition.segmentKey(start))
                    .setPosition(byteInSegment)
                    .setLength(C.LENGTH_UNSET)
                    .build());
            return C.LENGTH_UNSET;
        }
    }

    abstract static class ForwardingDataSource implements DataSource {
        final DataSource target;

        ForwardingDataSource(DataSource target) {
            this.target = target;
        }

        /**
         * Opens once the writer has data there. Waiting inside open() rather than failing matters:
         * when open() throws, ExoPlayer retries from the previous load's read position instead
         * of the new one, which would undo a seek. A cancelled load interrupts the wait.
         */
        long openWhenAvailable(DataSpec dataSpec) throws IOException {
            while (true) {
                try {
                    return target.open(dataSpec);
                } catch (DataPendingException e) {
                    target.close();
                    if (Thread.interrupted()) throw new InterruptedIOException();
                }
            }
        }

        @Override
        public void addTransferListener(TransferListener transferListener) {
            target.addTransferListener(transferListener);
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            return target.read(buffer, offset, length);
        }

        @Nullable
        @Override
        public Uri getUri() {
            return target.getUri();
        }

        @Override
        public Map<String, java.util.List<String>> getResponseHeaders() {
            return target.getResponseHeaders();
        }

        @Override
        public void close() throws IOException {
            target.close();
        }
    }
}
