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
 * Verifies that {@link LstBuilder} attaches the correct {@link JavaVersion} marker to parsed Java
 * source files by reading the project's build descriptor (pom.xml or build.gradle) rather than
 * defaulting to the running JVM version.
 *
 * <p>Each test creates a minimal project in a temp dir with a simple Java file and a specific
 * build-file configuration, then inspects the marker on the returned LST.
 */
class JavaVersionDetectionTest {
    private Path projectDir = Path.of("");

    @BeforeEach
    void createProjectDir() throws Exception {
        projectDir = Files.createTempDirectory("jvdt-");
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

    private JavaVersion buildAndGetJavaVersion() throws Exception {
        Files.writeString(projectDir.resolve("Hello.java"), "class Hello {}");
        List<SourceFile> sources = lstBuilder().build(projectDir).sourceFiles();
        SourceFile javaFile =
                single(sources, it -> it.getSourcePath().toString().endsWith(".java"));
        JavaVersion marker = javaFile.getMarkers().findFirst(JavaVersion.class).orElse(null);
        assertNotNull(marker, "JavaVersion marker must be present on parsed Java source file");
        return marker;
    }

    private JavaVersion buildAndGetJavaVersionForFile(String relativeFilePath) throws Exception {
        Path absPath = projectDir.resolve(relativeFilePath);
        Files.createDirectories(absPath.getParent());
        Files.writeString(absPath, "class " + nameWithoutExtension(absPath) + " {}");
        List<SourceFile> sources = lstBuilder().build(projectDir).sourceFiles();
        SourceFile javaFile =
                single(sources, it -> it.getSourcePath().toString().equals(relativeFilePath));
        JavaVersion marker = javaFile.getMarkers().findFirst(JavaVersion.class).orElse(null);
        assertNotNull(marker, "JavaVersion marker must be present on parsed Java source file");
        return marker;
    }

    // ─── Maven: maven-compiler-plugin <configuration> ─────────────────────────

    @Test
    @DisplayName("Maven compiler plugin release element sets source and target")
    void mavenCompilerPluginReleaseElementSetsSourceAndTarget() throws Exception {
        Files.writeString(
                projectDir.resolve("pom.xml"),
                """
                <project>
                  <build>
                    <plugins>
                      <plugin>
                        <artifactId>maven-compiler-plugin</artifactId>
                        <configuration>
                          <release>17</release>
                        </configuration>
                      </plugin>
                    </plugins>
                  </build>
                </project>\
                """);

        JavaVersion version = buildAndGetJavaVersion();
        assertEquals("17", version.getSourceCompatibility());
        assertEquals("17", version.getTargetCompatibility());
    }

    @Test
    @DisplayName("Maven compiler plugin source and target elements set independently")
    void mavenCompilerPluginSourceAndTargetElementsSetIndependently() throws Exception {
        Files.writeString(
                projectDir.resolve("pom.xml"),
                """
                <project>
                  <build>
                    <plugins>
                      <plugin>
                        <artifactId>maven-compiler-plugin</artifactId>
                        <configuration>
                          <source>11</source>
                          <target>11</target>
                        </configuration>
                      </plugin>
                    </plugins>
                  </build>
                </project>\
                """);

        JavaVersion version = buildAndGetJavaVersion();
        assertEquals("11", version.getSourceCompatibility());
        assertEquals("11", version.getTargetCompatibility());
    }

    @Test
    @DisplayName("Maven compiler plugin release takes priority over source and target elements")
    void mavenCompilerPluginReleaseTakesPriorityOverSourceAndTargetElements() throws Exception {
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
                          <source>11</source>
                          <target>11</target>
                        </configuration>
                      </plugin>
                    </plugins>
                  </build>
                </project>\
                """);

        JavaVersion version = buildAndGetJavaVersion();
        assertEquals("21", version.getSourceCompatibility());
        assertEquals("21", version.getTargetCompatibility());
    }

    // ─── Maven: project <properties> ─────────────────────────────────────────

    @Test
    @DisplayName("Maven maven compiler release property sets source and target")
    void mavenMavenCompilerReleasePropertySetsSourceAndTarget() throws Exception {
        Files.writeString(
                projectDir.resolve("pom.xml"),
                """
                <project>
                  <properties>
                    <maven.compiler.release>17</maven.compiler.release>
                  </properties>
                </project>\
                """);

        JavaVersion version = buildAndGetJavaVersion();
        assertEquals("17", version.getSourceCompatibility());
        assertEquals("17", version.getTargetCompatibility());
    }

    @Test
    @DisplayName("Maven maven compiler source and target properties")
    void mavenMavenCompilerSourceAndTargetProperties() throws Exception {
        Files.writeString(
                projectDir.resolve("pom.xml"),
                """
                <project>
                  <properties>
                    <maven.compiler.source>8</maven.compiler.source>
                    <maven.compiler.target>8</maven.compiler.target>
                  </properties>
                </project>\
                """);

        JavaVersion version = buildAndGetJavaVersion();
        assertEquals("8", version.getSourceCompatibility());
        assertEquals("8", version.getTargetCompatibility());
    }

    @Test
    @DisplayName("Maven plugin configuration takes priority over project properties")
    void mavenPluginConfigurationTakesPriorityOverProjectProperties() throws Exception {
        Files.writeString(
                projectDir.resolve("pom.xml"),
                """
                <project>
                  <properties>
                    <maven.compiler.release>11</maven.compiler.release>
                  </properties>
                  <build>
                    <plugins>
                      <plugin>
                        <artifactId>maven-compiler-plugin</artifactId>
                        <configuration>
                          <release>17</release>
                        </configuration>
                      </plugin>
                    </plugins>
                  </build>
                </project>\
                """);

        JavaVersion version = buildAndGetJavaVersion();
        assertEquals("17", version.getSourceCompatibility());
        assertEquals("17", version.getTargetCompatibility());
    }

    @Test
    @DisplayName(
            "Maven property interpolation placeholders are ignored and fall back to JVM version")
    void mavenPropertyInterpolationPlaceholdersAreIgnoredAndFallBackToJVMVersion()
            throws Exception {
        Files.writeString(
                projectDir.resolve("pom.xml"),
                """
                <project>
                  <build>
                    <plugins>
                      <plugin>
                        <artifactId>maven-compiler-plugin</artifactId>
                        <configuration>
                          <release>${java.version}</release>
                        </configuration>
                      </plugin>
                    </plugins>
                  </build>
                </project>\
                """);

        JavaVersion version = buildAndGetJavaVersion();
        String jvmMajor = jvmMajorVersion();
        // Interpolation placeholder must be skipped; falls back to JVM version
        assertEquals(jvmMajor, version.getSourceCompatibility());
    }

    // ─── Maven: Java 8 legacy "1.8" format ───────────────────────────────────

    @Test
    @DisplayName("Maven compiler plugin release 8 sets source and target")
    void mavenCompilerPluginRelease8SetsSourceAndTarget() throws Exception {
        Files.writeString(
                projectDir.resolve("pom.xml"),
                """
                <project>
                  <build>
                    <plugins>
                      <plugin>
                        <artifactId>maven-compiler-plugin</artifactId>
                        <configuration>
                          <release>8</release>
                        </configuration>
                      </plugin>
                    </plugins>
                  </build>
                </project>\
                """);

        JavaVersion version = buildAndGetJavaVersion();
        assertEquals("8", version.getSourceCompatibility());
        assertEquals("8", version.getTargetCompatibility());
    }

    @Test
    @DisplayName("Maven compiler plugin source 1dot8 legacy format is normalized to 8")
    void mavenCompilerPluginSource1dot8LegacyFormatIsNormalizedTo8() throws Exception {
        Files.writeString(
                projectDir.resolve("pom.xml"),
                """
                <project>
                  <build>
                    <plugins>
                      <plugin>
                        <artifactId>maven-compiler-plugin</artifactId>
                        <configuration>
                          <source>1.8</source>
                          <target>1.8</target>
                        </configuration>
                      </plugin>
                    </plugins>
                  </build>
                </project>\
                """);

        JavaVersion version = buildAndGetJavaVersion();
        assertEquals(
                "8",
                version.getSourceCompatibility(),
                "Legacy '1.8' source must be normalized to '8'");
        assertEquals(
                "8",
                version.getTargetCompatibility(),
                "Legacy '1.8' target must be normalized to '8'");
    }

    @Test
    @DisplayName("Maven maven compiler source 1dot8 property is normalized to 8")
    void mavenMavenCompilerSource1dot8PropertyIsNormalizedTo8() throws Exception {
        Files.writeString(
                projectDir.resolve("pom.xml"),
                """
                <project>
                  <properties>
                    <maven.compiler.source>1.8</maven.compiler.source>
                    <maven.compiler.target>1.8</maven.compiler.target>
                  </properties>
                </project>\
                """);

        JavaVersion version = buildAndGetJavaVersion();
        assertEquals(
                "8",
                version.getSourceCompatibility(),
                "Legacy '1.8' property must be normalized to '8'");
        assertEquals(
                "8",
                version.getTargetCompatibility(),
                "Legacy '1.8' property must be normalized to '8'");
    }

    // ─── Maven: Java 11 ───────────────────────────────────────────────────────

    @Test
    @DisplayName("Maven compiler plugin release element for Java 11")
    void mavenCompilerPluginReleaseElementForJava11() throws Exception {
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
                    </plugins>
                  </build>
                </project>\
                """);

        JavaVersion version = buildAndGetJavaVersion();
        assertEquals("11", version.getSourceCompatibility());
        assertEquals("11", version.getTargetCompatibility());
    }

