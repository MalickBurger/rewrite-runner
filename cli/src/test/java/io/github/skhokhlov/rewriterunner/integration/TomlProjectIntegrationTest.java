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
 * Integration tests for TOML projects.
 *
 * <p>Verifies that {@code .toml} files (Cargo.toml, pyproject.toml, etc.) are correctly parsed and
 * modified by the CLI using the TomlParser.
 */
@Tag("integration")
class TomlProjectIntegrationTest extends BaseIntegrationTest {
    private Path projectDir = Path.of("");
    private Path cacheDir = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        projectDir = Files.createTempDirectory("toml-it-project-");
        cacheDir = Files.createTempDirectory("toml-it-cache-");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(projectDir);
        deleteRecursively(cacheDir);
    }

    // ─── FindAndReplace (text-level, guaranteed change) ───────────────────────

    @Test
    @DisplayName("FindAndReplace modifies toml file content")
    void findAndReplaceModifiesTomlFileContent() throws Exception {
        Path tomlFile = projectDir.resolve("Cargo.toml");
        writeText(
                tomlFile,
                """
                [package]
                name = "my-app"
                version = "PLACEHOLDER"
                edition = "2021"\
                """);
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "1.0.0");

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
        String content = readText(tomlFile);
        assertTrue(content.contains("1.0.0"), "PLACEHOLDER should be replaced with 1.0.0");
        assertTrue(!content.contains("PLACEHOLDER"), "Original placeholder should be removed");
    }

    @Test
    @DisplayName("FindAndReplace with --dry-run does not modify toml file")
    void findAndReplaceWithDryRunDoesNotModifyTomlFile() throws Exception {
        Path tomlFile = projectDir.resolve("pyproject.toml");
        String original = "[tool.poetry]\nname = \"my-project\"\nversion = \"PLACEHOLDER\"\n";
        writeText(tomlFile, original);
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "0.1.0");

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

        assertEquals(original, readText(tomlFile), "--dry-run must not write toml changes to disk");
    }

    // ─── Diff output ──────────────────────────────────────────────────────────

    @Test
    @DisplayName("FindAndReplace produces unified diff for toml file")
    void findAndReplaceProducesUnifiedDiffForTomlFile() throws Exception {
        writeText(
                projectDir.resolve("Cargo.toml"),
                "[package]\nname = \"my-crate\"\nversion = \"PLACEHOLDER\"\n");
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
                        "--dry-run");

        assertEquals(0, result.exitCode(), "stderr: " + result.stderr());
        assertTrue(result.stdout().contains("---"), "Expected unified diff:\n" + result.stdout());
        assertTrue(
                result.stdout().contains("PLACEHOLDER"),
                "Diff should show removed text:\n" + result.stdout());
        assertTrue(
                result.stdout().contains("2.0.0"),
                "Diff should show added text:\n" + result.stdout());
    }

    // ─── Multiple TOML files ──────────────────────────────────────────────────

    @Test
    @DisplayName("FindAndReplace updates all toml files in project")
    void findAndReplaceUpdatesAllTomlFilesInProject() throws Exception {
        writeText(projectDir.resolve("Cargo.toml"), "[package]\nversion = \"PLACEHOLDER\"\n");
        writeText(
                projectDir.resolve("pyproject.toml"), "[tool.poetry]\nversion = \"PLACEHOLDER\"\n");
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "1.2.3");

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
                        "--output",
                        "files",
                        "--dry-run");

        assertEquals(0, result.exitCode(), "stderr: " + result.stderr());
        assertTrue(
                result.stdout().contains("Cargo.toml")
                        && result.stdout().contains("pyproject.toml"),
                "Both toml files should be reported as changed: " + result.stdout());
    }
}
