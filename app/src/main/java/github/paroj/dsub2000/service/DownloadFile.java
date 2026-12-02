/*
 This file is part of Subsonic.

 Subsonic is free software: you can redistribute it and/or modify
 it under the terms of the GNU General Public License as published by
 the Free Software Foundation, either version 3 of the License, or
 (at your option) any later version.

 Subsonic is distributed in the hope that it will be useful,
 but WITHOUT ANY WARRANTY; without even the implied warranty of
 MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 GNU General Public License for more details.

 You should have received a copy of the GNU General Public License
 along with Subsonic.  If not, see <http://www.gnu.org/licenses/>.

 Copyright 2009 (C) Sindre Mehus
 */
package github.paroj.dsub2000.service;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.FileNotFoundException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;

import android.content.Context;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.PowerManager;
import android.util.Log;

import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.source.MediaSource;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import github.paroj.dsub2000.domain.InternetRadioStation;
import github.paroj.dsub2000.domain.MusicDirectory;
import github.paroj.dsub2000.util.Constants;
import github.paroj.dsub2000.util.SilentBackgroundTask;
import github.paroj.dsub2000.util.FileUtil;
import github.paroj.dsub2000.util.SongDBHandler;
import github.paroj.dsub2000.util.Util;
import github.paroj.dsub2000.util.CacheCleaner;
import github.paroj.dsub2000.service.stream.Rendition;
import github.paroj.dsub2000.service.stream.StreamCache;
import github.paroj.dsub2000.service.stream.StreamConnector;
import github.paroj.dsub2000.service.stream.StreamPlayback;
import github.paroj.dsub2000.service.stream.TrackStore;
import github.paroj.dsub2000.service.stream.TrackWriter;

@OptIn(markerClass = UnstableApi.class)
public class DownloadFile {
    private static final String TAG = DownloadFile.class.getSimpleName();
    private static final int MAX_FAILURES = 5;
    /** Stream downloads that failed in a row without receiving data; then playback gives up. */
    private static final int MAX_STREAM_FAILURES = 5;
    private volatile int streamFailures;
    private final Context context;
    private final MusicDirectory.Entry song;
    private final File partialFile;
    private final File completeFile;
    private final File saveFile;

    private final MediaStoreService mediaStoreService;
    private DownloadTask downloadTask;
    private boolean save;
	private boolean failedDownload = false;
    private int failed = 0;
    // Looking up the maximum bit rate asks the system for the active network, which is
    // too slow to repeat for every song while a large playlist is queued (issue #135).
    private static final int UNKNOWN_BITRATE = -1;
    private int bitRate = UNKNOWN_BITRATE;
	private boolean isPlaying = false;
	private boolean saveWhenDone = false;
	private Long contentLength = null;
	/** How this track is streamed; resolved on first use, see {@link #resolveRendition}. */
	@Nullable private volatile Rendition rendition;
	@Nullable private volatile TrackWriter writer;
	/** Where the next download starts: a byte, or the start second of a time segment. */
	private volatile long downloadStart = 0;
	/**
	 * A transcode segment that started after 0 was finished, or an adaptive downgrade finished:
	 * it shouldn't become a complete music-cache file, so no further download is needed until
	 * the player asks for more.
	 */
	private volatile boolean segmentDone = false;
	/** Whether playback's throughput cap forced a transcode below the user's quality setting. */
	private volatile boolean adaptiveDowngrade = false;
	private boolean rateLimit = false;

    public DownloadFile(Context context, MusicDirectory.Entry song, boolean save) {
        this(context, song, save, FileUtil.getSongFiles(context, song));
    }

    DownloadFile(Context context, MusicDirectory.Entry song, boolean save, FileUtil.SongFiles files) {
        this.context = context;
        this.song = song;
        this.save = save;
        saveFile = files.save();
        partialFile = files.partial();
        completeFile = files.complete();
        mediaStoreService = new MediaStoreService(context);
    }

    public MusicDirectory.Entry getSong() {
        return song;
    }
	public boolean isSong() {
		return song.isSong();
	}

	public Context getContext() {
		return context;
	}

