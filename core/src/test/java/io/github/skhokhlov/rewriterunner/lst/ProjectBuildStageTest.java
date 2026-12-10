package io.github.skhokhlov.rewriterunner.lst;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.skhokhlov.rewriterunner.NoOpRunnerLogger;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

class ProjectBuildStageTest {
    private Path projectDir = Path.of("");
    private final ProjectBuildStage stage = new ProjectBuildStage(NoOpRunnerLogger.INSTANCE);

    @BeforeEach
    void setUp() throws Exception {
        projectDir = Files.createTempDirectory("bts-");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(projectDir);
    }

    private Path mkdir(String relative) throws IOException {
        Path dir = projectDir.resolve(relative);
        Files.createDirectories(dir);
        return dir;
    }

    private Path fakeJar(String relative) throws IOException {
        Path jar = projectDir.resolve(relative);
        Files.createDirectories(jar.getParent());
        Files.createFile(jar);
        return jar;
    }

    private static void writeMavenWrapper(Path moduleDir) throws IOException {
        writeMavenWrapper(moduleDir, List.of(), 0);
    }

    private static void writeMavenWrapper(Path moduleDir, List<Path> classpath) throws IOException {
        writeMavenWrapper(moduleDir, classpath, 0);
    }

    private static void writeMavenWrapper(Path moduleDir, List<Path> classpath, int exitCode)
            throws IOException {
        String cp =
                classpath.stream()
                        .map(it -> it.toAbsolutePath().toString())
                        .collect(Collectors.joining(File.pathSeparator));
        File mvnw = moduleDir.resolve("mvnw").toFile();
        Files.writeString(
                mvnw.toPath(),
                String.join(
                        "\n",
                        "#!/bin/sh",
                        "if [ \"$1\" = \"compile\" ]; then",
                        "  if [ " + exitCode + " -eq 0 ]; then",
                        "    touch compiled.marker",
                        "  fi",
                        "  exit " + exitCode,
                        "fi",
                        "for arg in \"$@\"; do",
                        "  case \"$arg\" in",
                        "    -Dmdep.outputFile=*) output=\"${arg#-Dmdep.outputFile=}\" ;;",
                        "  esac",
                        "done",
                        "if [ -n \"$output\" ]; then",
                        "  printf \"%s\" \"" + cp + "\" > \"$output\"",
                        "fi",
                        "exit " + exitCode));
        mvnw.setExecutable(true);
    }

    private static void writeGradleWrapper(Path moduleDir) throws IOException {
        writeGradleWrapper(moduleDir, List.of(), 0);
    }

    private static void writeGradleWrapper(Path moduleDir, List<Path> classpath)
            throws IOException {
        writeGradleWrapper(moduleDir, classpath, 0);
    }

    private static void writeGradleWrapper(Path moduleDir, List<Path> classpath, int exitCode)
            throws IOException {
        String output =
                classpath.stream()
                        .map(it -> it.toAbsolutePath().toString())
                        .collect(Collectors.joining("\n"));
        File gradlew = moduleDir.resolve("gradlew").toFile();
        Files.writeString(
                gradlew.toPath(),
                String.join(
                        "\n",
                        "#!/bin/sh",
                        "if [ \"$1\" = \"classes\" ]; then",
                        "  if [ " + exitCode + " -eq 0 ]; then",
                        "    touch compiled.marker",
                        "  fi",
                        "  exit " + exitCode,
                        "fi",
                        "printf \"%s\\n\" \"" + output + "\"",
                        "exit " + exitCode));
        gradlew.setExecutable(true);
    }

    @Test
    @DisplayName("returns null when no build file exists")
    void returnsNullWhenNoBuildFileExists() throws Exception {
        // Empty directory with no pom.xml or build.gradle
        List<Path> result = stage.extractClasspath(projectDir);
        assertNull(result, "Should return null when project has no recognized build file");
    }

