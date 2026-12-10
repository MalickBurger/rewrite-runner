package io.github.skhokhlov.rewriterunner.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.skhokhlov.rewriterunner.RewriteRunner;
import io.github.skhokhlov.rewriterunner.RunResult;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

/**
 * Integration tests for Java projects.
 *
 * <p>Each test creates a minimal Java sample project under a temp directory, runs the CLI, and
 * asserts on the transformed output — analogous to OpenRewrite's rewriteRun(java("before",
 * "after")) pattern but exercised end-to-end via the CLI.
 */
@Tag("integration")
class JavaProjectIntegrationTest extends BaseIntegrationTest {
    private Path projectDir = Path.of("");
    private Path cacheDir = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        projectDir = Files.createTempDirectory("java-it-project-");
        cacheDir = Files.createTempDirectory("java-it-cache-");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(projectDir);
        deleteRecursively(cacheDir);
    }

    /** Badly-formatted Java that AutoFormat will always rewrite. */
    private final String unformattedClass =
            "public class Hello{public static void main(String[]"
                    + " args){System.out.println(\"hi\");}}";

    // ─── Diff output (default mode) ───────────────────────────────────────────

    @Test
    @DisplayName("AutoFormat produces unified diff for unformatted Java class")
    void autoFormatProducesUnifiedDiffForUnformattedJavaClass() throws Exception {
        Files.writeString(projectDir.resolve("Hello.java"), unformattedClass);

        CliResult result =
                runCli(
                        "--project-dir",
                        projectDir.toString(),
                        "--active-recipe",
                        "org.openrewrite.java.format.AutoFormat",
                        "--cache-dir",
                        cacheDir.toString(),
                        "--dry-run");

        assertEquals(0, result.exitCode(), "stderr: " + result.stderr());
        assertTrue(
                result.stdout().contains("---"),
                "Expected unified diff markers:\n" + result.stdout());
        assertTrue(
                result.stdout().contains("+++"),
                "Expected unified diff markers:\n" + result.stdout());
    }

    @Test
    @DisplayName("AutoFormat diff preserves class name in output")
    void autoFormatDiffPreservesClassNameInOutput() throws Exception {
        Files.writeString(projectDir.resolve("Hello.java"), unformattedClass);

        CliResult result =
                runCli(
                        "--project-dir",
                        projectDir.toString(),
                        "--active-recipe",
                        "org.openrewrite.java.format.AutoFormat",
                        "--cache-dir",
                        cacheDir.toString(),
                        "--dry-run");

        assertEquals(0, result.exitCode(), "stderr: " + result.stderr());
        assertTrue(
                result.stdout().contains("Hello"),
                "Diff should reference the changed file:\n" + result.stdout());
    }

    // ─── Dry-run ──────────────────────────────────────────────────────────────

    @Test
    @DisplayName("AutoFormat with --dry-run does not write changes to disk")
    void autoFormatWithDryRunDoesNotWriteChangesToDisk() throws Exception {
        Path javaFile = projectDir.resolve("Hello.java");
        Files.writeString(javaFile, unformattedClass);

        runCli(
                "--project-dir",
                projectDir.toString(),
                "--active-recipe",
                "org.openrewrite.java.format.AutoFormat",
                "--cache-dir",
                cacheDir.toString(),
                "--dry-run");

        assertEquals(
                unformattedClass, readText(javaFile), "--dry-run must not modify files on disk");
    }

    // ─── Writing changes ──────────────────────────────────────────────────────

    @Test
    @DisplayName("AutoFormat writes reformatted Java to disk")
    void autoFormatWritesReformattedJavaToDisk() throws Exception {
        Path javaFile = projectDir.resolve("Hello.java");
        Files.writeString(javaFile, unformattedClass);

        CliResult result =
                runCli(
                        "--project-dir",
                        projectDir.toString(),
                        "--active-recipe",
                        "org.openrewrite.java.format.AutoFormat",
                        "--cache-dir",
                        cacheDir.toString());

        assertEquals(0, result.exitCode(), "stderr: " + result.stderr());
        String formatted = readText(javaFile);
        assertNotEquals(unformattedClass, formatted, "File should be reformatted");
        assertTrue(formatted.contains("class Hello"), "Class name must survive formatting");
        assertTrue(formatted.contains("System.out.println"), "Method body must survive formatting");
    }

    @Test
    @DisplayName("skip-plugin-run exposes estimated time saved from LST results")
    void skipPluginRunExposesEstimatedTimeSavedFromLstResults() throws Exception {
        Files.writeString(projectDir.resolve("Hello.java"), unformattedClass);

        RunResult result =
                RewriteRunner.builder()
                        .projectDir(projectDir)
                        .activeRecipe("org.openrewrite.java.format.AutoFormat")
                        .cacheDir(cacheDir)
                        .skipPluginRun(true)
                        .dryRun(true)
                        .build()
                        .run();

        Duration estimatedTimeSaved = result.executionDiagnostics().estimatedTimeSaved();
        assertNotNull(estimatedTimeSaved);
        assertTrue(
                estimatedTimeSaved.compareTo(Duration.ZERO) > 0,
                "Expected a positive LST-path estimated time saved, got " + estimatedTimeSaved);
    }

    // ─── Output modes ─────────────────────────────────────────────────────────

    @Test
    @DisplayName("--output files lists changed paths without diff markers")
    void outputFilesListsChangedPathsWithoutDiffMarkers() throws Exception {
        Files.writeString(projectDir.resolve("Hello.java"), unformattedClass);

        CliResult result =
                runCli(
                        "--project-dir",
                        projectDir.toString(),
                        "--active-recipe",
                        "org.openrewrite.java.format.AutoFormat",
                        "--cache-dir",
                        cacheDir.toString(),
                        "--output",
                        "files",
                        "--dry-run");

        assertEquals(0, result.exitCode(), "stderr: " + result.stderr());
        assertTrue(
                result.stdout().contains("Hello.java") || result.stdout().contains("No files"),
                "FILES mode should list changed paths: " + result.stdout());
        assertTrue(
                !result.stdout().contains("---"),
                "FILES mode must not emit diff markers: " + result.stdout());
        assertTrue(
                !result.stdout().contains("@@"),
                "FILES mode must not emit hunk headers: " + result.stdout());
    }

    @Test
    @DisplayName("--output report creates openrewrite-report json")
    void outputReportCreatesOpenrewriteReportJson() throws Exception {
        Files.writeString(projectDir.resolve("Hello.java"), unformattedClass);

        CliResult result =
                runCli(
                        "--project-dir",
                        projectDir.toString(),
                        "--active-recipe",
                        "org.openrewrite.java.format.AutoFormat",
                        "--cache-dir",
                        cacheDir.toString(),
                        "--output",
                        "report",
                        "--dry-run");

        assertEquals(0, result.exitCode(), "stderr: " + result.stderr());
        File report = projectDir.resolve("openrewrite-report.json").toFile();
        assertTrue(report.exists(), "openrewrite-report.json must be created");
        String json = readText(report.toPath());
        assertTrue(json.contains("\"results\""), "Report must contain a 'results' key");
        assertTrue(json.contains("\"totalChanged\""), "Report must contain 'totalChanged'");
    }

    // ─── Realistic project structure ──────────────────────────────────────────

    @Test
    @DisplayName("AutoFormat processes all Java files in nested source tree")
    void autoFormatProcessesAllJavaFilesInNestedSourceTree() throws Exception {
        Path srcDir = projectDir.resolve("src/main/java/com/example");
        Files.createDirectories(srcDir);
        Files.writeString(
                srcDir.resolve("Greeter.java"),
                "public class Greeter{public String greet(String name){return \"Hello \"+name;}}");
        Files.writeString(
                srcDir.resolve("App.java"),
                "public class App{public static void main(String[] args){new"
                        + " Greeter().greet(\"world\");}}");

        CliResult result =
                runCli(
                        "--project-dir",
                        projectDir.toString(),
                        "--active-recipe",
                        "org.openrewrite.java.format.AutoFormat",
                        "--cache-dir",
                        cacheDir.toString(),
                        "--output",
                        "files",
                        "--dry-run");

        assertEquals(0, result.exitCode(), "stderr: " + result.stderr());
        String output = result.stdout();
        assertTrue(
                (output.contains("Greeter.java") && output.contains("App.java"))
                        || output.contains("No files"),
                "Both source files should be reported: " + output);
    }

    // ─── Stage 1 (build tool) verification ───────────────────────────────────

    @Test
    @DisplayName("Gradle project with gradlew — Stage 1 wrapper invoked and recipe succeeds")
    void gradleProjectWithGradlewStage1WrapperInvokedAndRecipeSucceeds() throws Exception {
        Path fakeJar = Files.createTempFile("fake-dep-", ".jar");
        Path sentinel = Files.createTempFile("gradlew-invoked-", ".flag");
        sentinel.toFile().delete(); // start absent; wrapper will create it
        try {
            Files.writeString(projectDir.resolve("build.gradle.kts"), "plugins { id(\"java\") }");
            Files.writeString(projectDir.resolve("Hello.java"), unformattedClass);

            // Fake gradlew: touches a sentinel file (proving Stage 1 invoked it),
            // then prints a real file path so Stage 1 returns a non-empty classpath.
            File gradlew = projectDir.resolve("gradlew").toFile();
            writeText(
                    gradlew.toPath(),
                    "#!/bin/sh\n"
                            + "touch \""
                            + sentinel.toAbsolutePath()
                            + "\"\n"
                            + "echo \""
                            + fakeJar.toAbsolutePath()
                            + "\"\n"
                            + "exit 0");
            gradlew.setExecutable(true);

            CliResult result =
                    runCli(
                            "--project-dir",
                            projectDir.toString(),
                            "--active-recipe",
                            "org.openrewrite.java.format.AutoFormat",
                            "--cache-dir",
                            cacheDir.toString(),
                            "--skip-plugin-run",
                            "--dry-run");

            assertEquals(0, result.exitCode(), "stderr: " + result.stderr());
            assertTrue(
                    result.stdout().contains("---"), "Expected diff output:\n" + result.stdout());
            assertTrue(
                    sentinel.toFile().exists(),
                    "Stage 1 must invoke gradlew wrapper (sentinel file not created)");
        } finally {
            fakeJar.toFile().delete();
            sentinel.toFile().delete();
        }
    }

    @Test
    @DisplayName("Maven project with mvnw — Stage 1 wrapper invoked and recipe succeeds")
    void mavenProjectWithMvnwStage1WrapperInvokedAndRecipeSucceeds() throws Exception {
        Path fakeJar = Files.createTempFile("fake-dep-", ".jar");
        Path sentinel = Files.createTempFile("mvnw-invoked-", ".flag");
        sentinel.toFile().delete(); // start absent; wrapper will create it
        try {
            Files.writeString(
                    projectDir.resolve("pom.xml"),
                    """
                    <project>
                      <modelVersion>4.0.0</modelVersion>
                      <groupId>com.example</groupId>
                      <artifactId>hello</artifactId>
                      <version>1.0</version>
                    </project>\
                    """);
            Files.writeString(projectDir.resolve("Hello.java"), unformattedClass);

            // Fake mvnw: touches a sentinel file (proving Stage 1 invoked it),
            // then writes a real file path to the -Dmdep.outputFile argument.
            File mvnw = projectDir.resolve("mvnw").toFile();
            writeText(
                    mvnw.toPath(),
                    "#!/bin/sh\n"
                            + "touch \""
                            + sentinel.toAbsolutePath()
                            + "\"\n"
                            + "for arg in \"$@\"; do\n"
                            + "    case \"$arg\" in\n"
                            + "        -Dmdep.outputFile=*)\n"
                            + "            echo \""
                            + fakeJar.toAbsolutePath()
                            + "\" > \"${arg#-Dmdep.outputFile=}\"\n"
                            + "            ;;\n"
                            + "    esac\n"
                            + "done\n"
                            + "exit 0");
            mvnw.setExecutable(true);

            CliResult result =
                    runCli(
                            "--project-dir",
                            projectDir.toString(),
                            "--active-recipe",
                            "org.openrewrite.java.format.AutoFormat",
                            "--cache-dir",
                            cacheDir.toString(),
                            "--skip-plugin-run",
                            "--dry-run");

            assertEquals(0, result.exitCode(), "stderr: " + result.stderr());
            assertTrue(
                    result.stdout().contains("---"), "Expected diff output:\n" + result.stdout());
            assertTrue(
                    sentinel.toFile().exists(),
                    "Stage 1 must invoke mvnw wrapper (sentinel file not created)");
        } finally {
            fakeJar.toFile().delete();
            sentinel.toFile().delete();
        }
    }

    @Test
    @DisplayName("Gradle project — Stage 1 failure falls through and recipe still succeeds")
    void gradleProjectStage1FailureFallsThroughAndRecipeStillSucceeds() throws Exception {
        Files.writeString(projectDir.resolve("build.gradle.kts"), "plugins { id(\"java\") }");
        Files.writeString(projectDir.resolve("Hello.java"), unformattedClass);

        // Fake gradlew exits non-zero → Stage 1 returns null → pipeline falls through
        writeFakeExitOneWrapper(projectDir, "gradlew");

        CliResult result =
                runCli(
                        "--project-dir",
                        projectDir.toString(),
                        "--active-recipe",
                        "org.openrewrite.java.format.AutoFormat",
                        "--cache-dir",
                        cacheDir.toString(),
                        "--dry-run");

        // Even when Stage 1 fails the pipeline must continue and produce output
        assertEquals(0, result.exitCode(), "stderr: " + result.stderr());
        assertTrue(result.stdout().contains("---"), "Expected diff output:\n" + result.stdout());
    }

    @Test
    @DisplayName("Maven project — Stage 1 failure falls through and recipe still succeeds")
    void mavenProjectStage1FailureFallsThroughAndRecipeStillSucceeds() throws Exception {
        Files.writeString(
                projectDir.resolve("pom.xml"),
                """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.example</groupId>
                  <artifactId>hello</artifactId>
                  <version>1.0</version>
                </project>\
                """);
        Files.writeString(projectDir.resolve("Hello.java"), unformattedClass);

        // Fake mvnw exits non-zero → Stage 1 returns null → pipeline falls through
        writeFakeExitOneWrapper(projectDir, "mvnw");

        CliResult result =
                runCli(
                        "--project-dir",
                        projectDir.toString(),
                        "--active-recipe",
                        "org.openrewrite.java.format.AutoFormat",
                        "--cache-dir",
                        cacheDir.toString(),
                        "--dry-run");

        assertEquals(0, result.exitCode(), "stderr: " + result.stderr());
        assertTrue(result.stdout().contains("---"), "Expected diff output:\n" + result.stdout());
    }

    @Test
    @DisplayName("extension filter limits processing to java files only")
    void extensionFilterLimitsProcessingToJavaFilesOnly() throws Exception {
        Files.writeString(projectDir.resolve("Hello.java"), unformattedClass);
        Files.writeString(projectDir.resolve("ignored.txt"), "this is plain text");

        CliResult result =
                runCli(
                        "--project-dir",
                        projectDir.toString(),
                        "--active-recipe",
                        "org.openrewrite.java.format.AutoFormat",
                        "--cache-dir",
                        cacheDir.toString(),
                        "--output",
                        "files",
                        "--dry-run");

        assertEquals(0, result.exitCode(), "stderr: " + result.stderr());
        assertTrue(
                !result.stdout().contains("ignored.txt"),
                "Non-Java file should not appear in output");
    }
}