    /**
     * Returns the effective bit rate.
     */
    public int getBitRate() {
		if(bitRate == UNKNOWN_BITRATE) {
			bitRate = getActualBitrate();
		}
        if (bitRate > 0) {
            return bitRate;
        }
        return song.getBitRate() == null ? 160 : song.getBitRate();
    }
	private int getActualBitrate() {
		int br = song.isVideo() ? Util.getMaxVideoBitrate(context) : Util.getMaxBitrate(context);
		if(br == 0 && song.getTranscodedSuffix() != null && "mp3".equals(song.getTranscodedSuffix().toLowerCase())) {
			if(song.getBitRate() != null) {
				br = Math.min(320, song.getBitRate());
			} else {
				br = 320;
			}
		} else if(song.getSuffix() != null && (song.getTranscodedSuffix() == null || song.getSuffix().equals(song.getTranscodedSuffix()))) {
			// If just downsampling, don't try to upsample (ie: 128 kpbs -> 192 kpbs)
			if(song.getBitRate() != null && (br == 0 || br > song.getBitRate())) {
				br = song.getBitRate();
			}
		}

		return br;
	}
	
	/** Bytes of the track available locally: the complete file, or what the stream cache holds. */
	public long getCurrentSize() {
		File file = getCompleteFile();
		if(file.exists()) {
			return file.length();
		}
		Rendition current = rendition;
		return current == null ? 0L : new TrackStore(StreamCache.get(context).cache, current).cachedBytes();
	}

	public long getEstimatedSize() {
		if(contentLength != null) {
			return contentLength;
		}

		File file = getCompleteFile();
		Rendition current = rendition;
		if(file.exists()) {
			return file.length();
		}
		if(current != null) {
			TrackStore store = new TrackStore(StreamCache.get(context).cache, current);
			long length = store.contentLength(store.fullKey());
			if(length > 0) {
				return length;
			}
		}
		if(song.getDuration() == null) {
			return 0;
		} else {
			int br = ((current != null && current.bitRateKbps > 0 ? current.bitRateKbps : getBitRate()) * 1000) / 8;
			int duration = song.getDuration();
			return br * duration;
		}
	}

    public synchronized void download() {
    	download(false);
    }
    /**
     * Starts downloading in the background.
     *
     * @param highPerformanceWifi whether this download is backing active playback and should
     *                            prevent Wi-Fi power saving while it runs. Background caching
     *                            and sync downloads do not need a high-performance lock.
     */
    public synchronized void download(boolean highPerformanceWifi) {
		if (downloadTask != null && downloadTask.isRunning() && !downloadTask.isCancelled()) {
			return;
		}
    	rateLimit = false;
        failedDownload = false;
        downloadTask = new DownloadTask(context, highPerformanceWifi);
        downloadTask.execute();
    }
    public synchronized void downloadNow(MusicService musicService) {
    	rateLimit = true;
        failedDownload = false;
        downloadTask = new DownloadTask(context, false);
		downloadTask.setMusicService(musicService);
		try {
			downloadTask.doInBackground();
		} catch(InterruptedException e) {
			// This should never be reached
		}
    }
    /** Runs on the download thread, never on the caller's thread: it touches the database and the filesystem. */
    private void prepareDownload() {
		SongDBHandler.getHandler(context).addSong(this);  // Add every locally available
		// song to db so we can use their serverId for offline scrobbling
    	FileUtil.createDirectoryForParent(saveFile);
		if(bitRate == UNKNOWN_BITRATE) {
			bitRate = getActualBitrate();
		}
    }

    public synchronized void cancelDownload() {
        if (downloadTask != null) {
            downloadTask.cancel();
        }
		TrackWriter current = writer;
		if (current != null) {
			current.cancel();
		}
    }

	/** Restarts the download at {@code start} (a byte, or a segment's start second). */
	public synchronized void restartDownloadAt(long start, boolean highPerformanceWifi) {
		downloadStart = start;
		segmentDone = false;
		failedDownload = false;
		cancelDownload();
		downloadTask = null;
		download(highPerformanceWifi);
	}

