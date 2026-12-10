package io.github.skhokhlov.rewriterunner.lst;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.skhokhlov.rewriterunner.AetherContext;
import io.github.skhokhlov.rewriterunner.NoOpRunnerLogger;
import io.github.skhokhlov.rewriterunner.ParseFailure;
import io.github.skhokhlov.rewriterunner.lst.utils.ClasspathResolutionResult;
import io.github.skhokhlov.rewriterunner.lst.utils.GradleConfigData;
import io.github.skhokhlov.rewriterunner.lst.utils.GradleProjectData;
import io.github.skhokhlov.rewriterunner.lst.utils.StaticBuildFileParser;

import org.eclipse.aether.ConfigurationProperties;
import org.eclipse.aether.RepositorySystem;
import org.eclipse.aether.RepositorySystemSession;
import org.eclipse.aether.repository.LocalRepository;
import org.eclipse.aether.repository.RemoteRepository;
import org.eclipse.aether.supplier.RepositorySystemSupplier;
import org.eclipse.aether.util.graph.transformer.ClassicConflictResolver;
import org.eclipse.aether.util.graph.transformer.JavaScopeDeriver;
import org.eclipse.aether.util.graph.transformer.JavaScopeSelector;
import org.eclipse.aether.util.graph.transformer.NearestVersionSelector;
import org.eclipse.aether.util.graph.transformer.SimpleOptionalitySelector;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.jar.JarOutputStream;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Tests the pom.xml / build.gradle parsing logic in DependencyResolutionStage without hitting the
 * network (no actual artifact resolution).
 */