    @Test
    @DisplayName("Maven maven compiler release property for Java 11")
    void mavenMavenCompilerReleasePropertyForJava11() throws Exception {
        Files.writeString(
                projectDir.resolve("pom.xml"),
                """
                <project>
                  <properties>
                    <maven.compiler.release>11</maven.compiler.release>
                  </properties>
                </project>\
                """);

        JavaVersion version = buildAndGetJavaVersion();
        assertEquals("11", version.getSourceCompatibility());
        assertEquals("11", version.getTargetCompatibility());
    }

    // ─── Maven: Java 21 ───────────────────────────────────────────────────────

    @Test
    @DisplayName("Maven maven compiler release property for Java 21")
    void mavenMavenCompilerReleasePropertyForJava21() throws Exception {
        Files.writeString(
                projectDir.resolve("pom.xml"),
                """
                <project>
                  <properties>
                    <maven.compiler.release>21</maven.compiler.release>
                  </properties>
                </project>\
                """);

        JavaVersion version = buildAndGetJavaVersion();
        assertEquals("21", version.getSourceCompatibility());
        assertEquals("21", version.getTargetCompatibility());
    }

    // ─── Maven: Java 25 ───────────────────────────────────────────────────────

    @Test
    @DisplayName("Maven compiler plugin release element for Java 25")
    void mavenCompilerPluginReleaseElementForJava25() throws Exception {
        Files.writeString(
                projectDir.resolve("pom.xml"),
                """
                <project>
                  <build>
                    <plugins>
                      <plugin>
                        <artifactId>maven-compiler-plugin</artifactId>
                        <configuration>
                          <release>25</release>
                        </configuration>
                      </plugin>
                    </plugins>
                  </build>
                </project>\
                """);

        JavaVersion version = buildAndGetJavaVersion();
        assertEquals("25", version.getSourceCompatibility());
        assertEquals("25", version.getTargetCompatibility());
    }

