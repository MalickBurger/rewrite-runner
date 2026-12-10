package io.github.skhokhlov.rewriterunner.lst;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.skhokhlov.rewriterunner.AetherContext;
import io.github.skhokhlov.rewriterunner.NoOpRunnerLogger;
import io.github.skhokhlov.rewriterunner.ParseFailure;
import io.github.skhokhlov.rewriterunner.RunnerLogger;
import io.github.skhokhlov.rewriterunner.Unchecked;
import io.github.skhokhlov.rewriterunner.UsedExecutionStage;
import io.github.skhokhlov.rewriterunner.config.ToolConfig;
import io.github.skhokhlov.rewriterunner.lst.utils.ClasspathResolutionResult;
import io.github.skhokhlov.rewriterunner.lst.utils.GradleConfigData;
import io.github.skhokhlov.rewriterunner.lst.utils.GradleProjectData;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.openrewrite.SourceFile;
import org.openrewrite.gradle.GradleParser;
import org.openrewrite.gradle.marker.GradleDependencyConfiguration;
import org.openrewrite.gradle.marker.GradleProject;
import org.openrewrite.java.internal.JavaTypeCache;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Verifies that {@link GradleProject} markers are attached to Gradle build files in every code
 * path:
 *
 * <ul>
 *   <li><b>#90 fix</b>: GradleParser fallback paths (KotlinParser / GroovyParser) now call {@link
 *       io.github.skhokhlov.rewriterunner.lst.utils.MarkerFactory#addGradleProjectMarker}, so the
 *       marker is not silently dropped when GradleParser throws.
 *   <li><b>#78 fix</b>: When Stage 1 succeeds, {@link LstBuilder} now calls {@link
 *       DependencyResolutionStage#collectGradleProjectData} so that {@code gradleProjectData} is
 *       available for marker attachment even when Stage 2 was never run.
 * </ul>
 */
class GradleProjectMarkerTest {
    private Path projectDir = Path.of("");

    @BeforeEach
    void createProjectDir() throws Exception {
        projectDir = Files.createTempDirectory("gpmt-");
    }

    @AfterEach
    void deleteProjectDir() {
        deleteRecursively(projectDir);
    }

    private final ToolConfig toolConfig = new ToolConfig(NoOpRunnerLogger.INSTANCE);

    private final Map<String, GradleProjectData> minimalGradleData =
            linkedMapOf(
                    ":",
                    new GradleProjectData(
                            linkedMapOf(
                                    "implementation", new GradleConfigData(List.of(), List.of())),
                            List.of()));

    /**
     * Builds an {@link LstBuilder} where Stage 1 fails (returns null) and Stage 2 always returns
     * {@link #minimalGradleData}. {@code throwOnKtsParser} / {@code throwOnGroovyParser} force the
     * corresponding GradleParser fallback paths.
     */
    private LstBuilder lstBuilderWithGradleData(
            boolean throwOnKtsParser, boolean throwOnGroovyParser, RunnerLogger logger) {
        ProjectBuildStage failingBuildTool =
                new ProjectBuildStage(NoOpRunnerLogger.INSTANCE) {
                    @Override
                    public @Nullable List<Path> extractClasspath(Path projectDir) {
                        return null;
                    }
                };
        AetherContext aether =
                AetherContext.build(
                        projectDir.resolve("cache/repository"), NoOpRunnerLogger.INSTANCE);
        DependencyResolutionStage depStage =
                new DependencyResolutionStage(aether, NoOpRunnerLogger.INSTANCE) {
                    @Override
                    public ClasspathResolutionResult resolve(
                            Path projectDir, List<ParseFailure> parseFailures) {
                        Path stage2Jar = projectDir.resolve("stage2.jar");
                        try {
                            Files.writeString(stage2Jar, "");
                        } catch (IOException e) {
                            throw Unchecked.rethrow(e);
                        }
                        return new ClasspathResolutionResult(
                                List.of(stage2Jar),
                                minimalGradleData,
                                UsedExecutionStage.DEPENDENCY_RESOLUTION);
                    }
                };
        BuildFileParseStage buildFileStage =
                new BuildFileParseStage(aether, NoOpRunnerLogger.INSTANCE) {
                    @Override
                    public @Nullable ClasspathResolutionResult resolve(
                            Path projectDir, List<ParseFailure> parseFailures) {
                        return null;
                    }
                };
        return new LstBuilder(
                logger,
                projectDir.resolve("cache"),
                toolConfig,
                failingBuildTool,
                depStage,
                buildFileStage) {
            @Override
            protected GradleParser buildGradleKtsParser(
                    List<Path> classpath, List<Path> gradleDslClasspath, JavaTypeCache typeCache) {
                if (throwOnKtsParser) {
                    throw new RuntimeException("forced KTS parse failure for test");
                } else {
                    return super.buildGradleKtsParser(classpath, gradleDslClasspath, typeCache);
                }
            }

            @Override
            protected GradleParser buildGradleGroovyParser(
                    List<Path> classpath, List<Path> gradleDslClasspath, JavaTypeCache typeCache) {
                if (throwOnGroovyParser) {
                    throw new RuntimeException("forced Groovy parse failure for test");
                } else {
                    return super.buildGradleGroovyParser(classpath, gradleDslClasspath, typeCache);
                }
            }
        };
    }