	/**
	 * Whether a download into the stream cache is under way, from preparing it to the writer
	 * finishing. Counted, because a restarted task overlaps the one it replaces.
	 */
	public boolean isWriting() {
		return activeStreamDownloads.get() > 0;
	}
	private final java.util.concurrent.atomic.AtomicInteger activeStreamDownloads =
			new java.util.concurrent.atomic.AtomicInteger();

	/** Whether the running writer already serves the data at {@code start} (byte or segment second). */
	public boolean isWritingFrom(long start) {
		TrackWriter current = writer;
		Rendition known = rendition;
		if (current == null || known == null) return false;
		return known.isTimeAddressable() ? current.covers(known.segmentKey((int) start), 0)
				: current.covers(known.cacheKey, start);
	}

	/** Whether the download thread should work on this track. */
	public boolean needsDownload() {
		return !isWorkDone() && !segmentDone;
	}

	/** How the track is streamed, once known. */
	@Nullable
	public Rendition getRendition() {
		return rendition;
	}

	/**
	 * Asks the server how to stream this track (original or transcode, at what bit rate),
	 * once per track. Makes a network request; call off the main thread.
	 */
	public Rendition resolveRendition(MusicService musicService, boolean forPlayback) throws Exception {
		Rendition current = rendition;
		if (current != null) return current;
		synchronized (renditionLock) {
			if (rendition == null) {
				// Playback adapts to the network; pins and syncs keep the user's quality setting.
				int setting = Util.getMaxBitrate(context);
				int cap = forPlayback ? StreamQuality.maxBitrate(context) : setting;
				Rendition chosen = musicService.getRendition(context, song, cap);
				adaptiveDowngrade = forPlayback && chosen.isTimeAddressable()
						&& cap > 0 && (setting == 0 || cap < setting);
				rendition = chosen;
				Log.i(TAG, "Streaming " + song.getTitle() + " as " + rendition);
			}
			return rendition;
		}
	}
	private final Object renditionLock = new Object();

	/** Whether the player can start this track now: it is complete or its stream is known. */
	public boolean isPlayable() {
		return isStream() || isCompleteFileAvailable() || rendition != null;
	}

	/**
	 * The player's source for a track that is not complete: it reads the stream cache and has
	 * the download moved to wherever it misses data.
	 */
	MediaSource createStreamSource(MediaItem item) {
		Rendition current = rendition;
		if (current == null) throw new IllegalStateException("Stream of " + song + " not resolved");
		Integer seconds = song.getDuration();
		long durationUs = seconds == null || seconds <= 0 ? C.TIME_UNSET : seconds * C.MICROS_PER_SECOND;
		MediaItem streamItem = item.buildUpon()
				.setUri(Uri.parse("subsonic-stream://" + Uri.encode(current.cacheKey))).build();
		return StreamPlayback.createMediaSource(StreamCache.get(context), current, streamItem, durationUs,
				this::requestData);
	}

	/** Called on the player's loading thread when it misses data; must not block. */
	private int requestData(String key, long position) {
		Rendition current = rendition;
		if (current == null || isFailedMax() || streamFailures >= MAX_STREAM_FAILURES) {
			return StreamPlayback.Kicker.UNAVAILABLE;
		}
		TrackWriter active = writer;
		if (active != null && active.covers(key, position)) return StreamPlayback.Kicker.WAIT;
		// A time segment can't be continued by a new download: its bytes would differ.
		if (current.isTimeAddressable() && position > 0) return StreamPlayback.Kicker.SEGMENT_LOST;
		DownloadService service = DownloadService.getInstance();
		if (service == null || !Util.isAllowedToDownload(context)) return StreamPlayback.Kicker.UNAVAILABLE;
		service.requestDownload(this, TrackWriter.startFor(current, key, position));
		return StreamPlayback.Kicker.WAIT;
	}

	/** Time ranges in milliseconds that can be played without waiting, for the progress bar. */
	public List<long[]> getAvailableRanges(long durationMs) {
		if (durationMs <= 0) return Collections.emptyList();
		if (isCompleteFileAvailable()) {
			List<long[]> all = new ArrayList<>();
			all.add(new long[] {0, durationMs});
			return all;
		}
		Rendition current = rendition;
		if (current == null) return Collections.emptyList();
		return new TrackStore(StreamCache.get(context).cache, current).availableRanges(durationMs);
	}

