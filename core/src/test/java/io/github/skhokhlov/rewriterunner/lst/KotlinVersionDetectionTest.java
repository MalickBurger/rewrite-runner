package io.github.skhokhlov.rewriterunner.lst;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import io.github.skhokhlov.rewriterunner.AetherContext;
import io.github.skhokhlov.rewriterunner.NoOpRunnerLogger;
import io.github.skhokhlov.rewriterunner.ParseFailure;
import io.github.skhokhlov.rewriterunner.config.ToolConfig;
import io.github.skhokhlov.rewriterunner.lst.utils.ClasspathResolutionResult;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.openrewrite.SourceFile;
import org.openrewrite.java.marker.JavaVersion;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.function.Predicate;

/**
 * Verifies that {@link LstBuilder} attaches the correct {@link JavaVersion} marker (JVM target) to
 * parsed Kotlin source files by reading the project's build descriptor.
 *
 * <p>Kotlin-specific settings ({@code kotlinOptions.jvmTarget}, {@code kotlin-maven-plugin
 * <jvmTarget>}) take priority over shared Java settings; shared settings ({@code jvmToolchain},
 * {@code sourceCompatibility}, maven-compiler-plugin) serve as fallback.
 */
class KotlinVersionDetectionTest {
    private Path projectDir = Path.of("");

    @BeforeEach
    void createProjectDir() throws Exception {
        projectDir = Files.createTempDirectory("kvdt-");
    }

    @AfterEach
    void deleteProjectDir() {
        deleteRecursively(projectDir);
    }

    private final ProjectBuildStage failingBuildTool =
            new ProjectBuildStage(NoOpRunnerLogger.INSTANCE) {
                @Override
                public @Nullable List<Path> extractClasspath(Path projectDir) {
                    return null;
                }
            };

    private LstBuilder lstBuilder() {
        DependencyResolutionStage noOpDepStage =
                new DependencyResolutionStage(
                        AetherContext.build(
                                projectDir.resolve("cache").resolve("repository"),
                                NoOpRunnerLogger.INSTANCE),
                        NoOpRunnerLogger.INSTANCE) {
                    @Override
                    public @Nullable ClasspathResolutionResult resolve(
                            Path projectDir, List<ParseFailure> parseFailures) {
                        return null;
                    }
                };
        return new LstBuilder(
                NoOpRunnerLogger.INSTANCE,
                projectDir.resolve("cache"),
                new ToolConfig(NoOpRunnerLogger.INSTANCE),
                failingBuildTool,
                noOpDepStage);
    }

    private JavaVersion buildAndGetKotlinVersion() throws Exception {
        return buildAndGetKotlinVersion("Hello.kt");
    }

    private JavaVersion buildAndGetKotlinVersion(String fileName) throws Exception {
        Files.writeString(projectDir.resolve(fileName), "fun main() {}");
        List<SourceFile> sources = lstBuilder().build(projectDir).sourceFiles();
        SourceFile ktFile = single(sources, it -> it.getSourcePath().toString().endsWith(".kt"));
        JavaVersion marker = ktFile.getMarkers().findFirst(JavaVersion.class).orElse(null);
        assertNotNull(marker, "JavaVersion marker must be present on parsed Kotlin source file");
        return marker;
    }

    // ─── Gradle: Kotlin-specific jvmTarget ────────────────────────────────────

    @Test
    @DisplayName("Gradle kotlinOptions jvmTarget sets version for Kotlin files")
    void gradleKotlinOptionsJvmTargetSetsVersionForKotlinFiles() throws Exception {
        Files.writeString(
                projectDir.resolve("build.gradle.kts"),
                """
                plugins { kotlin("jvm") }
                tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile> {
                    kotlinOptions.jvmTarget = "17"
                }\
                """);

        JavaVersion version = buildAndGetKotlinVersion();
        assertEquals("17", version.getSourceCompatibility());
        assertEquals("17", version.getTargetCompatibility());
    }