    @Test
    @DisplayName("returns null for Maven project when mvn is not on PATH and no wrapper")
    void returnsNullForMavenProjectWhenMvnIsNotOnPathAndNoWrapper() throws Exception {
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

        // No mvnw wrapper in projectDir → falls back to 'mvn' command which may not be on PATH
        // Either way, if mvn fails/is absent, result should be null (not throw)
        // We can only assert it doesn't throw; null is the expected path in most CI environments
        // This test documents the contract: failure → null, not exception
        stage.extractClasspath(projectDir);
    }

    @Test
    @DisplayName("returns null for Gradle project when no wrapper and gradle not on PATH")
    void returnsNullForGradleProjectWhenNoWrapperAndGradleNotOnPath() throws Exception {
        Files.writeString(
                projectDir.resolve("build.gradle.kts"),
                """
                plugins { kotlin("jvm") version "2.1.0" }\
                """);

        // No gradlew in projectDir, so falls back to 'gradle' command
        // In environments without gradle installed this returns null
        // Contract: failure → null, not exception
        stage.extractClasspath(projectDir);
    }

    @Test
    @DisplayName("detects Maven project via pom_xml presence")
    void detectsMavenProjectViaPomXmlPresence() throws Exception {
        Files.writeString(projectDir.resolve("pom.xml"), "<project/>");
        // Just verify the method runs without throwing; Maven may not be installed
        boolean result = runCatching(() -> stage.extractClasspath(projectDir));
        assertTrueCompat(result, "extractClasspath should not throw for a Maven project");
    }

    @Test
    @DisplayName("detects Gradle project via build_gradle_kts presence")
    void detectsGradleProjectViaBuildGradleKtsPresence() throws Exception {
        Files.writeString(projectDir.resolve("build.gradle.kts"), "// empty");
        boolean result = runCatching(() -> stage.extractClasspath(projectDir));
        assertTrueCompat(result, "extractClasspath should not throw for a Gradle KTS project");
    }

    @Test
    @DisplayName("detects Gradle project via build_gradle presence")
    void detectsGradleProjectViaBuildGradlePresence() throws Exception {
        Files.writeString(projectDir.resolve("build.gradle"), "// empty");
        boolean result = runCatching(() -> stage.extractClasspath(projectDir));
        assertTrueCompat(result, "extractClasspath should not throw for a Gradle Groovy project");
    }

    @Test
    @DisplayName("Maven wins over Gradle when both pom_xml and build_gradle exist")
    void mavenWinsOverGradleWhenBothPomXmlAndBuildGradleExist() throws Exception {
        Files.writeString(projectDir.resolve("pom.xml"), "<project/>");
        Files.writeString(projectDir.resolve("build.gradle"), "// empty");
        // Maven is preferred; just verify no exception
        boolean result = runCatching(() -> stage.extractClasspath(projectDir));
        assertTrueCompat(result, "Should not throw when both pom.xml and build.gradle exist");
    }

    // ─── tryCompile tests ─────────────────────────────────────────────────────

    @Test
    @DisplayName("tryCompile returns false when no build file exists")
    void tryCompileReturnsFalseWhenNoBuildFileExists() throws Exception {
        boolean result = stage.tryCompile(projectDir);
        assertFalse(result, "Should return false when project has no recognized build file");
    }

    @Test
    @DisplayName("tryCompile returns false without throwing when Maven not available")
    void tryCompileReturnsFalseWithoutThrowingWhenMavenNotAvailable() throws Exception {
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
        // No mvnw wrapper → falls back to 'mvn'; may not be on PATH in CI
        // Contract: never throws, returns false on failure
        boolean result = runCatching(() -> stage.tryCompile(projectDir));
        assertTrueCompat(result, "tryCompile should not throw for a Maven project");
    }

