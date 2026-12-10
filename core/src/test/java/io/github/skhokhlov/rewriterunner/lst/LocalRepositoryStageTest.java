package io.github.skhokhlov.rewriterunner.lst;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.skhokhlov.rewriterunner.NoOpRunnerLogger;
import io.github.skhokhlov.rewriterunner.RunnerLogger;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

class LocalRepositoryStageTest {
    private Path projectDir = Path.of("");
    private Path userHome = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        projectDir = Files.createTempDirectory("lrst-");
        userHome = Files.createTempDirectory("lrst-home-");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(projectDir);
        deleteRecursively(userHome);
    }

    private static Path seedJar(Path root, String relativePath) throws IOException {
        Path jar = root.resolve(relativePath);
        Files.createDirectories(jar.getParent());
        Files.write(jar, new byte[0]);
        return jar;
    }

    @Test
    @DisplayName("returns empty list when no coordinates provided")
    void returnsEmptyListWhenNoCoordinatesProvided() throws Exception {
        LocalRepositoryStage stage =
                new LocalRepositoryStage(projectDir, NoOpRunnerLogger.INSTANCE, userHome);
        List<Path> result = stage.findAvailableJars(List.of());
        assertEquals(0, result.size());
    }

    @Test
    @DisplayName("returns empty list when no local JARs match")
    void returnsEmptyListWhenNoLocalJarsMatch() throws Exception {
        LocalRepositoryStage stage =
                new LocalRepositoryStage(projectDir, NoOpRunnerLogger.INSTANCE, userHome);
        List<Path> result =
                stage.findAvailableJars(List.of("com.example.nonexistent:ultra-rare-lib:99.99.99"));
        assertEquals(0, result.size(), "Should return empty when JAR is not locally cached");
    }

    @Test
    @DisplayName("only returns paths that actually exist on disk")
    void onlyReturnsPathsThatActuallyExistOnDisk() throws Exception {
        LocalRepositoryStage stage =
                new LocalRepositoryStage(projectDir, NoOpRunnerLogger.INSTANCE, userHome);
        Path jar = seedJar(projectDir, ".m2/repository/com/example/lib/1.0/lib-1.0.jar");
        List<Path> result =
                stage.findAvailableJars(List.of("com.example:lib:1.0", "org.phantom:unknown:2.0"));
        assertEquals(List.of(jar), result);
        result.forEach(path ->
                assertTrue(
                        path.toFile().exists(), "Returned path " + path + " must exist on disk"));
    }

    @Test
    @DisplayName("logs warning for each unresolved coordinate")
    void logsWarningForEachUnresolvedCoordinate() throws Exception {
        CapturingLogger log = new CapturingLogger();
        LocalRepositoryStage stage = new LocalRepositoryStage(projectDir, log, userHome);
        stage.findAvailableJars(List.of("com.example:missing:9.9.9"));
        List<CapturingLogger.LogEntry> warnings =
                log.entries.stream().filter(it -> it.level().equals("WARN")).toList();
        assertTrue(
                warnings.stream()
                        .anyMatch(entry -> {
                            String msg = entry.message();
                            return msg.contains("9.9.9")
                                    || msg.contains("missing")
                                    || msg.contains("cached");
                        }),
                "Expected a warning about the unresolved coordinate, got: " + log.entries);
    }

    @Test
    @DisplayName("handles malformed coordinates gracefully")
    void handlesMalformedCoordinatesGracefully() throws Exception {
        LocalRepositoryStage stage =
                new LocalRepositoryStage(projectDir, NoOpRunnerLogger.INSTANCE, userHome);
        // Coordinates with fewer than 3 parts should be silently skipped
        List<Path> result = stage.findAvailableJars(List.of("com.example:lib", "groupOnly"));
        assertEquals(0, result.size(), "Malformed coordinates should be ignored without throwing");
    }

    @Test
    @DisplayName("ignores coordinates with empty segments")
    void ignoresCoordinatesWithEmptySegments() throws Exception {
        LocalRepositoryStage stage =
                new LocalRepositoryStage(projectDir, NoOpRunnerLogger.INSTANCE, userHome);
        // Coordinates that have the right number of colons but blank fields
        // (e.g. a typo like "com.example::1.0") must be rejected, not silently
        // passed through as Coord("com.example", "", "1.0") which produces a
        // confusing "not found" warning instead of a clear "malformed" warning.
        List<Path> result =
                stage.findAvailableJars(
                        List.of(
                                "com.example::1.0", // empty artifactId
                                ":artifact:1.0", // empty groupId
                                "group:artifact:", // empty version
                                ":::" // all empty
                                ));
        assertEquals(
                0,
                result.size(),
                "Coordinates with empty segments should be rejected without throwing");
    }

    @Test
    @DisplayName(
            "coordinates with empty segments do not appear in the 'could not locate JAR' warning")
    void coordinatesWithEmptySegmentsDoNotAppearInTheCouldNotLocateJarWarning() throws Exception {
        // The "could not locate JAR in local caches" warning is specifically for
        // *valid* dependency coordinates that are absent from local Maven/Gradle caches.
        // A coordinate like "com.example::1.0" is malformed (typo), not merely absent;
        // polluting that warning with it gives users a misleading signal that they need
        // to populate their cache for a dependency that was never declared correctly.
        CapturingLogger log = new CapturingLogger();
        new LocalRepositoryStage(projectDir, log, userHome)
                .findAvailableJars(
                        List.of(
                                "com.example::1.0", // empty artifactId
                                ":artifact:1.0", // empty groupId
                                "group:artifact:" // empty version
                                ));

        List<String> messages =
                log.entries.stream().map(CapturingLogger.LogEntry::message).toList();
        assertFalse(
                messages.stream()
                        .anyMatch(msg ->
                                msg.contains("com.example::1.0")
                                        || msg.contains(":artifact:1.0")
                                        || msg.contains("group:artifact:")),
                "Malformed coordinates must not appear in any warning message; got: " + messages);
    }

    @Test
    @DisplayName("result list contains no duplicates")
    void resultListContainsNoDuplicates() throws Exception {
        LocalRepositoryStage stage =
                new LocalRepositoryStage(projectDir, NoOpRunnerLogger.INSTANCE, userHome);
        Path jar = seedJar(projectDir, ".m2/repository/com/example/lib/1.0/lib-1.0.jar");
        List<Path> result =
                stage.findAvailableJars(List.of("com.example:lib:1.0", "com.example:lib:1.0"));
        assertEquals(List.of(jar), result);
    }

    @Test
    @DisplayName("finds JAR seeded in global m2")
    void findsJarSeededInGlobalM2() throws Exception {
        Path jar = seedJar(userHome, ".m2/repository/com/example/lib/1.0/lib-1.0.jar");
        List<Path> result =
                new LocalRepositoryStage(projectDir, NoOpRunnerLogger.INSTANCE, userHome)
                        .findAvailableJars(List.of("com.example:lib:1.0"));
        assertEquals(List.of(jar), result);
    }

    // ─── Project-local cache discovery ───────────────────────────────────────

    @Test
    @DisplayName("finds JAR seeded in projectDir/.m2/repository")
    void findsJarSeededInProjectDirM2Repository() throws Exception {
        String group = "com.example";
        String artifact = "local-m2-lib";
        String version = "1.0";
        Path artifactDir =
                projectDir.resolve(
                        ".m2/repository/"
                                + group.replace('.', '/')
                                + "/"
                                + artifact
                                + "/"
                                + version);
        artifactDir.toFile().mkdirs();
        File jar = artifactDir.resolve(artifact + "-" + version + ".jar").toFile();
        Files.write(jar.toPath(), new byte[0]);

        List<Path> result =
                new LocalRepositoryStage(projectDir, NoOpRunnerLogger.INSTANCE, userHome)
                        .findAvailableJars(List.of(group + ":" + artifact + ":" + version));

        assertTrue(
                result.stream().anyMatch(it -> it.equals(jar.toPath())),
                "Should find JAR in projectDir/.m2");
    }

    @Test
    @DisplayName("finds JAR seeded in projectDir/.gradle/caches")
    void findsJarSeededInProjectDirGradleCaches() throws Exception {
        String group = "com.example";
        String artifact = "local-gradle-lib";
        String version = "2.0";
        // Mimic the Gradle cache layout:
        // caches/modules-2/files-2.1/<group>/<artifact>/<version>/<hash>/<jar>
        Path artifactDir =
                projectDir.resolve(
                        ".gradle/caches/modules-2/files-2.1/"
                                + group
                                + "/"
                                + artifact
                                + "/"
                                + version
                                + "/abc123");
        artifactDir.toFile().mkdirs();
        File jar = artifactDir.resolve(artifact + "-" + version + ".jar").toFile();
        Files.write(jar.toPath(), new byte[0]);

        List<Path> result =
                new LocalRepositoryStage(projectDir, NoOpRunnerLogger.INSTANCE, userHome)
                        .findAvailableJars(List.of(group + ":" + artifact + ":" + version));

        assertTrue(
                result.stream().anyMatch(it -> it.equals(jar.toPath())),
                "Should find JAR in projectDir/.gradle/caches");
    }

    @Test
    @DisplayName("prefers global m2 over project-local m2 for same coordinate")
    void prefersGlobalM2OverProjectLocalM2ForSameCoordinate() throws Exception {
        String relativePath = ".m2/repository/com/example/lib/1.0/lib-1.0.jar";
        Path globalJar = seedJar(userHome, relativePath);
        seedJar(projectDir, relativePath);
        List<Path> result =
                new LocalRepositoryStage(projectDir, NoOpRunnerLogger.INSTANCE, userHome)
                        .findAvailableJars(List.of("com.example:lib:1.0"));
        assertEquals(List.of(globalJar), result);
    }

    @Test
    @DisplayName("prefers project-local m2 over global Gradle cache")
    void prefersProjectLocalM2OverGlobalGradleCache() throws Exception {
        Path mavenJar = seedJar(projectDir, ".m2/repository/com/example/lib/1.0/lib-1.0.jar");
        seedJar(
                userHome,
                ".gradle/caches/modules-2/files-2.1/com.example/lib/1.0/hash/lib-1.0.jar");
        List<Path> result =
                new LocalRepositoryStage(projectDir, NoOpRunnerLogger.INSTANCE, userHome)
                        .findAvailableJars(List.of("com.example:lib:1.0"));
        assertEquals(List.of(mavenJar), result);
    }

    @Test
    @DisplayName("prefers global Gradle cache over project-local Gradle cache")
    void prefersGlobalGradleCacheOverProjectLocalGradleCache() throws Exception {
        String relativePath =
                ".gradle/caches/modules-2/files-2.1/com.example/lib/1.0/hash/lib-1.0.jar";
        Path globalJar = seedJar(userHome, relativePath);
        seedJar(projectDir, relativePath);
        List<Path> result =
                new LocalRepositoryStage(projectDir, NoOpRunnerLogger.INSTANCE, userHome)
                        .findAvailableJars(List.of("com.example:lib:1.0"));
        assertEquals(List.of(globalJar), result);
    }

    private static boolean deleteRecursively(Path root) {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
            return true;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            boolean ok = true;
            for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException e) {
                    ok = false;
                }
            }
            return ok;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /** Simple {@link RunnerLogger} that records calls for assertion in tests. */
    private static final class CapturingLogger implements RunnerLogger {
        record LogEntry(String level, String message) {
            // NOTE(java-port): keeps the Kotlin data-class format used in failure messages.
            @Override
            public String toString() {
                return "LogEntry(level=" + level + ", message=" + message + ")";
            }
        }

        final List<LogEntry> entries = new ArrayList<>();

        @Override
        public void lifecycle(String message) {
            entries.add(new LogEntry("INFO", message));
        }

        @Override
        public void info(String message) {
            entries.add(new LogEntry("INFO", message));
        }

        @Override
        public void debug(String message) {
            entries.add(new LogEntry("DEBUG", message));
        }

        @Override
        public void warn(String message) {
            entries.add(new LogEntry("WARN", message));
        }

        @Override
        public void error(String message, @Nullable Throwable cause) {
            entries.add(new LogEntry("ERROR", message));
        }
    }
}
