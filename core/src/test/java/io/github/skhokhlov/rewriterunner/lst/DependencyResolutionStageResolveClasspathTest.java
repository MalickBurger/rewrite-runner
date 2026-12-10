package io.github.skhokhlov.rewriterunner.lst;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.skhokhlov.rewriterunner.AetherContext;
import io.github.skhokhlov.rewriterunner.NoOpRunnerLogger;
import io.github.skhokhlov.rewriterunner.config.RepositoryConfig;
import io.github.skhokhlov.rewriterunner.config.ToolConfigDefaults;
import io.github.skhokhlov.rewriterunner.lst.utils.ClasspathResolutionResult;
import io.github.skhokhlov.rewriterunner.lst.utils.GradleProjectData;
import io.github.skhokhlov.rewriterunner.lst.utils.StaticBuildFileParser;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

/**
 * Tests for {@link DependencyResolutionStage#resolve} — the high-level orchestration method that
 * selects between Maven and Gradle parsing and delegates to Maven Resolver.
 *
 * <p>Resolution calls are intercepted via subclassing so no network is required.
 */
class DependencyResolutionStageResolveClasspathTest {
    private Path projectDir = Path.of("");
    private Path cacheDir = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        projectDir = Files.createTempDirectory("drsrct-project-");
        cacheDir = Files.createTempDirectory("drsrct-cache-");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(projectDir);
        deleteRecursively(cacheDir);
    }

    private Path mkdir(String relative) throws Exception {
        Path dir = projectDir.resolve(relative);
        Files.createDirectories(dir);
        return dir;
    }

    // ─── resolve routing ─────────────────────────────────────────────────────

    @Test
    @DisplayName("resolve returns null when no build file is present")
    void resolveReturnsNullWhenNoBuildFileIsPresent() throws Exception {
        // A real DependencyResolutionStage with no pom.xml / build.gradle falls through.
        DependencyResolutionStage stage =
                new DependencyResolutionStage(
                        AetherContext.build(
                                cacheDir.resolve("repository"), NoOpRunnerLogger.INSTANCE),
                        NoOpRunnerLogger.INSTANCE);
        // Empty directory: no pom.xml, no build.gradle
        ClasspathResolutionResult result = stage.resolve(projectDir, new ArrayList<>());
        assertNull(result, "Should fall through when no build descriptor exists");
    }

    @Test
    @DisplayName("resolve routes to Maven when pom_xml present")
    void resolveRoutesToMavenWhenPomXmlPresent() throws Exception {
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

        AtomicBoolean mavenSubprocessCalled = new AtomicBoolean(false);
        DependencyResolutionStage stage =
                new DependencyResolutionStage(
                        AetherContext.build(
                                cacheDir.resolve("repository"), NoOpRunnerLogger.INSTANCE),
                        NoOpRunnerLogger.INSTANCE) {
                    @Override
                    protected @Nullable String runMavenDependencyTreeOutput(Path projectDir) {
                        mavenSubprocessCalled.set(true);
                        return null;
                    }
                };
        stage.resolve(projectDir, new ArrayList<>());
        assertTrue(
                mavenSubprocessCalled.get(),
                "Maven subprocess should be invoked for pom.xml project");
    }

    @Test
    @DisplayName("resolve routes to Gradle when build_gradle_kts present")
    void resolveRoutesToGradleWhenBuildGradleKtsPresent() throws Exception {
        Files.writeString(
                projectDir.resolve("build.gradle.kts"),
                """
                plugins { kotlin("jvm") version "2.3.0" }\
                """);

        AtomicBoolean gradleCalled = new AtomicBoolean(false);
        DependencyResolutionStage stage =
                new DependencyResolutionStage(
                        AetherContext.build(
                                cacheDir.resolve("repository"), NoOpRunnerLogger.INSTANCE),
                        NoOpRunnerLogger.INSTANCE) {
                    @Override
                    protected @Nullable String runGradleDependenciesRawOutput(Path projectDir) {
                        gradleCalled.set(true);
                        return null;
                    }
                };
        stage.resolve(projectDir, new ArrayList<>());
        assertTrue(gradleCalled.get(), "build.gradle.kts should trigger the Gradle subprocess");
    }

    // ─── StaticBuildFileParser: parseMavenDependencies edge cases ────────────

    @Test
    @DisplayName("parseMavenDependencies includes provided-scoped dependencies")
    void parseMavenDependenciesIncludesProvidedScopedDependencies() throws Exception {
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
                            <groupId>javax.servlet</groupId>
                            <artifactId>javax.servlet-api</artifactId>
                            <version>4.0.1</version>
                            <scope>provided</scope>
                        </dependency>
                        <dependency>
                            <groupId>org.apache.commons</groupId>
                            <artifactId>commons-lang3</artifactId>
                            <version>3.12.0</version>
                        </dependency>
                    </dependencies>
                </project>\
                """);
        List<String> coords =
                new StaticBuildFileParser(NoOpRunnerLogger.INSTANCE)
                        .parseMavenDependencies(projectDir);
        assertTrue(
                coords.stream().anyMatch(it -> it.contains("servlet-api")),
                "provided scope must be included for compile-time type resolution");
        assertTrue(
                coords.stream().anyMatch(it -> it.contains("commons-lang3")),
                "compile scope should be included");
    }

    @Test
    @DisplayName("parseMavenDependencies skips system-scoped dependencies")
    void parseMavenDependenciesSkipsSystemScopedDependencies() throws Exception {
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
                            <groupId>com.oracle</groupId>
                            <artifactId>ojdbc8</artifactId>
                            <version>21.1.0.0</version>
                            <scope>system</scope>
                            <systemPath>/path/to/ojdbc8.jar</systemPath>
                        </dependency>
                    </dependencies>
                </project>\
                """);
        List<String> coords =
                new StaticBuildFileParser(NoOpRunnerLogger.INSTANCE)
                        .parseMavenDependencies(projectDir);
        assertTrue(coords.isEmpty(), "system scope should be excluded");
    }

    // ─── StaticBuildFileParser: parseGradleDependenciesStatically edge cases ─

    @Test
    @DisplayName("parseGradleDependenciesStatically handles three-arg Kotlin DSL form")
    void parseGradleDependenciesStaticallyHandlesThreeArgKotlinDslForm() throws Exception {
        Files.writeString(
                projectDir.resolve("build.gradle.kts"),
                """
                dependencies {
                    implementation("org.springframework", "spring-core", "6.1.0")
                    api("com.fasterxml.jackson.core", "jackson-databind", "2.16.0")
                }\
                """);
        List<String> coords =
                new StaticBuildFileParser(NoOpRunnerLogger.INSTANCE)
                        .parseGradleDependenciesStatically(projectDir);
        assertTrue(coords.contains("org.springframework:spring-core:6.1.0"));
        assertTrue(coords.contains("com.fasterxml.jackson.core:jackson-databind:2.16.0"));
    }

    @Test
    @DisplayName("parseGradleDependenciesStatically routes to build_gradle when kts absent")
    void parseGradleDependenciesStaticallyRoutesToBuildGradleWhenKtsAbsent() throws Exception {
        Files.writeString(
                projectDir.resolve("build.gradle"),
                """
                dependencies {
                    implementation 'org.apache.commons:commons-lang3:3.12.0'
                }\
                """);
        List<String> coords =
                new StaticBuildFileParser(NoOpRunnerLogger.INSTANCE)
                        .parseGradleDependenciesStatically(projectDir);
        assertTrue(coords.contains("org.apache.commons:commons-lang3:3.12.0"));
    }

    // ─── resolve POM-skip routing ───────────────────────────────────

    @Test
    @DisplayName("resolve calls resolveArtifactsDirectly when gradle task returns coords")
    void resolveCallsResolveArtifactsDirectlyWhenGradleTaskReturnsCoords() throws Exception {
        Files.writeString(projectDir.resolve("build.gradle.kts"), "plugins { kotlin(\"jvm\") }");

        AtomicBoolean directCalled = new AtomicBoolean(false);
        DependencyResolutionStage stage =
                new DependencyResolutionStage(
                        AetherContext.build(
                                cacheDir.resolve("repository"), NoOpRunnerLogger.INSTANCE),
                        NoOpRunnerLogger.INSTANCE) {
                    @Override
                    protected String runGradleDependenciesRawOutput(Path projectDir) {
                        return "compileClasspath - Compile classpath for source set 'main'.\n"
                                + "+--- org.apache.commons:commons-lang3:3.12.0\n";
                    }

                    @Override
                    protected List<Path> resolveArtifactsDirectly(List<String> coordinates) {
                        directCalled.set(true);
                        return List.of();
                    }
                };
        stage.resolve(projectDir, new ArrayList<>());
        assertTrue(
                directCalled.get(),
                "resolveArtifactsDirectly should be called for gradle task output");
    }

    @Test
    @DisplayName("gradle task returns null → returns empty (no static fallback)")
    void gradleTaskReturnsNullReturnsEmptyNoStaticFallback() throws Exception {
        Files.writeString(
                projectDir.resolve("build.gradle.kts"),
                """
                dependencies {
                    implementation("org.apache.commons:commons-lang3:3.12.0")
                }\
                """);

        AtomicBoolean directCalled = new AtomicBoolean(false);
        DependencyResolutionStage stage =
                new DependencyResolutionStage(
                        AetherContext.build(
                                cacheDir.resolve("repository"), NoOpRunnerLogger.INSTANCE),
                        NoOpRunnerLogger.INSTANCE) {
                    @Override
                    protected @Nullable String runGradleDependenciesRawOutput(Path projectDir) {
                        return null;
                    }

                    @Override
                    protected List<Path> resolveArtifactsDirectly(List<String> coordinates) {
                        directCalled.set(true);
                        return List.of();
                    }
                };
        ClasspathResolutionResult result = stage.resolve(projectDir, new ArrayList<>());
        assertFalse(
                directCalled.get(),
                "resolveArtifactsDirectly should NOT be called — no static fallback in Stage 2");
        assertNull(result, "Stage 2 should fall through when subprocess fails");
    }

    @Test
    @DisplayName("Maven falls through to empty when dependency:tree fails")
    void mavenFallsThroughToEmptyWhenDependencyTreeFails() throws Exception {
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
                            <groupId>org.apache.commons</groupId>
                            <artifactId>commons-lang3</artifactId>
                            <version>3.12.0</version>
                        </dependency>
                    </dependencies>
                </project>\
                """);

        DependencyResolutionStage stage =
                new DependencyResolutionStage(
                        AetherContext.build(
                                cacheDir.resolve("repository"), NoOpRunnerLogger.INSTANCE),
                        NoOpRunnerLogger.INSTANCE) {
                    @Override
                    protected @Nullable String runMavenDependencyTreeOutput(Path projectDir) {
                        return null;
                    }
                };
        ClasspathResolutionResult result = stage.resolve(projectDir, new ArrayList<>());
        assertNull(result, "Stage 2 should fall through when dependency:tree subprocess fails");
    }

    @Test
    @DisplayName("resolve runs Maven dependency:tree when pom.xml present")
    void resolveRunsMavenDependencyTreeWhenPomXmlPresent() throws Exception {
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

        AtomicBoolean directCalled = new AtomicBoolean(false);
        DependencyResolutionStage stage =
                new DependencyResolutionStage(
                        AetherContext.build(
                                cacheDir.resolve("repository"), NoOpRunnerLogger.INSTANCE),
                        NoOpRunnerLogger.INSTANCE) {
                    @Override
                    protected String runMavenDependencyTreeOutput(Path projectDir) {
                        return "[INFO] +- org.apache.commons:commons-lang3:jar:3.12.0:compile\n";
                    }

                    @Override
                    protected List<Path> resolveArtifactsDirectly(List<String> coordinates) {
                        directCalled.set(true);
                        return List.of();
                    }
                };
        stage.resolve(projectDir, new ArrayList<>());
        assertTrue(
                directCalled.get(),
                "resolveArtifactsDirectly should be called with parsed Maven coords");
    }

    @Test
    @DisplayName("resolve runs both Maven and Gradle subprocess when both build files present")
    void resolveRunsBothMavenAndGradleSubprocessWhenBothBuildFilesPresent() throws Exception {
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
        Files.writeString(projectDir.resolve("build.gradle"), "// mixed project");

        AtomicBoolean mavenCalled = new AtomicBoolean(false);
        AtomicBoolean gradleCalled = new AtomicBoolean(false);
        DependencyResolutionStage stage =
                new DependencyResolutionStage(
                        AetherContext.build(
                                cacheDir.resolve("repository"), NoOpRunnerLogger.INSTANCE),
                        NoOpRunnerLogger.INSTANCE) {
                    @Override
                    protected @Nullable String runMavenDependencyTreeOutput(Path projectDir) {
                        mavenCalled.set(true);
                        return null;
                    }

                    @Override
                    protected @Nullable String runGradleDependenciesRawOutput(Path projectDir) {
                        gradleCalled.set(true);
                        return null;
                    }
                };
        stage.resolve(projectDir, new ArrayList<>());
        assertTrue(mavenCalled.get(), "Maven subprocess should be attempted for mixed project");
        assertTrue(gradleCalled.get(), "Gradle subprocess should be attempted for mixed project");
    }

    @Test
    @DisplayName("resolve aggregates Maven coordinates from root-less build units")
    void resolveAggregatesMavenCoordinatesFromRootLessBuildUnits() throws Exception {
        Path api = mkdir("services/api");
        Files.writeString(api.resolve("pom.xml"), "<project/>");
        Path worker = mkdir("services/worker");
        Files.writeString(worker.resolve("pom.xml"), "<project/>");

        List<Path> calledDirs = new ArrayList<>();
        AtomicReference<List<String>> resolvedCoordinates = new AtomicReference<>(List.of());
        DependencyResolutionStage stage =
                new DependencyResolutionStage(
                        AetherContext.build(
                                cacheDir.resolve("repository"), NoOpRunnerLogger.INSTANCE),
                        NoOpRunnerLogger.INSTANCE) {
                    @Override
                    protected String runMavenDependencyTreeOutput(Path projectDir) {
                        calledDirs.add(projectDir);
                        String artifact = projectDir.getFileName().toString();
                        return "[INFO] +- org.example:" + artifact + ":jar:1.0.0:compile\n";
                    }

                    @Override
                    protected List<Path> resolveArtifactsDirectly(List<String> coordinates) {
                        resolvedCoordinates.set(coordinates);
                        return List.of();
                    }
                };

        stage.resolve(projectDir, new ArrayList<>());

        assertEquals(Set.of(api, worker), new LinkedHashSet<>(calledDirs));
        assertEquals(
                Set.of("org.example:api:1.0.0", "org.example:worker:1.0.0"),
                new LinkedHashSet<>(resolvedCoordinates.get()));
    }

    @Test
    @DisplayName("resolve falls through when any root-less unit fails")
    void resolveFallsThroughWhenAnyRootLessUnitFails() throws Exception {
        Path api = mkdir("services/api");
        Files.writeString(api.resolve("pom.xml"), "<project/>");
        Path worker = mkdir("services/worker");
        Files.writeString(worker.resolve("pom.xml"), "<project/>");

        AtomicBoolean resolveCalled = new AtomicBoolean(false);
        DependencyResolutionStage stage =
                new DependencyResolutionStage(
                        AetherContext.build(
                                cacheDir.resolve("repository"), NoOpRunnerLogger.INSTANCE),
                        NoOpRunnerLogger.INSTANCE) {
                    @Override
                    protected @Nullable String runMavenDependencyTreeOutput(Path projectDir) {
                        if (projectDir.equals(api)) {
                            return "[INFO] +- org.example:api:jar:1.0.0:compile\n";
                        } else {
                            return null;
                        }
                    }

                    @Override
                    protected List<Path> resolveArtifactsDirectly(List<String> coordinates) {
                        resolveCalled.set(true);
                        return List.of(cacheDir.resolve("api.jar"));
                    }
                };

        ClasspathResolutionResult result = stage.resolve(projectDir, new ArrayList<>());

        assertNull(result);
        assertFalse(
                resolveCalled.get(), "Partial build-unit coverage should fall through to Stage 3");
    }

    @Test
    @DisplayName("resolve merges Gradle project data from root-less build units")
    void resolveMergesGradleProjectDataFromRootLessBuildUnits() throws Exception {
        Path api = mkdir("services/api");
        Files.writeString(api.resolve("build.gradle.kts"), "");
        Path worker = mkdir("services/worker");
        Files.writeString(worker.resolve("build.gradle.kts"), "");

        List<Path> calledDirs = new ArrayList<>();
        DependencyResolutionStage stage =
                new DependencyResolutionStage(
                        AetherContext.build(
                                cacheDir.resolve("repository"), NoOpRunnerLogger.INSTANCE),
                        NoOpRunnerLogger.INSTANCE) {
                    @Override
                    protected String runGradleDependenciesRawOutput(Path projectDir) {
                        calledDirs.add(projectDir);
                        String artifact = projectDir.getFileName().toString();
                        return "> Task :dependencies\n"
                                + "compileClasspath - Compile classpath for source set 'main'.\n"
                                + "+--- org.example:"
                                + artifact
                                + ":1.0.0";
                    }

                    @Override
                    protected List<Path> resolveArtifactsDirectly(List<String> coordinates) {
                        return List.of(cacheDir.resolve("gradle.jar"));
                    }
                };

        ClasspathResolutionResult result = stage.resolve(projectDir, new ArrayList<>());

        assertEquals(Set.of(api, worker), new LinkedHashSet<>(calledDirs));
        Map<String, GradleProjectData> gradleProjectData =
                result == null ? null : result.gradleProjectData();
        assertEquals(
                Set.of(":services:api", ":services:worker"),
                gradleProjectData == null ? null : gradleProjectData.keySet());
    }

    @Test
    @DisplayName("collectGradleProjectData runs dependencies in each root-less Gradle unit")
    void collectGradleProjectDataRunsDependenciesInEachRootLessGradleUnit() throws Exception {
        Path api = mkdir("services/api");
        Files.writeString(api.resolve("build.gradle.kts"), "");
        Path worker = mkdir("services/worker");
        Files.writeString(worker.resolve("build.gradle.kts"), "");

        List<Path> calledDirs = new ArrayList<>();
        DependencyResolutionStage stage =
                new DependencyResolutionStage(
                        AetherContext.build(
                                cacheDir.resolve("repository"), NoOpRunnerLogger.INSTANCE),
                        NoOpRunnerLogger.INSTANCE) {
                    @Override
                    protected String runGradleDependenciesRawOutput(Path projectDir) {
                        calledDirs.add(projectDir);
                        String artifact = projectDir.getFileName().toString();
                        return "> Task :dependencies\n"
                                + "compileClasspath - Compile classpath for source set 'main'.\n"
                                + "+--- org.example:"
                                + artifact
                                + ":1.0.0";
                    }
                };

        Map<String, GradleProjectData> result = stage.collectGradleProjectData(projectDir);

        assertEquals(Set.of(api, worker), new LinkedHashSet<>(calledDirs));
        assertEquals(
                Set.of(":services:api", ":services:worker"),
                result == null ? null : result.keySet());
    }

    @Test
    @DisplayName("resolve reuses root wrappers for root-less build units")
    @DisabledOnOs(OS.WINDOWS)
    void resolveReusesRootWrappersForRootLessBuildUnits() throws Exception {
        Path mavenModule = mkdir("services/api");
        Files.writeString(mavenModule.resolve("pom.xml"), "<project/>");
        Path gradleModule = mkdir("services/worker");
        Files.writeString(gradleModule.resolve("build.gradle.kts"), "");
        Path callLog = projectDir.resolve("wrapper-calls.log");

        File mvnw = projectDir.resolve("mvnw").toFile();
        Files.writeString(
                mvnw.toPath(),
                String.join(
                        "\n",
                        "#!/bin/sh",
                        "echo \"maven:$(pwd)\" >> \"" + callLog.toAbsolutePath() + "\"",
                        "artifact=\"$(basename \"$(pwd)\")\"",
                        "echo \"[INFO] +- org.example:$artifact:jar:1.0.0:compile\"",
                        "exit 0"));
        mvnw.setExecutable(true);

        File gradlew = projectDir.resolve("gradlew").toFile();
        Files.writeString(
                gradlew.toPath(),
                String.join(
                        "\n",
                        "#!/bin/sh",
                        "echo \"gradle:$(pwd)\" >> \"" + callLog.toAbsolutePath() + "\"",
                        "artifact=\"$(basename \"$(pwd)\")\"",
                        "cat <<EOF",
                        "> Task :dependencies",
                        "compileClasspath - Compile classpath for source set 'main'.",
                        "+--- org.example:$artifact:1.0.0",
                        "EOF",
                        "exit 0"));
        gradlew.setExecutable(true);

        AtomicReference<List<String>> resolvedCoordinates = new AtomicReference<>(List.of());
        DependencyResolutionStage stage =
                new DependencyResolutionStage(
                        AetherContext.build(
                                cacheDir.resolve("repository"), NoOpRunnerLogger.INSTANCE),
                        NoOpRunnerLogger.INSTANCE) {
                    @Override
                    protected List<Path> resolveArtifactsDirectly(List<String> coordinates) {
                        resolvedCoordinates.set(coordinates);
                        return List.of();
                    }
                };

        stage.resolve(projectDir, new ArrayList<>());

        String calls = new String(Files.readAllBytes(callLog), StandardCharsets.UTF_8);
        assertTrue(calls.contains("maven:" + mavenModule.toRealPath()), calls);
        assertTrue(calls.contains("gradle:" + gradleModule.toRealPath()), calls);
        assertEquals(
                Set.of("org.example:api:1.0.0", "org.example:worker:1.0.0"),
                new LinkedHashSet<>(resolvedCoordinates.get()));
    }

    // ─── Extra repositories (buildRemoteRepos coverage) ───────────────────────

    @Test
    @DisplayName("stage accepts extra repositories with credentials")
    void stageAcceptsExtraRepositoriesWithCredentials() throws Exception {
        List<RepositoryConfig> repos =
                List.of(
                        new RepositoryConfig(
                                "https://private.example.com/maven2", "user", "secret"));
        DependencyResolutionStage stage =
                new DependencyResolutionStage(
                        buildAetherContext(cacheDir.resolve("repository"), repos),
                        NoOpRunnerLogger.INSTANCE);
        // Accessing the stage without an actual resolve call; call resolve
        // on an empty dir to exercise the lazy initializers (repos are built on first use)
        ClasspathResolutionResult result = stage.resolve(projectDir, new ArrayList<>());
        assertNull(result, "Empty project should fall through");
    }

    @Test
    @DisplayName("stage accepts extra repositories without credentials")
    void stageAcceptsExtraRepositoriesWithoutCredentials() throws Exception {
        List<RepositoryConfig> repos =
                List.of(new RepositoryConfig("https://public.example.com/maven2", null, null));
        DependencyResolutionStage stage =
                new DependencyResolutionStage(
                        buildAetherContext(cacheDir.resolve("repository"), repos),
                        NoOpRunnerLogger.INSTANCE);
        ClasspathResolutionResult result = stage.resolve(projectDir, new ArrayList<>());
        assertNull(result);
    }

    /**
     * Kotlin {@code AetherContext.build(dir, extraRepositories = repos, logger = NoOpRunnerLogger)}
     * with every other argument at its documented default.
     */
    private static AetherContext buildAetherContext(
            Path localRepoDir, List<RepositoryConfig> extraRepositories) {
        return AetherContext.build(
                localRepoDir,
                extraRepositories,
                ToolConfigDefaults.ARTIFACT_RESOLVER_CONNECT_TIMEOUT,
                ToolConfigDefaults.ARTIFACT_RESOLVER_REQUEST_TIMEOUT,
                ToolConfigDefaults.ARTIFACT_DOWNLOAD_THREADS,
                List.of(),
                ToolConfigDefaults.INCLUDE_MAVEN_CENTRAL,
                NoOpRunnerLogger.INSTANCE);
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
