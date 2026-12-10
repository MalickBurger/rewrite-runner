package io.github.skhokhlov.rewriterunner.lst;

import io.github.skhokhlov.rewriterunner.RunnerLogger;

import org.jspecify.annotations.Nullable;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * Stage 4 of the LST classpath-resolution pipeline: assemble the best available classpath from
 * local caches, <b>without downloading anything</b>.
 *
 * <p><b>Why Stage 4?</b> Stage 1 ({@link ProjectBuildStage}) and Stage 2 ({@link
 * DependencyResolutionStage}) can both fail — for example, in completely offline environments, in
 * repositories with no network access, or when the build tool is not installed and the declared
 * dependencies cannot be downloaded by Maven Resolver. Stage 3 is the last-resort fallback: it
 * reuses JARs that are already cached locally from previous builds or downloads, requiring no
 * subprocess invocation and no network access.
 *
 * <p><b>How it works:</b> Given a list of {@code groupId:artifactId:version} coordinates (extracted
 * from the build descriptor by {@link
 * io.github.skhokhlov.rewriterunner.lst.utils.StaticBuildFileParser#parseMavenDependencies} /
 * {@link
 * io.github.skhokhlov.rewriterunner.lst.utils.StaticBuildFileParser#parseGradleDependenciesStatically}),
 * Stage 4 looks up each coordinate in local repository caches using the standard Maven path layout
 * ({@code <group>/<artifact>/<version>/<artifact>-<version>.jar}):
 *
 * <ol>
 *   <li>{@code ~/.m2/repository} — the global Maven local repository.
 *   <li>{@code <projectDir>/.m2/repository} — a project-local Maven repository.
 *   <li>{@code ~/.gradle/caches} — the Gradle dependency cache (module files store).
 *   <li>{@code <projectDir>/.gradle/caches} — a project-local Gradle cache, used when {@code
 *       gradle.user.home} is set to a directory inside the project tree.
 * </ol>
 *
 * <p><b>Impact of missing JARs:</b> When a coordinate is not found in any cache, the corresponding
 * types in source files will resolve to {@code JavaType.Unknown} during OpenRewrite's
 * type-attribution phase. This does <b>not</b> prevent parsing or recipe execution — recipes that
 * do not rely on type information for those specific types will still work correctly. Missing types
 * are reported as warnings in the log so users can identify which dependencies were unresolvable.
 *
 * <p><b>Note:</b> Stage 4 never downloads JARs. If dependencies are missing from all local caches,
 * run the project's normal build ({@code mvn package}, {@code gradle build}) first to populate the
 * caches, then re-run the tool.
 */
public class LocalRepositoryStage {
    private final Path projectDir;
    private final RunnerLogger logger;
    private final List<Path> m2Roots;
    private final List<Path> gradleCacheRoots;

    /**
     * Internal API: not part of the supported library surface.
     *
     * @param projectDir Root directory of the project, used to locate project-local cache roots
     *     ({@code .m2/repository}, {@code .gradle/caches}).
     */
    public LocalRepositoryStage(Path projectDir, RunnerLogger logger, Path userHome) {
        this.projectDir = projectDir;
        this.logger = logger;
        this.m2Roots =
                List.of(
                        userHome.resolve(".m2/repository"),
                        projectDir.resolve(".m2").resolve("repository"));
        this.gradleCacheRoots =
                List.of(
                        userHome.resolve(".gradle/caches"),
                        projectDir.resolve(".gradle").resolve("caches"));
    }

    /**
     * Uses the standard global and project-local Maven/Gradle cache roots.
     *
     * @param projectDir Root directory of the project, used to locate project-local cache roots
     *     ({@code .m2/repository}, {@code .gradle/caches}).
     */
    public LocalRepositoryStage(Path projectDir, RunnerLogger logger) {
        this(projectDir, logger, Paths.get(System.getProperty("user.home")));
    }

    public final RunnerLogger getLogger() {
        return logger;
    }

    /**
     * Locates JARs for the given Maven coordinates in local caches, returning all that can be found
     * without any network access.
     *
     * <p>Each coordinate is looked up first in {@code ~/.m2/repository} (and {@code
     * <projectDir>/.m2/repository}), then in {@code ~/.gradle/caches} (and {@code
     * <projectDir>/.gradle/caches}). Coordinates not found in any cache are logged as a single
     * warning listing all missing artifacts.
     *
     * @param declaredCoordinates List of {@code groupId:artifactId:version} strings to look up
     *     (typically the output of {@link
     *     io.github.skhokhlov.rewriterunner.lst.utils.StaticBuildFileParser#parseMavenDependencies}
     *     or {@link
     *     io.github.skhokhlov.rewriterunner.lst.utils.StaticBuildFileParser#parseGradleDependenciesStatically}).
     * @return Paths of locally cached JARs, one per successfully located coordinate. Coordinates
     *     with no local cache hit are omitted; their types will appear as {@code JavaType.Unknown}
     *     in the LST.
     */
    public List<Path> findAvailableJars(List<String> declaredCoordinates) {
        Set<Path> found = new LinkedHashSet<>();
        List<String> notFound = new ArrayList<>();

        for (String coord : declaredCoordinates) {
            if (parseCoord(coord) == null) {
                continue; // malformed — skip silently
            }
            Path jar = findInM2(coord);
            if (jar == null) {
                jar = findInGradleCache(coord);
            }
            if (jar != null) {
                found.add(jar);
            } else {
                notFound.add(coord);
            }
        }

        if (!notFound.isEmpty()) {
            logger.warn(
                    "Stage 3 — could not locate "
                            + notFound.size()
                            + " JAR(s) in local caches. "
                            + "Affected types will be JavaType.Unknown:\n  "
                            + String.join("\n  ", notFound));
        }

        logger.info("Stage 3 — using " + found.size() + " locally cached JAR(s)");
        return new ArrayList<>(found);
    }

    // ─── ~/.m2 + projectDir/.m2 ───────────────────────────────────────────────

    private @Nullable Path findInM2(String coordinate) {
        Coord coord = parseCoord(coordinate);
        if (coord == null) {
            return null;
        }
        String groupId = coord.groupId();
        String artifactId = coord.artifactId();
        String version = coord.version();
        for (Path root : m2Roots) {
            Path jar =
                    root.resolve(groupId.replace('.', '/'))
                            .resolve(artifactId)
                            .resolve(version)
                            .resolve(artifactId + "-" + version + ".jar");
            if (Files.exists(jar)) {
                return jar;
            }
        }
        return null;
    }

    // ─── ~/.gradle/caches + projectDir/.gradle/caches ────────────────────────

    private @Nullable Path findInGradleCache(String coordinate) {
        Coord coord = parseCoord(coordinate);
        if (coord == null) {
            return null;
        }
        String groupId = coord.groupId();
        String artifactId = coord.artifactId();
        String version = coord.version();
        for (Path root : gradleCacheRoots) {
            if (!Files.exists(root)) {
                continue;
            }
            // Walk modules-*/files-*/<groupId>/<artifactId>/<version>/**/*.jar
            File jarFile =
                    walkTopDownFirst(
                            root.toFile(),
                            8,
                            file ->
                                    file.isFile()
                                            && extension(file).equals("jar")
                                            && file.getName().startsWith(artifactId + "-" + version)
                                            && file.getPath().contains("/" + groupId + "/")
                                            && file.getPath().contains("/" + artifactId + "/"));
            Path jar = jarFile != null ? jarFile.toPath() : null;
            if (jar != null) {
                return jar;
            }
        }
        return null;
    }

    // NOTE(java-port): Kotlin's `File.walkTopDown().maxDepth(8).filter { }.firstOrNull()` is
    // reproduced with File.listFiles() instead of Files.walk: FileTreeWalk follows directory
    // symlinks (including a symlinked cache root) and silently skips directories it cannot list,
    // whereas Files.walk does not descend into a symlinked start directory and throws
    // UncheckedIOException on an unreadable one. The visit order is the same pre-order,
    // listing-order traversal, and the first match short-circuits the walk as before.
    private static @Nullable File walkTopDownFirst(
            File root, int maxDepth, Predicate<File> filter) {
        if (root.isDirectory()) {
            return walkDirectory(root, 1, maxDepth, filter);
        }
        if (root.isFile() && filter.test(root)) {
            return root;
        }
        return null;
    }

    private static @Nullable File walkDirectory(
            File dir, int depth, int maxDepth, Predicate<File> filter) {
        if (filter.test(dir)) {
            return dir;
        }
        File[] children = dir.listFiles();
        if (children == null) {
            return null;
        }
        for (File child : children) {
            if (child.isDirectory() && depth < maxDepth) {
                File match = walkDirectory(child, depth + 1, maxDepth, filter);
                if (match != null) {
                    return match;
                }
            } else if (filter.test(child)) {
                return child;
            }
        }
        return null;
    }

    // NOTE(java-port): Kotlin's File.extension — the text after the last '.', or "" without one.
    private static String extension(File file) {
        String name = file.getName();
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1);
    }

    // ─── Helpers ─────────────────────────────────────────────────────────────

    private record Coord(String groupId, String artifactId, String version) {}

    private @Nullable Coord parseCoord(String coordinate) {
        String[] parts = coordinate.split(Pattern.quote(":"), -1);
        if (parts.length < 3) {
            return null;
        }
        for (String part : parts) {
            if (part.isBlank()) {
                return null;
            }
        }
        return new Coord(parts[0], parts[1], parts[2]);
    }
}
