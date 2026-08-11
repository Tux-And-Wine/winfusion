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

    public interface OnProgressListener {
        void onProgress(long total, long current);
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
                                       @Nullable AtomicBoolean isCancelled) {
        HttpURLConnection connection = null;
        try {
            URL url = new URL(address);
            connection = (HttpURLConnection) url.openConnection();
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
                    if (isCancelled != null && isCancelled.get()) {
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
            if (connection != null)
                connection.disconnect();
        }
    }
}
