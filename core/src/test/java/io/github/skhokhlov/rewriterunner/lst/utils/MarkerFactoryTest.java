package io.github.skhokhlov.rewriterunner.lst.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.skhokhlov.rewriterunner.NoOpRunnerLogger;
import io.github.skhokhlov.rewriterunner.RunnerLogger;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.openrewrite.marker.BuildTool;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

class MarkerFactoryTest {
    private Path projectDir = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        projectDir = Files.createTempDirectory("mft-");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(projectDir);
    }

    private static MarkerFactory markerFactory() {
        return markerFactory(NoOpRunnerLogger.INSTANCE);
    }

    private static MarkerFactory markerFactory(RunnerLogger logger) {
        return markerFactory(
                logger,
                (workDir, command, output, timeout, timeoutName, processLogger) -> {
                    if (output != null) {
                        output.append("Apache Maven 3.9.9\n");
                    }
                    return 0;
                });
    }

    private static MarkerFactory markerFactory(RunnerLogger logger, ProcessRunner processRunner) {
        return new MarkerFactory(
                logger,
                new StaticBuildFileParser(logger),
                new VersionDetector(logger),
                processRunner);
    }

    @Test
    @DisplayName("build-tool marker uses Gradle and warns when Maven and Gradle are both present")
    void buildToolMarkerUsesGradleAndWarnsWhenMavenAndGradleAreBothPresent() throws Exception {
        Files.writeString(projectDir.resolve("pom.xml"), "<project/>");
        Files.writeString(projectDir.resolve("build.gradle.kts"), "");
        MarkerCapturingLogger logger = new MarkerCapturingLogger();
        AtomicBoolean mavenProbeCalled = new AtomicBoolean(false);

        BuildTool marker =
                markerFactory(
                                logger,
                                (workDir, command, output, timeout, timeoutName, processLogger) -> {
                                    mavenProbeCalled.set(true);
                                    return 0;
                                })
                        .detectBuildToolMarker(projectDir);

        assertEquals(BuildTool.Type.Gradle, marker != null ? marker.getType() : null);
        assertEquals("unknown", marker != null ? marker.getVersion() : null);
        assertTrue(
                logger.warns.stream()
                        .anyMatch(it -> it.contains("Both Gradle and Maven build files")),
                "Expected both-build-files warning, got " + logger.warns);
        assertFalse(mavenProbeCalled.get());
    }

    @Test
    @DisplayName("build-tool marker uses Maven for pom-only roots")
    void buildToolMarkerUsesMavenForPomOnlyRoots() throws Exception {
        Files.writeString(projectDir.resolve("pom.xml"), "<project/>");

        BuildTool marker = markerFactory().detectBuildToolMarker(projectDir);

        assertEquals(BuildTool.Type.Maven, marker != null ? marker.getType() : null);
        assertEquals("3.9.9", marker != null ? marker.getVersion() : null);
    }

    @Test
    @DisplayName("build-tool marker is absent when no root descriptor exists")
    void buildToolMarkerIsAbsentWhenNoRootDescriptorExists() throws Exception {
        assertNull(markerFactory().detectBuildToolMarker(projectDir));
    }

    @Test
    @DisplayName("maven metadata probe uses a short timeout cap")
    void mavenMetadataProbeUsesAShortTimeoutCap() throws Exception {
        Files.writeString(projectDir.resolve("pom.xml"), "<project/>");
        Files.writeString(projectDir.resolve("mvnw"), "");
        AtomicReference<@Nullable List<String>> observedCommand = new AtomicReference<>(null);
        AtomicReference<@Nullable Duration> observedTimeout = new AtomicReference<>(null);
        Path expectedDir = projectDir;

        MarkerFactory factory =
                new MarkerFactory(
                        NoOpRunnerLogger.INSTANCE,
                        new StaticBuildFileParser(NoOpRunnerLogger.INSTANCE),
                        new VersionDetector(NoOpRunnerLogger.INSTANCE),
                        Duration.ofSeconds(20),
                        (workDir, command, output, timeout, timeoutName, processLogger) -> {
                            assertEquals(expectedDir, workDir);
                            observedCommand.set(command);
                            observedTimeout.set(timeout);
                            return null;
                        });

        BuildTool marker = factory.detectBuildToolMarker(projectDir);

        assertEquals(BuildTool.Type.Maven, marker != null ? marker.getType() : null);
        assertEquals("unknown", marker != null ? marker.getVersion() : null);
        assertEquals(List.of("./mvnw", "--version"), observedCommand.get());
        assertEquals(Duration.ofSeconds(5), observedTimeout.get());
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

    private static final class MarkerCapturingLogger implements RunnerLogger {
        final List<String> warns = new ArrayList<>();

        @Override
        public void lifecycle(String message) {
            NoOpRunnerLogger.INSTANCE.lifecycle(message);
        }

        @Override
        public void info(String message) {
            NoOpRunnerLogger.INSTANCE.info(message);
        }

        @Override
        public void debug(String message) {
            NoOpRunnerLogger.INSTANCE.debug(message);
        }

        @Override
        public void warn(String message) {
            warns.add(message);
        }

        @Override
        public void error(String message, @Nullable Throwable cause) {
            NoOpRunnerLogger.INSTANCE.error(message, cause);
        }
    }
}