    @Test
    @DisplayName("Maven maven compiler release property for Java 25")
    void mavenMavenCompilerReleasePropertyForJava25() throws Exception {
        Files.writeString(
                projectDir.resolve("pom.xml"),
                """
                <project>
                  <properties>
                    <maven.compiler.release>25</maven.compiler.release>
                  </properties>
                </project>\
                """);

        JavaVersion version = buildAndGetJavaVersion();
        assertEquals("25", version.getSourceCompatibility());
        assertEquals("25", version.getTargetCompatibility());
    }

    @Test
    @DisplayName("Maven compiler plugin source and target elements for Java 25")
    void mavenCompilerPluginSourceAndTargetElementsForJava25() throws Exception {
        Files.writeString(
                projectDir.resolve("pom.xml"),
                """
                <project>
                  <build>
                    <plugins>
                      <plugin>
                        <artifactId>maven-compiler-plugin</artifactId>
                        <configuration>
                          <source>25</source>
                          <target>25</target>
                        </configuration>
                      </plugin>
                    </plugins>
                  </build>
                </project>\
                """);

        JavaVersion version = buildAndGetJavaVersion();
        assertEquals("25", version.getSourceCompatibility());
        assertEquals("25", version.getTargetCompatibility());
    }

    // ─── Gradle ───────────────────────────────────────────────────────────────