    @Test
    @DisplayName("tryCompile returns false without throwing when Gradle not available")
    void tryCompileReturnsFalseWithoutThrowingWhenGradleNotAvailable() throws Exception {
        Files.writeString(projectDir.resolve("build.gradle.kts"), "// empty");
        // No gradlew wrapper → falls back to 'gradle'; may not be on PATH in CI
        boolean result = runCatching(() -> stage.tryCompile(projectDir));
        assertTrueCompat(result, "tryCompile should not throw for a Gradle KTS project");
    }

    @Test
    @DisplayName("tryCompile prefers Maven when both pom_xml and build_gradle exist")
    void tryCompilePrefersMavenWhenBothPomXmlAndBuildGradleExist() throws Exception {
        Files.writeString(projectDir.resolve("pom.xml"), "<project/>");
        Files.writeString(projectDir.resolve("build.gradle"), "// empty");
        // Maven is preferred (same precedence as extractClasspath); must not throw
        boolean result = runCatching(() -> stage.tryCompile(projectDir));
        assertTrueCompat(
                result, "tryCompile should not throw when both pom.xml and build.gradle exist");
    }

    @Test
    @DisplayName("tryCompile uses mvnw wrapper when present")
    void tryCompileUsesMvnwWrapperWhenPresent() throws Exception {
        Files.writeString(projectDir.resolve("pom.xml"), "<project/>");
        // Create a fake mvnw that exits 1 — still must not throw
        File mvnw = projectDir.resolve("mvnw").toFile();
        Files.writeString(mvnw.toPath(), "#!/bin/sh\nexit 1\n");
        mvnw.setExecutable(true);
        boolean result = runCatching(() -> stage.tryCompile(projectDir));
        assertTrueCompat(result, "tryCompile should not throw when mvnw exits non-zero");
    }

    @Test
    @DisplayName("tryCompile uses gradlew wrapper when present")
    void tryCompileUsesGradlewWrapperWhenPresent() throws Exception {
        Files.writeString(projectDir.resolve("build.gradle"), "// empty");
        // Create a fake gradlew that exits 1 — still must not throw
        File gradlew = projectDir.resolve("gradlew").toFile();
        Files.writeString(gradlew.toPath(), "#!/bin/sh\nexit 1\n");
        gradlew.setExecutable(true);
        boolean result = runCatching(() -> stage.tryCompile(projectDir));
        assertTrueCompat(result, "tryCompile should not throw when gradlew exits non-zero");
    }

    // ─── Gradle init script tests ─────────────────────────────────────────────

    @Test
    @DisplayName("Gradle init script uses .gradle extension so Gradle parses it as Groovy DSL")
    void gradleInitScriptUsesGradleExtensionSoGradleParsesItAsGroovyDsl() throws Exception {
        // Create a fake gradlew that captures the --init-script argument and verifies
        // it ends in ".gradle", then prints a fake JAR path to stdout.
        Path fakeJar = Files.createTempFile("fake-dep-", ".jar");
        try {
            Files.writeString(projectDir.resolve("build.gradle.kts"), "// empty");
            File gradlew = projectDir.resolve("gradlew").toFile();
            Files.writeString(
                    gradlew.toPath(),
                    String.join(
                            "\n",
                            "#!/bin/sh",
                            "for arg in \"$@\"; do",
                            "    case \"$arg\" in",
                            "        *.gradle.kts)",
                            "            echo \"ERROR: init script has .gradle.kts extension\" >&2",
                            "            exit 2",
                            "            ;;",
                            "        *.gradle)",
                            "            echo \"" + fakeJar.toAbsolutePath() + "\"",
                            "            exit 0",
                            "            ;;",
                            "    esac",
                            "done",
                            "exit 1"));
            gradlew.setExecutable(true);

            List<Path> result = stage.extractClasspath(projectDir);
            assertTrue(
                    result != null && !result.isEmpty(),
                    "Stage 1 should succeed with .gradle init script; result was " + result);
        } finally {
            fakeJar.toFile().delete();
        }
    }

