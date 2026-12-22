package com.winfusion.core.wfp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;

public final class Downloader {

    private static final int CONNECT_TIMEOUT_MS = 15_000;
    private static final int READ_TIMEOUT_MS = 30_000;

    public interface OnProgressListener {
        void onProgress(long total, long current);
    }

    /**
     * 下载取消信号。取消时断开当前连接，让阻塞中的连接/读取立即结束。
     */
    public static final class Cancellation {

        private final AtomicBoolean cancelled = new AtomicBoolean();
        @Nullable
        private volatile HttpURLConnection connection;

        public void cancel() {
            cancelled.set(true);
            HttpURLConnection current = connection;
            if (current != null)
                current.disconnect();
        }

        public boolean isCancelled() {
            return cancelled.get();
        }

        private void attach(@NonNull HttpURLConnection value) {
            connection = value;
            if (cancelled.get())
                value.disconnect();
        }

        private void detach() {
            connection = null;
        }
    }

    public static boolean downloadString(@NonNull String address, @NonNull StringBuilder out) {
        HttpURLConnection connection = null;
        try {
            URL url = new URL(address);
            connection = (HttpURLConnection) url.openConnection();
            connection.connect();
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK)
                return false;

            try (InputStream input = connection.getInputStream();
                 BufferedReader reader = new BufferedReader(new InputStreamReader(input))) {
                String line;
                while ((line = reader.readLine()) != null)
                    out.append(line).append('\n');
            }
            return true;
        } catch (IOException e) {
            return false;
        } finally {
            if (connection != null)
                connection.disconnect();
        }
    }

    public static boolean downloadFile(@NonNull String address, @NonNull Path dest,
                                       @Nullable OnProgressListener listener,
                                       @Nullable Cancellation cancellation) {
        if (cancellation != null && cancellation.isCancelled())
            return false;
        HttpURLConnection connection = null;
        try {
            URL url = new URL(address);
            connection = (HttpURLConnection) url.openConnection();
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            if (cancellation != null)
                cancellation.attach(connection);
            connection.connect();
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK)
                return false;

            long fileLength = connection.getContentLength();
            Files.createDirectories(dest.getParent());
            try (InputStream input = connection.getInputStream();
                 OutputStream output = Files.newOutputStream(dest)) {
                byte[] buffer = new byte[8192];
                long total = 0;
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (cancellation != null && cancellation.isCancelled()) {
                        Files.deleteIfExists(dest);
                        return false;
                    }
                    output.write(buffer, 0, count);
                    total += count;
                    if (listener != null)
                        listener.onProgress(fileLength, total);
                }
            }
            return true;
        } catch (IOException e) {
            try {
                Files.deleteIfExists(dest);
            } catch (IOException ignored) {
            }
            return false;
        } finally {
            if (cancellation != null)
                cancellation.detach();
            if (connection != null)
                connection.disconnect();
        }
    }
}