// NOTE(java-port): the Kotlin file carried @file:Suppress("DEPRECATION").
@SuppressWarnings("deprecation")
class DependencyResolutionStageTest {
    private Path projectDir = Path.of("");
    private Path cacheDir = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        projectDir = Files.createTempDirectory("drst-project-");
        cacheDir = Files.createTempDirectory("drst-cache-");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(projectDir);
        deleteRecursively(cacheDir);
    }

    private DependencyResolutionStage stage() {
        return new DependencyResolutionStage(
                AetherContext.build(cacheDir.resolve("repository"), NoOpRunnerLogger.INSTANCE),
                NoOpRunnerLogger.INSTANCE);
    }

    // Stage 2 needs build-tool metadata even when every artifact is already local.
    private DependencyResolutionStage stageWithMavenTree(String output) {
        return stageWithMavenTree(
                output,
                AetherContext.build(cacheDir.resolve("repository"), NoOpRunnerLogger.INSTANCE));
    }

    private DependencyResolutionStage stageWithMavenTree(String output, AetherContext context) {
        return new DependencyResolutionStage(context, NoOpRunnerLogger.INSTANCE) {
            @Override
            protected String runMavenDependencyTreeOutput(Path projectDir) {
                return output;
            }
        };
    }

    private StaticBuildFileParser staticParser() {
        return new StaticBuildFileParser(NoOpRunnerLogger.INSTANCE);
    }

    @Test
    @DisplayName("resolve honors configured process timeout")
    void resolveHonorsConfiguredProcessTimeout() throws Exception {
        Files.writeString(projectDir.resolve("pom.xml"), "<project/>");
        File mvnw = projectDir.resolve("mvnw").toFile();
        Files.writeString(
                mvnw.toPath(),
                """
                #!/bin/sh
                sleep 5
                exit 0\
                """);
        mvnw.setExecutable(true);
        DependencyResolutionStage timedStage =
                new DependencyResolutionStage(
                        AetherContext.build(
                                cacheDir.resolve("repository"), NoOpRunnerLogger.INSTANCE),
                        NoOpRunnerLogger.INSTANCE,
                        Duration.ofSeconds(1));

        long start = System.currentTimeMillis();
        ClasspathResolutionResult result = timedStage.resolve(projectDir, new ArrayList<>());
        long elapsed = System.currentTimeMillis() - start;

        assertNull(result, "Timed-out Stage 2 should fall through");
        assertTrue(
                elapsed < 4_000,
                "Configured 1s timeout should stop dependency:tree promptly, took "
                        + elapsed
                        + "ms");
    }

    // ─── Maven pom.xml parsing ────────────────────────────────────────────────

    @Test
    @DisplayName("parseMavenDependencies extracts compile-scoped dependencies")
    void parseMavenDependenciesExtractsCompileScopedDependencies() throws Exception {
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
                        <dependency>
                            <groupId>com.google.guava</groupId>
                            <artifactId>guava</artifactId>
                            <version>32.1.2-jre</version>
                        </dependency>
                    </dependencies>
                </project>\
                """);

        List<String> coords = staticParser().parseMavenDependencies(projectDir);

        assertEquals(2, coords.size());
        assertTrue(coords.contains("org.apache.commons:commons-lang3:3.12.0"));
        assertTrue(coords.contains("com.google.guava:guava:32.1.2-jre"));
    }

    @Test
    @DisplayName("parseMavenDependencies includes test-scoped dependencies")
    void parseMavenDependenciesIncludesTestScopedDependencies() throws Exception {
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
                        <dependency>
                            <groupId>org.junit.jupiter</groupId>
                            <artifactId>junit-jupiter</artifactId>
                            <version>5.10.0</version>
                            <scope>test</scope>
                        </dependency>
                    </dependencies>
                </project>\
                """);

        List<String> coords = staticParser().parseMavenDependencies(projectDir);

        assertEquals(2, coords.size(), "Test dependency should not be excluded");
        assertEquals("org.apache.commons:commons-lang3:3.12.0", first(coords));
    }

    @Test
    @DisplayName("parseMavenDependencies includes provided-scoped dependencies")
    void parseMavenDependenciesIncludesProvidedScopedDependencies() throws Exception {
        Files.writeString(
                projectDir.resolve("pom.xml"),
                """
                <project>
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>com.example</groupId>
                    <artifactId>app</artifactId>
                    <version>1.0</version>
                    <dependencies>
                        <dependency>
                            <groupId>javax.servlet</groupId>
                            <artifactId>javax.servlet-api</artifactId>
                            <version>4.0.1</version>
                            <scope>provided</scope>
                        </dependency>
                    </dependencies>
                </project>\
                """);

        List<String> coords = staticParser().parseMavenDependencies(projectDir);
        assertEquals(
                1,
                coords.size(),
                "Provided dependency must be included for compile-time type resolution");
        assertTrue(coords.contains("javax.servlet:javax.servlet-api:4.0.1"));
    }

    @Test
    @DisplayName("parseMavenDependencies skips dependency with property-placeholder version")
    void parseMavenDependenciesSkipsDependencyWithPropertyPlaceholderVersion() throws Exception {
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
                            <version>${commons.version}</version>
                        </dependency>
                        <dependency>
                            <groupId>com.google.guava</groupId>
                            <artifactId>guava</artifactId>
                            <version>32.1.2-jre</version>
                        </dependency>
                    </dependencies>
                </project>\
                """);

        List<String> coords = staticParser().parseMavenDependencies(projectDir);
        assertEquals(1, coords.size(), "Dependency with property version should be skipped");
        assertEquals("com.google.guava:guava:32.1.2-jre", first(coords));
    }

    @Test
    @DisplayName("parseMavenDependencies returns empty list when pom_xml absent")
    void parseMavenDependenciesReturnsEmptyListWhenPomXmlAbsent() throws Exception {
        List<String> coords = staticParser().parseMavenDependencies(projectDir);
        assertEquals(0, coords.size());
    }

    @Test
    @DisplayName("parseMavenDependencies returns empty list for malformed pom_xml")
    void parseMavenDependenciesReturnsEmptyListForMalformedPomXml() throws Exception {
        Files.writeString(projectDir.resolve("pom.xml"), "this is not xml");
        List<String> coords = staticParser().parseMavenDependencies(projectDir);
        assertEquals(
                0, coords.size(), "Malformed pom.xml should not throw, should return empty list");
    }

    @Test
    @DisplayName("parseMavenDependencies excludes runtime-scoped dependencies")
    void parseMavenDependenciesExcludesRuntimeScopedDependencies() throws Exception {
        Files.writeString(
                projectDir.resolve("pom.xml"),
                """
                <project>
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>com.example</groupId>
                    <artifactId>app</artifactId>
                    <version>1.0</version>
                    <dependencies>
                        <dependency>
                            <groupId>org.postgresql</groupId>
                            <artifactId>postgresql</artifactId>
                            <version>42.7.0</version>
                            <scope>runtime</scope>
                        </dependency>
                    </dependencies>
                </project>\
                """);

        List<String> coords = staticParser().parseMavenDependencies(projectDir);
        assertEquals(0, coords.size(), "runtime-scoped dependency must be excluded");
    }

    // ─── Static Gradle build file parsing ────────────────────────────────────

    @Test
    @DisplayName("parseGradleDependenciesStatically extracts Kotlin DSL string coordinates")
    void parseGradleDependenciesStaticallyExtractsKotlinDslStringCoordinates() throws Exception {
        Files.writeString(
                projectDir.resolve("build.gradle.kts"),
                """
                dependencies {
                    implementation("org.apache.commons:commons-lang3:3.12.0")
                    implementation("com.google.guava:guava:32.1.2-jre")
                    testImplementation("org.junit.jupiter:junit-jupiter:5.10.0")
                }\
                """);

        List<String> coords = staticParser().parseGradleDependenciesStatically(projectDir);

        assertTrue(
                coords.contains("org.apache.commons:commons-lang3:3.12.0"),
                "Should find commons-lang3");
        assertTrue(coords.contains("com.google.guava:guava:32.1.2-jre"), "Should find guava");
        assertTrue(
                coords.contains("org.junit.jupiter:junit-jupiter:5.10.0"),
                "Should find junit (no scope filter)");
    }

    @Test
    @DisplayName("parseGradleDependenciesStatically extracts Groovy DSL single-quoted coordinates")
    void parseGradleDependenciesStaticallyExtractsGroovyDslSingleQuotedCoordinates()
            throws Exception {
        Files.writeString(
                projectDir.resolve("build.gradle"),
                """
                dependencies {
                    implementation 'org.springframework:spring-core:6.1.0'
                    runtimeOnly 'ch.qos.logback:logback-classic:1.4.11'
                }\
                """);

        List<String> coords = staticParser().parseGradleDependenciesStatically(projectDir);

        assertTrue(coords.contains("org.springframework:spring-core:6.1.0"));
        assertFalse(
                coords.contains("ch.qos.logback:logback-classic:1.4.11"),
                "runtimeOnly dep must not appear on compile classpath");
    }

    @Test
    @DisplayName("parseGradleDependenciesStatically prefers build_gradle_kts over build_gradle")
    void parseGradleDependenciesStaticallyPrefersBuildGradleKtsOverBuildGradle() throws Exception {
        Files.writeString(
                projectDir.resolve("build.gradle.kts"),
                """
                dependencies {
                    implementation("com.google.guava:guava:32.1.2-jre")
                }\
                """);
        Files.writeString(
                projectDir.resolve("build.gradle"),
                """
                dependencies {
                    implementation 'org.apache.commons:commons-lang3:3.12.0'
                }\
                """);

        List<String> coords = staticParser().parseGradleDependenciesStatically(projectDir);

        assertTrue(
                coords.contains("com.google.guava:guava:32.1.2-jre"), "KTS should take precedence");
        assertTrue(
                coords.stream().noneMatch(it -> it.contains("commons-lang3")),
                "Groovy file should not be read");
    }

    @Test
    @DisplayName("parseGradleDependenciesStatically returns empty list when no build file")
    void parseGradleDependenciesStaticallyReturnsEmptyListWhenNoBuildFile() throws Exception {
        List<String> coords = staticParser().parseGradleDependenciesStatically(projectDir);
        assertEquals(0, coords.size());
    }

    @Test
    @DisplayName("parseGradleDependenciesStatically scans subproject build files")
    void parseGradleDependenciesStaticallyScansSubprojectBuildFiles() throws Exception {
        // Root settings declares two subprojects
        Files.writeString(
                projectDir.resolve("settings.gradle.kts"),
                """
                include(":core", ":api")\
                """);
        Files.writeString(
                projectDir.resolve("build.gradle.kts"),
                """
                dependencies {
                    implementation("com.google.guava:guava:32.1.2-jre")
                }\
                """);
        File coreDir = projectDir.resolve("core").toFile();
        coreDir.mkdirs();
        Files.writeString(
                coreDir.toPath().resolve("build.gradle.kts"),
                """
                dependencies {
                    implementation("org.apache.commons:commons-lang3:3.12.0")
                }\
                """);
        File apiDir = projectDir.resolve("api").toFile();
        apiDir.mkdirs();
        Files.writeString(
                apiDir.toPath().resolve("build.gradle"),
                """
                dependencies {
                    implementation 'org.slf4j:slf4j-api:2.0.0'
                }\
                """);

        List<String> coords = staticParser().parseGradleDependenciesStatically(projectDir);

        assertTrue(
                coords.contains("com.google.guava:guava:32.1.2-jre"),
                "Root project dependency should be found");
        assertTrue(
                coords.contains("org.apache.commons:commons-lang3:3.12.0"),
                ":core subproject dependency should be found");
        assertTrue(
                coords.contains("org.slf4j:slf4j-api:2.0.0"),
                ":api subproject dependency should be found");
    }

    @Test
    @DisplayName("parseGradleDependenciesStatically deduplicates identical coordinates")
    void parseGradleDependenciesStaticallyDeduplicatesIdenticalCoordinates() throws Exception {
        Files.writeString(
                projectDir.resolve("build.gradle.kts"),
                """
                dependencies {
                    implementation("com.google.guava:guava:32.1.2-jre")
                    implementation("com.google.guava:guava:32.1.2-jre")
                }\
                """);

        List<String> coords = staticParser().parseGradleDependenciesStatically(projectDir);
        assertEquals(
                coords.stream().distinct().toList(), coords, "Coordinates should be deduplicated");
    }

    @Test
    @DisplayName("parseGradleDependenciesStatically ignores BOM and platform entries")
    void parseGradleDependenciesStaticallyIgnoresBomAndPlatformEntries() throws Exception {
        Files.writeString(
                projectDir.resolve("build.gradle.kts"),
                """
                dependencies {
                    implementation(platform("org.springframework.boot:spring-boot-dependencies:3.2.0"))
                    implementation("org.springframework:spring-core:6.1.0")
                }\
                """);

        List<String> coords = staticParser().parseGradleDependenciesStatically(projectDir);
        assertTrue(
                coords.stream().noneMatch(it -> it.contains("platform") || it.contains("bom")),
                "BOM entries should be ignored");
        assertTrue(
                coords.stream().anyMatch(it -> it.contains("spring-core")),
                "Regular dependency should be included");
    }

    @Test
    @DisplayName("parseGradleDependenciesStatically excludes runtimeOnly dependencies")
    void parseGradleDependenciesStaticallyExcludesRuntimeOnlyDependencies() throws Exception {
        Files.writeString(
                projectDir.resolve("build.gradle.kts"),
                """
                dependencies {
                    implementation("org.apache.commons:commons-lang3:3.12.0")
                    runtimeOnly("org.postgresql:postgresql:42.7.0")
                }\
                """);

        List<String> coords = staticParser().parseGradleDependenciesStatically(projectDir);

        assertTrue(
                coords.contains("org.apache.commons:commons-lang3:3.12.0"),
                "compile-time dep must be included");
        assertFalse(
                coords.contains("org.postgresql:postgresql:42.7.0"),
                "runtimeOnly dep must not appear on classpath");
    }

    // ─── Gradle dependencies task output parsing ──────────────────────────────

    @Test
    @DisplayName("parseGradleDependencyTaskOutput extracts simple coordinates")
    void parseGradleDependencyTaskOutputExtractsSimpleCoordinates() throws Exception {
        String output =
                """
                compileClasspath - Compile classpath for source set 'main'.
                +--- org.apache.commons:commons-lang3:3.12.0
                \\--- com.google.guava:guava:32.1.2-jre\
                """;

        List<String> coords = stage().parseGradleDependencyTaskOutput(output);

        assertTrue(coords.contains("org.apache.commons:commons-lang3:3.12.0"));
        assertTrue(coords.contains("com.google.guava:guava:32.1.2-jre"));
    }

    @Test
    @DisplayName("parseGradleDependencyTaskOutput uses resolved version when overridden")
    void parseGradleDependencyTaskOutputUsesResolvedVersionWhenOverridden() throws Exception {
        String output =
                """
                compileClasspath - Compile classpath for source set 'main'.
                +--- com.google.guava:guava:30.0-jre -> 32.1.2-jre
                \\--- org.springframework:spring-core:5.3.0 -> 6.1.0\
                """;

        List<String> coords = stage().parseGradleDependencyTaskOutput(output);

        assertTrue(
                coords.contains("com.google.guava:guava:32.1.2-jre"),
                "Should use resolved version after ->");
        assertTrue(
                coords.contains("org.springframework:spring-core:6.1.0"),
                "Should use resolved version after ->");
        assertFalse(
                coords.stream().anyMatch(it -> it.contains("30.0") || it.contains("5.3.0")),
                "Should not contain declared version");
    }

    @Test
    @DisplayName("parseGradleDependencyTaskOutput handles nested transitive dependencies")
    void parseGradleDependencyTaskOutputHandlesNestedTransitiveDependencies() throws Exception {
        String output =
                """
                compileClasspath - Compile classpath for source set 'main'.
                +--- org.springframework.boot:spring-boot-starter-web:3.2.0
                |    +--- org.springframework.boot:spring-boot-starter:3.2.0
                |    |    \\--- org.springframework.boot:spring-boot:3.2.0
                |    \\--- org.springframework:spring-webmvc:6.1.0
                \\--- com.google.guava:guava:32.1.2-jre\
                """;

        List<String> coords = stage().parseGradleDependencyTaskOutput(output);

        assertTrue(coords.contains("org.springframework.boot:spring-boot-starter-web:3.2.0"));
        assertTrue(coords.contains("org.springframework.boot:spring-boot-starter:3.2.0"));
        assertTrue(coords.contains("org.springframework.boot:spring-boot:3.2.0"));
        assertTrue(coords.contains("org.springframework:spring-webmvc:6.1.0"));
        assertTrue(coords.contains("com.google.guava:guava:32.1.2-jre"));
    }

    @Test
    @DisplayName("parseGradleDependencyTaskOutput deduplicates across configurations")
    void parseGradleDependencyTaskOutputDeduplicatesAcrossConfigurations() throws Exception {
        String output =
                """
                compileClasspath - Compile classpath for source set 'main'.
                \\--- com.google.guava:guava:32.1.2-jre

                runtimeClasspath - Runtime classpath of source set 'main'.
                \\--- com.google.guava:guava:32.1.2-jre\
                """;

        List<String> coords = stage().parseGradleDependencyTaskOutput(output);

        assertEquals(1, coords.size(), "Duplicate coordinates should be deduplicated");
        assertTrue(coords.contains("com.google.guava:guava:32.1.2-jre"));
    }

    @Test
    @DisplayName("parseGradleDependencyTaskOutput skips FAILED resolutions")
    void parseGradleDependencyTaskOutputSkipsFailedResolutions() throws Exception {
        String output =
                """
                compileClasspath - Compile classpath for source set 'main'.
                +--- com.example:missing-artifact:1.0 FAILED
                \\--- com.google.guava:guava:32.1.2-jre\
                """;

        List<String> coords = stage().parseGradleDependencyTaskOutput(output);

        assertFalse(
                coords.stream().anyMatch(it -> it.contains("FAILED")),
                "FAILED entries should be excluded");
        assertTrue(coords.contains("com.google.guava:guava:32.1.2-jre"));
    }

    @Test
    @DisplayName("parseGradleDependencyTaskOutput returns empty list for empty output")
    void parseGradleDependencyTaskOutputReturnsEmptyListForEmptyOutput() throws Exception {
        List<String> coords = stage().parseGradleDependencyTaskOutput("");
        assertEquals(0, coords.size());
    }

    @Test
    @DisplayName("parseGradleDependencyTaskOutput aggregates dependencies from multiple projects")
    void parseGradleDependencyTaskOutputAggregatesDependenciesFromMultipleProjects()
            throws Exception {
        // Simulates output from running both root and subproject dependencies tasks
        String output =
                """
                > Task :dependencies

                compileClasspath - Compile classpath for source set 'main'.
                \\--- org.apache.commons:commons-lang3:3.12.0

                > Task :api:dependencies

                compileClasspath - Compile classpath for source set 'main'.
                \\--- com.google.guava:guava:32.1.2-jre\
                """;

        List<String> coords = stage().parseGradleDependencyTaskOutput(output);

        assertTrue(coords.contains("org.apache.commons:commons-lang3:3.12.0"));
        assertTrue(coords.contains("com.google.guava:guava:32.1.2-jre"));
    }

    @Test
    @DisplayName(
            "parseGradleDependencyTaskOutput includes dependencies from testCompileClasspath"
                    + " configuration")
    void parseGradleDependencyTaskOutputIncludesDependenciesFromTestCompileClasspathConfiguration()
            throws Exception {
        String output =
                """
                testCompileClasspath - Compile classpath for source set 'test'.
                \\--- junit:junit:4.13.2\
                """;

        List<String> coords = stage().parseGradleDependencyTaskOutput(output);

        assertTrue(
                coords.contains("junit:junit:4.13.2"),
                "test compile classpath dep must be included");
    }

    @Test
    @DisplayName(
            "parseGradleDependencyTaskOutput excludes dependencies from runtimeClasspath"
                    + " configuration")
    void parseGradleDependencyTaskOutputExcludesDependenciesFromRuntimeClasspathConfiguration()
            throws Exception {
        String output =
                """
                compileClasspath - Compile classpath for source set 'main'.
                \\--- org.apache.commons:commons-lang3:3.12.0

                runtimeClasspath - Runtime classpath for source set 'main'.
                \\--- org.postgresql:postgresql:42.7.0\
                """;

        List<String> coords = stage().parseGradleDependencyTaskOutput(output);

        assertTrue(coords.contains("org.apache.commons:commons-lang3:3.12.0"));
        assertFalse(
                coords.contains("org.postgresql:postgresql:42.7.0"),
                "runtime-only dependency must not appear on compile classpath");
    }

    @Test
    @DisplayName(
            "parseGradleDependencyTaskOutput excludes dependencies from testRuntimeClasspath"
                    + " configuration")
    void parseGradleDependencyTaskOutputExcludesDependenciesFromTestRuntimeClasspathConfiguration()
            throws Exception {
        String output =
                """
                testCompileClasspath - Compile classpath for source set 'test'.
                \\--- junit:junit:4.13.2

                testRuntimeClasspath - Runtime classpath for source set 'test'.
                \\--- ch.qos.logback:logback-classic:1.4.0\
                """;

        List<String> coords = stage().parseGradleDependencyTaskOutput(output);

        assertTrue(coords.contains("junit:junit:4.13.2"));
        assertFalse(
                coords.contains("ch.qos.logback:logback-classic:1.4.0"),
                "test runtime-only dependency must not appear on classpath");
    }

    // ─── Maven dependency:tree output parsing ─────────────────────────────────

    @Test
    @DisplayName("parseMavenDependencyTreeOutput includes compile-scoped dependencies")
    void parseMavenDependencyTreeOutputIncludesCompileScopedDependencies() throws Exception {
        String output = "[INFO] +- org.apache.commons:commons-lang3:jar:3.12.0:compile";
        List<String> coords = stage().parseMavenDependencyTreeOutput(output);
        assertTrue(coords.contains("org.apache.commons:commons-lang3:3.12.0"));
    }

    @Test
    @DisplayName("parseMavenDependencyTreeOutput includes provided-scoped dependencies")
    void parseMavenDependencyTreeOutputIncludesProvidedScopedDependencies() throws Exception {
        String output = "[INFO] +- javax.servlet:javax.servlet-api:jar:4.0.1:provided";
        List<String> coords = stage().parseMavenDependencyTreeOutput(output);
        assertTrue(
                coords.contains("javax.servlet:javax.servlet-api:4.0.1"),
                "provided-scoped dep must be included for compile-time type resolution");
    }

    @Test
    @DisplayName("parseMavenDependencyTreeOutput includes test-scoped dependencies")
    void parseMavenDependencyTreeOutputIncludesTestScopedDependencies() throws Exception {
        String output = "[INFO] +- junit:junit:jar:4.13.2:test";
        List<String> coords = stage().parseMavenDependencyTreeOutput(output);
        assertTrue(
                coords.contains("junit:junit:4.13.2"),
                "test-scoped dep must be included for test source type resolution");
    }

    @Test
    @DisplayName("parseMavenDependencyTreeOutput excludes runtime-scoped dependencies")
    void parseMavenDependencyTreeOutputExcludesRuntimeScopedDependencies() throws Exception {
        String output = "[INFO] +- org.postgresql:postgresql:jar:42.7.0:runtime";
        List<String> coords = stage().parseMavenDependencyTreeOutput(output);
        assertFalse(
                coords.contains("org.postgresql:postgresql:42.7.0"),
                "runtime-scoped dependency must not appear on compile classpath");
    }

    @Test
    @DisplayName("parseMavenDependencyTreeOutput excludes system-scoped dependencies")
    void parseMavenDependencyTreeOutputExcludesSystemScopedDependencies() throws Exception {
        String output = "[INFO] +- com.sun:tools:jar:1.8:system";
        List<String> coords = stage().parseMavenDependencyTreeOutput(output);
        assertFalse(
                coords.contains("com.sun:tools:1.8"),
                "system-scoped dependency must not appear on compile classpath");
    }

    // ─── Subproject discovery ─────────────────────────────────────────────────

    @Test
    @DisplayName("discoverSubprojects finds subprojects from Kotlin DSL settings")
    void discoverSubprojectsFindsSubprojectsFromKotlinDslSettings() throws Exception {
        Files.writeString(
                projectDir.resolve("settings.gradle.kts"),
                """
                rootProject.name = "my-app"
                include(":api")
                include(":core", ":web")\
                """);

        List<String> subs = staticParser().discoverSubprojects(projectDir);

        assertTrue(subs.contains(":api"));
        assertTrue(subs.contains(":core"));
        assertTrue(subs.contains(":web"));
    }

    @Test
    @DisplayName("discoverSubprojects normalizes Kotlin DSL include without leading colon")
    void discoverSubprojectsNormalizesKotlinDslIncludeWithoutLeadingColon() throws Exception {
        Files.writeString(
                projectDir.resolve("settings.gradle.kts"),
                """
                rootProject.name = "my-app"
                include("api")
                include("core", "web")\
                """);

        List<String> subs = staticParser().discoverSubprojects(projectDir);

        assertEquals(List.of(":api", ":core", ":web"), subs);
    }

    @Test
    @DisplayName("discoverSubprojects normalizes nested Kotlin DSL include path")
    void discoverSubprojectsNormalizesNestedKotlinDslIncludePath() throws Exception {
        Files.writeString(
                projectDir.resolve("settings.gradle.kts"),
                """
                include("services:api")\
                """);

        List<String> subs = staticParser().discoverSubprojects(projectDir);

        assertEquals(List.of(":services:api"), subs);
    }

    @Test
    @DisplayName("discoverSubprojects finds subprojects from Groovy DSL settings")
    void discoverSubprojectsFindsSubprojectsFromGroovyDslSettings() throws Exception {
        Files.writeString(
                projectDir.resolve("settings.gradle"),
                """
                rootProject.name = 'my-app'
                include ':service'
                include ':common'\
                """);

        List<String> subs = staticParser().discoverSubprojects(projectDir);

        assertTrue(subs.contains(":service"));
        assertTrue(subs.contains(":common"));
    }

    @Test
    @DisplayName("discoverSubprojects prefers settings_gradle_kts over settings_gradle")
    void discoverSubprojectsPrefersSettingsGradleKtsOverSettingsGradle() throws Exception {
        Files.writeString(
                projectDir.resolve("settings.gradle.kts"),
                """
                include(":from-kts")\
                """);
        Files.writeString(
                projectDir.resolve("settings.gradle"),
                """
                include ':from-groovy'\
                """);

        List<String> subs = staticParser().discoverSubprojects(projectDir);

        assertTrue(subs.contains(":from-kts"), "KTS settings should take precedence");
        assertFalse(subs.contains(":from-groovy"), "Groovy settings should not be read");
    }

    @Test
    @DisplayName("discoverSubprojects returns empty list when no settings file")
    void discoverSubprojectsReturnsEmptyListWhenNoSettingsFile() throws Exception {
        List<String> subs = staticParser().discoverSubprojects(projectDir);
        assertEquals(0, subs.size());
    }

    // ─── Version catalog parsing ──────────────────────────────────────────────

    @Test
    @DisplayName("parseCatalogLibraryEntry resolves module + version.ref")
    void parseCatalogLibraryEntryResolvesModuleVersionRef() throws Exception {
        Map<String, String> versions = Map.of("guava", "32.1.2-jre");
        String line = "guava = { module = \"com.google.guava:guava\", version.ref = \"guava\" }";
        assertEquals(
                "com.google.guava:guava:32.1.2-jre",
                staticParser().parseCatalogLibraryEntry(line, versions));
    }

    @Test
    @DisplayName("parseCatalogLibraryEntry resolves module + inline version")
    void parseCatalogLibraryEntryResolvesModuleInlineVersion() throws Exception {
        String line =
                """
                logback = { module = "ch.qos.logback:logback-classic", version = "1.4.11" }\
                """;
        assertEquals(
                "ch.qos.logback:logback-classic:1.4.11",
                staticParser().parseCatalogLibraryEntry(line, Map.of()));
    }

    @Test
    @DisplayName("parseCatalogLibraryEntry resolves group+name + version.ref")
    void parseCatalogLibraryEntryResolvesGroupNameVersionRef() throws Exception {
        Map<String, String> versions = Map.of("spring", "6.1.0");
        String line =
                """
                spring-core = { group = "org.springframework", name = "spring-core", version.ref = "spring" }\
                """;
        assertEquals(
                "org.springframework:spring-core:6.1.0",
                staticParser().parseCatalogLibraryEntry(line, versions));
    }

    @Test
    @DisplayName("parseCatalogLibraryEntry resolves group+name + inline version")
    void parseCatalogLibraryEntryResolvesGroupNameInlineVersion() throws Exception {
        String line =
                """
                spring-web = { group = "org.springframework", name = "spring-web", version = "6.1.0" }\
                """;
        assertEquals(
                "org.springframework:spring-web:6.1.0",
                staticParser().parseCatalogLibraryEntry(line, Map.of()));
    }

    @Test
    @DisplayName("parseCatalogLibraryEntry resolves string literal form")
    void parseCatalogLibraryEntryResolvesStringLiteralForm() throws Exception {
        String line = "utils = \"com.example:utils:1.0.0\"";
        assertEquals(
                "com.example:utils:1.0.0", staticParser().parseCatalogLibraryEntry(line, Map.of()));
    }

    @Test
    @DisplayName("parseCatalogLibraryEntry returns null when version.ref has no mapping")
    void parseCatalogLibraryEntryReturnsNullWhenVersionRefHasNoMapping() throws Exception {
        String line = "lib = { module = \"com.example:lib\", version.ref = \"missing\" }";
        assertFalse(
                staticParser().parseCatalogLibraryEntry(line, Map.of()) != null,
                "Unknown version.ref should yield null");
    }

    @Test
    @DisplayName("parseCatalogLibraryEntry returns null when no version present")
    void parseCatalogLibraryEntryReturnsNullWhenNoVersionPresent() throws Exception {
        String line = "lib = { module = \"com.example:lib\" }";
        assertEquals(null, staticParser().parseCatalogLibraryEntry(line, Map.of()));
    }

    @Test
    @DisplayName("parseVersionCatalogs reads libs.versions.toml and resolves all library forms")
    void parseVersionCatalogsReadsLibsVersionsTomlAndResolvesAllLibraryForms() throws Exception {
        File gradleDir = projectDir.resolve("gradle").toFile();
        gradleDir.mkdirs();
        Files.writeString(
                gradleDir.toPath().resolve("libs.versions.toml"),
                """
                [versions]
                guava = "32.1.2-jre"
                spring = "6.1.0"

                [libraries]
                # module + version.ref
                guava = { module = "com.google.guava:guava", version.ref = "guava" }
                # module + inline version
                logback = { module = "ch.qos.logback:logback-classic", version = "1.4.11" }
                # group + name + version.ref
                spring-core = { group = "org.springframework", name = "spring-core", version.ref = "spring" }
                # string literal
                commons = "org.apache.commons:commons-lang3:3.12.0"

                [bundles]
                web = ["guava", "spring-core"]\
                """);

        List<String> coords = staticParser().parseVersionCatalogs(projectDir);

        assertTrue(coords.contains("com.google.guava:guava:32.1.2-jre"));
        assertTrue(coords.contains("ch.qos.logback:logback-classic:1.4.11"));
        assertTrue(coords.contains("org.springframework:spring-core:6.1.0"));
        assertTrue(coords.contains("org.apache.commons:commons-lang3:3.12.0"));
    }

    @Test
    @DisplayName("parseVersionCatalogs returns empty when no gradle/ directory")
    void parseVersionCatalogsReturnsEmptyWhenNoGradleDirectory() throws Exception {
        assertEquals(List.of(), staticParser().parseVersionCatalogs(projectDir));
    }

    @Test
    @DisplayName("parseVersionCatalogs ignores comments and blank lines")
    void parseVersionCatalogsIgnoresCommentsAndBlankLines() throws Exception {
        File gradleDir = projectDir.resolve("gradle").toFile();
        gradleDir.mkdirs();
        Files.writeString(
                gradleDir.toPath().resolve("libs.versions.toml"),
                """
                # top comment
                [versions]
                # version comment
                guava = "32.1.2-jre"

                [libraries]
                # library comment
                guava = { module = "com.google.guava:guava", version.ref = "guava" }\
                """);

        List<String> coords = staticParser().parseVersionCatalogs(projectDir);
        assertEquals(List.of("com.google.guava:guava:32.1.2-jre"), coords);
    }

    @Test
    @DisplayName("parseGradleDependenciesStatically includes version catalog coordinates")
    void parseGradleDependenciesStaticallyIncludesVersionCatalogCoordinates() throws Exception {
        Files.writeString(
                projectDir.resolve("build.gradle.kts"),
                """
                dependencies {
                    implementation(libs.guava)
                    implementation("org.apache.commons:commons-lang3:3.12.0")
                }\
                """);
        File gradleDir = projectDir.resolve("gradle").toFile();
        gradleDir.mkdirs();
        Files.writeString(
                gradleDir.toPath().resolve("libs.versions.toml"),
                """
                [versions]
                guava = "32.1.2-jre"

                [libraries]
                guava = { module = "com.google.guava:guava", version.ref = "guava" }\
                """);

        List<String> coords = staticParser().parseGradleDependenciesStatically(projectDir);

        assertTrue(
                coords.contains("com.google.guava:guava:32.1.2-jre"),
                "Catalog-resolved dependency should be present");
        assertTrue(
                coords.contains("org.apache.commons:commons-lang3:3.12.0"),
                "Literal dependency should still be present");
    }

    // ─── Maven Resolver session configuration ─────────────────────────────────

    @Test
    @DisplayName(
            "resolve resolves artifact from local repository without 'No local repository"
                    + " manager' error")
    void resolveResolvesArtifactFromLocalRepositoryWithoutNoLocalRepositoryManagerError()
            throws Exception {
        // Regression test: newSession() previously closed the bootstrap session via .use{}
        // which could invalidate the LocalRepositoryManager, resulting in
        // "No local repository manager or local repositories set on session" for every
        // artifact — so Stage 2 always produced an empty classpath.
        //
        // We seed a minimal JAR into cacheDir/repository at the expected Maven path,
        // declare it as a dependency in pom.xml, and verify resolve finds it.

        String group = "com.example.test";
        String artifact = "fake-lib";
        String version = "1.0";
        String groupPath = group.replace('.', '/');
        File artifactDir =
                cacheDir.resolve("repository/" + groupPath + "/" + artifact + "/" + version)
                        .toFile();
        artifactDir.mkdirs();
        // Create a minimal valid JAR (ZIP with MANIFEST.MF)
        File jarFile = new File(artifactDir, artifact + "-" + version + ".jar");
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(jarFile))) {
            zip.putNextEntry(new ZipEntry("META-INF/MANIFEST.MF"));
            zip.write("Manifest-Version: 1.0\n".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        // Also seed a minimal POM so Maven Resolver can find the artifact metadata
        File pomFile = new File(artifactDir, artifact + "-" + version + ".pom");
        Files.writeString(
                pomFile.toPath(),
                "<project>\n"
                        + "                       <modelVersion>4.0.0</modelVersion>\n"
                        + "                       <groupId>"
                        + group
                        + "</groupId>\n"
                        + "                       <artifactId>"
                        + artifact
                        + "</artifactId>\n"
                        + "                       <version>"
                        + version
                        + "</version>\n"
                        + "                   </project>");

        Files.writeString(
                projectDir.resolve("pom.xml"),
                String.join(
                        "\n",
                        "<project>",
                        "    <modelVersion>4.0.0</modelVersion>",
                        "    <groupId>com.example</groupId>",
                        "    <artifactId>my-app</artifactId>",
                        "    <version>1.0</version>",
                        "    <dependencies>",
                        "        <dependency>",
                        "            <groupId>" + group + "</groupId>",
                        "            <artifactId>" + artifact + "</artifactId>",
                        "            <version>" + version + "</version>",
                        "        </dependency>",
                        "    </dependencies>",
                        "</project>"));

        ClasspathResolutionResult resolved =
                stageWithMavenTree(
                                "[INFO] +- "
                                        + group
                                        + ":"
                                        + artifact
                                        + ":jar:"
                                        + version
                                        + ":compile")
                        .resolve(projectDir, new ArrayList<>());
        assertNotNull(resolved);
        assertTrue(
                resolved.classpath().stream()
                        .anyMatch(it ->
                                it.getFileName()
                                        .toString()
                                        .equals(artifact + "-" + version + ".jar")),
                "Should resolve the local artifact; resolved: " + resolved.classpath());
    }

    // ─── Conflict resolution (single-pass batch resolution) ──────────────────

    private record Dep(String artifactId, String version) {}

    private static void publishArtifact(
            Path fakeRemote,
            String group,
            String groupPath,
            String artifactId,
            String version,
            List<Dep> deps)
            throws Exception {
        Path dir = fakeRemote.resolve(groupPath + "/" + artifactId + "/" + version);
        Files.createDirectories(dir);
        String depsXml =
                deps.stream()
                        .map(d ->
                                "<dependency><groupId>"
                                        + group
                                        + "</groupId>"
                                        + "<artifactId>"
                                        + d.artifactId()
                                        + "</artifactId><version>"
                                        + d.version()
                                        + "</version></dependency>")
                        .collect(Collectors.joining("\n"));
        Files.writeString(
                dir.resolve(artifactId + "-" + version + ".pom"),
                "<?xml version=\"1.0\"?>\n"
                        + "<project>\n"
                        + "  <modelVersion>4.0.0</modelVersion>\n"
                        + "  <groupId>"
                        + group
                        + "</groupId>\n"
                        + "  <artifactId>"
                        + artifactId
                        + "</artifactId>\n"
                        + "  <version>"
                        + version
                        + "</version>\n"
                        + "  "
                        + (!depsXml.isEmpty() ? "<dependencies>" + depsXml + "</dependencies>" : "")
                        + "\n"
                        + "</project>");
        new JarOutputStream(
                        new FileOutputStream(
                                dir.resolve(artifactId + "-" + version + ".jar").toFile()))
                .close();
    }

    @Test
    @DisplayName("resolve resolves only declared direct deps — transitive shared-util is absent")
    void resolveResolvesOnlyDeclaredDirectDepsTransitiveSharedUtilIsAbsent() throws Exception {
        // resolve uses resolveArtifactsDirectly for all coordinate sources,
        // so only the explicitly declared dep JARs are downloaded (no POM traversal).
        // Transitive dependencies (like shared-util) are intentionally omitted to
        // avoid the overhead of POM downloads; OpenRewrite handles JavaType.Unknown for
        // missing transitives. Conflict resolution for transitives is therefore not
        // applicable in this path.
        String group = "conflict.test";
        String groupPath = group.replace('.', '/');
        Path fakeRemote = cacheDir.resolve("fake-remote");

        publishArtifact(fakeRemote, group, groupPath, "shared-util", "1.0", List.of());
        publishArtifact(fakeRemote, group, groupPath, "shared-util", "2.0", List.of());
        publishArtifact(
                fakeRemote,
                group,
                groupPath,
                "dep-alpha",
                "1.0",
                List.of(new Dep("shared-util", "1.0")));
        publishArtifact(
                fakeRemote,
                group,
                groupPath,
                "dep-beta",
                "1.0",
                List.of(new Dep("shared-util", "2.0")));

        Files.writeString(
                projectDir.resolve("pom.xml"),
                "<project>\n"
                        + "  <modelVersion>4.0.0</modelVersion>\n"
                        + "  <groupId>com.example</groupId>\n"
                        + "  <artifactId>my-app</artifactId>\n"
                        + "  <version>1.0</version>\n"
                        + "  <dependencies>\n"
                        + "    <dependency><groupId>"
                        + group
                        + "</groupId><artifactId>dep-alpha</artifactId><version>1.0</version></dependency>\n"
                        + "    <dependency><groupId>"
                        + group
                        + "</groupId><artifactId>dep-beta</artifactId><version>1.0</version></dependency>\n"
                        + "  </dependencies>\n"
                        + "</project>");

        RepositorySystem system = new RepositorySystemSupplier().get();
        Path localCache = cacheDir.resolve("local-cache");
        Files.createDirectories(localCache);
        RepositorySystemSession session =
                system.createSessionBuilder()
                        .withLocalRepositories(new LocalRepository(localCache))
                        .setSystemProperties(System.getProperties())
                        .setDependencyGraphTransformer(
                                new ClassicConflictResolver(
                                        new NearestVersionSelector(),
                                        new JavaScopeSelector(),
                                        new SimpleOptionalitySelector(),
                                        new JavaScopeDeriver()))
                        .setConfigProperty(ConfigurationProperties.CONNECT_TIMEOUT, 5_000)
                        .setConfigProperty(ConfigurationProperties.REQUEST_TIMEOUT, 5_000)
                        .setConfigProperty(
                                "aether.remoteRepositoryFilter.prefixes.resolvePrefixFiles", false)
                        .setIgnoreArtifactDescriptorRepositories(true)
                        .build();
        List<RemoteRepository> fakeRemoteRepo =
                List.of(
                        new RemoteRepository.Builder(
                                        "fake-central", "default", fakeRemote.toUri().toString())
                                .build());
        AetherContext ctx = new AetherContext(system, session, fakeRemoteRepo);

        ClasspathResolutionResult resolved =
                stageWithMavenTree(
                                "[INFO] +- "
                                        + group
                                        + ":dep-alpha:jar:1.0:compile\n"
                                        + "[INFO] +- "
                                        + group
                                        + ":dep-beta:jar:1.0:compile",
                                ctx)
                        .resolve(projectDir, new ArrayList<>());
        assertNotNull(resolved);

        // Only the two direct deps should be resolved — no transitive shared-util
        List<Path> depAlphaJars =
                resolved.classpath().stream()
                        .filter(it -> it.getFileName().toString().startsWith("dep-alpha"))
                        .toList();
        List<Path> depBetaJars =
                resolved.classpath().stream()
                        .filter(it -> it.getFileName().toString().startsWith("dep-beta"))
                        .toList();
        List<Path> sharedUtilJars =
                resolved.classpath().stream()
                        .filter(it -> it.getFileName().toString().startsWith("shared-util"))
                        .toList();
        assertEquals(1, depAlphaJars.size(), "dep-alpha should be resolved as a direct dep");
        assertEquals(1, depBetaJars.size(), "dep-beta should be resolved as a direct dep");
        assertEquals(
                0,
                sharedUtilJars.size(),
                "shared-util is a transitive dep and should NOT be resolved (direct-only mode)");
    }

    @Test
    @DisplayName("discoverSubprojects deduplicates repeated entries")
    void discoverSubprojectsDeduplicatesRepeatedEntries() throws Exception {
        Files.writeString(
                projectDir.resolve("settings.gradle.kts"),
                """
                include(":api")
                include(":api")
                include(":core")\
                """);

        List<String> subs = staticParser().discoverSubprojects(projectDir);
        assertEquals(subs.stream().distinct().toList(), subs, "Subprojects should be deduplicated");
        assertEquals(2, subs.size());
    }

    // ─── parseGradleDependencyTaskOutputByProject ────────────────────────────

    @Test
    @DisplayName("parseGradleDependencyTaskOutputByProject splits single-project output")
    void parseGradleDependencyTaskOutputByProjectSplitsSingleProjectOutput() throws Exception {
        String output =
                """
                > Task :dependencies

                compileClasspath - Compile classpath for source set 'main'.
                +--- org.apache.commons:commons-lang3:3.12.0
                \\--- com.google.guava:guava:32.1.2-jre

                runtimeClasspath - Runtime classpath.
                \\--- org.apache.commons:commons-lang3:3.12.0\
                """;

        Map<String, GradleProjectData> result =
                stage().parseGradleDependencyTaskOutputByProject(output);

        assertEquals(1, result.size(), "Should have one project entry for root");
        assertTrue(result.containsKey(":"), "Root project should be keyed as ':'");
        GradleProjectData rootData = Objects.requireNonNull(result.get(":"));
        assertTrue(
                rootData.configurationsByName().containsKey("compileClasspath"),
                "Should have compileClasspath configuration");
        assertTrue(
                rootData.configurationsByName().containsKey("runtimeClasspath"),
                "Should have runtimeClasspath configuration");
    }

    @Test
    @DisplayName("parseGradleDependencyTaskOutputByProject splits multi-project output")
    void parseGradleDependencyTaskOutputByProjectSplitsMultiProjectOutput() throws Exception {
        String output =
                """
                > Task :dependencies

                compileClasspath - Compile classpath for source set 'main'.
                \\--- org.apache.commons:commons-lang3:3.12.0

                > Task :api:dependencies

                compileClasspath - Compile classpath for source set 'main'.
                \\--- com.google.guava:guava:32.1.2-jre

                > Task :core:util:dependencies

                compileClasspath - Compile classpath for source set 'main'.
                \\--- org.slf4j:slf4j-api:2.0.0\
                """;

        Map<String, GradleProjectData> result =
                stage().parseGradleDependencyTaskOutputByProject(output);

        assertEquals(3, result.size(), "Should have three project entries");
        assertTrue(result.containsKey(":"), "Root should be keyed as ':'");
        assertTrue(result.containsKey(":api"), "Subproject should be keyed as ':api'");
        assertTrue(
                result.containsKey(":core:util"),
                "Nested subproject should be keyed as ':core:util'");

        GradleConfigData rootConfig =
                Objects.requireNonNull(result.get(":"))
                        .configurationsByName()
                        .get("compileClasspath");
        assertFalse(rootConfig == null, "Root should have compileClasspath");
        assertTrue(
                rootConfig.requested().contains("org.apache.commons:commons-lang3:3.12.0"),
                "Root requested should contain commons-lang3");

        GradleConfigData apiConfig =
                Objects.requireNonNull(result.get(":api"))
                        .configurationsByName()
                        .get("compileClasspath");
        assertFalse(apiConfig == null, ":api should have compileClasspath");
        assertTrue(
                apiConfig.requested().contains("com.google.guava:guava:32.1.2-jre"),
                ":api requested should contain guava");
    }

    @Test
    @DisplayName("parseGradleDependencyTaskOutputByProject captures resolved versions")
    void parseGradleDependencyTaskOutputByProjectCapturesResolvedVersions() throws Exception {
        String output =
                """
                > Task :dependencies

                compileClasspath - Compile classpath for source set 'main'.
                +--- com.google.guava:guava:30.0-jre -> 32.1.2-jre
                \\--- org.springframework:spring-core:5.3.0 -> 6.1.0\
                """;

        Map<String, GradleProjectData> result =
                stage().parseGradleDependencyTaskOutputByProject(output);
        GradleConfigData config =
                Objects.requireNonNull(
                        Objects.requireNonNull(result.get(":"))
                                .configurationsByName()
                                .get("compileClasspath"));

        assertTrue(
                config.requested().contains("com.google.guava:guava:30.0-jre"),
                "Requested should use declared version");
        assertTrue(
                config.resolved().contains("com.google.guava:guava:32.1.2-jre"),
                "Resolved should use final version after ->");
        assertTrue(
                config.requested().contains("org.springframework:spring-core:5.3.0"),
                "Requested should use declared version for spring");
        assertTrue(
                config.resolved().contains("org.springframework:spring-core:6.1.0"),
                "Resolved should use final version after -> for spring");
    }

    @Test
    @DisplayName(
            "parseGradleDependencyTaskOutputByProject returns root for output without task headers")
    void parseGradleDependencyTaskOutputByProjectReturnsRootForOutputWithoutTaskHeaders()
            throws Exception {
        String output =
                """
                compileClasspath - Compile classpath for source set 'main'.
                \\--- com.google.guava:guava:32.1.2-jre\
                """;

        Map<String, GradleProjectData> result =
                stage().parseGradleDependencyTaskOutputByProject(output);

        assertEquals(1, result.size(), "Should produce one entry even without task headers");
        assertTrue(result.containsKey(":"), "Should be keyed as root ':'");
    }

    // ─── resolve returns ClasspathResolutionResult ──────────────────

    @Test
    @DisplayName("resolve returns ClasspathResolutionResult for Maven project")
    void resolveReturnsClasspathResolutionResultForMavenProject() throws Exception {
        String group = "com.example.test";
        String artifact = "fake-maven-lib";
        String version = "1.0";
        String groupPath = group.replace('.', '/');
        File artifactDir =
                cacheDir.resolve("repository/" + groupPath + "/" + artifact + "/" + version)
                        .toFile();
        artifactDir.mkdirs();
        File jarFile = new File(artifactDir, artifact + "-" + version + ".jar");
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(jarFile))) {
            zip.putNextEntry(new ZipEntry("META-INF/MANIFEST.MF"));
            zip.write("Manifest-Version: 1.0\n".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        File pomFile = new File(artifactDir, artifact + "-" + version + ".pom");
        Files.writeString(
                pomFile.toPath(),
                "<project><modelVersion>4.0.0</modelVersion>\n"
                        + "                   <groupId>"
                        + group
                        + "</groupId><artifactId>"
                        + artifact
                        + "</artifactId><version>"
                        + version
                        + "</version></project>");

        Files.writeString(
                projectDir.resolve("pom.xml"),
                String.join(
                        "\n",
                        "<project><modelVersion>4.0.0</modelVersion>",
                        "  <groupId>com.example</groupId><artifactId>my-app</artifactId>"
                                + "<version>1.0</version>",
                        "  <dependencies>",
                        "    <dependency><groupId>"
                                + group
                                + "</groupId><artifactId>"
                                + artifact
                                + "</artifactId><version>"
                                + version
                                + "</version></dependency>",
                        "  </dependencies>",
                        "</project>"));

        ClasspathResolutionResult result =
                stageWithMavenTree(
                                "[INFO] +- "
                                        + group
                                        + ":"
                                        + artifact
                                        + ":jar:"
                                        + version
                                        + ":compile")
                        .resolve(projectDir, new ArrayList<>());
        assertNotNull(result);
        assertTrue(
                result.classpath().stream()
                        .anyMatch(it ->
                                it.getFileName()
                                        .toString()
                                        .equals(artifact + "-" + version + ".jar")),
                "Classpath should contain the resolved JAR");
        assertEquals(
                null,
                result.gradleProjectData(),
                "Maven project should have null gradleProjectData");
    }

    // ─── Malformed Maven coordinate handling ─────────────────────────────────

    /**
     * Test harness: exposes the 2-arg {@code resolveArtifactsDirectly} as a public method and stubs
     * the 1-arg Aether-calling overload. Keeps the test offline and captures the coordinates that
     * survive the filter.
     */
    private abstract static class TestStage extends DependencyResolutionStage {
        List<String> capturedCoords = List.of();
        int aetherCalls = 0;

        TestStage(AetherContext ctx) {
            super(ctx, NoOpRunnerLogger.INSTANCE);
        }

        @Override
        protected List<Path> resolveArtifactsDirectly(List<String> coordinates) {
            aetherCalls += 1;
            capturedCoords = coordinates;
            return stubResult(coordinates);
        }

        abstract List<Path> stubResult(List<String> coordinates);

        List<Path> callResolveArtifactsDirectly(
                List<String> coordinates, List<ParseFailure> parseFailures) {
            return resolveArtifactsDirectly(coordinates, parseFailures);
        }
    }

    @Test
    @DisplayName("resolveArtifactsDirectly skips malformed coordinates and resolves the rest")
    void resolveArtifactsDirectlySkipsMalformedCoordinatesAndResolvesTheRest() throws Exception {
        TestStage stub =
                new TestStage(
                        AetherContext.build(
                                cacheDir.resolve("repository"), NoOpRunnerLogger.INSTANCE)) {
                    @Override
                    List<Path> stubResult(List<String> coordinates) {
                        return List.of(Path.of("/fake/good-lib-1.0.jar"));
                    }
                };

        List<ParseFailure> failures = new ArrayList<>();
        List<Path> resolved =
                stub.callResolveArtifactsDirectly(
                        List.of("com.example:good:1.0", "com.example:bad name:1.0"), failures);

        assertEquals(
                List.of("com.example:good:1.0"),
                stub.capturedCoords,
                "Only the good coordinate should reach the resolver");
        assertEquals(1, resolved.size(), "Good coordinate should produce one resolved JAR");
        assertEquals(1, failures.size(), "Bad coordinate should be recorded as a ParseFailure");
        assertEquals("com.example:bad name:1.0", single(failures).path());
        assertEquals("DependencyResolutionStage", single(failures).parser());
        assertTrue(
                single(failures).reason().toLowerCase(Locale.ROOT).contains("illegal")
                        || single(failures)
                                .reason()
                                .toLowerCase(Locale.ROOT)
                                .contains("maven coordinate"));
    }

    @Test
    @DisplayName("resolveArtifactsDirectly returns empty list when every coordinate is malformed")
    void resolveArtifactsDirectlyReturnsEmptyListWhenEveryCoordinateIsMalformed() throws Exception {
        TestStage stub =
                new TestStage(
                        AetherContext.build(
                                cacheDir.resolve("repository"), NoOpRunnerLogger.INSTANCE)) {
                    @Override
                    List<Path> stubResult(List<String> coordinates) {
                        return List.of();
                    }
                };

        List<ParseFailure> failures = new ArrayList<>();
        List<Path> resolved =
                stub.callResolveArtifactsDirectly(
                        List.of("com.example:bad name:1.0", "com.example:also bad:2.0"), failures);

        assertTrue(resolved.isEmpty(), "All-malformed input should yield empty classpath");
        assertEquals(0, stub.aetherCalls, "Aether must not be called when every coordinate is bad");
        assertEquals(2, failures.size(), "Each malformed coordinate should record a failure");
    }

    /** Kotlin {@code first()}: the first element, otherwise throws. */
    private static <T> T first(List<T> list) {
        if (list.isEmpty()) {
            throw new NoSuchElementException("List is empty.");
        }
        return list.get(0);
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