    @Test
    @DisplayName("Gradle jvmTarget Groovy DSL sets version for Kotlin files")
    void gradleJvmTargetGroovyDSLSetsVersionForKotlinFiles() throws Exception {
        Files.writeString(
                projectDir.resolve("build.gradle"),
                """
                plugins { id 'org.jetbrains.kotlin.jvm' }
                compileKotlin { kotlinOptions.jvmTarget = '11' }\
                """);

        JavaVersion version = buildAndGetKotlinVersion();
        assertEquals("11", version.getSourceCompatibility());
        assertEquals("11", version.getTargetCompatibility());
    }

    @Test
    @DisplayName("Gradle JvmTarget constant sets version for Kotlin files")
    void gradleJvmTargetConstantSetsVersionForKotlinFiles() throws Exception {
        Files.writeString(
                projectDir.resolve("build.gradle.kts"),
                """
                plugins { kotlin("jvm") }
                tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile> {
                    compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21)
                }\
                """);

        JavaVersion version = buildAndGetKotlinVersion();
        assertEquals("21", version.getSourceCompatibility());
        assertEquals("21", version.getTargetCompatibility());
    }

    @Test
    @DisplayName("Gradle JvmTarget JVM_1_8 constant is normalized to 8")
    void gradleJvmTargetJVM18ConstantIsNormalizedTo8() throws Exception {
        Files.writeString(
                projectDir.resolve("build.gradle.kts"),
                """
                plugins { kotlin("jvm") }
                tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile> {
                    compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_1_8)
                }\
                """);

        JavaVersion version = buildAndGetKotlinVersion();
        assertEquals("8", version.getSourceCompatibility());
        assertEquals("8", version.getTargetCompatibility());
    }

    @Test
    @DisplayName("Gradle jvmTarget takes precedence over jvmToolchain for Kotlin files")
    void gradleJvmTargetTakesPrecedenceOverJvmToolchainForKotlinFiles() throws Exception {
        Files.writeString(
                projectDir.resolve("build.gradle.kts"),
                """
                plugins { kotlin("jvm") }
                kotlin { jvmToolchain(21) }
                compileKotlin { kotlinOptions.jvmTarget = "17" }\
                """);

        JavaVersion version = buildAndGetKotlinVersion();
        assertEquals("17", version.getSourceCompatibility());
    }

    // ─── Gradle: fallback to shared Java settings ─────────────────────────────

    @Test
    @DisplayName("Gradle jvmToolchain is used when no jvmTarget is set")
    void gradleJvmToolchainIsUsedWhenNoJvmTargetIsSet() throws Exception {
        Files.writeString(
                projectDir.resolve("build.gradle.kts"),
                """
                plugins { kotlin("jvm") }
                kotlin { jvmToolchain(21) }\
                """);

        JavaVersion version = buildAndGetKotlinVersion();
        assertEquals("21", version.getSourceCompatibility());
        assertEquals("21", version.getTargetCompatibility());
    }

    @Test
    @DisplayName("Gradle sourceCompatibility is used as fallback for Kotlin files")
    void gradleSourceCompatibilityIsUsedAsFallbackForKotlinFiles() throws Exception {
        Files.writeString(
                projectDir.resolve("build.gradle"),
                """
                plugins { id 'java' }
                sourceCompatibility = '17'
                targetCompatibility = '17'\
                """);

        JavaVersion version = buildAndGetKotlinVersion();
        assertEquals("17", version.getSourceCompatibility());
        assertEquals("17", version.getTargetCompatibility());
    }

    // ─── Maven: Kotlin-specific jvmTarget ─────────────────────────────────────

