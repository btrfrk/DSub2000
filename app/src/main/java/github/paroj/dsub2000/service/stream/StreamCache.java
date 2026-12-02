package github.paroj.dsub2000.service.stream;

import android.content.Context;

import androidx.annotation.OptIn;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.database.StandaloneDatabaseProvider;
import androidx.media3.datasource.cache.Cache;
import androidx.media3.datasource.cache.CacheEvictor;
import androidx.media3.datasource.cache.CacheSpan;
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor;
import androidx.media3.datasource.cache.SimpleCache;
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter;

import java.io.File;
import java.util.ArrayList;

/**
 * Process-wide cache for tracks that are still being downloaded.
 *
 * <p>It lives in the app's private cache directory, separate from the music cache, and is
 * bounded by its own LRU limit. Finished tracks are exported to the music cache as before.
 */
@OptIn(markerClass = UnstableApi.class)
public final class StreamCache {
    private static final long MAX_BYTES = 768L * 1024 * 1024;
    private static StreamCache instance;

    public final Cache cache;
    public final DefaultBandwidthMeter bandwidthMeter;
    private final Object spanMonitor = new Object();
    private long spanGeneration;

    StreamCache(Cache cache, DefaultBandwidthMeter bandwidthMeter) {
        this.cache = cache;
        this.bandwidthMeter = bandwidthMeter;
    }

    public static synchronized StreamCache get(Context context) {
        if (instance == null) {
            Context app = context.getApplicationContext();
            File dir = new File(app.getCacheDir(), "stream");
            NotifyingEvictor evictor = new NotifyingEvictor(new LeastRecentlyUsedCacheEvictor(MAX_BYTES));
            SimpleCache cache = new SimpleCache(dir, evictor, new StandaloneDatabaseProvider(app));
            instance = new StreamCache(cache, DefaultBandwidthMeter.getSingletonInstance(app));
            evictor.target = instance;
        }
        return instance;
    }

    /** For tests: wraps a cache built with a {@link NotifyingEvictor}. */
    public static StreamCache forTest(Cache cache, NotifyingEvictor evictor, DefaultBandwidthMeter meter) {
        StreamCache streamCache = new StreamCache(cache, meter);
        evictor.target = streamCache;
        return streamCache;
    }

    /** Evicts through a delegate and tells waiting readers about every committed span. */
    public static final class NotifyingEvictor implements CacheEvictor {
        private final CacheEvictor delegate;
        volatile StreamCache target;

        public NotifyingEvictor(CacheEvictor delegate) {
            this.delegate = delegate;
        }

        @Override
        public boolean requiresCacheSpanTouches() {
            return delegate.requiresCacheSpanTouches();
        }

        @Override
        public void onCacheInitialized() {
            delegate.onCacheInitialized();
        }

        @Override
        public void onStartFile(Cache cache, String key, long position, long length) {
            delegate.onStartFile(cache, key, position, length);
        }

        @Override
        public void onSpanAdded(Cache cache, CacheSpan span) {
            delegate.onSpanAdded(cache, span);
            StreamCache streamCache = target;
            if (streamCache != null) streamCache.onSpanAdded();
        }

        @Override
        public void onSpanRemoved(Cache cache, CacheSpan span) {
            delegate.onSpanRemoved(cache, span);
        }

        @Override
        public void onSpanTouched(Cache cache, CacheSpan oldSpan, CacheSpan newSpan) {
            delegate.onSpanTouched(cache, oldSpan, newSpan);
        }
    }

    /** Drops all cached streams and segments. Safe while the cache is open. */
    public void clear() {
        for (String key : new ArrayList<>(cache.getKeys())) {
            try {
                cache.removeResource(key);
            } catch (RuntimeException ignored) {
                // A span currently locked by a writer is skipped.
            }
        }
        TrackStore.clearEmptySegments();
    }

    /** Wakes readers waiting for data; called whenever a writer commits a span. */
    void onSpanAdded() {
        synchronized (spanMonitor) {
            spanGeneration++;
            spanMonitor.notifyAll();
        }
    }

    /**
     * Waits until {@code key} has data at {@code position}, a span is committed elsewhere, or
     * the timeout passes.
     */
    public void awaitData(String key, long position, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (true) {
            long seen;
            synchronized (spanMonitor) {
                seen = spanGeneration;
            }
            // Query the cache outside the monitor: the cache calls onSpanAdded() under its own lock.
            if (cache.getCachedLength(key, position, 1) > 0) return;
            synchronized (spanMonitor) {
                long left = deadline - System.currentTimeMillis();
                if (left <= 0) return;
                if (seen == spanGeneration) spanMonitor.wait(left);
            }
        }
    }
}
