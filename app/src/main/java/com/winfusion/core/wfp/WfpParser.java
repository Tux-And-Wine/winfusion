package com.winfusion.core.wfp;

import static com.winfusion.core.wfp.Wfp.VERSION_1;
import static com.winfusion.core.wfp.Wfp.VERSION_2;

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
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

public final class WfpParser {

    private static final String Type = "type";
    private static final String SchemaVersion = "schemaVersion";
    private static final String Name = "name";
    private static final String Author = "author";
    private static final String Comment = "comment";
    private static final String PackageCopyright = "packageCopyright";
    private static final String PackageLicense = "packageLicense";
    private static final String LibraryCopyright = "libraryCopyright";
    private static final String LibraryLicense = "libraryLicense";
    private static final String Details = "details";
    private static final String Property = "property";

    private static final String VersionName = "versionName";
    private static final String VersionCode = "versionCode";
    private static final String Description = "description";
    private static final String FileList = "files";
    private static final String FileSource = "source";
    private static final String FileTarget = "target";
    private static final String FileMode = "mode";
    private static final String Hints = "hints";
    private static final String HintWine = "wine";
    private static final String HintWineBinPath = "binPath";
    private static final String HintWineLibPath = "libPath";
    private static final String HintDriver = "driver";
    private static final String HintDriverIcd = "icd";
    private static final String HintDriverEnv = "env";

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
    private static Wfp buildWfp(@Nullable Path path, @NonNull JsonObject json)
            throws BadWfpFormatException {

        int schemaVersion = json.get(SchemaVersion).getAsInt();

        try {
            if (schemaVersion == VERSION_1)
                return buildWfpVersion1(path, json);
            if (schemaVersion == VERSION_2)
                return buildWfpVersion2(path, json);
        } catch (RuntimeException e) {
            throw new BadWfpFormatException(e);
        }

        throw new BadWfpFormatException("Unsupported schemaVersion: " + schemaVersion);
    }

    @NonNull
    private static Wfp buildWfpVersion1(@Nullable Path path, @NonNull JsonObject json) {
        return parseBase(path, json, VERSION_1);
    }

    @NonNull
    private static Wfp buildWfpVersion2(@Nullable Path path, @NonNull JsonObject json) {
        Wfp wfp = parseBase(path, json, VERSION_2);

        if (json.has(VersionName))
            wfp.setVersionName(json.get(VersionName).getAsString());
        else
            wfp.setVersionName(wfp.getName());

        if (json.has(VersionCode))
            wfp.setVersionCode(json.get(VersionCode).getAsInt());

        if (json.has(Description))
            wfp.setDescription(json.get(Description).getAsString());

        if (json.has(FileList))
            wfp.setFiles(parseFiles(json.getAsJsonArray(FileList)));

        if (json.has(Hints))
            wfp.setHints(parseHints(json.getAsJsonObject(Hints)));

        return wfp;
    }

    @NonNull
    private static Wfp parseBase(@Nullable Path path, @NonNull JsonObject json, int schemaVersion) {
        Wfp wfp = new Wfp();
        wfp.setWfpHome(path == null ? null : path.getParent().toAbsolutePath().toString());
        wfp.setWfpType(WfpType.fromId(json.get(Type).getAsString()));
        wfp.setSchemaVersion(schemaVersion);
        wfp.setName(json.get(Name).getAsString());
        wfp.setAuthor(json.get(Author).getAsString());
        wfp.setPackageCopyright(json.get(PackageCopyright).getAsString());
        wfp.setPackageLicense(json.get(PackageLicense).getAsString());
        wfp.setLibraryCopyright(json.get(LibraryCopyright).getAsString());
        wfp.setLibraryLicense(json.get(LibraryLicense).getAsString());
        wfp.setDetails(json.get(Details).getAsString());

        String commentStr;
        JsonElement commentElement = json.get(Comment);
        if (commentElement.isJsonPrimitive()) {
            commentStr = commentElement.getAsString();
        } else {
            Locale locale = Locale.getDefault();
            // FIXME: implement for more locales
            if (Objects.equals("zh", locale.getLanguage()))
                commentStr = commentElement.getAsJsonObject().get("zh_cn").getAsString();
            else
                commentStr = commentElement.getAsJsonObject().get("en_us").getAsString();
        }
        wfp.setComment(commentStr);

        TreeMap<String, String> map = new TreeMap<>();
        Map<String, JsonElement> jsonMap = json.get(Property).getAsJsonObject().asMap();
        for (Map.Entry<String, JsonElement> entry : jsonMap.entrySet())
            map.put(entry.getKey(), entry.getValue().getAsString());
        wfp.setProperty(map);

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

    @NonNull
    private static Wfp.WfpHints parseHints(@NonNull JsonObject json) {
        Wfp.WfpHints hints = new Wfp.WfpHints();

        JsonElement wineElement = json.get(HintWine);
        if (wineElement != null && wineElement.isJsonObject()) {
            JsonObject wine = wineElement.getAsJsonObject();
            if (wine.has(HintWineBinPath))
                hints.setWineBinPath(wine.get(HintWineBinPath).getAsString());
            if (wine.has(HintWineLibPath))
                hints.setWineLibPath(wine.get(HintWineLibPath).getAsString());
        }

        JsonElement driverElement = json.get(HintDriver);
        if (driverElement != null && driverElement.isJsonObject()) {
            JsonObject driver = driverElement.getAsJsonObject();
            if (driver.has(HintDriverIcd))
                hints.setDriverIcd(driver.get(HintDriverIcd).getAsString());

            JsonElement envElement = driver.get(HintDriverEnv);
            if (envElement != null && envElement.isJsonObject()) {
                TreeMap<String, String> env = new TreeMap<>();
                Map<String, JsonElement> jsonMap = envElement.getAsJsonObject().asMap();
                for (Map.Entry<String, JsonElement> entry : jsonMap.entrySet())
                    env.put(entry.getKey(), entry.getValue().getAsString());
                hints.setDriverEnv(env);
            }
        }

        return hints;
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