	/** A file holding the track's tags: the complete file, or the cached start of the stream. */
	@Nullable
	public File getTagFile() {
		if (isCompleteFileAvailable()) return getCompleteFile();
		Rendition current = rendition;
		return current == null ? null : new TrackStore(StreamCache.get(context).cache, current).headFile();
	}

	/** Drops this track's data from the stream cache. */
	public void removeStreamCache() {
		Rendition current = rendition;
		if (current != null) {
			new TrackStore(StreamCache.get(context).cache, current).removeAll();
		}
	}

    public File getCompleteFile() {
        if (saveFile.exists()) {
            return saveFile;
        }

        if (completeFile.exists()) {
            return completeFile;
        }

        return saveFile;
    }
	public File getSaveFile() {
		return saveFile;
	}

    public File getPartialFile() {
        return partialFile;
    }

    public boolean isSaved() {
        return saveFile.exists();
    }

    public synchronized boolean isCompleteFileAvailable() {
        return saveFile.exists() || completeFile.exists();
    }

    public synchronized boolean isWorkDone() {
        return saveFile.exists() || (completeFile.exists() && !save) || saveWhenDone;
    }

	public synchronized boolean isDownloading() {
        return downloadTask != null && downloadTask.isRunning();
    }

    public synchronized boolean isDownloadCancelled() {
        return downloadTask != null && downloadTask.isCancelled();
    }

    public boolean shouldSave() {
        return save;
    }

    public boolean isFailed() {
        return failedDownload;
    }
    public boolean isFailedMax() {
    	return failed > MAX_FAILURES;
    }

    public void delete() {
        cancelDownload();
        
        // Remove from mediaStore BEFORE deleting file since it calls getCompleteFile
		deleteFromStore();
		
		// Delete all possible versions of the file
		File parent = partialFile.getParentFile();
        Util.delete(partialFile);
        Util.delete(completeFile);
        Util.delete(saveFile);
		FileUtil.deleteEmptyDir(parent);
		removeStreamCache();
    }

    public void unpin() {
        if (saveFile.exists()) {
        	// Delete old store entry before renaming to pinned file
            saveFile.renameTo(completeFile);
			renameInStore(saveFile, completeFile);
        }
    }

    public boolean cleanup() {
        boolean ok = true;
        if (completeFile.exists() || saveFile.exists()) {
            ok = Util.delete(partialFile);
            removeStreamCache();
        }
        if (saveFile.exists()) {
            ok &= Util.delete(completeFile);
        }
        return ok;
    }

    // In support of LRU caching.
    public void updateModificationDate() {
        updateModificationDate(saveFile);
        updateModificationDate(partialFile);
        updateModificationDate(completeFile);
    }

    private void updateModificationDate(File file) {
        if (file.exists()) {
            boolean ok = file.setLastModified(System.currentTimeMillis());
            if (!ok) {
                Log.w(TAG, "Failed to set last-modified date on " + file);
            }
        }
    }
	
	public void setPlaying(boolean isPlaying) {
		try {
			if(saveWhenDone && !isPlaying) {
				promote(completeFile, saveFile);
				saveWhenDone = false;
			}
		} catch(IOException ex) {
			Log.w(TAG, "Failed to rename file for " + song, ex);
		}
		
		this.isPlaying = isPlaying;
	}
	/** Promotes a partial file a crashed older version left complete; see the lifecycle restore. */
	public void renamePartial() {
		try {
			promote(partialFile, completeFile);
		} catch(IOException ex) {
			Log.w(TAG, "Failed to rename file " + partialFile + " to " + completeFile, ex);
		}
	}
	