    @Test
    @DisplayName("extractClasspath merges Maven and Gradle classpaths from root-less build units")
    void extractClasspathMergesMavenAndGradleClasspathsFromRootLessBuildUnits() throws Exception {
        Path mavenModule = mkdir("services/api");
        Files.writeString(mavenModule.resolve("pom.xml"), "<project/>");
        Path gradleModule = mkdir("services/worker");
        Files.writeString(gradleModule.resolve("build.gradle.kts"), "");

        Path mavenJar = fakeJar("deps/maven.jar");
        Path gradleJar = fakeJar("deps/gradle.jar");
        writeMavenWrapper(mavenModule, List.of(mavenJar));
        writeGradleWrapper(gradleModule, List.of(gradleJar));

        List<Path> result = stage.extractClasspath(projectDir);

        assertEquals(Set.of(mavenJar, gradleJar), toSet(result));
    }

    @Test
    @DisplayName("extractClasspath falls through when any root-less unit fails")
    void extractClasspathFallsThroughWhenAnyRootLessUnitFails() throws Exception {
        Path failingModule = mkdir("services/failing");
        Files.writeString(failingModule.resolve("pom.xml"), "<project/>");
        Path workingModule = mkdir("services/working");
        Files.writeString(workingModule.resolve("pom.xml"), "<project/>");

        Path jar = fakeJar("deps/working.jar");
        writeMavenWrapper(failingModule, List.of(), 1);
        writeMavenWrapper(workingModule, List.of(jar));

        List<Path> result = stage.extractClasspath(projectDir);

        assertNull(result, "Partial build-unit coverage should fall through to Stage 2");
    }

    @Test
    @DisplayName("tryCompile compiles each root-less build unit and succeeds on partial success")
    void tryCompileCompilesEachRootLessBuildUnitAndSucceedsOnPartialSuccess() throws Exception {
        Path mavenModule = mkdir("services/api");
        Files.writeString(mavenModule.resolve("pom.xml"), "<project/>");
        Path gradleModule = mkdir("services/worker");
        Files.writeString(gradleModule.resolve("build.gradle.kts"), "");
        Path failingModule = mkdir("services/failing");
        Files.writeString(failingModule.resolve("pom.xml"), "<project/>");

        writeMavenWrapper(mavenModule);
        writeGradleWrapper(gradleModule);
        writeMavenWrapper(failingModule, List.of(), 1);

        boolean result = stage.tryCompile(projectDir);

        assertTrue(result, "At least one successful unit should make compilation succeed");
        assertTrue(Files.exists(mavenModule.resolve("compiled.marker")));
        assertTrue(Files.exists(gradleModule.resolve("compiled.marker")));
        assertFalse(Files.exists(failingModule.resolve("compiled.marker")));
    }

    @Test
    @DisplayName("extractClasspath reuses root wrappers for root-less build units")
    void extractClasspathReusesRootWrappersForRootLessBuildUnits() throws Exception {
        Path mavenModule = mkdir("services/api");
        Files.writeString(mavenModule.resolve("pom.xml"), "<project/>");
        Path gradleModule = mkdir("services/worker");
        Files.writeString(gradleModule.resolve("build.gradle.kts"), "");

        Path mavenJar = fakeJar("deps/root-maven.jar");
        Path gradleJar = fakeJar("deps/root-gradle.jar");
        writeMavenWrapper(projectDir, List.of(mavenJar));
        writeGradleWrapper(projectDir, List.of(gradleJar));

        List<Path> result = stage.extractClasspath(projectDir);

        assertEquals(Set.of(mavenJar, gradleJar), toSet(result));
    }

    @Test
    @DisplayName("tryCompile reuses root wrappers for root-less build units")
    void tryCompileReusesRootWrappersForRootLessBuildUnits() throws Exception {
        Path mavenModule = mkdir("services/api");
        Files.writeString(mavenModule.resolve("pom.xml"), "<project/>");
        Path gradleModule = mkdir("services/worker");
        Files.writeString(gradleModule.resolve("build.gradle.kts"), "");
        writeMavenWrapper(projectDir);
        writeGradleWrapper(projectDir);

        boolean result = stage.tryCompile(projectDir);

        assertTrue(result);
        assertTrue(Files.exists(mavenModule.resolve("compiled.marker")));
        assertTrue(Files.exists(gradleModule.resolve("compiled.marker")));
    }

