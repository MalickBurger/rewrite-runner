package io.github.skhokhlov.rewriterunner.lst.utils;

import io.github.skhokhlov.rewriterunner.RunnerLogger;
import io.github.skhokhlov.rewriterunner.Unchecked;
import io.github.skhokhlov.rewriterunner.config.DurationParser;

import org.jspecify.annotations.Nullable;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Subprocess seam shared by the classpath stages, the plugin strategies and the marker factory:
 * {@link #run} is the injectable function type, and the static members are the build-unit discovery
 * and wrapper-resolution helpers that lived beside it.
 *
 * <p>Internal API: not part of the supported library surface.
 */
@FunctionalInterface
public interface ProcessRunner {
    @Nullable Integer run(
            Path workDir,
            List<String> command,
            @Nullable StringBuilder captureStdout,
            Duration timeout,
            String timeoutName,
            RunnerLogger logger);

    long TIMEOUT_DRAIN_JOIN_MILLIS = 100L;

    int BUILD_UNIT_DISCOVERY_SUBDIR_DEPTH = 3;

    // walkFileTree visits the root at maxDepth=1, so add one to reach subdirectories at depth 3.
    int BUILD_UNIT_DISCOVERY_WALK_MAX_DEPTH = BUILD_UNIT_DISCOVERY_SUBDIR_DEPTH + 1;

    /**
     * Runs an external process in {@code workDir} and waits up to {@code timeout} for it to finish.
     *
     * <p>Both stdout and stderr are always drained on background threads to prevent OS pipe-buffer
     * deadlock (~64 KB limit). Each line is logged at DEBUG level (visible with {@code --debug}).
     * When {@code captureStdout} is non-null, stdout lines are also appended to it (for classpath
     * extraction); stderr is still drained and logged. When {@code captureOutput} is non-null, both
     * stdout and stderr lines are appended to it (for plugin output parsing).
     *
     * <p>Defaults in the original signature: {@code captureStdout = null}, {@code captureOutput =
     * null}, {@code timeout = ToolConfigDefaults.SUBPROCESS_RUN_TIMEOUT}, {@code timeoutName =
     * "processTimeout"}, {@code env = Map.of()}.
     *
     * @return The process exit code, or {@code null} if the process could not be started or timed
     *     out.
     */
    static @Nullable Integer runProcess(
            Path workDir,
            List<String> command,
            @Nullable StringBuilder captureStdout,
            @Nullable StringBuilder captureOutput,
            Duration timeout,
            String timeoutName,
            Map<String, String> env,
            RunnerLogger logger) {
        DurationParser.requirePositive(timeout, timeoutName);
        ProcessBuilder pb = new ProcessBuilder(command).directory(workDir.toFile());
        if (!env.isEmpty()) {
            pb.environment().putAll(env);
        }

        Process process;
        try {
            process = pb.start();
        } catch (Exception e) {
            logger.warn("Failed to start process " + command.get(0) + ": " + e.getMessage());
            return null;
        }

        // Always drain both streams on background threads to prevent pipe-buffer deadlock.
        // Log each line at DEBUG so Maven/Gradle output is visible with --debug.
        String executable = command.get(0);
        String prefix = executable.substring(executable.lastIndexOf('/') + 1);
        Thread stdoutThread =
                drainStream(
                        process.getInputStream(),
                        "stdout",
                        prefix,
                        captureStdout,
                        captureOutput,
                        logger);
        Thread stderrThread =
                drainStream(
                        process.getErrorStream(),
                        "stderr",
                        prefix,
                        captureStdout,
                        captureOutput,
                        logger);

        long timeoutMillis = Math.max(timeout.toMillis(), 1);
        boolean finished;
        try {
            finished = process.waitFor(timeoutMillis, TimeUnit.MILLISECONDS);
            if (!finished) {
                process.destroyForcibly();
                closeProcessStreams(process);
                stdoutThread.join(TIMEOUT_DRAIN_JOIN_MILLIS);
                stderrThread.join(TIMEOUT_DRAIN_JOIN_MILLIS);
                logger.warn("Process " + command.get(0) + " timed out after " + timeout);
                return null;
            }

            stdoutThread.join();
            stderrThread.join();
        } catch (InterruptedException e) {
            throw Unchecked.rethrow(e);
        }

        return process.exitValue();
    }

    private static Thread drainStream(
            InputStream stream,
            String tag,
            String prefix,
            @Nullable StringBuilder captureStdout,
            @Nullable StringBuilder captureOutput,
            RunnerLogger logger) {
        Thread thread =
                new Thread(
                        null,
                        () -> {
                            try (BufferedReader reader =
                                    new BufferedReader(
                                            new InputStreamReader(
                                                    stream, StandardCharsets.UTF_8))) {
                                String line;
                                while ((line = reader.readLine()) != null) {
                                    logger.debug("[" + prefix + " " + tag + "] " + line);
                                    if (tag.equals("stdout") && captureStdout != null) {
                                        captureStdout.append(line).append('\n');
                                    }
                                    if (captureOutput != null) {
                                        synchronized (captureOutput) {
                                            captureOutput.append(line).append('\n');
                                        }
                                    }
                                }
                            } catch (IOException e) {
                                logger.debug(
                                        "["
                                                + prefix
                                                + " "
                                                + tag
                                                + "] stream closed: "
                                                + e.getMessage());
                            }
                        },
                        "process-drain-" + tag);
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    private static void closeProcessStreams(Process process) {
        for (java.io.Closeable stream :
                List.of(
                        process.getOutputStream(),
                        process.getInputStream(),
                        process.getErrorStream())) {
            try {
                stream.close();
            } catch (IOException ignored) {
                // Best effort: the process may already have closed one or more streams.
            }
        }
    }

    /**
     * Returns the {@code build.gradle.kts} or {@code build.gradle} file in {@code dir}, or null if
     * neither exists.
     */
    static @Nullable Path findBuildFile(Path dir) {
        Path kts = dir.resolve("build.gradle.kts");
        if (Files.exists(kts)) {
            return kts;
        }
        Path groovy = dir.resolve("build.gradle");
        if (Files.exists(groovy)) {
            return groovy;
        }
        return null;
    }

    /**
     * Returns the {@code settings.gradle.kts} or {@code settings.gradle} file in {@code dir}, or
     * null if neither exists.
     */
    static @Nullable Path findSettingsFile(Path dir) {
        Path kts = dir.resolve("settings.gradle.kts");
        if (Files.exists(kts)) {
            return kts;
        }
        Path groovy = dir.resolve("settings.gradle");
        if (Files.exists(groovy)) {
            return groovy;
        }
        return null;
    }

    /**
     * Returns {@code true} when {@code dir} contains a {@code build.gradle} or {@code
     * build.gradle.kts} or {@code settings.gradle} or {@code settings.gradle.kts} file.
     */
    static boolean hasBuildGradle(Path dir) {
        return Files.exists(dir.resolve("build.gradle"))
                || Files.exists(dir.resolve("build.gradle.kts"))
                || Files.exists(dir.resolve("settings.gradle"))
                || Files.exists(dir.resolve("settings.gradle.kts"));
    }

    /**
     * Returns the single build-tool identity of {@code dir} for provenance/marker purposes.
     *
     * <p>This verdict is intentionally exclusive and root-only. Classpath resolution remains
     * non-exclusive through {@link #discoverBuildUnits}, so projects with both build files still
     * resolve both tool classpaths while their provenance marker uses Gradle.
     */
    static BuildToolKind detectBuildTool(Path dir, RunnerLogger logger) {
        boolean hasGradle = hasBuildGradle(dir);
        boolean hasMaven = Files.exists(dir.resolve("pom.xml"));
        if (hasGradle && hasMaven) {
            logger.warn(
                    "Both Gradle and Maven build files in "
                            + dir
                            + " - "
                            + "treating as Gradle for provenance");
            return BuildToolKind.GRADLE;
        }
        if (hasGradle) {
            return BuildToolKind.GRADLE;
        }
        if (hasMaven) {
            return BuildToolKind.MAVEN;
        }
        return BuildToolKind.NONE;
    }

    /** {@link #discoverBuildUnits(Path, int, RunnerLogger)} with the default cap of 25 units. */
    static List<BuildUnit> discoverBuildUnits(Path dir, RunnerLogger logger) {
        return discoverBuildUnits(dir, 25, logger);
    }

    /**
     * Discovers build-tool invocation roots under {@code dir}.
     *
     * <p>Root descriptors keep the historical single-root invocation for that tool. When a tool has
     * no root descriptor, discovery falls back to top-most subdirectory descriptors up to depth 3,
     * skipping {@link FileCollector#DEFAULT_EXCLUDED_DIRS} and pruning below the first build unit
     * found.
     */
    static List<BuildUnit> discoverBuildUnits(Path dir, int maxUnits, RunnerLogger logger) {
        return discoverBuildUnitResult(dir, maxUnits, logger).units();
    }

    /**
     * {@link #discoverBuildUnitResult(Path, int, RunnerLogger)} with the default cap of 25 units.
     */
    static BuildUnitDiscoveryResult discoverBuildUnitResult(Path dir, RunnerLogger logger) {
        return discoverBuildUnitResult(dir, 25, logger);
    }

    static BuildUnitDiscoveryResult discoverBuildUnitResult(
            Path dir, int maxUnits, RunnerLogger logger) {
        if (maxUnits <= 0) {
            return new BuildUnitDiscoveryResult(List.of(), false);
        }

        List<BuildUnit> candidates = new ArrayList<>();

        boolean hasRootMaven = Files.exists(dir.resolve("pom.xml"));
        boolean hasRootGradle = hasBuildGradle(dir);

        if (hasRootMaven) {
            candidates.add(new BuildUnit(dir, BuildToolKind.MAVEN));
        }
        if (hasRootGradle) {
            candidates.add(new BuildUnit(dir, BuildToolKind.GRADLE));
        }

        boolean discoverMavenSubdirs = !hasRootMaven;
        boolean discoverGradleSubdirs = !hasRootGradle;
        if (!discoverMavenSubdirs && !discoverGradleSubdirs) {
            return capBuildUnits(candidates, dir, maxUnits, logger);
        }

        try {
            Files.walkFileTree(
                    dir,
                    Set.of(),
                    BUILD_UNIT_DISCOVERY_WALK_MAX_DEPTH,
                    new SimpleFileVisitor<Path>() {
                        @Override
                        public FileVisitResult preVisitDirectory(
                                Path current, BasicFileAttributes attrs) {
                            if (!current.equals(dir)
                                    && current.getFileName() != null
                                    && FileCollector.DEFAULT_EXCLUDED_DIRS.contains(
                                            current.getFileName().toString())) {
                                return FileVisitResult.SKIP_SUBTREE;
                            }

                            if (current.equals(dir)) {
                                return FileVisitResult.CONTINUE;
                            }

                            boolean foundUnit = false;
                            if (discoverMavenSubdirs && Files.exists(current.resolve("pom.xml"))) {
                                candidates.add(new BuildUnit(current, BuildToolKind.MAVEN));
                                foundUnit = true;
                            }
                            if (discoverGradleSubdirs && hasBuildGradle(current)) {
                                candidates.add(new BuildUnit(current, BuildToolKind.GRADLE));
                                foundUnit = true;
                            }
                            return foundUnit
                                    ? FileVisitResult.SKIP_SUBTREE
                                    : FileVisitResult.CONTINUE;
                        }
                    });
        } catch (Exception e) {
            logger.warn("Could not discover build units under " + dir + ": " + e.getMessage());
        }

        return capBuildUnits(candidates, dir, maxUnits, logger);
    }

    private static BuildUnitDiscoveryResult capBuildUnits(
            List<BuildUnit> candidates, Path dir, int maxUnits, RunnerLogger logger) {
        List<BuildUnit> sorted = new ArrayList<>(candidates);
        sorted.sort(
                Comparator.comparing((BuildUnit unit) -> normalizedRelativePath(dir, unit.dir()))
                        .thenComparingInt(unit -> unit.tool().ordinal()));
        boolean truncated = sorted.size() > maxUnits;
        if (truncated) {
            logger.warn(
                    "Discovered more than "
                            + maxUnits
                            + " build unit(s) under "
                            + dir
                            + "; "
                            + "using the first "
                            + maxUnits
                            + " by root-relative path and leaving the rest to later stages");
        }
        return new BuildUnitDiscoveryResult(
                List.copyOf(sorted.subList(0, Math.min(maxUnits, sorted.size()))), truncated);
    }

    private static String normalizedRelativePath(Path root, Path path) {
        return root.relativize(path).toString().replace('\\', '/');
    }

    /**
     * Returns the Maven executable to use for {@code projectDir}:
     *
     * <ul>
     *   <li>{@code ./mvnw} if a Unix wrapper is present
     *   <li>{@code mvnw.cmd} if a Windows wrapper is present
     *   <li>{@code mvn} as a fallback (must be on PATH)
     * </ul>
     */
    static String resolveMavenCommand(Path projectDir) {
        if (Files.exists(projectDir.resolve("mvnw"))) {
            return "./mvnw";
        }
        if (Files.exists(projectDir.resolve("mvnw.cmd"))) {
            return "mvnw.cmd";
        }
        return "mvn";
    }

    /**
     * Returns the Maven executable for {@code projectDir}, falling back to a wrapper at {@code
     * rootDir} when a root-less build unit does not carry its own wrapper.
     */
    static String resolveMavenCommand(Path projectDir, Path rootDir) {
        if (Files.exists(projectDir.resolve("mvnw"))) {
            return "./mvnw";
        }
        if (Files.exists(projectDir.resolve("mvnw.cmd"))) {
            return "mvnw.cmd";
        }
        if (Files.exists(rootDir.resolve("mvnw"))) {
            return rootDir.resolve("mvnw").toAbsolutePath().toString();
        }
        if (Files.exists(rootDir.resolve("mvnw.cmd"))) {
            return rootDir.resolve("mvnw.cmd").toAbsolutePath().toString();
        }
        return "mvn";
    }

    /**
     * Returns the Gradle executable to use for {@code projectDir}:
     *
     * <ul>
     *   <li>{@code ./gradlew} if a Unix wrapper is present
     *   <li>{@code gradlew.bat} if a Windows wrapper is present
     *   <li>{@code gradle} as a fallback (must be on PATH)
     * </ul>
     */
    static String resolveGradleCommand(Path projectDir) {
        if (Files.exists(projectDir.resolve("gradlew"))) {
            return "./gradlew";
        }
        if (Files.exists(projectDir.resolve("gradlew.bat"))) {
            return "gradlew.bat";
        }
        return "gradle";
    }

    /**
     * Returns the Gradle executable for {@code projectDir}, falling back to a wrapper at {@code
     * rootDir} when a root-less build unit does not carry its own wrapper.
     */
    static String resolveGradleCommand(Path projectDir, Path rootDir) {
        if (Files.exists(projectDir.resolve("gradlew"))) {
            return "./gradlew";
        }
        if (Files.exists(projectDir.resolve("gradlew.bat"))) {
            return "gradlew.bat";
        }
        if (Files.exists(rootDir.resolve("gradlew"))) {
            return rootDir.resolve("gradlew").toAbsolutePath().toString();
        }
        if (Files.exists(rootDir.resolve("gradlew.bat"))) {
            return rootDir.resolve("gradlew.bat").toAbsolutePath().toString();
        }
        return "gradle";
    }
}
