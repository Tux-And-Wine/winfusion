package com.winfusion.core.wfp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public final class WfpParser {

    private static final String Type = "type";
    private static final String Name = "name";
    private static final String By = "by";
    private static final String Url = "url";
    private static final String Details = "details";
    private static final String FileList = "files";
    private static final String FileSource = "source";
    private static final String FileTarget = "target";
    private static final String FileMode = "mode";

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

    /**
     * 从已解析的 JSON 对象直接构建 Wfp，避免重新解压包内 info.json。
     */
    @NonNull
    public static Wfp parse(@NonNull JsonObject json) {
        return buildWfp(null, json);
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
        wfp.setBy(json.has(By) ? json.get(By).getAsString() : null);
        wfp.setUrl(json.has(Url) ? json.get(Url).getAsString() : null);
        wfp.setDetails(json.has(Details) ? json.get(Details).getAsString() : null);

        if (json.has(FileList))
            wfp.setFiles(parseFiles(json.getAsJsonArray(FileList)));

        return wfp;
    }

    @NonNull
    private static List<Wfp.WfpFile> parseFiles(@NonNull JsonArray array) {
        List<Wfp.WfpFile> files = new ArrayList<>();
        for (int i = 0; i < array.size(); i++) {
            JsonObject item = array.get(i).getAsJsonObject();
            String source = item.get(FileSource).getAsString();
            String target = item.get(FileTarget).getAsString();
            Wfp.WfpFile.Mode mode = Wfp.WfpFile.Mode.Copy;
            if (item.has(FileMode) && Objects.equals(item.get(FileMode).getAsString(), "symlink"))
                mode = Wfp.WfpFile.Mode.Symlink;
            files.add(new Wfp.WfpFile(source, target, mode));
        }
        return files;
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
