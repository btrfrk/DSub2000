package github.paroj.dsub2000.service.stream;

import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.cache.Cache;
import androidx.media3.datasource.cache.CacheSpan;
import androidx.media3.datasource.cache.ContentMetadata;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.NavigableSet;
import java.util.TreeMap;

/** What the stream cache holds for one {@link Rendition} of a track. */
@OptIn(markerClass = UnstableApi.class)
public final class TrackStore {
    private final Cache cache;
    private final Rendition rendition;

    public TrackStore(Cache cache, Rendition rendition) {
        this.cache = cache;
        this.rendition = rendition;
    }

    public Rendition rendition() {
        return rendition;
    }

    /** Key whose bytes make up the whole track: the byte stream, or the segment starting at 0. */
    public String fullKey() {
        return rendition.isTimeAddressable() ? rendition.segmentKey(0) : rendition.cacheKey;
    }

    /** Length of a resource once the server finished sending it, else {@link C#LENGTH_UNSET}. */
    public long contentLength(String key) {
        return ContentMetadata.getContentLength(cache.getContentMetadata(key));
    }

    public boolean isComplete(String key) {
        long length = contentLength(key);
        return length > 0 && cache.isCached(key, 0, length);
    }

    /** Whether the whole track is cached and can be exported. */
    public boolean isComplete() {
        return isComplete(fullKey());
    }

    /** Bytes of the whole track that are cached. */
    public long cachedBytes() {
        return cache.getCachedBytes(fullKey(), 0, Long.MAX_VALUE);
    }

    /** Start seconds of all cached segments, mapped to whether each is complete. */
    public TreeMap<Integer, Boolean> segments() {
        TreeMap<Integer, Boolean> segments = new TreeMap<>();
        if (!rendition.isTimeAddressable()) return segments;
        for (String key : cache.getKeys()) {
            int start = rendition.segmentStart(key);
            if (start >= 0) segments.put(start, isComplete(key));
        }
        return segments;
    }

    /**
     * Segment to play {@code timeUs} from: the latest complete segment that starts at or before it,
     * otherwise a new segment at the whole second.
     */
    public int segmentStartFor(long timeUs) {
        int second = (int) Math.max(0, timeUs / C.MICROS_PER_SECOND);
        Integer best = null;
        for (java.util.Map.Entry<Integer, Boolean> segment : segments().headMap(second, true).entrySet()) {
            if (segment.getValue()) best = segment.getKey();
        }
        return best != null ? best : second;
    }

    /** Drops segments that were cut short; they can never be continued. */
    public void removeIncompleteSegments(int keepStart) {
        for (java.util.Map.Entry<Integer, Boolean> segment : segments().entrySet()) {
            if (!segment.getValue() && segment.getKey() != keepStart) {
                removeQuietly(rendition.segmentKey(segment.getKey()));
            }
        }
    }

    public void removeSegment(int start) {
        removeQuietly(rendition.segmentKey(start));
    }

    /** Removes everything cached for this rendition. */
    public void removeAll() {
        if (rendition.isTimeAddressable()) {
            for (int start : segments().keySet()) removeQuietly(rendition.segmentKey(start));
        } else {
            removeQuietly(rendition.cacheKey);
        }
    }

    /**
     * Available time ranges in milliseconds, merged and sorted, for the progress bar.
     *
     * @param durationMs track duration; byte positions map proportionally onto it
     */
    public List<long[]> availableRanges(long durationMs) {
        List<long[]> ranges = new ArrayList<>();
        if (durationMs <= 0) return ranges;
        if (rendition.isTimeAddressable()) {
            long bytesPerSecond = rendition.bytesPerSecond();
            for (java.util.Map.Entry<Integer, Boolean> segment : segments().entrySet()) {
                String key = rendition.segmentKey(segment.getKey());
                long startMs = segment.getKey() * 1000L;
                long endMs;
                if (segment.getValue()) {
                    endMs = durationMs;
                } else if (bytesPerSecond > 0) {
                    long contiguous = Math.max(0, cache.getCachedLength(key, 0, Long.MAX_VALUE));
                    endMs = startMs + contiguous * 1000 / bytesPerSecond;
                } else {
                    continue;
                }
                ranges.add(new long[] {startMs, Math.min(durationMs, endMs)});
            }
        } else {
            long length = contentLength(rendition.cacheKey);
            if (length <= 0) return ranges;
            NavigableSet<CacheSpan> spans = cache.getCachedSpans(rendition.cacheKey);
            for (CacheSpan span : spans) {
                ranges.add(new long[] {span.position * durationMs / length,
                        Math.min(durationMs, (span.position + span.length) * durationMs / length)});
            }
        }
        return merge(ranges);
    }

    /** Copies the whole cached track to {@code target}. */
    public void exportTo(File target) throws IOException {
        String key = fullKey();
        long length = contentLength(key);
        if (length <= 0 || !cache.isCached(key, 0, length)) {
            throw new IOException("Track is not completely cached: " + rendition);
        }
        long position = 0;
        byte[] buffer = new byte[64 * 1024];
        try (OutputStream out = new FileOutputStream(target)) {
            for (CacheSpan span : cache.getCachedSpans(key)) {
                if (span.position > position || span.file == null) {
                    throw new IOException("Cached track has a gap at " + position);
                }
                long skip = position - span.position;
                long left = span.position + span.length - position;
                if (left <= 0) continue;
                try (InputStream in = new FileInputStream(span.file)) {
                    long skipped = 0;
                    while (skipped < skip) {
                        long n = in.skip(skip - skipped);
                        if (n <= 0) throw new IOException("Short cache file " + span.file);
                        skipped += n;
                    }
                    while (left > 0) {
                        int read = in.read(buffer, 0, (int) Math.min(buffer.length, left));
                        if (read == -1) throw new IOException("Short cache file " + span.file);
                        out.write(buffer, 0, read);
                        left -= read;
                        position += read;
                    }
                }
            }
        }
        if (position != length) throw new IOException("Exported " + position + " of " + length + " bytes");
    }

    private void removeQuietly(String key) {
        try {
            cache.removeResource(key);
        } catch (RuntimeException ignored) {
            // A span still being written is removed once its writer releases it.
        }
    }

    static List<long[]> merge(List<long[]> ranges) {
        ranges.sort((a, b) -> Long.compare(a[0], b[0]));
        List<long[]> merged = new ArrayList<>();
        for (long[] range : ranges) {
            if (range[1] <= range[0]) continue;
            long[] last = merged.isEmpty() ? null : merged.get(merged.size() - 1);
            // Bridge rounding gaps of up to half a second.
            if (last != null && range[0] <= last[1] + 500) {
                last[1] = Math.max(last[1], range[1]);
            } else {
                merged.add(new long[] {range[0], range[1]});
            }
        }
        return merged;
    }
}