    @Test
    @DisplayName("Maven kotlin-maven-plugin jvmTarget sets version for Kotlin files")
    void mavenKotlinMavenPluginJvmTargetSetsVersionForKotlinFiles() throws Exception {
        Files.writeString(
                projectDir.resolve("pom.xml"),
                """
                <project>
                  <build>
                    <plugins>
                      <plugin>
                        <groupId>org.jetbrains.kotlin</groupId>
                        <artifactId>kotlin-maven-plugin</artifactId>
                        <configuration>
                          <jvmTarget>17</jvmTarget>
                        </configuration>
                      </plugin>
                    </plugins>
                  </build>
                </project>\
                """);

        JavaVersion version = buildAndGetKotlinVersion();
        assertEquals("17", version.getSourceCompatibility());
        assertEquals("17", version.getTargetCompatibility());
    }

    @Test
    @DisplayName("Maven kotlin-maven-plugin jvmTarget takes precedence over maven-compiler-plugin")
    void mavenKotlinMavenPluginJvmTargetTakesPrecedenceOverMavenCompilerPlugin() throws Exception {
        Files.writeString(
                projectDir.resolve("pom.xml"),
                """
                <project>
                  <build>
                    <plugins>
                      <plugin>
                        <artifactId>maven-compiler-plugin</artifactId>
                        <configuration>
                          <release>11</release>
                        </configuration>
                      </plugin>
                      <plugin>
                        <groupId>org.jetbrains.kotlin</groupId>
                        <artifactId>kotlin-maven-plugin</artifactId>
                        <configuration>
                          <jvmTarget>17</jvmTarget>
                        </configuration>
                      </plugin>
                    </plugins>
                  </build>
                </project>\
                """);

        JavaVersion version = buildAndGetKotlinVersion();
        assertEquals("17", version.getSourceCompatibility());
    }

    // ─── Maven: fallback to shared Java settings ──────────────────────────────

    @Test
    @DisplayName("Maven maven-compiler-plugin release is used as fallback for Kotlin files")
    void mavenMavenCompilerPluginReleaseIsUsedAsFallbackForKotlinFiles() throws Exception {
        Files.writeString(
                projectDir.resolve("pom.xml"),
                """
                <project>
                  <build>
                    <plugins>
                      <plugin>
                        <artifactId>maven-compiler-plugin</artifactId>
                        <configuration>
                          <release>21</release>
                        </configuration>
                      </plugin>
                    </plugins>
                  </build>
                </project>\
                """);

        JavaVersion version = buildAndGetKotlinVersion();
        assertEquals("21", version.getSourceCompatibility());
        assertEquals("21", version.getTargetCompatibility());
    }

    @Test
    @DisplayName("Maven maven.compiler.release property is used as fallback for Kotlin files")
    void mavenMavenCompilerReleasePropertyIsUsedAsFallbackForKotlinFiles() throws Exception {
        Files.writeString(
                projectDir.resolve("pom.xml"),
                """
                <project>
                  <properties>
                    <maven.compiler.release>17</maven.compiler.release>
                  </properties>
                </project>\
                """);

        JavaVersion version = buildAndGetKotlinVersion();
        assertEquals("17", version.getSourceCompatibility());
        assertEquals("17", version.getTargetCompatibility());
    }

    // ─── No build file fallback ───────────────────────────────────────────────

    @Test
    @DisplayName("no build file falls back to running JVM major version for Kotlin files")
    void noBuildFileFallsBackToRunningJVMMajorVersionForKotlinFiles() throws Exception {
        JavaVersion version = buildAndGetKotlinVersion();
        String jvmMajor = jvmMajorVersion();
        assertEquals(jvmMajor, version.getSourceCompatibility());
        assertEquals(jvmMajor, version.getTargetCompatibility());
    }

    // ─── Multi-subproject resolution ──────────────────────────────────────────

