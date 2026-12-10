package io.github.skhokhlov.rewriterunner.lst;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.skhokhlov.rewriterunner.AetherContext;
import io.github.skhokhlov.rewriterunner.NoOpRunnerLogger;
import io.github.skhokhlov.rewriterunner.config.ToolConfig;
import io.github.skhokhlov.rewriterunner.lst.utils.ClasspathResolutionResult;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Tests for {@link LstBuilder#gatherDeclaredCoordinates}.
 *
 * <p>Verifies that Stage 3 receives proper Maven coordinate strings (groupId:artifactId:version)
 * and NOT file-system paths (which would cause {@code LocalRepositoryStage.parseCoord} to fail).
 */
class GatherDeclaredCoordinatesTest {
    private Path projectDir = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        projectDir = Files.createTempDirectory("gdct-");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(projectDir);
    }

    private static ProjectBuildStage failingBuildTool() {
        return new ProjectBuildStage(NoOpRunnerLogger.INSTANCE) {
            @Override
            public @Nullable List<Path> extractClasspath(Path projectDir) {
                return null;
            }
        };
    }

    private LstBuilder lstBuilder(DependencyResolutionStage depStage) {
        return new LstBuilder(
                NoOpRunnerLogger.INSTANCE,
                projectDir.resolve("cache"),
                new ToolConfig(NoOpRunnerLogger.INSTANCE),
                failingBuildTool(),
                depStage);
    }

    @Test
    @DisplayName("returns Maven coordinate strings for Maven project")
    void returnsMavenCoordinateStringsForMavenProject() throws Exception {
        Files.writeString(
                projectDir.resolve("pom.xml"),
                """
                <project>
                  <dependencies>
                    <dependency>
                      <groupId>org.apache.commons</groupId>
                      <artifactId>commons-lang3</artifactId>
                      <version>3.12.0</version>
                    </dependency>
                    <dependency>
                      <groupId>com.google.guava</groupId>
                      <artifactId>guava</artifactId>
                      <version>33.0.0-jre</version>
                    </dependency>
                  </dependencies>
                </project>\
                """);

        DependencyResolutionStage noOpDepStage =
                new DependencyResolutionStage(
                        AetherContext.build(
                                projectDir.resolve("cache").resolve("repository"),
                                NoOpRunnerLogger.INSTANCE),
                        NoOpRunnerLogger.INSTANCE) {
                    @Override
                    public @Nullable ClasspathResolutionResult resolve(
                            Path projectDir,
                            List<io.github.skhokhlov.rewriterunner.ParseFailure> parseFailures) {
                        return null;
                    }
                };

        List<String> coords = lstBuilder(noOpDepStage).gatherDeclaredCoordinates(projectDir);

        assertTrue(!coords.isEmpty(), "Should return coordinates for project with dependencies");
        for (String coord : coords) {
            String[] parts = coord.split(Pattern.quote(":"), -1);
            assertEquals(
                    3,
                    parts.length,
                    "Coordinate must be groupId:artifactId:version, got: " + coord);
            assertFalse(coord.startsWith("/"), "Coordinate must not be a file path, got: " + coord);
            assertFalse(coord.endsWith(".jar"), "Coordinate must not end with .jar, got: " + coord);
            assertTrue(!parts[0].isBlank(), "groupId must not be blank in: " + coord);
            assertTrue(!parts[1].isBlank(), "artifactId must not be blank in: " + coord);
            assertTrue(!parts[2].isBlank(), "version must not be blank in: " + coord);
        }
    }

    @Test
    @DisplayName("includes child module Maven coordinates for Stage 4 cache scan")
    void includesChildModuleMavenCoordinatesForStage4CacheScan() throws Exception {
        Files.writeString(
                projectDir.resolve("pom.xml"),
                """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.example</groupId>
                  <artifactId>parent</artifactId>
                  <version>1.0</version>
                  <packaging>pom</packaging>
                  <modules>
                    <module>api</module>
                  </modules>
                </project>\
                """);
        Path moduleDir = projectDir.resolve("api");
        Files.createDirectories(moduleDir);
        Files.writeString(
                moduleDir.resolve("pom.xml"),
                """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.example</groupId>
                  <artifactId>api</artifactId>
                  <version>1.0</version>
                  <dependencies>
                    <dependency>
                      <groupId>com.example.stage4</groupId>
                      <artifactId>child-only-lib</artifactId>
                      <version>1.0.0</version>
                    </dependency>
                  </dependencies>
                </project>\
                """);
        Path localJarDir =
                projectDir.resolve(".m2/repository/com/example/stage4/child-only-lib/1.0.0");
        Files.createDirectories(localJarDir);
        Path localJar = localJarDir.resolve("child-only-lib-1.0.0.jar");
        Files.writeString(localJar, "");

        DependencyResolutionStage noOpDepStage =
                new DependencyResolutionStage(
                        AetherContext.build(
                                projectDir.resolve("cache").resolve("repository"),
                                NoOpRunnerLogger.INSTANCE),
                        NoOpRunnerLogger.INSTANCE) {
                    @Override
                    public @Nullable ClasspathResolutionResult resolve(
                            Path projectDir,
                            List<io.github.skhokhlov.rewriterunner.ParseFailure> parseFailures) {
                        return null;
                    }
                };

        List<String> coords = lstBuilder(noOpDepStage).gatherDeclaredCoordinates(projectDir);
        List<Path> jars =
                new LocalRepositoryStage(projectDir, NoOpRunnerLogger.INSTANCE)
                        .findAvailableJars(coords);

        assertTrue(
                coords.contains("com.example.stage4:child-only-lib:1.0.0"),
                "Stage 4 coordinates should include dependencies declared only in child modules");
        assertTrue(
                jars.contains(localJar),
                "Stage 4 should find child module dependencies already cached locally");
    }

    @Test
    @DisplayName("returns Maven coordinate strings for Gradle project")
    void returnsMavenCoordinateStringsForGradleProject() throws Exception {
        Files.writeString(
                projectDir.resolve("build.gradle.kts"),
                """
                dependencies {
                    implementation("org.apache.commons:commons-lang3:3.12.0")
                    api("com.fasterxml.jackson.core:jackson-databind:2.18.2")
                }\
                """);

        DependencyResolutionStage noOpDepStage =
                new DependencyResolutionStage(
                        AetherContext.build(
                                projectDir.resolve("cache").resolve("repository"),
                                NoOpRunnerLogger.INSTANCE),
                        NoOpRunnerLogger.INSTANCE) {
                    @Override
                    public @Nullable ClasspathResolutionResult resolve(
                            Path projectDir,
                            List<io.github.skhokhlov.rewriterunner.ParseFailure> parseFailures) {
                        return null;
                    }
                };

        List<String> coords = lstBuilder(noOpDepStage).gatherDeclaredCoordinates(projectDir);

        assertTrue(
                !coords.isEmpty(),
                "Should return coordinates for Gradle project with dependencies");
        for (String coord : coords) {
            String[] parts = coord.split(Pattern.quote(":"), -1);
            assertEquals(
                    3,
                    parts.length,
                    "Coordinate must be groupId:artifactId:version, got: " + coord);
            assertFalse(coord.startsWith("/"), "Coordinate must not be a file path, got: " + coord);
            assertFalse(coord.endsWith(".jar"), "Coordinate must not end with .jar, got: " + coord);
        }
    }

    @Test
    @DisplayName("returns empty list when no build file exists")
    void returnsEmptyListWhenNoBuildFileExists() throws Exception {
        DependencyResolutionStage noOpDepStage =
                new DependencyResolutionStage(
                        AetherContext.build(
                                projectDir.resolve("cache").resolve("repository"),
                                NoOpRunnerLogger.INSTANCE),
                        NoOpRunnerLogger.INSTANCE) {
                    @Override
                    public @Nullable ClasspathResolutionResult resolve(
                            Path projectDir,
                            List<io.github.skhokhlov.rewriterunner.ParseFailure> parseFailures) {
                        return null;
                    }
                };

        List<String> coords = lstBuilder(noOpDepStage).gatherDeclaredCoordinates(projectDir);
        assertEquals(0, coords.size(), "Should return empty list when no build file present");
    }

    @Test
    @DisplayName("returns empty list when depResolutionStage parseMavenDependencies throws")
    void returnsEmptyListWhenDepResolutionStageParseMavenDependenciesThrows() throws Exception {
        Files.writeString(projectDir.resolve("pom.xml"), "<project><invalid/></project>");

        DependencyResolutionStage throwingDepStage =
                new DependencyResolutionStage(
                        AetherContext.build(
                                projectDir.resolve("cache").resolve("repository"),
                                NoOpRunnerLogger.INSTANCE),
                        NoOpRunnerLogger.INSTANCE) {
                    @Override
                    public @Nullable ClasspathResolutionResult resolve(
                            Path projectDir,
                            List<io.github.skhokhlov.rewriterunner.ParseFailure> parseFailures) {
                        throw new RuntimeException("Simulated failure");
                    }
                };

        // gatherDeclaredCoordinates must not propagate the exception
        List<String> coords = lstBuilder(throwingDepStage).gatherDeclaredCoordinates(projectDir);
        assertEquals(0, coords.size(), "Should return empty on exception, not propagate it");
    }

    @Test
    @DisplayName("coordinates do not contain file-path separators")
    void coordinatesDoNotContainFilePathSeparators() throws Exception {
        Files.writeString(
                projectDir.resolve("pom.xml"),
                """
                <project>
                  <dependencies>
                    <dependency>
                      <groupId>junit</groupId>
                      <artifactId>junit</artifactId>
                      <version>4.13.2</version>
                    </dependency>
                  </dependencies>
                </project>\
                """);

        DependencyResolutionStage noOpDepStage =
                new DependencyResolutionStage(
                        AetherContext.build(
                                projectDir.resolve("cache").resolve("repository"),
                                NoOpRunnerLogger.INSTANCE),
                        NoOpRunnerLogger.INSTANCE) {
                    @Override
                    public @Nullable ClasspathResolutionResult resolve(
                            Path projectDir,
                            List<io.github.skhokhlov.rewriterunner.ParseFailure> parseFailures) {
                        return null;
                    }
                };

        List<String> coords = lstBuilder(noOpDepStage).gatherDeclaredCoordinates(projectDir);
        for (String coord : coords) {
            assertFalse(
                    coord.contains("/") || coord.contains("\\"),
                    "Coordinate '" + coord + "' must not contain file-path separators");
        }
    }

    /** Best-effort recursive delete, like Kotlin's {@code File.deleteRecursively()}. */
    private static boolean deleteRecursively(Path root) {
        if (!Files.exists(root)) {
            return true;
        }
        boolean ok = true;
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
                try {
                    Files.deleteIfExists(path);
                } catch (Exception e) {
                    ok = false;
                }
            }
        } catch (Exception e) {
            return false;
        }
        return ok;
    }
}