	private void deleteFromStore() {
		if(!Util.getPreferences(context).getBoolean(Constants.PREFERENCES_KEY_HIDE_MEDIA, false)) {
			try {
				mediaStoreService.deleteFromMediaStore(this);
			} catch (Exception e) {
				Log.w(TAG, "Failed to remove from store", e);
			}
		}
	}
	private void saveToStore() {
		if(!Util.getPreferences(context).getBoolean(Constants.PREFERENCES_KEY_HIDE_MEDIA, false)) {
			try {
				mediaStoreService.saveInMediaStore(this);
			} catch(Exception e) {
				Log.w(TAG, "Failed to save in media store", e);
			}
		}
	}
	private void renameInStore(File start, File end) {
		try {
			mediaStoreService.renameInMediaStore(start, end);
		} catch(Exception e) {
			Log.w(TAG, "Failed to rename in store", e);
		}
	}
	private void promote(File from, File to) throws IOException {
		if(from.equals(completeFile)) {
			Util.renameFile(from, to);
			renameInStore(from, to);
		} else {
			deleteFromStore();
			Util.renameFile(from, to);
			saveToStore();
		}
	}

	public boolean isStream() {
		return song != null && song instanceof InternetRadioStation;
	}
	public String getStream() {
		if(song != null && song instanceof InternetRadioStation) {
			InternetRadioStation station = (InternetRadioStation) song;
			return station.getStreamUrl();
		} else {
			return null;
		}
	}

    @Override
    public String toString() {
        return "DownloadFile (" + song + ")";
    }

	// Don't do this.  Causes infinite loop if two instances of same song
	/*@Override
	public boolean equals(Object o) {
		if (this == o) {
			return true;
		}
		if (o == null || getClass() != o.getClass()) {
			return false;
		}

		DownloadFile downloadFile = (DownloadFile) o;
		return Util.equals(this.getSong(), downloadFile.getSong());
	}*/

    private class DownloadTask extends SilentBackgroundTask<Void> {
		private MusicService musicService;
		final boolean highPerformanceWifi;

		public DownloadTask(Context context, boolean highPerformanceWifi) {
			super(context);
			this.highPerformanceWifi = highPerformanceWifi;
		}

        @Override
        public Void doInBackground() throws InterruptedException {
            PowerManager.WakeLock wakeLock = null;
			WifiManager.WifiLock wifiLock = null;
            try {
				prepareDownload();

                if (Util.isScreenLitOnDownload(context)) {
                    PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
                    wakeLock = pm.newWakeLock(PowerManager.SCREEN_DIM_WAKE_LOCK | PowerManager.ON_AFTER_RELEASE, toString());
                    wakeLock.acquire();
                }
				
				wifiLock = Util.createWifiLock(context, toString(), highPerformanceWifi);
				wifiLock.acquire();

                if (saveFile.exists()) {
                    Log.i(TAG, saveFile + " already exists. Skipping.");
                    checkDownloads();
                    return null;
                }
                if (completeFile.exists()) {
                    if (save) {
						if(isPlaying) {
							saveWhenDone = true;
						} else {
							promote(completeFile, saveFile);
						}
                    } else {
                        Log.i(TAG, completeFile + " already exists. Skipping.");
                    }
                    checkDownloads();
                    return null;
                }

				if(musicService == null) {
                	musicService = MusicServiceFactory.getMusicService(context);
				}

				if (song.isVideo()) {
					downloadWholeFile(musicService);
					promote(partialFile, save ? saveFile : completeFile);
				} else {
					downloadThroughStreamCache(musicService);
				}

            } catch(InterruptedException x) {
				throw x;
			} catch(FileNotFoundException x) {
				Util.delete(completeFile);
				Util.delete(saveFile);
				if(!isCancelled()) {
					failed = MAX_FAILURES + 1;
					failedDownload = true;
					Log.w(TAG, "Failed to download '" + song + "'.", x);
				}
			} catch(IOException x) {
				Util.delete(completeFile);
				Util.delete(saveFile);
				if(!isCancelled()) {
					failedDownload = true;
					Log.w(TAG, "Failed to download '" + song + "'.", x);
				}
			} catch (Exception x) {
                Util.delete(completeFile);
                Util.delete(saveFile);
                if (!isCancelled()) {
                	failed++;
                    failedDownload = true;
                    Log.w(TAG, "Failed to download '" + song + "'.", x);
                }
            } finally {
                if (wakeLock != null) {
                    wakeLock.release();
                    Log.i(TAG, "Released wake lock " + wakeLock);
                }
				if (wifiLock != null) {
					wifiLock.release();
				}
			}
			
			// Only run these if not interrupted, ie: cancelled
			DownloadService downloadService = DownloadService.getInstance();
			if(downloadService != null && !isCancelled()) {
				new CacheCleaner(context, downloadService).cleanSpace();
				checkDownloads();
			}

			return null;
        }
        