    private LstBuilder lstBuilderWithStage2EmptyDataAndStage3Win(
            Path fakeJar, boolean throwOnKtsParser) {
        ProjectBuildStage failingBuildTool =
                new ProjectBuildStage(NoOpRunnerLogger.INSTANCE) {
                    @Override
                    public @Nullable List<Path> extractClasspath(Path projectDir) {
                        return null;
                    }
                };
        AetherContext aether =
                AetherContext.build(
                        projectDir.resolve("cache/repository"), NoOpRunnerLogger.INSTANCE);
        DependencyResolutionStage depStage =
                new DependencyResolutionStage(aether, NoOpRunnerLogger.INSTANCE) {
                    @Override
                    protected String runGradleDependenciesRawOutput(Path projectDir) {
                        return """
                        > Task :dependencies
                        compileClasspath - Compile classpath for source set 'main'.
                        +--- org.example:lib:1.0.0\
                        """;
                    }

                    @Override
                    protected List<Path> resolveArtifactsDirectly(List<String> coordinates) {
                        return List.of();
                    }
                };
        BuildFileParseStage buildFileStage =
                new BuildFileParseStage(aether, NoOpRunnerLogger.INSTANCE) {
                    @Override
                    public ClasspathResolutionResult resolve(
                            Path projectDir, List<ParseFailure> parseFailures) {
                        return new ClasspathResolutionResult(
                                List.of(fakeJar), null, UsedExecutionStage.DIRECT_PARSE);
                    }
                };
        return new LstBuilder(
                NoOpRunnerLogger.INSTANCE,
                projectDir.resolve("cache"),
                toolConfig,
                failingBuildTool,
                depStage,
                buildFileStage) {
            @Override
            protected GradleParser buildGradleKtsParser(
                    List<Path> classpath, List<Path> gradleDslClasspath, JavaTypeCache typeCache) {
                if (throwOnKtsParser) {
                    throw new RuntimeException("forced KTS parse failure for test");
                } else {
                    return super.buildGradleKtsParser(classpath, gradleDslClasspath, typeCache);
                }
            }
        };
    }

