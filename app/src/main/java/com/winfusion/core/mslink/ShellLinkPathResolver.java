package com.winfusion.core.mslink;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winfusion.core.mslink.section.ByteData;
import com.winfusion.core.mslink.section.ExtraData;
import com.winfusion.core.mslink.section.LinkInfo;
import com.winfusion.core.mslink.section.StringData;
import com.winfusion.core.mslink.section.block.BaseExtraDataBlock;
import com.winfusion.core.mslink.section.block.EnvironmentVariableDataBlock;
import com.winfusion.core.mslink.section.block.IconEnvironmentDataBlock;

/**
 * Resolves human-usable target / working directory / icon paths from a parsed
 * {@link ShellLink}, preferring Unicode LinkInfo fields, then ANSI LinkInfo,
 * StringData, and finally EnvironmentVariable / IconEnvironment ExtraData.
 */
public final class ShellLinkPathResolver {

    private ShellLinkPathResolver() {
    }

    /**
     * Best-effort absolute or environment target path for launching the link.
     */
    @Nullable
    public static String resolveTargetPath(@NonNull ShellLink link) {
        LinkInfo info = link.getLinkInfo();
        if (info != null) {
            String path = joinPath(
                    firstNonEmpty(stringOf(info.getLocalBasePathUnicode()),
                            stringOf(info.getLocalBasePath())),
                    firstNonEmpty(stringOf(info.getCommonPathSuffixUnicode()),
                            stringOf(info.getCommonPathSuffix())));
            if (path != null && !path.isEmpty())
                return path;

            if (info.getCommonNetworkRelativeLink() != null) {
                String net = firstNonEmpty(
                        stringOf(info.getCommonNetworkRelativeLink().getNetNameUnicode()),
                        stringOf(info.getCommonNetworkRelativeLink().getNetName()));
                String suffix = firstNonEmpty(stringOf(info.getCommonPathSuffixUnicode()),
                        stringOf(info.getCommonPathSuffix()));
                path = joinPath(net, suffix);
                if (path != null && !path.isEmpty())
                    return path;
            }
        }

        StringData strings = link.getStringData();
        if (strings != null) {
            String relative = stringOf(strings.getRelativePath());
            if (relative != null && !relative.isEmpty())
                return relative;
        }

        EnvironmentVariableDataBlock env = findBlock(link, EnvironmentVariableDataBlock.class);
        if (env != null) {
            String target = env.getTarget();
            if (target != null && !target.isEmpty())
                return target;
        }

        return null;
    }

    @Nullable
    public static String resolveWorkingDirectory(@NonNull ShellLink link) {
        StringData strings = link.getStringData();
        if (strings != null) {
            String dir = stringOf(strings.getWorkingDir());
            if (dir != null && !dir.isEmpty())
                return dir;
        }
        return null;
    }

    @Nullable
    public static String resolveArguments(@NonNull ShellLink link) {
        StringData strings = link.getStringData();
        if (strings == null)
            return null;
        return stringOf(strings.getCommandLineArguments());
    }

    @Nullable
    public static String resolveName(@NonNull ShellLink link) {
        StringData strings = link.getStringData();
        if (strings == null)
            return null;
        return stringOf(strings.getNameString());
    }

    @Nullable
    public static String resolveIconLocation(@NonNull ShellLink link) {
        StringData strings = link.getStringData();
        if (strings != null) {
            String icon = stringOf(strings.getIconLocation());
            if (icon != null && !icon.isEmpty())
                return icon;
        }
        IconEnvironmentDataBlock iconEnv = findBlock(link, IconEnvironmentDataBlock.class);
        if (iconEnv != null)
            return iconEnv.getTarget();
        return null;
    }

    @Nullable
    public static <T extends BaseExtraDataBlock> T findBlock(@NonNull ShellLink link,
                                                             @NonNull Class<T> type) {
        ExtraData extra = link.getExtraData();
        if (extra == null)
            return null;
        for (BaseExtraDataBlock block : extra.getItemIDList()) {
            if (type.isInstance(block))
                return type.cast(block);
        }
        return null;
    }

    @Nullable
    private static String stringOf(@Nullable ByteData data) {
        if (data == null)
            return null;
        String value = data.toString();
        if (value == null)
            return null;
        // Trim trailing NULs sometimes left in fixed buffers.
        int end = value.indexOf('\0');
        if (end >= 0)
            value = value.substring(0, end);
        value = value.trim();
        return value.isEmpty() ? null : value;
    }

    @Nullable
    private static String firstNonEmpty(@Nullable String a, @Nullable String b) {
        if (a != null && !a.isEmpty())
            return a;
        if (b != null && !b.isEmpty())
            return b;
        return null;
    }

    @Nullable
    private static String joinPath(@Nullable String base, @Nullable String suffix) {
        if (base == null || base.isEmpty())
            return suffix;
        if (suffix == null || suffix.isEmpty())
            return base;
        if (base.endsWith("\\") || base.endsWith("/")
                || suffix.startsWith("\\") || suffix.startsWith("/"))
            return base + suffix;
        return base + "\\" + suffix;
    }
}
