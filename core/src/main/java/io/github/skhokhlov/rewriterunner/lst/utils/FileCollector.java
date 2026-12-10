package io.github.skhokhlov.rewriterunner.lst.utils;

import io.github.skhokhlov.rewriterunner.Unchecked;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Walks a project tree and buckets collected files by extension key.
 *
 * <p>Applies excluded-directory filtering, glob-pattern exclusions, and Dockerfile name-based
 * detection on top of the regular extension matching.
 *
 * <p>Internal API: not part of the supported library surface.
 */
public final class FileCollector {
    public static final String PLAIN_TEXT = ".plaintext";
    public static final int PLAIN_TEXT_SIZE_THRESHOLD_MB = 10;

    private static final long BYTES_PER_MB = 1024L * 1024L;

    public static final Set<String> DEFAULT_EXTENSIONS =
            Collections.unmodifiableSet(
                    new LinkedHashSet<>(
                            List.of(
                                    ".java",
                                    ".kt",
                                    ".kts",
                                    ".groovy",
                                    ".gradle",
                                    ".yaml",
                                    ".yml",
                                    ".json",
                                    ".xml",
                                    ".properties",
                                    ".toml",
                                    ".hcl",
                                    ".tf",
                                    ".tfvars",
                                    ".proto",
                                    ".dockerfile",
                                    ".containerfile")));

    public static final Set<String> DEFAULT_EXCLUDED_DIRS =
            Collections.unmodifiableSet(
                    new LinkedHashSet<>(
                            List.of(
                                    ".git",
                                    "build",
                                    "target",
                                    "node_modules",
                                    ".gradle",
                                    ".idea",
                                    "out",
                                    "dist")));

    // NOTE(java-port): never read, exactly as in the Kotlin source; kept for constructor parity.
    private final Set<String> defaultExtensions;

    private final Set<String> excludedDirNames;

    public FileCollector() {
        this(DEFAULT_EXTENSIONS, DEFAULT_EXCLUDED_DIRS);
    }

    public FileCollector(Set<String> defaultExtensions, Set<String> excludedDirNames) {
        this.defaultExtensions = defaultExtensions;
        this.excludedDirNames = excludedDirNames;
    }

    /** {@link #collectFiles(Path, Set, List, List)} with no plain-text masks. */
    public Map<String, List<Path>> collectFiles(
            Path projectDir, Set<String> effectiveExtensions, List<String> excludeGlobs) {
        return collectFiles(projectDir, effectiveExtensions, excludeGlobs, List.of());
    }

    /**
     * Collects all files under {@code projectDir} that match {@code effectiveExtensions}, grouped
     * by extension key. Dockerfile-like filenames (e.g. {@code Dockerfile}, {@code Dockerfile.dev})
     * are bucketed under {@code .dockerfile} when that extension is active.
     */
    public Map<String, List<Path>> collectFiles(
            Path projectDir,
            Set<String> effectiveExtensions,
            List<String> excludeGlobs,
            List<String> plainTextMasks) {
        List<PathMatcher> matchers = exactGlobMatchers(excludeGlobs);
        List<PathMatcher> plainTextMatchers = plainTextGlobMatchers(plainTextMasks);
        boolean matchDockerByName = effectiveExtensions.contains(".dockerfile");

        Map<String, List<Path>> result = new LinkedHashMap<>();

        try (Stream<Path> stream = Files.walk(projectDir)) {
            stream.forEach(path -> {
                Path relative = projectDir.relativize(path);

                boolean inExcludedDir = false;
                for (Path part : relative) {
                    if (excludedDirNames.contains(name(part))) {
                        inExcludedDir = true;
                        break;
                    }
                }
                if (inExcludedDir) {
                    return;
                }

                boolean matchedGlob = matchesAny(matchers, relative);
                if (matchedGlob) {
                    return;
                }

                if (!Files.isRegularFile(path)) {
                    return;
                }

                String ext = ("." + extension(path)).toLowerCase(Locale.ROOT);
                @Nullable String key;
                if (effectiveExtensions.contains(ext)) {
                    key = ext;
                } else if (matchDockerByName && isDockerfileName(path)) {
                    key = ".dockerfile";
                } else if (matchesAny(plainTextMatchers, relative) && isWithinPlainTextSize(path)) {
                    key = PLAIN_TEXT;
                } else {
                    key = null;
                }
                if (key == null) {
                    return;
                }
                result.computeIfAbsent(key, k -> new ArrayList<>()).add(path);
            });
        } catch (IOException e) {
            throw Unchecked.rethrow(e);
        }

        return result;
    }

    /**
     * Returns true for files that the DockerParser accepts by name convention: filenames starting
     * with {@code dockerfile} or {@code containerfile} (case-insensitive), e.g. {@code Dockerfile},
     * {@code Dockerfile.dev}, {@code Containerfile}.
     */
    private boolean isDockerfileName(Path path) {
        String name = name(path).toLowerCase(Locale.ROOT);
        return name.startsWith("dockerfile") || name.startsWith("containerfile");
    }

    private List<PathMatcher> exactGlobMatchers(List<String> globs) {
        List<PathMatcher> matchers = new ArrayList<>();
        for (String glob : globs) {
            matchers.add(FileSystems.getDefault().getPathMatcher("glob:" + glob));
        }
        return matchers;
    }

    private List<PathMatcher> plainTextGlobMatchers(List<String> globs) {
        List<PathMatcher> matchers = new ArrayList<>();
        for (String glob : globs) {
            matchers.add(FileSystems.getDefault().getPathMatcher("glob:" + glob));
            if (glob.startsWith("**/")) {
                matchers.add(
                        FileSystems.getDefault()
                                .getPathMatcher("glob:" + glob.substring("**/".length())));
            }
        }
        return matchers;
    }

    private boolean matchesAny(List<PathMatcher> matchers, Path relative) {
        for (PathMatcher matcher : matchers) {
            if (matcher.matches(relative)) {
                return true;
            }
        }
        return false;
    }

    private boolean isWithinPlainTextSize(Path path) {
        try {
            return Files.size(path) <= PLAIN_TEXT_SIZE_THRESHOLD_MB * BYTES_PER_MB;
        } catch (Exception ignored) {
            return false;
        }
    }

    /** Kotlin's {@code Path.name}: the file name, or {@code ""} when the path has none. */
    private static String name(Path path) {
        Path fileName = path.getFileName();
        return fileName == null ? "" : fileName.toString();
    }

    /** Kotlin's {@code Path.extension}: the text after the last dot, or {@code ""} without one. */
    private static String extension(Path path) {
        Path fileName = path.getFileName();
        if (fileName == null) {
            return "";
        }
        String name = fileName.toString();
        int dot = name.lastIndexOf('.');
        return dot == -1 ? "" : name.substring(dot + 1);
    }
}
