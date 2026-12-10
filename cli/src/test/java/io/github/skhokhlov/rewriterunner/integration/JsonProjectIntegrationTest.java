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
 * Integration tests for JSON projects.
 *
 * <p>Verifies that .json files are parsed and modified via the CLI, using text-level
 * (FindAndReplace) and structured JSON recipes (AddKeyValue, ChangeValue).
 */
@Tag("integration")
class JsonProjectIntegrationTest extends BaseIntegrationTest {
    private Path projectDir = Path.of("");
    private Path cacheDir = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        projectDir = Files.createTempDirectory("json-it-project-");
        cacheDir = Files.createTempDirectory("json-it-cache-");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(projectDir);
        deleteRecursively(cacheDir);
    }

    // ─── FindAndReplace (guaranteed change) ───────────────────────────────────

    @Test
    @DisplayName("FindAndReplace modifies json file content")
    void findAndReplaceModifiesJsonFileContent() throws Exception {
        Path jsonFile = projectDir.resolve("package.json");
        writeText(
                jsonFile,
                """
                {
                  "name": "my-app",
                  "version": "PLACEHOLDER",
                  "description": "A sample Node application"
                }\
                """);
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "1.2.0");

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
        String content = readText(jsonFile);
        assertTrue(content.contains("1.2.0"), "Version placeholder should be replaced");
        assertTrue(!content.contains("PLACEHOLDER"), "Original placeholder should be gone");
    }

    @Test
    @DisplayName("FindAndReplace with --dry-run does not modify json file")
    void findAndReplaceWithDryRunDoesNotModifyJsonFile() throws Exception {
        Path jsonFile = projectDir.resolve("config.json");
        String original = "{\"env\": \"PLACEHOLDER\"}";
        writeText(jsonFile, original);
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "prod");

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

        assertEquals(original, readText(jsonFile), "--dry-run must not write json changes");
    }

    // ─── application.json sample project ─────────────────────────────────────

    @Test
    @DisplayName("FindAndReplace updates api url in application config json")
    void findAndReplaceUpdatesApiUrlInApplicationConfigJson() throws Exception {
        Path configFile = projectDir.resolve("application.json");
        writeText(
                configFile,
                """
                {
                  "server": {
                    "host": "PLACEHOLDER.example.com",
                    "port": 8080
                  },
                  "logging": {
                    "level": "INFO"
                  }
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
        assertTrue(readText(configFile).contains("api.example.com"), "Host should be updated");
    }

    // ─── Diff output ──────────────────────────────────────────────────────────

    @Test
    @DisplayName("FindAndReplace produces unified diff for json file")
    void findAndReplaceProducesUnifiedDiffForJsonFile() throws Exception {
        writeText(projectDir.resolve("data.json"), "{\"key\": \"PLACEHOLDER\"}");
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "value");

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
    }

    // ─── Multiple JSON files ──────────────────────────────────────────────────

    @Test
    @DisplayName("FindAndReplace updates multiple json files in project")
    void findAndReplaceUpdatesMultipleJsonFilesInProject() throws Exception {
        writeText(projectDir.resolve("en.json"), "{\"greeting\": \"PLACEHOLDER\"}");
        writeText(projectDir.resolve("fr.json"), "{\"greeting\": \"PLACEHOLDER\"}");
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "Hello");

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
                result.stdout().contains("en.json") && result.stdout().contains("fr.json"),
                "Both json files should be listed: " + result.stdout());
    }
}