    @Test
    @DisplayName("Gradle sourceCompatibility Groovy DSL quoted string")
    void gradleSourceCompatibilityGroovyDSLQuotedString() throws Exception {
        Files.writeString(
                projectDir.resolve("build.gradle"),
                """
                plugins { id 'java' }
                sourceCompatibility = '17'
                targetCompatibility = '17'\
                """);

        JavaVersion version = buildAndGetJavaVersion();
        assertEquals("17", version.getSourceCompatibility());
        assertEquals("17", version.getTargetCompatibility());
    }

    @Test
    @DisplayName("Gradle sourceCompatibility Kotlin DSL JavaVersion constant")
    void gradleSourceCompatibilityKotlinDSLJavaVersionConstant() throws Exception {
        Files.writeString(
                projectDir.resolve("build.gradle.kts"),
                """
                plugins { java }
                sourceCompatibility = JavaVersion.VERSION_17
                targetCompatibility = JavaVersion.VERSION_17\
                """);

        JavaVersion version = buildAndGetJavaVersion();
        assertEquals("17", version.getSourceCompatibility());
        assertEquals("17", version.getTargetCompatibility());
    }

    @Test
    @DisplayName("Gradle jvmToolchain sets source and target")
    void gradleJvmToolchainSetsSourceAndTarget() throws Exception {
        Files.writeString(
                projectDir.resolve("build.gradle.kts"),
                """
                plugins { kotlin("jvm") }
                kotlin { jvmToolchain(21) }\
                """);

        JavaVersion version = buildAndGetJavaVersion();
        assertEquals("21", version.getSourceCompatibility());
        assertEquals("21", version.getTargetCompatibility());
    }

    @Test
    @DisplayName("Gradle java toolchain block with JavaLanguageVersion of")
    void gradleJavaToolchainBlockWithJavaLanguageVersionOf() throws Exception {
        Files.writeString(
                projectDir.resolve("build.gradle.kts"),
                """
                plugins { java }
                java {
                    toolchain {
                        languageVersion = JavaLanguageVersion.of(17)
                    }
                }\
                """);

        JavaVersion version = buildAndGetJavaVersion();
        assertEquals("17", version.getSourceCompatibility());
        assertEquals("17", version.getTargetCompatibility());
    }

    // ─── Gradle: Java 8 ──────────────────────────────────────────────────────

    @Test
    @DisplayName("Gradle sourceCompatibility 1dot8 legacy format is normalized to 8")
    void gradleSourceCompatibility1dot8LegacyFormatIsNormalizedTo8() throws Exception {
        Files.writeString(
                projectDir.resolve("build.gradle"),
                """
                plugins { id 'java' }
                sourceCompatibility = '1.8'
                targetCompatibility = '1.8'\
                """);

        JavaVersion version = buildAndGetJavaVersion();
        assertEquals(
                "8",
                version.getSourceCompatibility(),
                "Legacy '1.8' Gradle format must be normalized to '8'");
        assertEquals(
                "8",
                version.getTargetCompatibility(),
                "Legacy '1.8' Gradle format must be normalized to '8'");
    }

