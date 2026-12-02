/*
	This file is part of ServerProxy.
	SocketProxy is free software: you can redistribute it and/or modify
	it under the terms of the GNU General Public License as published by
	the Free Software Foundation, either version 3 of the License, or
	(at your option) any later version.
	Subsonic is distributed in the hope that it will be useful,
	but WITHOUT ANY WARRANTY; without even the implied warranty of
	MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
	GNU General Public License for more details.
	You should have received a copy of the GNU General Public License
	along with Subsonic. If not, see <http://www.gnu.org/licenses/>.
	Copyright 2014 (C) Scott Jackson
*/

package github.paroj.serverproxy;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.net.SocketException;

import android.content.Context;
import android.util.Log;

public class FileProxy extends ServerProxy {
	private static final String TAG = FileProxy.class.getSimpleName();

	public FileProxy(Context context) {
		super(context);
	}

	protected ProxyTask getTask(Socket client) {
		return new StreamFileTask(client);
	}

	protected class StreamFileTask extends ProxyTask {
		File file;

		public StreamFileTask(Socket client) {
			super(client);
		}

		@Override
		public boolean processRequest() {
			if(!super.processRequest()) {
				return false;
			}

			Log.i(TAG, "Processing request for file " + path);
			file = new File(path);
			if (!file.exists()) {
				Log.e(TAG, "File " + path + " does not exist");
				return false;
			}

			if(cbSkip != 0 && cbSkip >= file.length()) {
				Log.w(TAG, "Requested position is beyond the end of the file");
				return false;
			}

			return true;
		}

		@Override
		public void run() {
			long fileSize = file.length();

			// Create HTTP header
			String headers;
			if(cbSkip == 0) {
				headers = "HTTP/1.0 200 OK\r\n";
			} else {
				headers = "HTTP/1.0 206 OK\r\n";
				headers += "Content-Range: bytes " + cbSkip + "-" + (fileSize - 1)
						+ "/" + fileSize + "\r\n";

				Log.i(TAG, "Streaming starts from: " + cbSkip);
			}

			String name = file.getPath();
			int index = name.lastIndexOf('.');
			String ext = "";
			if(index != -1) {
				ext = name.substring(index + 1).toLowerCase();
			}
			if("mp3".equals(ext)) {
				headers += "Content-Type: audio/mpeg\r\n";
			} else {
				headers += "Content-Type: application/octet-stream\r\n";
			}

			headers += "Content-Length: " + (fileSize - cbSkip) + "\r\n";
			headers += "Accept-Ranges: bytes \r\n";
			headers += "Connection: close\r\n";
			headers += "\r\n";
			Log.i(TAG, "Streaming fileSize: " + fileSize);

			FileInputStream input = null;
			OutputStream output = null;
			byte[] buff = new byte[64 * 1024];
			try {
				output = new BufferedOutputStream(client.getOutputStream(), 32 * 1024);
				output.write(headers.getBytes());

				input = new FileInputStream(file);
				long toSkip = cbSkip;
				while (toSkip > 0) {
					long skipped = input.skip(toSkip);
					if (skipped <= 0) break;
					toSkip -= skipped;
				}
				int cbRead;
				while (isRunning && !client.isClosed() && (cbRead = input.read(buff)) != -1) {
					output.write(buff, 0, cbRead);
				}
				output.flush();
			}
			catch (SocketException socketException) {
				Log.e(TAG, "SocketException() thrown, proxy client has probably closed. This can exit harmlessly");
			}
			catch (Exception e) {
				Log.e(TAG, "Exception thrown from streaming task:");
				Log.e(TAG, e.getClass().getName() + " : " + e.getLocalizedMessage());
			}

			// Cleanup
			try {
				if (output != null) {
					output.close();
				}
				if(input != null) {
					input.close();
				}
				client.close();
			}
			catch (IOException e) {
				Log.e(TAG, "IOException while cleaning up streaming task:");
				Log.e(TAG, e.getClass().getName() + " : " + e.getLocalizedMessage());
			}
		}
	}
}
