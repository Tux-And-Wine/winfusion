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

    /**
     * 必字段缺失、类型不识别、名称不合法都抛 {@link BadWfpFormatException}。
     * <p>
     * 这里不能漏出 {@link RuntimeException}：调用方（{@code ContentManager#loadWfp}、
     * {@code Profile#isArm64ECWineVersion}）只捕获受检异常，裸 NPE 会一路穿到启动链上。
     * </p>
     */
    @NonNull
    private static Wfp buildWfp(@Nullable Path path, @NonNull JsonObject json)
            throws BadWfpFormatException {
        String typeId;
        String name;
        try {
            typeId = json.get(Type).getAsString();
            name = json.get(Name).getAsString();
        } catch (RuntimeException e) {
            throw new BadWfpFormatException("info.json requires both \"type\" and \"name\".", e);
        }

        WfpType type = WfpType.fromId(typeId);
        if (type == WfpType.Unknown)
            throw new BadWfpFormatException("Unknown wfp type: " + typeId);
        if (!isValidName(name))
            throw new BadWfpFormatException("Invalid wfp name: " + name);

        try {
            Wfp wfp = new Wfp();
            wfp.setWfpHome(path == null ? null : path.getParent().toAbsolutePath().toString());
            wfp.setWfpType(type);
            wfp.setName(name);
            wfp.setArch(json.has(Arch) ? json.get(Arch).getAsString() : null);
            wfp.setBy(json.has(By) ? json.get(By).getAsString() : null);
            wfp.setUrl(json.has(Url) ? json.get(Url).getAsString() : null);
            wfp.setDetails(json.has(Details) ? json.get(Details).getAsString() : null);
            return wfp;
        } catch (RuntimeException e) {
            // 可选字段存在但类型不是字符串（如 "details": 1）时 getAsString() 会抛
            throw new BadWfpFormatException(e);
        }
    }

    /**
     * name 会被直接用作目录名，禁止空串与路径分隔符，避免写到包目录之外。
     */
    private static boolean isValidName(@NonNull String name) {
        return !name.isEmpty()
                && !name.contains("/")
                && !name.contains("\\")
                && !name.contains("..");
    }

    public static class BadWfpFormatException extends Exception {

        public BadWfpFormatException(String message) {
            super(message);
        }

        public BadWfpFormatException(Throwable cause) {
            super(cause);
        }

        public BadWfpFormatException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