    /**
     * Builds an {@link LstBuilder} where Stage 1 succeeds (returns an empty classpath) and {@link
     * DependencyResolutionStage#collectGradleProjectData} returns {@code gradleData}.
     */
    private LstBuilder lstBuilderWithStage1Success(
            @Nullable Map<String, GradleProjectData> gradleData, RunnerLogger logger) {
        ProjectBuildStage stage1BuildTool =
                new ProjectBuildStage(logger) {
                    @Override
                    public List<Path> extractClasspath(Path projectDir) {
                        return List.of();
                    }
                };
        AetherContext aether =
                AetherContext.build(
                        projectDir.resolve("cache/repository"), NoOpRunnerLogger.INSTANCE);
        DependencyResolutionStage depStage =
                new DependencyResolutionStage(aether, NoOpRunnerLogger.INSTANCE) {
                    @Override
                    public @Nullable Map<String, GradleProjectData> collectGradleProjectData(
                            Path projectDir) {
                        return gradleData;
                    }
                };
        BuildFileParseStage buildFileStage =
                new BuildFileParseStage(aether, NoOpRunnerLogger.INSTANCE) {
                    @Override
                    public @Nullable ClasspathResolutionResult resolve(
                            Path projectDir, List<ParseFailure> parseFailures) {
                        return null;
                    }
                };
        return new LstBuilder(
                logger,
                projectDir.resolve("cache"),
                toolConfig,
                stage1BuildTool,
                depStage,
                buildFileStage);
    }

    @Test
    @DisplayName("GradleProject marker is absent when Stage 2 only collected data and Stage 3 wins")
    void gradleProjectMarkerIsAbsentWhenStage2OnlyCollectedDataAndStage3Wins() throws Exception {
        Path fakeJar = projectDir.resolve("stage3.jar");
        Files.writeString(fakeJar, "");
        Files.writeString(projectDir.resolve("build.gradle.kts"), "// empty build");

        List<SourceFile> sources =
                lstBuilderWithStage2EmptyDataAndStage3Win(fakeJar, true)
                        .build(projectDir)
                        .sourceFiles();

        assertTrue(!sources.isEmpty(), "Expected at least one parsed source file");
        assertFalse(
                sources.stream()
                        .anyMatch(it -> it.getMarkers().findFirst(GradleProject.class).isPresent()),
                "Stage 3 wins must not inherit GradleProject data from a Stage 2 fall-through");
    }

    // ─── Issue #90: fallback paths must attach GradleProject marker ───────────

    @Test
    @DisplayName("GradleProject marker attached to gradle.kts via KotlinParser fallback (#90)")
    void gradleProjectMarkerAttachedToGradleKtsViaKotlinParserFallback90() throws Exception {
        Files.writeString(projectDir.resolve("build.gradle.kts"), "// empty build");
        List<SourceFile> sources =
                lstBuilderWithGradleData(true, false, NoOpRunnerLogger.INSTANCE)
                        .build(projectDir)
                        .sourceFiles();
        assertTrue(!sources.isEmpty(), "Expected at least one parsed source file");
        assertTrue(
                sources.stream()
                        .anyMatch(it -> it.getMarkers().findFirst(GradleProject.class).isPresent()),
                "Expected GradleProject marker on .gradle.kts file when falling back to"
                        + " KotlinParser");
    }

    @Test
    @DisplayName("GradleProject marker attached to build.gradle via GroovyParser fallback (#90)")
    void gradleProjectMarkerAttachedToBuildGradleViaGroovyParserFallback90() throws Exception {
        Files.writeString(projectDir.resolve("build.gradle"), "// empty build");
        List<SourceFile> sources =
                lstBuilderWithGradleData(false, true, NoOpRunnerLogger.INSTANCE)
                        .build(projectDir)
                        .sourceFiles();
        assertTrue(!sources.isEmpty(), "Expected at least one parsed source file");
        assertTrue(
                sources.stream()
                        .anyMatch(it -> it.getMarkers().findFirst(GradleProject.class).isPresent()),
                "Expected GradleProject marker on .gradle file when falling back to GroovyParser");
    }

    // ─── Issue #78: Stage 1 path must attach GradleProject marker ────────────

    @Test
    @DisplayName(
            "GradleProject marker attached when Stage 1 succeeds and collectGradleProjectData"
                    + " returns data (#78)")
    void gradleProjectMarkerAttachedWhenStage1SucceedsAndCollectGradleProjectDataReturnsData78()
            throws Exception {
        Files.writeString(projectDir.resolve("build.gradle.kts"), "// empty build");
        List<SourceFile> sources =
                lstBuilderWithStage1Success(minimalGradleData, NoOpRunnerLogger.INSTANCE)
                        .build(projectDir)
                        .sourceFiles();
        assertTrue(!sources.isEmpty(), "Expected at least one parsed source file");
        assertTrue(
                sources.stream()
                        .anyMatch(it -> it.getMarkers().findFirst(GradleProject.class).isPresent()),
                "Expected GradleProject marker when Stage 1 succeeds and gradle data available");
    }