    @Test
    @DisplayName("Gradle sourceCompatibility VERSION_1_8 constant is normalized to 8")
    void gradleSourceCompatibilityVERSION18ConstantIsNormalizedTo8() throws Exception {
        Files.writeString(
                projectDir.resolve("build.gradle.kts"),
                """
                plugins { java }
                sourceCompatibility = JavaVersion.VERSION_1_8
                targetCompatibility = JavaVersion.VERSION_1_8\
                """);

        JavaVersion version = buildAndGetJavaVersion();
        assertEquals(
                "8",
                version.getSourceCompatibility(),
                "JavaVersion.VERSION_1_8 must be normalized to '8'");
        assertEquals(
                "8",
                version.getTargetCompatibility(),
                "JavaVersion.VERSION_1_8 must be normalized to '8'");
    }

    @Test
    @DisplayName("Gradle jvmToolchain 8 sets source and target")
    void gradleJvmToolchain8SetsSourceAndTarget() throws Exception {
        Files.writeString(
                projectDir.resolve("build.gradle.kts"),
                """
                plugins { kotlin("jvm") }
                kotlin { jvmToolchain(8) }\
                """);

        JavaVersion version = buildAndGetJavaVersion();
        assertEquals("8", version.getSourceCompatibility());
        assertEquals("8", version.getTargetCompatibility());
    }

    @Test
    @DisplayName("Gradle JavaLanguageVersion of 8 sets source and target")
    void gradleJavaLanguageVersionOf8SetsSourceAndTarget() throws Exception {
        Files.writeString(
                projectDir.resolve("build.gradle.kts"),
                """
                plugins { java }
                java {
                    toolchain {
                        languageVersion = JavaLanguageVersion.of(8)
                    }
                }\
                """);

        JavaVersion version = buildAndGetJavaVersion();
        assertEquals("8", version.getSourceCompatibility());
        assertEquals("8", version.getTargetCompatibility());
    }

    // ─── Gradle: Java 11 ─────────────────────────────────────────────────────

    @Test
    @DisplayName("Gradle sourceCompatibility Groovy DSL for Java 11")
    void gradleSourceCompatibilityGroovyDSLForJava11() throws Exception {
        Files.writeString(
                projectDir.resolve("build.gradle"),
                """
                plugins { id 'java' }
                sourceCompatibility = '11'
                targetCompatibility = '11'\
                """);

        JavaVersion version = buildAndGetJavaVersion();
        assertEquals("11", version.getSourceCompatibility());
        assertEquals("11", version.getTargetCompatibility());
    }

    @Test
    @DisplayName("Gradle jvmToolchain for Java 11")
    void gradleJvmToolchainForJava11() throws Exception {
        Files.writeString(
                projectDir.resolve("build.gradle.kts"),
                """
                plugins { kotlin("jvm") }
                kotlin { jvmToolchain(11) }\
                """);

        JavaVersion version = buildAndGetJavaVersion();
        assertEquals("11", version.getSourceCompatibility());
        assertEquals("11", version.getTargetCompatibility());
    }

    @Test
    @DisplayName("Gradle JavaLanguageVersion of 11")
    void gradleJavaLanguageVersionOf11() throws Exception {
        Files.writeString(
                projectDir.resolve("build.gradle.kts"),
                """
                plugins { java }
                java {
                    toolchain {
                        languageVersion = JavaLanguageVersion.of(11)
                    }
                }\
                """);

        JavaVersion version = buildAndGetJavaVersion();
        assertEquals("11", version.getSourceCompatibility());
        assertEquals("11", version.getTargetCompatibility());
    }

    // ─── Gradle: Java 21 ─────────────────────────────────────────────────────