    @Test
    @DisplayName("subproject build file sets version for Kotlin files in that subproject")
    void subprojectBuildFileSetsVersionForKotlinFilesInThatSubproject() throws Exception {
        Files.createDirectories(projectDir.resolve("subproject1"));
        Files.writeString(
                projectDir.resolve("subproject1/build.gradle.kts"),
                """
                plugins { kotlin("jvm") }
                compileKotlin { kotlinOptions.jvmTarget = "17" }\
                """);

        Path absPath = projectDir.resolve("subproject1/src/main/kotlin/Hello.kt");
        Files.createDirectories(absPath.getParent());
        Files.writeString(absPath, "fun main() {}");
        List<SourceFile> sources = lstBuilder().build(projectDir).sourceFiles();
        JavaVersion marker =
                single(
                                sources,
                                it ->
                                        it.getSourcePath()
                                                .toString()
                                                .equals("subproject1/src/main/kotlin/Hello.kt"))
                        .getMarkers()
                        .findFirst(JavaVersion.class)
                        .orElse(null);
        assertNotNull(marker);
        assertEquals("17", marker.getSourceCompatibility());
    }

    @Test
    @DisplayName(
            "deeply nested Kotlin file falls back to root build file when no subproject build file")
    void deeplyNestedKotlinFileFallsBackToRootBuildFileWhenNoSubprojectBuildFile()
            throws Exception {
        Files.writeString(
                projectDir.resolve("build.gradle.kts"),
                """
                plugins { kotlin("jvm") }
                kotlin { jvmToolchain(11) }\
                """);

        Path absPath = projectDir.resolve("subproject1/src/main/kotlin/Hello.kt");
        Files.createDirectories(absPath.getParent());
        Files.writeString(absPath, "fun main() {}");
        List<SourceFile> sources = lstBuilder().build(projectDir).sourceFiles();
        JavaVersion marker =
                single(
                                sources,
                                it ->
                                        it.getSourcePath()
                                                .toString()
                                                .equals("subproject1/src/main/kotlin/Hello.kt"))
                        .getMarkers()
                        .findFirst(JavaVersion.class)
                        .orElse(null);
        assertNotNull(marker);
        assertEquals("11", marker.getSourceCompatibility());
    }

    // ─── .kts files also receive the marker ───────────────────────────────────

    @Test
    @DisplayName("plain kts file receives JavaVersion marker")
    void plainKtsFileReceivesJavaVersionMarker() throws Exception {
        Files.writeString(
                projectDir.resolve("build.gradle.kts"),
                """
                plugins { kotlin("jvm") }
                kotlin { jvmToolchain(21) }\
                """);
        Files.writeString(projectDir.resolve("script.kts"), "println(\"hello\")");

        List<SourceFile> sources = lstBuilder().build(projectDir).sourceFiles();
        SourceFile ktsFile =
                single(sources, it -> it.getSourcePath().toString().equals("script.kts"));
        JavaVersion marker = ktsFile.getMarkers().findFirst(JavaVersion.class).orElse(null);
        assertNotNull(marker, "JavaVersion marker must be present on .kts file");
        assertEquals("21", marker.getSourceCompatibility());
    }

    /** Returns the major version string of the running JVM, e.g. "21". */
    private static String jvmMajorVersion() {
        String property = System.getProperty("java.version");
        String v = property != null ? property : "";
        String stripped = v.startsWith("1.") ? v.substring("1.".length()) : v;
        int dot = stripped.indexOf('.');
        return dot < 0 ? stripped : stripped.substring(0, dot);
    }

    /** Kotlin's {@code Iterable.single(predicate)}. */
    private static <T> T single(List<T> items, Predicate<T> predicate) {
        @Nullable T single = null;
        boolean found = false;
        for (T item : items) {
            if (predicate.test(item)) {
                if (found) {
                    throw new IllegalArgumentException(
                            "Collection contains more than one matching element.");
                }
                single = item;
                found = true;
            }
        }
        if (!found) {
            throw new NoSuchElementException(
                    "Collection contains no element matching the predicate.");
        }
        return single;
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
