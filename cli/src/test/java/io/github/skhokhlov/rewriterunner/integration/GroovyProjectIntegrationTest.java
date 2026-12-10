package io.github.skhokhlov.rewriterunner.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Integration tests for Groovy and Gradle Groovy DSL projects.
 *
 * <p>Verifies that {@code .groovy} source files and {@code .gradle} Groovy DSL build scripts are
 * parsed by the Groovy OpenRewrite parser and that recipes can modify them.
 *
 * <p>The 3-stage classpath resolution pipeline (build-tool → Maven Resolver → local cache) applies
 * to the GroovyParser the same way it does to JavaParser and KotlinParser — the resolved classpath
 * is shared across all language parsers per {@code build} invocation. In addition, {@code .gradle}
 * files receive the Gradle DSL classpath on top of the project classpath, enabling Gradle API types
 * to resolve in build scripts.
 */
@Tag("integration")
class GroovyProjectIntegrationTest extends BaseIntegrationTest {
    private Path projectDir = Path.of("");
    private Path cacheDir = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        projectDir = Files.createTempDirectory("groovy-it-project-");
        cacheDir = Files.createTempDirectory("groovy-it-cache-");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(projectDir);
        deleteRecursively(cacheDir);
    }

    // ─── Groovy source files (.groovy) ────────────────────────────────────────

    @Test
    @DisplayName("FindAndReplace modifies groovy source file content")
    void findAndReplaceModifiesGroovySourceFileContent() throws Exception {
        Path groovyFile = projectDir.resolve("Helper.groovy");
        writeText(
                groovyFile,
                """
                class Helper {
                    String greet() { return "PLACEHOLDER" }
                }\
                """);
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "hello");

        CliResult result =
                runCli(
                        "--project-dir",
                        projectDir.toString(),
                        "--active-recipe",
                        "com.example.integration.FindAndReplace",
                        "--rewrite-config",
                        projectDir.resolve("rewrite.yaml").toString(),
                        "--cache-dir",
                        cacheDir.toString());

        assertEquals(0, result.exitCode(), "stderr: " + result.stderr());
        assertTrue(
                readText(groovyFile).contains("hello"),
                "PLACEHOLDER should be replaced in .groovy file");
        assertTrue(
                !readText(groovyFile).contains("PLACEHOLDER"),
                "Original placeholder should not remain");
    }

    @Test
    @DisplayName("groovy files are included by default without explicit include-extensions")
    void groovyFilesAreIncludedByDefaultWithoutExplicitIncludeExtensions() throws Exception {
        Path groovyFile = projectDir.resolve("Service.groovy");
        writeText(groovyFile, "class Service { def name = 'PLACEHOLDER' }");
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "my-service");

        CliResult result =
                runCli(
                        "--project-dir",
                        projectDir.toString(),
                        "--active-recipe",
                        "com.example.integration.FindAndReplace",
                        "--rewrite-config",
                        projectDir.resolve("rewrite.yaml").toString(),
                        "--cache-dir",
                        cacheDir.toString());

        assertEquals(0, result.exitCode(), "stderr: " + result.stderr());
        assertTrue(
                readText(groovyFile).contains("my-service"),
                ".groovy file should be processed by default");
    }

    @Test
    @DisplayName("FindAndReplace with --dry-run does not modify groovy file")
    void findAndReplaceWithDryRunDoesNotModifyGroovyFile() throws Exception {
        Path groovyFile = projectDir.resolve("App.groovy");
        String original = "class App { def version = 'PLACEHOLDER' }";
        writeText(groovyFile, original);
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "1.0.0");

        runCli(
                "--project-dir",
                projectDir.toString(),
                "--active-recipe",
                "com.example.integration.FindAndReplace",
                "--rewrite-config",
                projectDir.resolve("rewrite.yaml").toString(),
                "--cache-dir",
                cacheDir.toString(),
                "--dry-run");

        assertEquals(
                original,
                readText(groovyFile),
                "--dry-run must not write changes for .groovy files");
    }

    // ─── Gradle Groovy DSL build scripts (.gradle) ────────────────────────────

    @Test
    @DisplayName("FindAndReplace modifies gradle build script content")
    void findAndReplaceModifiesGradleBuildScriptContent() throws Exception {
        Path gradleFile = projectDir.resolve("build.gradle");
        writeText(
                gradleFile,
                """
                plugins {
                    id 'java'
                }
                group = 'PLACEHOLDER'\
                """);
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "com.example");

        CliResult result =
                runCli(
                        "--project-dir",
                        projectDir.toString(),
                        "--active-recipe",
                        "com.example.integration.FindAndReplace",
                        "--rewrite-config",
                        projectDir.resolve("rewrite.yaml").toString(),
                        "--cache-dir",
                        cacheDir.toString(),
                        "--skip-plugin-run");

        assertEquals(0, result.exitCode(), "stderr: " + result.stderr());
        assertTrue(
                readText(gradleFile).contains("com.example"),
                "PLACEHOLDER should be replaced in .gradle file");
        assertTrue(
                !readText(gradleFile).contains("PLACEHOLDER"),
                "Original placeholder should not remain in .gradle file");
    }

    @Test
    @DisplayName("gradle files are included by default without explicit include-extensions")
    void gradleFilesAreIncludedByDefaultWithoutExplicitIncludeExtensions() throws Exception {
        Path gradleFile = projectDir.resolve("settings.gradle");
        writeText(gradleFile, "rootProject.name = 'PLACEHOLDER'");
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "my-project");

        CliResult result =
                runCli(
                        "--project-dir",
                        projectDir.toString(),
                        "--active-recipe",
                        "com.example.integration.FindAndReplace",
                        "--rewrite-config",
                        projectDir.resolve("rewrite.yaml").toString(),
                        "--cache-dir",
                        cacheDir.toString(),
                        "--skip-plugin-run");

        assertEquals(0, result.exitCode(), "stderr: " + result.stderr());
        assertTrue(
                readText(gradleFile).contains("my-project"),
                ".gradle file should be processed by default");
    }

    @Test
    @DisplayName("excludePaths skips .groovy file while still processing .gradle")
    void excludePathsSkipsGroovyFileWhileStillProcessingGradle() throws Exception {
        Path groovyFile = projectDir.resolve("Helper.groovy");
        Path gradleFile = projectDir.resolve("build.gradle");
        writeText(groovyFile, "class Helper { def x = 'PLACEHOLDER' }");
        writeText(gradleFile, "group = 'PLACEHOLDER'");
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "REPLACED");

        runCli(
                "--project-dir",
                projectDir.toString(),
                "--active-recipe",
                "com.example.integration.FindAndReplace",
                "--rewrite-config",
                projectDir.resolve("rewrite.yaml").toString(),
                "--cache-dir",
                cacheDir.toString(),
                "--skip-plugin-run",
                "--exclude-paths",
                "Helper.groovy");

        assertEquals(
                "class Helper { def x = 'PLACEHOLDER' }",
                readText(groovyFile),
                ".groovy file should be excluded by --exclude-paths");
        assertTrue(
                readText(gradleFile).contains("REPLACED"), ".gradle file should still be modified");
    }

    @Test
    @DisplayName("both groovy and gradle files are processed when no path exclusion is set")
    void bothGroovyAndGradleFilesAreProcessedWhenNoPathExclusionIsSet() throws Exception {
        Path groovyFile = projectDir.resolve("Helper.groovy");
        Path gradleFile = projectDir.resolve("build.gradle");
        writeText(groovyFile, "def x = 'PLACEHOLDER'");
        writeText(gradleFile, "group = 'PLACEHOLDER'");
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "REPLACED");

        runCli(
                "--project-dir",
                projectDir.toString(),
                "--active-recipe",
                "com.example.integration.FindAndReplace",
                "--rewrite-config",
                projectDir.resolve("rewrite.yaml").toString(),
                "--cache-dir",
                cacheDir.toString(),
                "--skip-plugin-run");

        assertTrue(readText(groovyFile).contains("REPLACED"), ".groovy file should be modified");
        assertTrue(readText(gradleFile).contains("REPLACED"), ".gradle file should be modified");
    }
}
