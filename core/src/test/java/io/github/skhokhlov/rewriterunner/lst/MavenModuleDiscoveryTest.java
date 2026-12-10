package io.github.skhokhlov.rewriterunner.lst;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.skhokhlov.rewriterunner.AetherContext;
import io.github.skhokhlov.rewriterunner.NoOpRunnerLogger;
import io.github.skhokhlov.rewriterunner.RunnerLogger;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * Verifies static Maven module discovery reports incomplete checkouts without losing valid
 * dependencies.
 */
class MavenModuleDiscoveryTest {
    private Path projectDir = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        projectDir = Files.createTempDirectory("maven-module-discovery-");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(projectDir);
    }

    private BuildFileParseStage stage(List<String> warnings) {
        return new BuildFileParseStage(
                AetherContext.build(projectDir.resolve("cache"), NoOpRunnerLogger.INSTANCE),
                new RunnerLogger() {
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
                        warnings.add(message);
                    }

                    @Override
                    public void error(String message, @Nullable Throwable cause) {
                        NoOpRunnerLogger.INSTANCE.error(message, cause);
                    }
                });
    }

    @Test
    @DisplayName("missing module warns with its aggregator while valid dependencies are retained")
    void missingModuleWarnsWithItsAggregatorWhileValidDependenciesAreRetained() throws Exception {
        Files.writeString(
                projectDir.resolve("pom.xml"),
                """
                <project>
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>com.example</groupId><artifactId>root</artifactId><version>1.0</version>
                    <modules><module>missing</module><module>api</module></modules>
                    <dependencies><dependency>
                        <groupId>com.example</groupId><artifactId>root-lib</artifactId><version>1.0</version>
                    </dependency></dependencies>
                </project>\
                """);
        Files.createDirectories(projectDir.resolve("api"));
        Files.writeString(
                projectDir.resolve("api/pom.xml"),
                """
                <project>
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>com.example</groupId><artifactId>api</artifactId><version>1.0</version>
                    <dependencies><dependency>
                        <groupId>com.example</groupId><artifactId>api-lib</artifactId><version>2.0</version>
                    </dependency></dependencies>
                </project>\
                """);
        List<String> warnings = new ArrayList<>();

        List<String> coordinates = stage(warnings).gatherAllCoordinates(projectDir);

        assertEquals(List.of("com.example:root-lib:1.0", "com.example:api-lib:2.0"), coordinates);
        String warning = single(warnings);
        assertTrue(warning.contains("'missing'"), warning);
        assertTrue(warning.contains(projectDir.resolve("pom.xml").toString()), warning);
    }

    @Test
    @DisplayName("every missing module warns and discovery returns no coordinates")
    void everyMissingModuleWarnsAndDiscoveryReturnsNoCoordinates() throws Exception {
        Files.writeString(
                projectDir.resolve("pom.xml"),
                """
                <project>
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>com.example</groupId><artifactId>root</artifactId><version>1.0</version>
                    <modules><module>missing-dir</module><module>missing-pom</module></modules>
                </project>\
                """);
        Files.createDirectories(projectDir.resolve("missing-pom"));
        List<String> warnings = new ArrayList<>();

        List<String> coordinates = stage(warnings).gatherAllCoordinates(projectDir);

        assertTrue(coordinates.isEmpty(), coordinates.toString());
        assertEquals(2, warnings.size());
        for (String module : List.of("missing-dir", "missing-pom")) {
            String warning = single(warnings, it -> it.contains("'" + module + "'"));
            assertTrue(warning.contains(projectDir.resolve("pom.xml").toString()), warning);
        }
    }

    @Test
    @DisplayName("valid module declarations do not emit a missing-module warning")
    void validModuleDeclarationsDoNotEmitAMissingModuleWarning() throws Exception {
        Files.writeString(
                projectDir.resolve("pom.xml"),
                """
                <project>
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>com.example</groupId><artifactId>root</artifactId><version>1.0</version>
                    <modules><module>api</module></modules>
                </project>\
                """);
        Files.createDirectories(projectDir.resolve("api"));
        Files.writeString(
                projectDir.resolve("api/pom.xml"),
                """
                <project>
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>com.example</groupId><artifactId>api</artifactId><version>1.0</version>
                </project>\
                """);
        List<String> warnings = new ArrayList<>();

        List<String> coordinates = stage(warnings).gatherAllCoordinates(projectDir);

        assertTrue(coordinates.isEmpty(), coordinates.toString());
        assertTrue(warnings.isEmpty(), warnings.toString());
    }

    /** Kotlin {@code single()}: the only element, otherwise throws. */
    private static <T> T single(List<T> list) {
        if (list.isEmpty()) {
            throw new NoSuchElementException("List is empty.");
        }
        if (list.size() > 1) {
            throw new IllegalArgumentException("List has more than one element.");
        }
        return list.get(0);
    }

    /** Kotlin {@code single { predicate }}: exactly one matching element, otherwise throws. */
    private static <T> T single(List<T> list, Predicate<T> predicate) {
        List<T> matching = list.stream().filter(predicate).toList();
        if (matching.isEmpty()) {
            throw new NoSuchElementException(
                    "Collection contains no element matching the predicate.");
        }
        if (matching.size() > 1) {
            throw new IllegalArgumentException(
                    "Collection contains more than one matching element.");
        }
        return matching.get(0);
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
