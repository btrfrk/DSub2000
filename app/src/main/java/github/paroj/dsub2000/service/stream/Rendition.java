package github.paroj.dsub2000.service.stream;

import androidx.annotation.Nullable;

import java.util.Collections;
import java.util.List;

/**
 * One way of fetching a track from the server, chosen once per track.
 *
 * <p>{@link Kind#BYTES} streams are the original file (or a server-side cached transcode):
 * byte addressable through HTTP Range, cached under one key. {@link Kind#TIME} streams are
 * live transcodes: they can only be started at a whole second, and each start is a separate
 * segment cached under its own key ({@link #segmentKey(int)}).
 */
public final class Rendition {
	public enum Kind { BYTES, TIME }

	public final Kind kind;
	/** Cache key of the byte stream, or the prefix of the segment keys. */
	public final String cacheKey;
	/** REST method to call, e.g. {@code getTranscodeStream} or {@code stream}. */
	public final String method;
	public final List<String> parameterNames;
	public final List<Object> parameterValues;
	/** Query parameter carrying the start time in seconds, for {@link Kind#TIME}. */
	@Nullable public final String offsetParameter;
	/** Container of a {@link Kind#TIME} stream: "ogg", "mp3", "flac", ... */
	@Nullable public final String container;
	/** Stream bit rate in kbps, 0 if unknown. */
	public final int bitRateKbps;

	public Rendition(Kind kind, String cacheKey, String method, List<String> parameterNames,
			List<Object> parameterValues, @Nullable String offsetParameter, @Nullable String container,
			int bitRateKbps) {
		if (parameterNames.size() != parameterValues.size()) {
			throw new IllegalArgumentException("Parameter names and values differ in length");
		}
		this.kind = kind;
		this.cacheKey = cacheKey;
		this.method = method;
		this.parameterNames = Collections.unmodifiableList(parameterNames);
		this.parameterValues = Collections.unmodifiableList(parameterValues);
		this.offsetParameter = offsetParameter;
		this.container = container;
		this.bitRateKbps = bitRateKbps;
	}

	public boolean isTimeAddressable() {
		return kind == Kind.TIME;
	}

	/** Cache key of the time segment that starts at {@code startSeconds}. */
	public String segmentKey(int startSeconds) {
		return segmentKey(cacheKey, startSeconds);
	}

	static String segmentKey(String baseKey, int startSeconds) {
		return baseKey + "@" + startSeconds;
	}

	/** Start second of a segment key of this rendition, or -1 if the key belongs to something else. */
	public int segmentStart(String key) {
		String prefix = cacheKey + "@";
		if (!key.startsWith(prefix)) return -1;
		try {
			return Integer.parseInt(key.substring(prefix.length()));
		} catch (NumberFormatException e) {
			return -1;
		}
	}

	/** Expected bytes per second, or 0 when the bit rate is unknown. */
	public long bytesPerSecond() {
		return bitRateKbps * 1000L / 8;
	}

	@Override
	public String toString() {
		return "Rendition(" + kind + ", " + cacheKey + ", " + bitRateKbps + " kbps)";
	}
}