        /**
         * Downloads into the stream cache, from where the player reads, starting where it was
         * last asked to; a finished track is exported to the music cache.
         */
        private void downloadThroughStreamCache(MusicService musicService) throws Exception {
			activeStreamDownloads.incrementAndGet();
			try {
				writeStreamCache(musicService);
			} finally {
				activeStreamDownloads.decrementAndGet();
			}
        }

        private void writeStreamCache(MusicService musicService) throws Exception {
			Rendition current = resolveRendition(musicService, highPerformanceWifi);
			StreamCache streamCache = StreamCache.get(context);
			TrackStore store = new TrackStore(streamCache.cache, current);
			long start = downloadStart;
			TrackWriter previous = writer;
			if (previous != null && !previous.isFinished()) {
				// Let a canceled writer release the cache before this one starts on the same track.
				previous.cancel();
				if (!previous.awaitFinished(WRITER_HANDOVER_MS)) {
					Log.w(TAG, "Previous download of " + song + " didn't stop in time");
				}
			}
			if (isCancelled()) throw new InterruptedException("Canceled");
			if (!store.isComplete()) {
				StreamConnector connector = (r, bytePosition, startSeconds) -> {
					try {
						return musicService.openStream(context, r, bytePosition, startSeconds);
					} catch (IOException e) {
						throw e;
					} catch (Exception e) {
						throw new IOException(e);
					}
				};
				TrackWriter active = new TrackWriter(streamCache, current, connector, streamCache.bandwidthMeter,
						getBitRate(), start);
				synchronized (DownloadFile.this) {
					if (isCancelled()) throw new InterruptedException("Canceled");
					writer = active;
				}
				Log.i(TAG, "Downloading " + song + " from " + start + " (" + current + ")");
				try {
					active.run();
					streamFailures = 0;
				} catch (InterruptedException e) {
					if (isCancelled()) throw e;
					// Another task took over this track; this one just ends.
					Thread.interrupted();
					return;
				} catch (IOException e) {
					boolean gotData = active.transferredBytes() > 0;
					streamFailures = gotData ? 1 : streamFailures + 1;
					// Nothing at all came back: likely an error the server will repeat, which must
					// count towards giving up (sync adapters retry until then).
					if (!gotData) throw new Exception("Stream of " + song + " failed", e);
					throw e;
				}
			}
			if (!store.isComplete() || (!save && adaptiveDowngrade)) {
				// A seeked transcode, or one temporarily downgraded below the user's quality
				// setting for a slow network, stays in the stream cache instead of becoming a file.
				segmentDone = true;
				downloadStart = 0;
				return;
			}
			store.exportTo(partialFile);
			downloadAndSaveCoverArt(musicService);
			// The player reads the stream cache, so the file can be promoted while playing.
			promote(partialFile, save ? saveFile : completeFile);
			downloadStart = 0;
			// Background downloads and syncs aren't being played from the stream cache; drop their
			// spans right away so bulk downloads don't double-store or churn the LRU.
			DownloadService service = DownloadService.getInstance();
			if (service == null || !service.isPlaybackUsing(song)) {
				store.removeAll();
			}
        }

        private static final long WRITER_HANDOVER_MS = 30_000;

