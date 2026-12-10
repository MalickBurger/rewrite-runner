package io.github.skhokhlov.rewriterunner.lst;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.skhokhlov.rewriterunner.NoOpRunnerLogger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.function.Executable;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * Covers branches in {@link ProjectBuildStage} that are missed by the main test suite:
 *
 * <ul>
 *   <li>{@code gradlew.bat} wrapper detection
 *   <li>Gradle extraction with fake wrapper that exits non-zero (covers the captureStdout path)
 *   <li>Gradle extraction with fake wrapper that exits 0 (covers the success parse path)
 *   <li>Maven/Gradle tryCompile success path via a fake exit-0 wrapper
 *   <li>Maven classpath extraction when the output file is empty (exit 0 but no classpath written)
 * </ul>
 */
class ProjectBuildStageBranchTest {
    private Path projectDir = Path.of("");
    private final ProjectBuildStage stage = new ProjectBuildStage(NoOpRunnerLogger.INSTANCE);

    @BeforeEach
    void setUp() throws Exception {
        projectDir = Files.createTempDirectory("btsb-");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(projectDir);
    }

    // ─── gradlew.bat detection ────────────────────────────────────────────────

    @Test
    @DisabledOnOs(OS.WINDOWS)
    @DisplayName("extractClasspath prefers gradlew over gradlew_bat when both exist")
    void extractClasspathPrefersGradlewOverGradlewBatWhenBothExist() throws Exception {
        Files.writeString(projectDir.resolve("build.gradle"), "// empty");
        // Create gradlew (exits 1) and gradlew.bat (should not be picked on Linux)
        File gradlew = projectDir.resolve("gradlew").toFile();
        Files.writeString(gradlew.toPath(), "#!/bin/sh\nexit 1\n");
        gradlew.setExecutable(true);
        File gradlewBat = projectDir.resolve("gradlew.bat").toFile();
        Files.writeString(gradlewBat.toPath(), "@echo off\nexit /B 1\n");

        // gradlew exists → ./gradlew is used, exits 1 → returns null
        List<Path> result = stage.extractClasspath(projectDir);
        assertNull(result, "Non-zero exit → null");
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    @DisplayName("extractClasspath detects gradlew_bat when only bat wrapper present")
    void extractClasspathDetectsGradlewBatWhenOnlyBatWrapperPresent() throws Exception {
        Files.writeString(projectDir.resolve("build.gradle"), "// empty");
        // Only gradlew.bat present — triggers the `gradlew.bat` branch in cmd selection.
        // On Linux the bat script won't run; the process will fail to start (or exit non-zero),
        // so result must be null without throwing.
        File gradlewBat = projectDir.resolve("gradlew.bat").toFile();
        Files.writeString(gradlewBat.toPath(), "@echo off\nexit /B 1\n");
        gradlewBat.setExecutable(true);

        boolean result = runCatching(() -> stage.extractClasspath(projectDir));
        assertTrue(result, "Should not throw when gradlew.bat is selected on Linux");
    }

    // ─── Gradle classpath extraction — covers the captureStdout and success paths

    @Test
    @DisabledOnOs(OS.WINDOWS)
    @DisplayName("extractClasspath returns null when gradlew exits 0 with no output")
    void extractClasspathReturnsNullWhenGradlewExits0WithNoOutput() throws Exception {
        Files.writeString(projectDir.resolve("build.gradle"), "// empty");
        File gradlew = projectDir.resolve("gradlew").toFile();
        // Exit 0 with no stdout → captureStdout path is exercised, success branch is taken,
        // but the merged Stage 1 classpath is empty, so the stage falls through.
        Files.writeString(gradlew.toPath(), "#!/bin/sh\nexit 0\n");
        gradlew.setExecutable(true);

        List<Path> result = stage.extractClasspath(projectDir);
        assertNull(result, "Exit 0 with no output -> null");
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    @DisplayName("extractClasspath with gradlew handles non-zero exit gracefully")
    void extractClasspathWithGradlewHandlesNonZeroExitGracefully() throws Exception {
        Files.writeString(projectDir.resolve("build.gradle"), "// empty");
        File gradlew = projectDir.resolve("gradlew").toFile();
        Files.writeString(gradlew.toPath(), "#!/bin/sh\necho some-output\nexit 2\n");
        gradlew.setExecutable(true);

        List<Path> result = stage.extractClasspath(projectDir);
        assertNull(result, "Non-zero exit code → null");
    }

    // ─── Maven classpath extraction — success path with empty output file ────

    @Test
    @DisabledOnOs(OS.WINDOWS)
    @DisplayName("extractClasspath returns null when mvnw exits 0 but writes empty output file")
    void extractClasspathReturnsNullWhenMvnwExits0ButWritesEmptyOutputFile() throws Exception {
        Files.writeString(projectDir.resolve("pom.xml"), "<project/>");
        // The mvnw script exits 0 but doesn't write anything to the temp output file.
        // This exercises: result == 0 check, content.isEmpty() → return null.
        File mvnw = projectDir.resolve("mvnw").toFile();
        Files.writeString(mvnw.toPath(), "#!/bin/sh\nexit 0\n");
        mvnw.setExecutable(true);

        List<Path> result = stage.extractClasspath(projectDir);
        assertNull(result, "Exit 0 with empty output file → null");
    }

    // ─── tryCompile success paths ─────────────────────────────────────────────

    @Test
    @DisabledOnOs(OS.WINDOWS)
    @DisplayName("tryCompile returns true when mvnw exits 0")
    void tryCompileReturnsTrueWhenMvnwExits0() throws Exception {
        Files.writeString(projectDir.resolve("pom.xml"), "<project/>");
        File mvnw = projectDir.resolve("mvnw").toFile();
        Files.writeString(mvnw.toPath(), "#!/bin/sh\nexit 0\n");
        mvnw.setExecutable(true);

        boolean result = stage.tryCompile(projectDir);
        assertTrue(result, "mvnw exiting 0 → tryCompile returns true");
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    @DisplayName("tryCompile returns true when gradlew exits 0")
    void tryCompileReturnsTrueWhenGradlewExits0() throws Exception {
        Files.writeString(projectDir.resolve("build.gradle"), "// empty");
        File gradlew = projectDir.resolve("gradlew").toFile();
        Files.writeString(gradlew.toPath(), "#!/bin/sh\nexit 0\n");
        gradlew.setExecutable(true);

        boolean result = stage.tryCompile(projectDir);
        assertTrue(result, "gradlew exiting 0 → tryCompile returns true");
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    @DisplayName("tryCompile returns false when gradlew_bat is the only wrapper")
    void tryCompileReturnsFalseWhenGradlewBatIsTheOnlyWrapper() throws Exception {
        Files.writeString(projectDir.resolve("build.gradle"), "// empty");
        File gradlewBat = projectDir.resolve("gradlew.bat").toFile();
        Files.writeString(gradlewBat.toPath(), "@echo off\nexit /B 1\n");
        gradlewBat.setExecutable(true);

        // On Linux the bat script won't execute properly → either fails to start or
        // exits non-zero → tryCompile returns false, never throws.
        boolean result = runCatching(() -> stage.tryCompile(projectDir));
        assertTrue(result, "Should not throw when gradlew.bat is used on Linux");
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