    @Test
    @DisplayName(
            "warning emitted when Stage 1 succeeds but collectGradleProjectData returns null for"
                    + " Gradle project (#78)")
    void warningEmittedWhenStage1SucceedsButCollectGradleProjectDataReturnsNullForGradleProject78()
            throws Exception {
        Files.writeString(projectDir.resolve("build.gradle.kts"), "// empty build");
        List<String> warnings = new ArrayList<>();
        RunnerLogger capturingLogger = new CapturingLogger(warnings);
        lstBuilderWithStage1Success(null, capturingLogger).build(projectDir);
        assertTrue(
                warnings.stream()
                        .anyMatch(it -> it.contains("GradleProject markers could not be built")),
                "Expected warning about missing GradleProject markers. Warnings: " + warnings);
    }

    @Test
    @DisplayName("no GradleProject warning emitted for non-Gradle project when Stage 1 succeeds")
    void noGradleProjectWarningEmittedForNonGradleProjectWhenStage1Succeeds() throws Exception {
        Files.writeString(
                projectDir.resolve("pom.xml"),
                """
                <project>
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>com.example</groupId>
                    <artifactId>test</artifactId>
                    <version>1.0</version>
                </project>\
                """);
        List<String> warnings = new ArrayList<>();
        RunnerLogger capturingLogger = new CapturingLogger(warnings);
        lstBuilderWithStage1Success(null, capturingLogger).build(projectDir);
        assertFalse(
                warnings.stream()
                        .anyMatch(it -> it.contains("GradleProject markers could not be built")),
                "Should not warn about Gradle markers for Maven-only project");
    }

    @Test
    @DisplayName("GradleProject marker uses per-project metadata for subprojects and nested paths")
    void gradleProjectMarkerUsesPerProjectMetadataForSubprojectsAndNestedPaths() throws Exception {
        Files.writeString(
                projectDir.resolve("settings.gradle.kts"),
                """
                rootProject.name = "root-app"
                include(":api", ":core:util")\
                """);
        Files.writeString(
                projectDir.resolve("build.gradle.kts"),
                """
                group = "com.example.root"
                version = "1.0.0"
                repositories { mavenCentral() }\
                """);
        projectDir.resolve("api").toFile().mkdirs();
        Files.writeString(
                projectDir.resolve("api/build.gradle.kts"),
                """
                group = "com.example.api"
                version = "2.0.0"
                repositories { maven { url = "https://repo.example.test/maven" } }\
                """);
        projectDir.resolve("core/util").toFile().mkdirs();
        Files.writeString(
                projectDir.resolve("core/util/build.gradle"),
                """
                group = 'com.example.util'
                version = '3.0.0'
                repositories { google() }\
                """);

        Map<String, GradleProjectData> gradleData = new LinkedHashMap<>();
        gradleData.put(
                ":",
                new GradleProjectData(
                        linkedMapOf(
                                "compileClasspath",
                                new GradleConfigData(
                                        List.of("com.example:root-lib:1.0.0"),
                                        List.of("com.example:root-lib:1.0.0"))),
                        List.of()));
        gradleData.put(
                ":api",
                new GradleProjectData(
                        linkedMapOf(
                                "compileClasspath",
                                new GradleConfigData(
                                        List.of("com.example:api-lib:1.0.0"),
                                        List.of("com.example:api-lib:1.1.0"))),
                        List.of()));
        gradleData.put(
                ":core:util",
                new GradleProjectData(
                        linkedMapOf(
                                "compileClasspath",
                                new GradleConfigData(
                                        List.of("com.example:util-lib:1.0.0"),
                                        List.of("com.example:util-lib:1.0.1"))),
                        List.of()));

        List<SourceFile> sources =
                lstBuilderWithStage1Success(gradleData, NoOpRunnerLogger.INSTANCE)
                        .build(projectDir)
                        .sourceFiles();

        GradleProject root = markerFor(sources, "build.gradle.kts");
        assertEquals(":", root.getPath());
        assertEquals("root-app", root.getName());
        assertEquals("com.example.root", root.getGroup());
        assertEquals("1.0.0", root.getVersion());
        assertTrue(
                root.getMavenRepositories().stream()
                        .anyMatch(it -> "https://repo.maven.apache.org/maven2".equals(it.getUri())),
                "Root should use mavenCentral repository from root build file");

        GradleProject api = markerFor(sources, "api/build.gradle.kts");
        assertEquals(":api", api.getPath());
        assertEquals("api", api.getName());
        assertEquals("com.example.api", api.getGroup());
        assertEquals("2.0.0", api.getVersion());
        assertTrue(
                api.getMavenRepositories().stream()
                        .anyMatch(it -> "https://repo.example.test/maven".equals(it.getUri())),
                "API should use repository declared in api/build.gradle.kts");

        GradleProject util = markerFor(sources, "core/util/build.gradle");
        assertEquals(":core:util", util.getPath());
        assertEquals("util", util.getName());
        assertEquals("com.example.util", util.getGroup());
        assertEquals("3.0.0", util.getVersion());
        assertTrue(
                util.getMavenRepositories().stream()
                        .anyMatch(it ->
                                "https://dl.google.com/dl/android/maven2".equals(it.getUri())),
                "Nested subproject should use repository declared in core/util/build.gradle");
    }