    @Test
    @DisplayName("Gradle sourceCompatibility Groovy DSL for Java 21")
    void gradleSourceCompatibilityGroovyDSLForJava21() throws Exception {
        Files.writeString(
                projectDir.resolve("build.gradle"),
                """
                plugins { id 'java' }
                sourceCompatibility = '21'
                targetCompatibility = '21'\
                """);

        JavaVersion version = buildAndGetJavaVersion();
        assertEquals("21", version.getSourceCompatibility());
        assertEquals("21", version.getTargetCompatibility());
    }

    @Test
    @DisplayName("Gradle JavaLanguageVersion of 21")
    void gradleJavaLanguageVersionOf21() throws Exception {
        Files.writeString(
                projectDir.resolve("build.gradle.kts"),
                """
                plugins { java }
                java {
                    toolchain {
                        languageVersion = JavaLanguageVersion.of(21)
                    }
                }\
                """);

        JavaVersion version = buildAndGetJavaVersion();
        assertEquals("21", version.getSourceCompatibility());
        assertEquals("21", version.getTargetCompatibility());
    }

    // ─── Gradle: Java 25 ─────────────────────────────────────────────────────

    @Test
    @DisplayName("Gradle sourceCompatibility for Java 25")
    void gradleSourceCompatibilityForJava25() throws Exception {
        Files.writeString(
                projectDir.resolve("build.gradle"),
                """
                plugins { id 'java' }
                sourceCompatibility = '25'
                targetCompatibility = '25'\
                """);

        JavaVersion version = buildAndGetJavaVersion();
        assertEquals("25", version.getSourceCompatibility());
        assertEquals("25", version.getTargetCompatibility());
    }

    @Test
    @DisplayName("Gradle jvmToolchain for Java 25")
    void gradleJvmToolchainForJava25() throws Exception {
        Files.writeString(
                projectDir.resolve("build.gradle.kts"),
                """
                plugins { kotlin("jvm") }
                kotlin { jvmToolchain(25) }\
                """);

        JavaVersion version = buildAndGetJavaVersion();
        assertEquals("25", version.getSourceCompatibility());
        assertEquals("25", version.getTargetCompatibility());
    }

    @Test
    @DisplayName("Gradle JavaLanguageVersion of 25")
    void gradleJavaLanguageVersionOf25() throws Exception {
        Files.writeString(
                projectDir.resolve("build.gradle.kts"),
                """
                plugins { java }
                java {
                    toolchain {
                        languageVersion = JavaLanguageVersion.of(25)
                    }
                }\
                """);

        JavaVersion version = buildAndGetJavaVersion();
        assertEquals("25", version.getSourceCompatibility());
        assertEquals("25", version.getTargetCompatibility());
    }

    @Test
    @DisplayName("Gradle options release takes priority over sourceCompatibility")
    void gradleOptionsReleaseTakesPriorityOverSourceCompatibility() throws Exception {
        Files.writeString(
                projectDir.resolve("build.gradle"),
                """
                plugins { id 'java' }
                sourceCompatibility = '11'
                targetCompatibility = '11'
                compileJava.options.release = 17\
                """);

        JavaVersion version = buildAndGetJavaVersion();
        assertEquals("17", version.getSourceCompatibility());
        assertEquals("17", version.getTargetCompatibility());
    }

    // ─── No build file fallback ───────────────────────────────────────────────

    @Test
    @DisplayName("no build file falls back to running JVM major version")
    void noBuildFileFallsBackToRunningJVMMajorVersion() throws Exception {
        // No pom.xml or build.gradle in projectDir
        JavaVersion version = buildAndGetJavaVersion();
        String jvmMajor = jvmMajorVersion();
        assertEquals(jvmMajor, version.getSourceCompatibility());
        assertEquals(jvmMajor, version.getTargetCompatibility());
    }

    // ─── Marker metadata ──────────────────────────────────────────────────────

    // ─── Multi-subproject build file resolution ───────────────────────────────