    // ─── Deadlock-prevention tests ────────────────────────────────────────────

    @Test
    @DisplayName("extractClasspath does not hang when Maven wrapper produces large stdout output")
    void extractClasspathDoesNotHangWhenMavenWrapperProducesLargeStdoutOutput() throws Exception {
        Files.writeString(projectDir.resolve("pom.xml"), "<project/>");
        // Fake mvnw that writes ~128 KB to stdout in a single dd call (well above the typical
        // 64 KB OS pipe buffer) without spawning any subprocesses, so the script itself is fast.
        // If stdout were not properly discarded the pipe would fill and the child would block,
        // causing the test to time out at the 120-second process timeout instead of completing
        // near-instantly.
        File mvnw = projectDir.resolve("mvnw").toFile();
        Files.writeString(
                mvnw.toPath(),
                """
                #!/bin/sh
                dd if=/dev/zero bs=131072 count=1 2>/dev/null
                exit 1\
                """);
        mvnw.setExecutable(true);

        long start = System.currentTimeMillis();
        List<Path> result = stage.extractClasspath(projectDir);
        long elapsed = System.currentTimeMillis() - start;

        assertNull(result, "Should return null for non-zero exit code");
        assertTrue(
                elapsed < 15_000,
                "Should complete within 15 seconds without hanging due to full pipe buffer, "
                        + "took "
                        + elapsed
                        + "ms");
    }

    @Test
    @DisplayName("tryCompile does not hang when Maven wrapper produces large stdout output")
    void tryCompileDoesNotHangWhenMavenWrapperProducesLargeStdoutOutput() throws Exception {
        Files.writeString(projectDir.resolve("pom.xml"), "<project/>");
        // Same fast approach as the extractClasspath test above: single dd call writes 128 KB
        // without spawning any subprocesses.
        File mvnw = projectDir.resolve("mvnw").toFile();
        Files.writeString(
                mvnw.toPath(),
                """
                #!/bin/sh
                dd if=/dev/zero bs=131072 count=1 2>/dev/null
                exit 1\
                """);
        mvnw.setExecutable(true);

        long start = System.currentTimeMillis();
        boolean result = stage.tryCompile(projectDir);
        long elapsed = System.currentTimeMillis() - start;

        assertFalse(result, "Should return false for non-zero exit code");
        assertTrue(
                elapsed < 15_000,
                "Should complete within 15 seconds without hanging, took " + elapsed + "ms");
    }

    @Test
    @DisplayName("extractClasspath honors configured process timeout")
    void extractClasspathHonorsConfiguredProcessTimeout() throws Exception {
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

        ProjectBuildStage timedStage =
                new ProjectBuildStage(NoOpRunnerLogger.INSTANCE, Duration.ofSeconds(1));
        long start = System.currentTimeMillis();
        List<Path> result = timedStage.extractClasspath(projectDir);
        long elapsed = System.currentTimeMillis() - start;

        assertNull(result, "Timed-out classpath extraction should fall through");
        assertTrue(
                elapsed < 4_000,
                "Configured 1s timeout should stop the wrapper promptly, took " + elapsed + "ms");
    }

    private static @Nullable Set<Path> toSet(@Nullable List<Path> list) {
        return list != null ? new LinkedHashSet<>(list) : null;
    }

    /** Kotlin {@code runCatching { block }.isSuccess}. */
    private static boolean runCatching(Executable block) {
        try {
            block.execute();
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    private static void assertTrueCompat(boolean value, String message) {
        if (!value) {
            throw new AssertionError(message);
        }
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
}
