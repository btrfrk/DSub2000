package github.paroj.dsub2000.service.stream;

import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.DataReader;
import androidx.media3.common.Format;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ExtractorInput;
import androidx.media3.extractor.ExtractorOutput;
import androidx.media3.extractor.PositionHolder;
import androidx.media3.extractor.SeekMap;
import androidx.media3.extractor.SeekPoint;
import androidx.media3.extractor.TrackOutput;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Presents a live transcode, fetched as separately started time segments, as one seekable
 * track with real positions.
 *
 * <p>Input positions are "segment positions": the start second in the upper 32 bits, the byte
 * within that segment in the lower 32 ({@link #position(int, long)}). A seek maps the target time
 * to a segment start; the segment's own extractor then sees a fresh stream whose timestamps
 * start at zero, and its samples are shifted by the segment start.
 */
@OptIn(markerClass = UnstableApi.class)
public final class SegmentedExtractor implements Extractor {
    /** Picks the segment to load a position from. */
    public interface SegmentLocator {
        /** Start second of the segment to read {@code timeUs} from; at or before it. */
        int segmentStartFor(long timeUs);
    }

    private final Supplier<Extractor> innerFactory;
    private final long durationUs;
    private final SegmentLocator locator;
    private final Map<Integer, OffsetTrackOutput> tracks = new HashMap<>();
    @Nullable private ExtractorOutput output;
    @Nullable private Extractor inner;
    private volatile long offsetUs;
    private boolean tracksEnded;

    public SegmentedExtractor(Supplier<Extractor> innerFactory, long durationUs, SegmentLocator locator) {
        this.innerFactory = innerFactory;
        this.durationUs = durationUs;
        this.locator = locator;
    }

    public static long position(int startSeconds, long byteInSegment) {
        return ((long) startSeconds << 32) | byteInSegment;
    }

    public static int segmentStart(long position) {
        return (int) (position >>> 32);
    }

    public static long byteInSegment(long position) {
        return position & 0xFFFFFFFFL;
    }

    @Override
    public boolean sniff(ExtractorInput input) {
        return true;
    }

    @Override
    public void init(ExtractorOutput output) {
        this.output = output;
        output.seekMap(new SegmentSeekMap());
        startSegment(0);
    }

    @Override
    public int read(ExtractorInput input, PositionHolder seekPosition) throws IOException {
        Extractor current = inner;
        if (current == null) throw new IllegalStateException("Not initialized");
        return current.read(input, seekPosition);
    }

    @Override
    public void seek(long position, long timeUs) {
        startSegment(segmentStart(position));
    }

    @Override
    public void release() {
        if (inner != null) inner.release();
        inner = null;
    }

    private void startSegment(int startSeconds) {
        if (inner != null) inner.release();
        offsetUs = startSeconds * C.MICROS_PER_SECOND;
        Extractor extractor = innerFactory.get();
        extractor.init(new SegmentOutput());
        inner = extractor;
    }

    private final class SegmentSeekMap implements SeekMap {
        @Override
        public boolean isSeekable() {
            return durationUs != C.TIME_UNSET;
        }

        @Override
        public long getDurationUs() {
            return durationUs;
        }

        @Override
        public SeekPoints getSeekPoints(long timeUs) {
            if (durationUs == C.TIME_UNSET) return new SeekPoints(SeekPoint.START);
            long clamped = Math.max(0, Math.min(timeUs, durationUs - 1));
            int start = locator.segmentStartFor(clamped);
            return new SeekPoints(new SeekPoint(start * C.MICROS_PER_SECOND, position(start, 0)));
        }
    }

    /** Routes a segment extractor's output to the shared tracks; its own seek map is ignored. */
    private final class SegmentOutput implements ExtractorOutput {
        @Override
        public TrackOutput track(int id, int type) {
            OffsetTrackOutput track = tracks.get(id);
            if (track == null) {
                track = new OffsetTrackOutput(output.track(id, type));
                tracks.put(id, track);
            }
            return track;
        }

        @Override
        public void endTracks() {
            if (!tracksEnded) {
                tracksEnded = true;
                output.endTracks();
            }
        }

        @Override
        public void seekMap(SeekMap seekMap) {
            // Seeking is ours: positions span segments.
        }
    }

    private final class OffsetTrackOutput implements TrackOutput {
        private final TrackOutput target;

        OffsetTrackOutput(TrackOutput target) {
            this.target = target;
        }

        @Override
        public void format(Format format) {
            target.format(format);
        }

        @Override
        public int sampleData(DataReader input, int length, boolean allowEndOfInput, int sampleDataPart)
                throws IOException {
            return target.sampleData(input, length, allowEndOfInput, sampleDataPart);
        }

        @Override
        public void sampleData(ParsableByteArray data, int length, int sampleDataPart) {
            target.sampleData(data, length, sampleDataPart);
        }

        @Override
        public void sampleMetadata(long timeUs, int flags, int size, int offset, @Nullable CryptoData cryptoData) {
            target.sampleMetadata(timeUs + offsetUs, flags, size, offset, cryptoData);
        }
    }
}
