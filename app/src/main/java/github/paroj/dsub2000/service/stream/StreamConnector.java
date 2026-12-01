package github.paroj.dsub2000.service.stream;

import java.io.IOException;
import java.net.HttpURLConnection;

/** Opens the HTTP request for a {@link Rendition}; the music service implements it with its auth and TLS setup. */
public interface StreamConnector {
	/**
	 * Connects to the stream.
	 *
	 * @param bytePosition first byte to request for {@link Rendition.Kind#BYTES}, otherwise ignored
	 * @param startSeconds start time for {@link Rendition.Kind#TIME}, otherwise ignored
	 * @return a connection whose response code has been read
	 */
	HttpURLConnection connect(Rendition rendition, long bytePosition, int startSeconds) throws IOException;
}
