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
 * Integration tests for YAML projects.
 *
 * <p>Verifies that .yaml and .yml files are correctly parsed and modified by the CLI, using both
 * text-level (FindAndReplace) and structured YAML recipes (MergeYaml).
 */
@Tag("integration")
class YamlProjectIntegrationTest extends BaseIntegrationTest {
    private Path projectDir = Path.of("");
    private Path cacheDir = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        projectDir = Files.createTempDirectory("yaml-it-project-");
        cacheDir = Files.createTempDirectory("yaml-it-cache-");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(projectDir);
        deleteRecursively(cacheDir);
    }

    // ─── FindAndReplace (text-level, guaranteed change) ───────────────────────

    @Test
    @DisplayName("FindAndReplace modifies yaml file content")
    void findAndReplaceModifiesYamlFileContent() throws Exception {
        Path yamlFile = projectDir.resolve("application.yaml");
        writeText(
                yamlFile,
                """
                server:
                  port: PLACEHOLDER
                spring:
                  application:
                    name: my-app\
                """);
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "8080");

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
        String content = readText(yamlFile);
        assertTrue(content.contains("8080"), "PLACEHOLDER should be replaced with 8080");
        assertTrue(!content.contains("PLACEHOLDER"), "Original placeholder should be removed");
    }

    @Test
    @DisplayName("FindAndReplace processes yml extension as well as yaml")
    void findAndReplaceProcessesYmlExtensionAsWellAsYaml() throws Exception {
        Path ymlFile = projectDir.resolve("config.yml");
        writeText(ymlFile, "database:\n  url: jdbc:postgresql://PLACEHOLDER:5432/mydb");
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "localhost");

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
                readText(ymlFile).contains("localhost"),
                "PLACEHOLDER should be replaced in .yml file");
    }

    @Test
    @DisplayName("FindAndReplace with --dry-run does not modify yaml file")
    void findAndReplaceWithDryRunDoesNotModifyYamlFile() throws Exception {
        Path yamlFile = projectDir.resolve("application.yaml");
        String original = "server:\n  port: PLACEHOLDER\n";
        writeText(yamlFile, original);
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "8080");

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

        assertEquals(original, readText(yamlFile), "--dry-run must not write yaml changes to disk");
    }

    // ─── Diff output ──────────────────────────────────────────────────────────

    @Test
    @DisplayName("FindAndReplace produces unified diff for yaml file")
    void findAndReplaceProducesUnifiedDiffForYamlFile() throws Exception {
        writeText(
                projectDir.resolve("application.yaml"),
                "environment: PLACEHOLDER\nregion: us-east-1\n");
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "production");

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
                result.stdout().contains("production"),
                "Diff should show added text:\n" + result.stdout());
    }

    // ─── MergeYaml (structured YAML recipe) ───────────────────────────────────

    @Test
    @DisplayName("MergeYaml adds missing keys to yaml file")
    void mergeYamlAddsMissingKeysToYamlFile() throws Exception {
        Path yamlFile = projectDir.resolve("application.yaml");
        writeText(yamlFile, "server:\n  port: 8080\n");
        writeRewriteYaml(
                projectDir,
                "com.example.integration.AddManagementPort",
                """
                - org.openrewrite.yaml.MergeYaml:
                    key: $
                    yaml: |
                      management:
                        server:
                          port: 8090\
                """);

        CliResult result =
                runCli(
                        "--project-dir",
                        projectDir.toString(),
                        "--active-recipe",
                        "com.example.integration.AddManagementPort",
                        "--rewrite-config",
                        projectDir.resolve("rewrite.yaml").toString(),
                        "--cache-dir",
                        cacheDir.toString());

        assertEquals(0, result.exitCode(), "stderr: " + result.stderr());
        String content = readText(yamlFile);
        assertTrue(content.contains("management"), "MergeYaml should add the management block");
        assertTrue(content.contains("8090"), "Merged port value should appear in file");
    }

    // ─── Multiple YAML files ──────────────────────────────────────────────────

    @Test
    @DisplayName("FindAndReplace updates all yaml files in project")
    void findAndReplaceUpdatesAllYamlFilesInProject() throws Exception {
        writeText(projectDir.resolve("application.yaml"), "profile: PLACEHOLDER\n");
        writeText(
                projectDir.resolve("application-dev.yaml"), "profile: PLACEHOLDER\ndebug: true\n");
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "default");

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
                result.stdout().contains("application.yaml")
                        && result.stdout().contains("application-dev.yaml"),
                "Both yaml files should be reported as changed: " + result.stdout());
    }
}