        /** Downloads the whole file in one request; used for videos, which aren't played here. */
        private void downloadWholeFile(MusicService musicService) throws Exception {
            InputStream in = null;
            FileOutputStream out = null;
            try {
				// Some devices seem to throw error on partial file which doesn't exist
				boolean compare;
				try {
					compare = (bitRate == 0) || (song.getDuration() == 0) || (partialFile.length() == 0) || (bitRate * song.getDuration() * 1000 / 8) > partialFile.length();
				} catch(Exception e) {
					compare = true;
				}
				if(compare) {
					// Attempt partial HTTP GET, appending to the file if it exists.
					HttpURLConnection connection = musicService.getDownloadInputStream(context, song, partialFile.length(), bitRate, DownloadTask.this);
					long contentLength = connection.getContentLength();
					if(contentLength > 0) {
						Log.i(TAG, "Content Length: " + contentLength);
						DownloadFile.this.contentLength = contentLength;
					}

					in = connection.getInputStream();
					boolean partial = connection.getResponseCode() == HttpURLConnection.HTTP_PARTIAL;
					if (partial) {
						Log.i(TAG, "Executed partial HTTP GET, skipping " + partialFile.length() + " bytes");
					}

					out = new FileOutputStream(partialFile, partial);
					long n = copy(in, out);
					Log.i(TAG, "Downloaded " + n + " bytes to " + partialFile);
					out.flush();
					out.close();

					if (isCancelled()) {
						throw new Exception("Download of '" + song + "' was cancelled");
					} else if(partialFile.length() == 0) {
						throw new Exception("Download of '" + song + "' failed.  File is 0 bytes long.");
					}

					downloadAndSaveCoverArt(musicService);
				}
            } finally {
                Util.close(in);
                Util.close(out);
            }
        }

        private void checkDownloads() {
        	DownloadService downloadService = DownloadService.getInstance();
        	if(downloadService != null) {
        		downloadService.checkDownloads();
        	}
        }

        @Override
        public String toString() {
            return "DownloadTask (" + song + ")";
        }

		public void setMusicService(MusicService musicService) {
			this.musicService = musicService;
		}

        private void downloadAndSaveCoverArt(MusicService musicService) throws Exception {
            try {
                if (song.getCoverArt() != null) {
					// Check if album art already exists, don't want to needlessly load into memory
					File coverArtFile = FileUtil.getAlbumArtFile(context, song);
					if(!coverArtFile.exists()) {
						musicService.getCoverArt(context, song, 0, null, null);
					}
					if(!coverArtFile.exists()) {
						return;
					}

					// Keep the art next to the downloaded songs for offline mode and MediaStore
					File albumArtFile = FileUtil.getOfflineAlbumArtFile(context, song);
					if(!albumArtFile.exists()) {
						FileUtil.copyFile(coverArtFile, albumArtFile);
					}

					// Servers with embedded art return a different image per song, which
					// cannot be represented by the single album art file above
					File songArtFile = FileUtil.getOfflineSongArtFile(context, saveFile);
					if(!songArtFile.exists()) {
						FileUtil.copyFile(coverArtFile, songArtFile);
					}
                }
            } catch (Exception x) {
                Log.e(TAG, "Failed to get cover art.", x);
            }
        }

        private long copy(final InputStream in, OutputStream out) throws IOException, InterruptedException {

            // Start a thread that will close the input stream if the task is
            // cancelled, thus causing the copy() method to return.
            new Thread("DownloadFile_copy") {
                @Override
                public void run() {
                    while (true) {
                        Util.sleepQuietly(3000L);
                        if (isCancelled()) {
                            Util.close(in);
                            return;
                        }
                        if (!isRunning()) {
                            return;
                        }
                    }
                }
            }.start();

            byte[] buffer = new byte[1024 * 16];
            long count = 0;
            int n;
            long lastLog = System.currentTimeMillis();

			boolean activeLimit = rateLimit;
            while (!isCancelled() && (n = in.read(buffer)) != -1) {
                out.write(buffer, 0, n);
                count += n;

                long now = System.currentTimeMillis();
                if (now - lastLog > 3000L) {  // Only every so often.
                    Log.i(TAG, "Downloaded " + Util.formatBytes(count) + " of " + song);
                    lastLog = now;
					
					// Re-establish every few seconds whether screen is on or not
					if(rateLimit) {
						PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
						if(pm.isScreenOn()) {
							activeLimit = true;
						} else {
							activeLimit = false;
						}
					}
                }
                
                // If screen is on and rateLimit is true, stop downloading from exhausting bandwidth
                if(activeLimit) {
                	Thread.sleep(10L);
                }
            }
            return count;
        }
    }
}
