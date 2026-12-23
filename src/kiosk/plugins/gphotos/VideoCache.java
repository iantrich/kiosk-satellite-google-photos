// SPDX-License-Identifier: Apache-2.0
package kiosk.plugins.gphotos;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Downloads the next videos ahead of time, on its own thread so photos never wait for them. A video that is not here
 * yet, or too large to keep, is streamed instead.
 */
final class VideoCache {
    /** Google's transcodes to try in turn: 720p and 360p H.264, which load far sooner than 1080p or the original. */
    static final String[] FORMATS = {"=m22", "=m18"};
    private static final int MAX_BYTES = 48 * 1024 * 1024;
    private static final int KEPT = 3;

    private final Http http = new Http.Default();
    private final Map<String, File> files = new LinkedHashMap<>();
    private ExecutorService downloads;

    /** Starts downloading the video at url, unless it is already here or on its way. */
    synchronized void want(String url) {
        if (files.containsKey(url)) return;
        files.put(url, null);
        if (downloads == null) {
            downloads = Executors.newSingleThreadExecutor(task -> {
                Thread thread = new Thread(task, "google-photos-videos");
                thread.setDaemon(true);
                return thread;
            });
        }
        downloads.execute(() -> download(url));
    }

    /** The downloaded file, or null. */
    synchronized File file(String url) { return files.get(url); }

    private void download(String url) {
        for (String format : FORMATS) {
            try {
                Http.Response response = http.request(url + format, null, MAX_BYTES);
                if (response.status != 200 || response.body.length == 0) continue;
                File file = File.createTempFile("album-video", ".mp4");
                file.deleteOnExit();
                try (OutputStream out = new FileOutputStream(file)) { out.write(response.body); }
                keep(url, file);
                return;
            } catch (IOException | RuntimeException | OutOfMemoryError failed) {
                // The next size may still work, and streaming is the last resort.
            }
        }
        synchronized (this) { files.remove(url); }
    }

    private synchronized void keep(String url, File file) {
        if (!files.containsKey(url)) {
            file.delete();
            return;
        }
        files.put(url, file);
        for (Iterator<File> oldest = files.values().iterator(); files.size() > KEPT && oldest.hasNext(); ) {
            File old = oldest.next();
            if (old == file) continue;
            if (old != null) old.delete();
            oldest.remove();
        }
    }

    synchronized void clear() {
        if (downloads != null) downloads.shutdownNow();
        downloads = null;
        http.abort();
        for (File file : files.values()) if (file != null) file.delete();
        files.clear();
    }
}