    @Test
    @DisplayName(
            "no root build file Maven subproject pom sets version for files in that subproject")
    void noRootBuildFileMavenSubprojectPomSetsVersionForFilesInThatSubproject() throws Exception {
        Files.createDirectories(projectDir.resolve("subproject1"));
        Files.writeString(
                projectDir.resolve("subproject1/pom.xml"),
                """
                <project>
                  <properties>
                    <maven.compiler.release>17</maven.compiler.release>
                  </properties>
                </project>\
                """);

        JavaVersion version = buildAndGetJavaVersionForFile("subproject1/src/main/java/Hello.java");
        assertEquals("17", version.getSourceCompatibility());
        assertEquals("17", version.getTargetCompatibility());
    }

    @Test
    @DisplayName(
            "no root build file Gradle subproject build.gradle.kts sets version for files in that"
                    + " subproject")
    void noRootBuildFileGradleSubprojectBuildGradleKtsSetsVersionForFilesInThatSubproject()
            throws Exception {
        Files.createDirectories(projectDir.resolve("subproject1"));
        Files.writeString(
                projectDir.resolve("subproject1/build.gradle.kts"),
                """
                plugins { kotlin("jvm") }
                kotlin { jvmToolchain(21) }\
                """);

        JavaVersion version = buildAndGetJavaVersionForFile("subproject1/src/Hello.java");
        assertEquals("21", version.getSourceCompatibility());
        assertEquals("21", version.getTargetCompatibility());
    }

    @Test
    @DisplayName("two Maven subprojects each with different Java versions resolve independently")
    void twoMavenSubprojectsEachWithDifferentJavaVersionsResolveIndependently() throws Exception {
        Files.createDirectories(projectDir.resolve("subproject1"));
        Files.createDirectories(projectDir.resolve("subproject2"));
        Files.writeString(
                projectDir.resolve("subproject1/pom.xml"),
                """
                <project>
                  <properties>
                    <maven.compiler.release>17</maven.compiler.release>
                  </properties>
                </project>\
                """);
        Files.writeString(
                projectDir.resolve("subproject2/pom.xml"),
                """
                <project>
                  <properties>
                    <maven.compiler.release>11</maven.compiler.release>
                  </properties>
                </project>\
                """);

        Path absHello = projectDir.resolve("subproject1/src/main/java/Hello.java");
        Files.createDirectories(absHello.getParent());
        Files.writeString(absHello, "class Hello {}");
        Path absWorld = projectDir.resolve("subproject2/src/main/java/World.java");
        Files.createDirectories(absWorld.getParent());
        Files.writeString(absWorld, "class World {}");

        List<SourceFile> sources = lstBuilder().build(projectDir).sourceFiles();
        JavaVersion helloMarker =
                single(
                                sources,
                                it ->
                                        it.getSourcePath()
                                                .toString()
                                                .equals("subproject1/src/main/java/Hello.java"))
                        .getMarkers()
                        .findFirst(JavaVersion.class)
                        .orElse(null);
        JavaVersion worldMarker =
                single(
                                sources,
                                it ->
                                        it.getSourcePath()
                                                .toString()
                                                .equals("subproject2/src/main/java/World.java"))
                        .getMarkers()
                        .findFirst(JavaVersion.class)
                        .orElse(null);
        assertNotNull(helloMarker);
        assertNotNull(worldMarker);
        assertEquals("17", helloMarker.getSourceCompatibility());
        assertEquals("11", worldMarker.getSourceCompatibility());
    }