    @Test
    @DisplayName("GradleProject marker configurations include requested and resolved dependencies")
    void gradleProjectMarkerConfigurationsIncludeRequestedAndResolvedDependencies()
            throws Exception {
        Files.writeString(projectDir.resolve("build.gradle.kts"), "// empty build");
        Map<String, GradleProjectData> gradleData =
                linkedMapOf(
                        ":",
                        new GradleProjectData(
                                linkedMapOf(
                                        "compileClasspath",
                                        new GradleConfigData(
                                                List.of("org.sample:demo-lib:1.0.0"),
                                                List.of("org.sample:demo-lib:1.1.0"))),
                                List.of()));

        List<SourceFile> sources =
                lstBuilderWithStage1Success(gradleData, NoOpRunnerLogger.INSTANCE)
                        .build(projectDir)
                        .sourceFiles();
        GradleProject marker =
                single(sources, "build.gradle.kts")
                        .getMarkers()
                        .findFirst(GradleProject.class)
                        .orElse(null);
        assertNotNull(marker, "Expected GradleProject marker on build.gradle.kts");

        GradleDependencyConfiguration compileClasspath =
                marker.getNameToConfiguration().get("compileClasspath");
        assertNotNull(compileClasspath, "Expected compileClasspath configuration");

        List<String> requested =
                compileClasspath.getRequested().stream()
                        .map(it ->
                                it.getGroupId() + ":" + it.getArtifactId() + ":" + it.getVersion())
                        .toList();
        List<String> directResolved =
                compileClasspath.getDirectResolved().stream()
                        .map(it ->
                                it.getGroupId() + ":" + it.getArtifactId() + ":" + it.getVersion())
                        .toList();
        assertTrue(
                requested.contains("org.sample:demo-lib:1.0.0"),
                "Expected requested dependencies to be propagated from GradleProjectData");
        assertTrue(
                directResolved.contains("org.sample:demo-lib:1.1.0"),
                "Expected resolved dependencies to be propagated from GradleProjectData");
    }

