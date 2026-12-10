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
 * Integration tests for Kotlin projects.
 *
 * <p>Uses {@link org.openrewrite.kotlin.format.AutoFormat} to verify that .kt files are parsed by
 * the Kotlin OpenRewrite parser and that formatting changes are applied.
 */
@Tag("integration")
class KotlinProjectIntegrationTest extends BaseIntegrationTest {
    private Path projectDir = Path.of("");
    private Path cacheDir = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        projectDir = Files.createTempDirectory("kotlin-it-project-");
        cacheDir = Files.createTempDirectory("kotlin-it-cache-");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(projectDir);
        deleteRecursively(cacheDir);
    }

    /** Compact Kotlin that AutoFormat will expand with whitespace. */
    private final String unformattedKt =
            "fun greet(name: String): String {return \"Hello, $name!\"}";

    // ─── Parsing and diff ─────────────────────────────────────────────────────

    @Test
    @DisplayName("AutoFormat runs successfully on Kotlin source files")
    void autoFormatRunsSuccessfullyOnKotlinSourceFiles() throws Exception {
        Files.writeString(projectDir.resolve("Greeter.kt"), unformattedKt);

        CliResult result =
                runCli(
                        "--project-dir",
                        projectDir.toString(),
                        "--active-recipe",
                        "org.openrewrite.kotlin.format.AutoFormat",
                        "--cache-dir",
                        cacheDir.toString(),
                        "--dry-run");

        assertEquals(
                0,
                result.exitCode(),
                "AutoFormat should succeed on valid Kotlin, stderr: " + result.stderr());
    }

    @Test
    @DisplayName("AutoFormat produces diff or no-changes message for Kotlin source")
    void autoFormatProducesDiffOrNoChangesMessageForKotlinSource() throws Exception {
        Files.writeString(projectDir.resolve("Greeter.kt"), unformattedKt);

        CliResult result =
                runCli(
                        "--project-dir",
                        projectDir.toString(),
                        "--active-recipe",
                        "org.openrewrite.kotlin.format.AutoFormat",
                        "--cache-dir",
                        cacheDir.toString(),
                        "--dry-run");

        assertEquals(0, result.exitCode(), "stderr: " + result.stderr());
        assertTrue(
                result.stdout().contains("---") || result.stdout().contains("No changes"),
                "Expected a diff or 'No changes' message:\n" + result.stdout());
    }

    // ─── FindAndReplace (language-agnostic, guaranteed change) ────────────────

    @Test
    @DisplayName("FindAndReplace modifies Kotlin source file content")
    void findAndReplaceModifiesKotlinSourceFileContent() throws Exception {
        Path ktFile = projectDir.resolve("Config.kt");
        Files.writeString(
                ktFile,
                """
                object Config {
                    const val API_URL = "https://PLACEHOLDER.example.com"
                    const val TIMEOUT = 30
                }\
                """);
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "api");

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
        String content = readText(ktFile);
        assertTrue(
                content.contains("api.example.com"),
                "PLACEHOLDER should be replaced in Kotlin file");
        assertTrue(!content.contains("PLACEHOLDER"), "Original placeholder should not remain");
    }

    @Test
    @DisplayName("FindAndReplace with --dry-run does not modify Kotlin file")
    void findAndReplaceWithDryRunDoesNotModifyKotlinFile() throws Exception {
        Path ktFile = projectDir.resolve("Config.kt");
        String original = "val endpoint = \"https://PLACEHOLDER.example.com\"";
        Files.writeString(ktFile, original);
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "api");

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
                original, readText(ktFile), "--dry-run must not write changes for Kotlin files");
    }

    // ─── Kotlin Script (.kts) support ────────────────────────────────────────

    @Test
    @DisplayName("FindAndReplace modifies kts script file content")
    void findAndReplaceModifiesKtsScriptFileContent() throws Exception {
        Path ktsFile = projectDir.resolve("build.gradle.kts");
        Files.writeString(
                ktsFile,
                """
                plugins {
                    kotlin("jvm") version "PLACEHOLDER"
                }\
                """);
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "2.0.0");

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
        String content = readText(ktsFile);
        assertTrue(content.contains("2.0.0"), "PLACEHOLDER should be replaced in .kts file");
        assertTrue(!content.contains("PLACEHOLDER"), "Original placeholder should not remain");
    }

    @Test
    @DisplayName("kts files are included by default without explicit include-extensions")
    void ktsFilesAreIncludedByDefaultWithoutExplicitIncludeExtensions() throws Exception {
        Path ktsFile = projectDir.resolve("settings.gradle.kts");
        Files.writeString(ktsFile, "rootProject.name = \"PLACEHOLDER\"");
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
                readText(ktsFile).contains("my-project"),
                ".kts file should be processed by default");
    }

    @Test
    @DisplayName("FindAndReplace with --dry-run does not modify kts file")
    void findAndReplaceWithDryRunDoesNotModifyKtsFile() throws Exception {
        Path ktsFile = projectDir.resolve("build.gradle.kts");
        String original = "val version = \"PLACEHOLDER\"";
        Files.writeString(ktsFile, original);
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
                "--skip-plugin-run",
                "--dry-run");

        assertEquals(
                original, readText(ktsFile), "--dry-run must not write changes for .kts files");
    }

    @Test
    @DisplayName("both kt and kts files are processed when no include-extensions is set")
    void bothKtAndKtsFilesAreProcessedWhenNoIncludeExtensionsIsSet() throws Exception {
        Path ktFile = projectDir.resolve("Main.kt");
        Path ktsFile = projectDir.resolve("build.gradle.kts");
        Files.writeString(ktFile, "val url = \"PLACEHOLDER\"");
        Files.writeString(ktsFile, "val url = \"PLACEHOLDER\"");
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

        assertTrue(readText(ktFile).contains("REPLACED"), ".kt file should be modified");
        assertTrue(readText(ktsFile).contains("REPLACED"), ".kts file should be modified");
    }

    @Test
    @DisplayName("excludePaths skips .kt files while still processing .kts")
    void excludePathsSkipsKtFilesWhileStillProcessingKts() throws Exception {
        Path ktFile = projectDir.resolve("App.kt");
        Path ktsFile = projectDir.resolve("build.gradle.kts");
        Files.writeString(ktFile, "val url = \"PLACEHOLDER\"");
        Files.writeString(ktsFile, "val version = \"PLACEHOLDER\"");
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
                "App.kt");

        assertEquals(
                "val url = \"PLACEHOLDER\"",
                readText(ktFile),
                ".kt file should be excluded by --exclude-paths");
        assertTrue(readText(ktsFile).contains("REPLACED"), ".kts file should still be modified");
    }
}