    @Test
    @DisplayName("two Gradle subprojects each with different Java versions resolve independently")
    void twoGradleSubprojectsEachWithDifferentJavaVersionsResolveIndependently() throws Exception {
        Files.createDirectories(projectDir.resolve("subproject1"));
        Files.createDirectories(projectDir.resolve("subproject2"));
        Files.writeString(
                projectDir.resolve("subproject1/build.gradle.kts"),
                """
                plugins { kotlin("jvm") }
                kotlin { jvmToolchain(21) }\
                """);
        Files.writeString(
                projectDir.resolve("subproject2/build.gradle"),
                """
                plugins { id 'java' }
                sourceCompatibility = '11'
                targetCompatibility = '11'\
                """);

        Path absAlpha = projectDir.resolve("subproject1/src/Alpha.java");
        Files.createDirectories(absAlpha.getParent());
        Files.writeString(absAlpha, "class Alpha {}");
        Path absBeta = projectDir.resolve("subproject2/src/Beta.java");
        Files.createDirectories(absBeta.getParent());
        Files.writeString(absBeta, "class Beta {}");

        List<SourceFile> sources = lstBuilder().build(projectDir).sourceFiles();
        JavaVersion alphaMarker =
                single(
                                sources,
                                it ->
                                        it.getSourcePath()
                                                .toString()
                                                .equals("subproject1/src/Alpha.java"))
                        .getMarkers()
                        .findFirst(JavaVersion.class)
                        .orElse(null);
        JavaVersion betaMarker =
                single(
                                sources,
                                it ->
                                        it.getSourcePath()
                                                .toString()
                                                .equals("subproject2/src/Beta.java"))
                        .getMarkers()
                        .findFirst(JavaVersion.class)
                        .orElse(null);
        assertNotNull(alphaMarker);
        assertNotNull(betaMarker);
        assertEquals("21", alphaMarker.getSourceCompatibility());
        assertEquals("11", betaMarker.getSourceCompatibility());
    }

    @Test
    @DisplayName("subproject build file takes precedence over root build file")
    void subprojectBuildFileTakesPrecedenceOverRootBuildFile() throws Exception {
        Files.writeString(
                projectDir.resolve("pom.xml"),
                """
                <project>
                  <properties>
                    <maven.compiler.release>11</maven.compiler.release>
                  </properties>
                </project>\
                """);
        Files.createDirectories(projectDir.resolve("subproject1"));
        Files.writeString(
                projectDir.resolve("subproject1/pom.xml"),
                """
                <project>
                  <properties>
                    <maven.compiler.release>17</maven.compiler.release>
                  </properties>
                </project>\
                """);

        JavaVersion version = buildAndGetJavaVersionForFile("subproject1/src/main/java/Hello.java");
        assertEquals("17", version.getSourceCompatibility());
    }

    @Test
    @DisplayName("deeply nested file with no subproject build file falls back to root build file")
    void deeplyNestedFileWithNoSubprojectBuildFileFallsBackToRootBuildFile() throws Exception {
        Files.writeString(
                projectDir.resolve("pom.xml"),
                """
                <project>
                  <properties>
                    <maven.compiler.release>11</maven.compiler.release>
                  </properties>
                </project>\
                """);

        JavaVersion version = buildAndGetJavaVersionForFile("subproject1/src/main/java/Hello.java");
        assertEquals("11", version.getSourceCompatibility());
    }

    @Test
    @DisplayName("no build file anywhere in subproject path falls back to JVM version")
    void noBuildFileAnywhereInSubprojectPathFallsBackToJVMVersion() throws Exception {
        JavaVersion version = buildAndGetJavaVersionForFile("subproject1/src/Hello.java");
        String jvmMajor = jvmMajorVersion();
        assertEquals(jvmMajor, version.getSourceCompatibility());
    }

    // ─── Marker metadata ──────────────────────────────────────────────────────

    @Test
    @DisplayName("JavaVersion marker carries JVM runtime version and vendor")
    void javaVersionMarkerCarriesJVMRuntimeVersionAndVendor() throws Exception {
        Files.writeString(projectDir.resolve("pom.xml"), "<project/>");

        JavaVersion version = buildAndGetJavaVersion();
        assertNotNull(
                version.getCreatedBy(),
                "createdBy must be set from java.runtime.version system property");
        assertNotNull(
                version.getVmVendor(), "vmVendor must be set from java.vm.vendor system property");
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

    /** Kotlin's {@code File.nameWithoutExtension}. */
    private static String nameWithoutExtension(Path path) {
        String name = path.getFileName().toString();
        int dot = name.lastIndexOf('.');
        return dot < 0 ? name : name.substring(0, dot);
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
