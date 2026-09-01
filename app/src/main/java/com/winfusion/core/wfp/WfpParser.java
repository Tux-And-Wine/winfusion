package com.winfusion.core.wfp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.nio.file.Path;

public final class WfpParser {

    private static final String Type = "type";
    private static final String Name = "name";
    private static final String Arch = "arch";
    private static final String By = "by";
    private static final String Url = "url";
    private static final String Details = "details";

    @NonNull
    public static Wfp parse(@NonNull Path profilePath) throws IOException, BadWfpFormatException {
        try (InputStream stream = Files.newInputStream(profilePath)) {
            return parse(profilePath, stream);
        }
    }

    @NonNull
    public static Wfp parse(@NonNull InputStream inputStream) throws IOException, BadWfpFormatException {
        return parse(null, inputStream);
    }

    @NonNull
    private static Wfp parse(@Nullable Path profilePath, @NonNull InputStream inputStream)
            throws IOException, BadWfpFormatException {

        JsonObject json;
        try (InputStreamReader reader = new InputStreamReader(inputStream)) {
            json = JsonParser.parseReader(reader).getAsJsonObject();
        } catch (RuntimeException e) {
            throw new BadWfpFormatException(e);
        }

        return buildWfp(profilePath, json);
    }

    @NonNull
    private static Wfp buildWfp(@Nullable Path path, @NonNull JsonObject json) {
        Wfp wfp = new Wfp();
        wfp.setWfpHome(path == null ? null : path.getParent().toAbsolutePath().toString());
        wfp.setWfpType(WfpType.fromId(json.get(Type).getAsString()));
        wfp.setName(json.get(Name).getAsString());
        wfp.setArch(json.has(Arch) ? json.get(Arch).getAsString() : null);
        wfp.setBy(json.has(By) ? json.get(By).getAsString() : null);
        wfp.setUrl(json.has(Url) ? json.get(Url).getAsString() : null);
        wfp.setDetails(json.has(Details) ? json.get(Details).getAsString() : null);

        return wfp;
    }

    public static class BadWfpFormatException extends Exception {

        public BadWfpFormatException(String message) {
            super(message);
        }

        public BadWfpFormatException(Throwable cause) {
            super(cause);
        }
    }
}
