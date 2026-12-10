package io.github.skhokhlov.rewriterunner.lst;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.skhokhlov.rewriterunner.AetherContext;
import io.github.skhokhlov.rewriterunner.NoOpRunnerLogger;
import io.github.skhokhlov.rewriterunner.ParseFailure;
import io.github.skhokhlov.rewriterunner.lst.utils.ClasspathResolutionResult;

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
import java.util.stream.Stream;

/**
 * Tests for {@link BuildFileParseStage}: static build-file coordinate discovery and POM-traversal
 * delegation.
 *
 * <p>Resolution calls are intercepted via subclassing of {@link BuildFileParseStage} so no network
 * access is required.
 */
class BuildFileParseStageTest {
    private Path projectDir = Path.of("");
    private Path cacheDir = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        projectDir = Files.createTempDirectory("bfrs-project-");
        cacheDir = Files.createTempDirectory("bfrs-cache-");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(projectDir);
        deleteRecursively(cacheDir);
    }

    // ─── Helper: fake BuildFileParseStage ───────────────────────────────────

    private List<String> capturedCoords = List.of();
    private boolean traversalCalled = false;

    private void resetTracking() {
        capturedCoords = List.of();
        traversalCalled = false;
    }

    private BuildFileParseStage fakeStage() {
        return fakeStage(List.of());
    }

    private BuildFileParseStage fakeStage(List<Path> traversalResult) {
        return new BuildFileParseStage(
                AetherContext.build(cacheDir.resolve("repo"), NoOpRunnerLogger.INSTANCE),
                NoOpRunnerLogger.INSTANCE) {
            @Override
            protected List<Path> resolveWithPomTraversal(List<String> coordinates) {
                traversalCalled = true;
                capturedCoords = coordinates;
                return traversalResult;
            }
        };
    }

    // ─── Maven single-module ──────────────────────────────────────────────────

    @Test
    @DisplayName("Maven single-module: parses pom.xml and calls resolveWithPomTraversal")
    void mavenSingleModuleParsesPomXmlAndCallsResolveWithPomTraversal() throws Exception {
        resetTracking();
        Files.writeString(
                projectDir.resolve("pom.xml"),
                """
                <project>
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>com.example</groupId>
                    <artifactId>single</artifactId>
                    <version>1.0</version>
                    <dependencies>
                        <dependency>
                            <groupId>org.apache.commons</groupId>
                            <artifactId>commons-lang3</artifactId>
                            <version>3.12.0</version>
                        </dependency>
                        <dependency>
                            <groupId>com.google.guava</groupId>
                            <artifactId>guava</artifactId>
                            <version>32.0.0-jre</version>
                        </dependency>
                    </dependencies>
                </project>\
                """);

        fakeStage().resolve(projectDir, new ArrayList<>());

        assertTrue(traversalCalled, "resolveWithPomTraversal should be called");
        assertTrue(
                capturedCoords.stream().anyMatch(it -> it.contains("commons-lang3")),
                "commons-lang3 should appear in captured coords");
        assertTrue(
                capturedCoords.stream().anyMatch(it -> it.contains("guava")),
                "guava should appear in captured coords");
    }

    // ─── Maven multi-module ───────────────────────────────────────────────────

    @Test
    @DisplayName("Maven multi-module: discovers and parses module pom.xml files")
    void mavenMultiModuleDiscoversAndParsesModulePomXmlFiles() throws Exception {
        resetTracking();
        // Root aggregator POM with two modules declared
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
                        <module>impl</module>
                    </modules>
                </project>\
                """);
        Files.createDirectories(projectDir.resolve("api"));
        Files.writeString(
                projectDir.resolve("api/pom.xml"),
                """
                <project>
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>com.example</groupId>
                    <artifactId>api</artifactId>
                    <version>1.0</version>
                    <dependencies>
                        <dependency>
                            <groupId>org.apache.commons</groupId>
                            <artifactId>commons-lang3</artifactId>
                            <version>3.12.0</version>
                        </dependency>
                    </dependencies>
                </project>\
                """);
        Files.createDirectories(projectDir.resolve("impl"));
        Files.writeString(
                projectDir.resolve("impl/pom.xml"),
                """
                <project>
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>com.example</groupId>
                    <artifactId>impl</artifactId>
                    <version>1.0</version>
                    <dependencies>
                        <dependency>
                            <groupId>com.google.guava</groupId>
                            <artifactId>guava</artifactId>
                            <version>32.0.0-jre</version>
                        </dependency>
                    </dependencies>
                </project>\
                """);

        fakeStage().resolve(projectDir, new ArrayList<>());

        assertTrue(traversalCalled);
        assertTrue(capturedCoords.stream().anyMatch(it -> it.contains("commons-lang3")));
        assertTrue(capturedCoords.stream().anyMatch(it -> it.contains("guava")));
    }

    // ─── Maven: subdir discovery (no root pom.xml) ────────────────────────────

    @Test
    @DisplayName("Maven: no pom.xml in root but present in subdir → discovers it")
    void mavenNoPomXmlInRootButPresentInSubdirDiscoversIt() throws Exception {
        resetTracking();
        Path appDir = projectDir.resolve("app");
        Files.createDirectories(appDir);
        Files.writeString(
                appDir.resolve("pom.xml"),
                """
                <project>
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>com.example</groupId>
                    <artifactId>app</artifactId>
                    <version>1.0</version>
                    <dependencies>
                        <dependency>
                            <groupId>org.apache.commons</groupId>
                            <artifactId>commons-lang3</artifactId>
                            <version>3.12.0</version>
                        </dependency>
                    </dependencies>
                </project>\
                """);

        fakeStage().resolve(projectDir, new ArrayList<>());

        assertTrue(traversalCalled);
        assertTrue(capturedCoords.stream().anyMatch(it -> it.contains("commons-lang3")));
    }

    @Test
    @DisplayName("Maven fallback discovery ignores pom.xml files in build output dirs")
    void mavenFallbackDiscoveryIgnoresPomXmlFilesInBuildOutputDirs() throws Exception {
        resetTracking();
        Path appDir = projectDir.resolve("app");
        Files.createDirectories(appDir);
        Files.writeString(
                appDir.resolve("pom.xml"),
                """
                <project>
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>com.example</groupId>
                    <artifactId>app</artifactId>
                    <version>1.0</version>
                    <dependencies>
                        <dependency>
                            <groupId>org.apache.commons</groupId>
                            <artifactId>commons-lang3</artifactId>
                            <version>3.12.0</version>
                        </dependency>
                    </dependencies>
                </project>\
                """);
        Path targetDir = appDir.resolve("target");
        Files.createDirectories(targetDir);
        Files.writeString(
                targetDir.resolve("pom.xml"),
                """
                <project>
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>com.example.generated</groupId>
                    <artifactId>generated</artifactId>
                    <version>1.0</version>
                    <dependencies>
                        <dependency>
                            <groupId>com.google.guava</groupId>
                            <artifactId>guava</artifactId>
                            <version>32.0.0-jre</version>
                        </dependency>
                    </dependencies>
                </project>\
                """);

        fakeStage().resolve(projectDir, new ArrayList<>());

        assertTrue(traversalCalled);
        assertTrue(capturedCoords.stream().anyMatch(it -> it.contains("commons-lang3")));
        assertFalse(
                capturedCoords.stream().anyMatch(it -> it.contains("guava")),
                "Generated pom.xml under target/ must not contribute coordinates");
    }

    @Test
    @DisplayName("Maven fallback discovery keeps real pom.xml files at depth three")
    void mavenFallbackDiscoveryKeepsRealPomXmlFilesAtDepthThree() throws Exception {
        resetTracking();
        Path apiDir = projectDir.resolve("one/two/three");
        Files.createDirectories(apiDir);
        Files.writeString(
                apiDir.resolve("pom.xml"),
                """
                <project>
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>com.example</groupId>
                    <artifactId>api</artifactId>
                    <version>1.0</version>
                    <dependencies>
                        <dependency>
                            <groupId>org.slf4j</groupId>
                            <artifactId>slf4j-api</artifactId>
                            <version>2.0.0</version>
                        </dependency>
                    </dependencies>
                </project>\
                """);

        fakeStage().resolve(projectDir, new ArrayList<>());

        assertTrue(traversalCalled);
        assertTrue(capturedCoords.stream().anyMatch(it -> it.equals("org.slf4j:slf4j-api:2.0.0")));
    }

    // ─── Maven: traversal returns JARs ────────────────────────────────────────

    @Test
    @DisplayName("Maven: resolveWithPomTraversal returns JARs through resolve")
    void mavenResolveWithPomTraversalReturnsJARsThroughResolve() throws Exception {
        resetTracking();
        Path fakeJar = cacheDir.resolve("fake.jar");
        Files.writeString(fakeJar, "");
        Files.writeString(
                projectDir.resolve("pom.xml"),
                """
                <project>
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>com.example</groupId>
                    <artifactId>test</artifactId>
                    <version>1.0</version>
                    <dependencies>
                        <dependency>
                            <groupId>org.slf4j</groupId>
                            <artifactId>slf4j-api</artifactId>
                            <version>2.0.0</version>
                        </dependency>
                    </dependencies>
                </project>\
                """);

        ClasspathResolutionResult result =
                fakeStage(List.of(fakeJar)).resolve(projectDir, new ArrayList<>());

        assertEquals(List.of(fakeJar), result == null ? null : result.classpath());
    }

    // ─── Maven: traversal returns empty ───────────────────────────────────────

    @Test
    @DisplayName("Maven: resolveWithPomTraversal returns empty → stage returns empty")
    void mavenResolveWithPomTraversalReturnsEmptyStageReturnsEmpty() throws Exception {
        resetTracking();
        Files.writeString(
                projectDir.resolve("pom.xml"),
                """
                <project>
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>com.example</groupId>
                    <artifactId>test</artifactId>
                    <version>1.0</version>
                    <dependencies>
                        <dependency>
                            <groupId>org.slf4j</groupId>
                            <artifactId>slf4j-api</artifactId>
                            <version>2.0.0</version>
                        </dependency>
                    </dependencies>
                </project>\
                """);

        ClasspathResolutionResult result = fakeStage().resolve(projectDir, new ArrayList<>());

        assertNull(result);
    }

    // ─── Gradle single-module ─────────────────────────────────────────────────

    @Test
    @DisplayName("Gradle single-module: parses build.gradle and calls resolveWithPomTraversal")
    void gradleSingleModuleParsesBuildGradleAndCallsResolveWithPomTraversal() throws Exception {
        resetTracking();
        Files.writeString(
                projectDir.resolve("build.gradle"),
                """
                dependencies {
                    implementation 'org.apache.commons:commons-lang3:3.12.0'
                }\
                """);

        fakeStage().resolve(projectDir, new ArrayList<>());

        assertTrue(traversalCalled);
        assertTrue(capturedCoords.stream().anyMatch(it -> it.contains("commons-lang3")));
    }

    // ─── Gradle multi-module ──────────────────────────────────────────────────

    @Test
    @DisplayName("Gradle multi-module: parses settings.gradle includes + subproject build files")
    void gradleMultiModuleParsesSettingsGradleIncludesSubprojectBuildFiles() throws Exception {
        resetTracking();
        Files.writeString(projectDir.resolve("settings.gradle"), "include ':sub'");
        Files.writeString(
                projectDir.resolve("build.gradle"),
                """
                dependencies {
                    implementation 'org.apache.commons:commons-lang3:3.12.0'
                }\
                """);
        Path subDir = projectDir.resolve("sub");
        Files.createDirectories(subDir);
        Files.writeString(
                subDir.resolve("build.gradle"),
                """
                dependencies {
                    implementation 'com.google.guava:guava:32.0.0-jre'
                }\
                """);

        fakeStage().resolve(projectDir, new ArrayList<>());

        assertTrue(traversalCalled);
        assertTrue(capturedCoords.stream().anyMatch(it -> it.contains("commons-lang3")));
        assertTrue(capturedCoords.stream().anyMatch(it -> it.contains("guava")));
    }

    @Test
    @DisplayName("Gradle multi-module: parses settings.gradle.kts include without leading colon")
    void gradleMultiModuleParsesSettingsGradleKtsIncludeWithoutLeadingColon() throws Exception {
        resetTracking();
        Files.writeString(
                projectDir.resolve("settings.gradle.kts"),
                """
                include("services:api")\
                """);
        Files.writeString(
                projectDir.resolve("build.gradle.kts"),
                """
                dependencies {
                    implementation("org.apache.commons:commons-lang3:3.12.0")
                }\
                """);
        Path subDir = projectDir.resolve("services/api");
        Files.createDirectories(subDir);
        Files.writeString(
                subDir.resolve("build.gradle.kts"),
                """
                dependencies {
                    implementation("com.google.guava:guava:32.0.0-jre")
                }\
                """);

        fakeStage().resolve(projectDir, new ArrayList<>());

        assertTrue(traversalCalled);
        assertTrue(capturedCoords.stream().anyMatch(it -> it.contains("commons-lang3")));
        assertTrue(capturedCoords.stream().anyMatch(it -> it.contains("guava")));
    }

    // ─── Gradle version catalog ───────────────────────────────────────────────

    @Test
    @DisplayName("Gradle version catalog: resolves version.ref entries from libs.versions.toml")
    void gradleVersionCatalogResolvesVersionRefEntriesFromLibsVersionsToml() throws Exception {
        resetTracking();
        Files.writeString(projectDir.resolve("build.gradle"), "// no inline deps");
        Files.createDirectories(projectDir.resolve("gradle"));
        Files.writeString(
                projectDir.resolve("gradle/libs.versions.toml"),
                """
                [versions]
                slf4j = "2.0.7"

                [libraries]
                slf4j-api = { module = "org.slf4j:slf4j-api", version.ref = "slf4j" }\
                """);

        fakeStage().resolve(projectDir, new ArrayList<>());

        assertTrue(traversalCalled);
        assertTrue(capturedCoords.stream().anyMatch(it -> it.equals("org.slf4j:slf4j-api:2.0.7")));
    }

    // ─── Gradle Kotlin DSL ────────────────────────────────────────────────────

    @Test
    @DisplayName("Gradle: build.gradle.kts (Kotlin DSL) is parsed")
    void gradleBuildGradleKtsKotlinDSLIsParsed() throws Exception {
        resetTracking();
        Files.writeString(
                projectDir.resolve("build.gradle.kts"),
                """
                dependencies {
                    implementation("org.apache.commons:commons-lang3:3.12.0")
                }\
                """);

        fakeStage().resolve(projectDir, new ArrayList<>());

        assertTrue(traversalCalled);
        assertTrue(capturedCoords.stream().anyMatch(it -> it.contains("commons-lang3")));
    }

    // ─── Gradle: subdir build file discovery ──────────────────────────────────

    @Test
    @DisplayName("Gradle: no build file in root but present in subdir → discovers it")
    void gradleNoBuildFileInRootButPresentInSubdirDiscoversIt() throws Exception {
        resetTracking();
        Path appDir = projectDir.resolve("app");
        Files.createDirectories(appDir);
        Files.writeString(
                appDir.resolve("build.gradle"),
                """
                dependencies {
                    implementation 'org.apache.commons:commons-lang3:3.12.0'
                }\
                """);

        fakeStage().resolve(projectDir, new ArrayList<>());

        assertTrue(traversalCalled);
        assertTrue(capturedCoords.stream().anyMatch(it -> it.contains("commons-lang3")));
    }

    @Test
    @DisplayName("Gradle fallback discovery keeps real build files at depth three")
    void gradleFallbackDiscoveryKeepsRealBuildFilesAtDepthThree() throws Exception {
        resetTracking();
        Path appDir = projectDir.resolve("one/two/three");
        Files.createDirectories(appDir);
        Files.writeString(
                appDir.resolve("build.gradle.kts"),
                """
                dependencies {
                    implementation("org.slf4j:slf4j-api:2.0.0")
                }\
                """);

        fakeStage().resolve(projectDir, new ArrayList<>());

        assertTrue(traversalCalled);
        assertTrue(capturedCoords.stream().anyMatch(it -> it.equals("org.slf4j:slf4j-api:2.0.0")));
    }

    @Test
    @DisplayName("Gradle fallback discovery ignores build files in build output dirs")
    void gradleFallbackDiscoveryIgnoresBuildFilesInBuildOutputDirs() throws Exception {
        resetTracking();
        Path appDir = projectDir.resolve("app");
        Files.createDirectories(appDir);
        Files.writeString(
                appDir.resolve("build.gradle"),
                """
                dependencies {
                    implementation 'org.apache.commons:commons-lang3:3.12.0'
                }\
                """);
        Path tmpDir = projectDir.resolve("build/tmp");
        Files.createDirectories(tmpDir);
        Files.writeString(
                tmpDir.resolve("build.gradle"),
                """
                dependencies {
                    implementation 'com.google.guava:guava:32.0.0-jre'
                }\
                """);

        fakeStage().resolve(projectDir, new ArrayList<>());

        assertTrue(traversalCalled);
        assertTrue(capturedCoords.stream().anyMatch(it -> it.contains("commons-lang3")));
        assertFalse(
                capturedCoords.stream().anyMatch(it -> it.contains("guava")),
                "Generated build.gradle under build/ must not contribute coordinates");
    }

    // ─── Mixed Maven + Gradle ─────────────────────────────────────────────────

    @Test
    @DisplayName("Mixed Maven+Gradle: both pom.xml and build.gradle parsed and coords combined")
    void mixedMavenGradleBothPomXmlAndBuildGradleParsedAndCoordsCombined() throws Exception {
        resetTracking();
        Files.writeString(
                projectDir.resolve("pom.xml"),
                """
                <project>
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>com.example</groupId>
                    <artifactId>mixed</artifactId>
                    <version>1.0</version>
                    <dependencies>
                        <dependency>
                            <groupId>org.apache.commons</groupId>
                            <artifactId>commons-lang3</artifactId>
                            <version>3.12.0</version>
                        </dependency>
                    </dependencies>
                </project>\
                """);
        Files.writeString(
                projectDir.resolve("build.gradle"),
                """
                dependencies {
                    implementation 'com.google.guava:guava:32.0.0-jre'
                }\
                """);

        fakeStage().resolve(projectDir, new ArrayList<>());

        assertTrue(traversalCalled);
        assertTrue(
                capturedCoords.stream().anyMatch(it -> it.contains("commons-lang3")),
                "Maven dep should appear");
        assertTrue(
                capturedCoords.stream().anyMatch(it -> it.contains("guava")),
                "Gradle dep should appear");
    }

    // ─── Edge cases ───────────────────────────────────────────────────────────

    @Test
    @DisplayName("No build files anywhere → returns empty without calling resolveWithPomTraversal")
    void noBuildFilesAnywhereReturnsEmptyWithoutCallingResolveWithPomTraversal() throws Exception {
        resetTracking();
        // Empty project dir — no pom.xml, no build.gradle

        ClasspathResolutionResult result = fakeStage().resolve(projectDir, new ArrayList<>());

        assertNull(result);
        assertFalse(traversalCalled, "resolveWithPomTraversal should NOT be called");
    }

    @Test
    @DisplayName("resolveWithPomTraversal receives deduplicated coords across all build files")
    void resolveWithPomTraversalReceivesDeduplicatedCoordsAcrossAllBuildFiles() throws Exception {
        resetTracking();
        // Same dep declared in root pom and submodule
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
                        <module>child</module>
                    </modules>
                    <dependencies>
                        <dependency>
                            <groupId>org.apache.commons</groupId>
                            <artifactId>commons-lang3</artifactId>
                            <version>3.12.0</version>
                        </dependency>
                    </dependencies>
                </project>\
                """);
        Path childDir = projectDir.resolve("child");
        Files.createDirectories(childDir);
        Files.writeString(
                childDir.resolve("pom.xml"),
                """
                <project>
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>com.example</groupId>
                    <artifactId>child</artifactId>
                    <version>1.0</version>
                    <dependencies>
                        <dependency>
                            <groupId>org.apache.commons</groupId>
                            <artifactId>commons-lang3</artifactId>
                            <version>3.12.0</version>
                        </dependency>
                    </dependencies>
                </project>\
                """);

        fakeStage().resolve(projectDir, new ArrayList<>());

        assertTrue(traversalCalled);
        long commonsCount =
                capturedCoords.stream().filter(it -> it.contains("commons-lang3")).count();
        assertEquals(1, commonsCount, "Duplicate coord should appear only once");
    }

    @Test
    @DisplayName("stage returns empty when resolveWithPomTraversal returns empty")
    void stageReturnsEmptyWhenResolveWithPomTraversalReturnsEmpty() throws Exception {
        resetTracking();
        Files.writeString(
                projectDir.resolve("build.gradle"),
                """
                dependencies {
                    implementation 'org.apache.commons:commons-lang3:3.12.0'
                }\
                """);

        ClasspathResolutionResult result = fakeStage().resolve(projectDir, new ArrayList<>());

        assertNull(result);
    }

    // ─── Malformed Maven coordinate handling ─────────────────────────────────

    /**
     * Variant of {@link #fakeStage} that overrides {@code gatherAllCoordinates} to inject crafted
     * coordinate strings — bypassing the static parser, whose regex would otherwise filter out an
     * obviously malformed coord before {@code resolve}'s filter could see it.
     */
    private BuildFileParseStage fakeStageWithCoords(List<String> coords) {
        return fakeStageWithCoords(coords, List.of());
    }

    private BuildFileParseStage fakeStageWithCoords(
            List<String> coords, List<Path> traversalResult) {
        return new BuildFileParseStage(
                AetherContext.build(cacheDir.resolve("repo"), NoOpRunnerLogger.INSTANCE),
                NoOpRunnerLogger.INSTANCE) {
            @Override
            public List<String> gatherAllCoordinates(Path projectDir) {
                return coords;
            }

            @Override
            protected List<Path> resolveWithPomTraversal(List<String> coordinates) {
                traversalCalled = true;
                capturedCoords = coordinates;
                return traversalResult;
            }
        };
    }

    @Test
    @DisplayName("resolve skips malformed coordinates and records ParseFailure")
    void resolveSkipsMalformedCoordinatesAndRecordsParseFailure() throws Exception {
        resetTracking();
        List<ParseFailure> failures = new ArrayList<>();
        BuildFileParseStage stage =
                fakeStageWithCoords(
                        List.of(
                                "org.apache.commons:commons-lang3:3.12.0",
                                "com.example:bad name:1.0"),
                        List.of(Path.of("/fake/commons-lang3.jar")));

        ClasspathResolutionResult result = stage.resolve(projectDir, failures);

        assertTrue(traversalCalled, "POM traversal should still run for the good coordinate");
        assertEquals(
                List.of("org.apache.commons:commons-lang3:3.12.0"),
                capturedCoords,
                "Only the good coordinate should reach the traversal call");
        assertEquals(
                List.of("com.example:bad name:1.0"),
                failures.stream().map(ParseFailure::path).toList(),
                "Malformed coordinate should be recorded once");
        assertEquals("BuildFileParseStage", single(failures).parser());
        assertEquals(
                1,
                result == null ? null : result.classpath().size(),
                "Good coordinate should still resolve");
    }

    @Test
    @DisplayName(
            "resolve returns null without calling traversal when every coordinate is malformed")
    void resolveReturnsNullWithoutCallingTraversalWhenEveryCoordinateIsMalformed()
            throws Exception {
        resetTracking();
        List<ParseFailure> failures = new ArrayList<>();
        BuildFileParseStage stage =
                fakeStageWithCoords(
                        List.of("com.example:bad name:1.0", "com.example:also bad:2.0"));

        ClasspathResolutionResult result = stage.resolve(projectDir, failures);

        assertFalse(
                traversalCalled,
                "POM traversal should be skipped when every coordinate is malformed");
        assertNull(result);
        assertEquals(2, failures.size(), "Each malformed coordinate should be recorded");
        assertTrue(failures.stream().allMatch(it -> it.parser().equals("BuildFileParseStage")));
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