    @Test
    @DisplayName(
            "GradleProject marker repositories are parsed from build file, not GradleProjectData")
    void gradleProjectMarkerRepositoriesAreParsedFromBuildFileNotGradleProjectData()
            throws Exception {
        Files.writeString(
                projectDir.resolve("build.gradle.kts"),
                """
                repositories {
                    mavenCentral()
                }\
                """);
        Map<String, GradleProjectData> gradleData =
                linkedMapOf(
                        ":",
                        new GradleProjectData(
                                linkedMapOf(
                                        "compileClasspath",
                                        new GradleConfigData(List.of(), List.of())),
                                List.of("https://repo.example.invalid/should-not-be-used")));

        List<SourceFile> sources =
                lstBuilderWithStage1Success(gradleData, NoOpRunnerLogger.INSTANCE)
                        .build(projectDir)
                        .sourceFiles();
        GradleProject marker =
                single(sources, "build.gradle.kts")
                        .getMarkers()
                        .findFirst(GradleProject.class)
                        .orElse(null);
        assertNotNull(marker, "Expected GradleProject marker on build.gradle.kts");

        List<String> repoUris =
                marker.getMavenRepositories().stream().map(it -> it.getUri()).toList();
        assertTrue(
                repoUris.contains("https://repo.maven.apache.org/maven2"),
                "Expected repository URLs from static build-file parsing");
        assertFalse(
                repoUris.contains("https://repo.example.invalid/should-not-be-used"),
                "Should ignore repositoryUrls from GradleProjectData until that field is"
                        + " populated");
    }

    /**
     * Captures warnings; every other level is a no-op, as {@code RunnerLogger by NoOpRunnerLogger}.
     */
    private static final class CapturingLogger implements RunnerLogger {
        private final List<String> warnings;

        CapturingLogger(List<String> warnings) {
            this.warnings = warnings;
        }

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
    }

    /** The test-local {@code markerFor(path)} helper of the Kotlin test. */
    private static GradleProject markerFor(List<SourceFile> sources, String path) {
        @Nullable SourceFile source = null;
        int matches = 0;
        for (SourceFile it : sources) {
            if (it.getSourcePath().toString().equals(path)) {
                source = it;
                matches++;
            }
        }
        // Kotlin's singleOrNull: null unless exactly one element matches.
        if (matches != 1) {
            source = null;
        }
        assertNotNull(source, "Expected source file " + path + " to be parsed");
        GradleProject marker = source.getMarkers().findFirst(GradleProject.class).orElse(null);
        assertNotNull(marker, "Expected GradleProject marker on " + path);
        return marker;
    }

    /** Kotlin's {@code single { it.sourcePath.toString() == path }}. */
    private static SourceFile single(List<SourceFile> sources, String path) {
        @Nullable SourceFile single = null;
        for (SourceFile it : sources) {
            if (it.getSourcePath().toString().equals(path)) {
                if (single != null) {
                    throw new IllegalArgumentException(
                            "Collection contains more than one matching element.");
                }
                single = it;
            }
        }
        if (single == null) {
            throw new java.util.NoSuchElementException(
                    "Collection contains no element matching the predicate.");
        }
        return single;
    }

    /** Kotlin's single-entry {@code mapOf(key to value)}, which keeps insertion order. */
    private static <V> Map<String, V> linkedMapOf(String key, V value) {
        Map<String, V> map = new LinkedHashMap<>();
        map.put(key, value);
        return map;
    }

    /** Kotlin's {@code File.deleteRecursively()}: best effort, never throws. */
    private static boolean deleteRecursively(Path root) {
        if (!Files.exists(root)) {
            return true;
        }
        boolean[] ok = {true};
        try {
            Files.walkFileTree(
                    root,
                    new SimpleFileVisitor<>() {
                        @Override
                        public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                            try {
                                Files.delete(file);
                            } catch (IOException e) {
                                ok[0] = false;
                            }
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult visitFileFailed(Path file, IOException exc) {
                            ok[0] = false;
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult postVisitDirectory(
                                Path dir, @Nullable IOException exc) {
                            try {
                                Files.delete(dir);
                            } catch (IOException e) {
                                ok[0] = false;
                            }
                            return FileVisitResult.CONTINUE;
                        }
                    });
        } catch (IOException e) {
            return false;
        }
        return ok[0];
    }
}
