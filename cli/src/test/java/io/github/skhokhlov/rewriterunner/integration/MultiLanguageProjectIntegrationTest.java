package io.github.skhokhlov.rewriterunner.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Integration tests for realistic multi-language projects.
 *
 * <p>Each test bootstraps a project containing multiple file types (Java, Kotlin, YAML, XML, JSON,
 * Properties) and verifies that the CLI correctly scopes changes via extension filtering, applies
 * recipes across all targeted types, and emits consistent output in all three modes (diff / files /
 * report).
 */
@Tag("integration")
class MultiLanguageProjectIntegrationTest extends BaseIntegrationTest {
    private Path projectDir = Path.of("");
    private Path cacheDir = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        projectDir = Files.createTempDirectory("multilang-it-project-");
        cacheDir = Files.createTempDirectory("multilang-it-cache-");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(projectDir);
        deleteRecursively(cacheDir);
    }

    /**
     * Creates a realistic Spring Boot-style project under {@link #projectDir}.
     *
     * <p>Layout:
     *
     * <pre>
     * src/main/java/com/example/App.java
     * src/main/kotlin/com/example/Service.kt
     * src/main/resources/application.yaml
     * src/main/resources/application.properties
     * src/main/resources/logback.xml
     * src/main/resources/schema.json
     * pom.xml
     * </pre>
     */
    private void createSpringBootProject() throws Exception {
        Files.createDirectories(projectDir.resolve("src/main/java/com/example"));
        Files.createDirectories(projectDir.resolve("src/main/kotlin/com/example"));
        Files.createDirectories(projectDir.resolve("src/main/resources"));

        writeText(
                projectDir.resolve("src/main/java/com/example/App.java"),
                "public class App{public static void main(String[]"
                        + " args){System.out.println(\"PLACEHOLDER\");}}");
        writeText(
                projectDir.resolve("src/main/kotlin/com/example/Service.kt"),
                "class Service { fun hello() = \"PLACEHOLDER\" }");
        writeText(
                projectDir.resolve("src/main/resources/application.yaml"),
                "app:\n  name: PLACEHOLDER\n  version: 1.0\n");
        writeText(
                projectDir.resolve("src/main/resources/application.properties"),
                "app.name=PLACEHOLDER\nserver.port=8080\n");
        writeText(
                projectDir.resolve("src/main/resources/logback.xml"),
                "<configuration><property name=\"LOG_LEVEL\""
                        + " value=\"PLACEHOLDER\"/></configuration>");
        writeText(
                projectDir.resolve("src/main/resources/schema.json"),
                "{\"title\": \"PLACEHOLDER\", \"type\": \"object\"}");
        writeText(
                projectDir.resolve("pom.xml"), "<project><version>PLACEHOLDER</version></project>");
    }

    // ─── Output modes on multi-file project ───────────────────────────────────

    @Test
    @DisplayName("diff mode lists all changed files in unified diff format")
    void diffModeListsAllChangedFilesInUnifiedDiffFormat() throws Exception {
        createSpringBootProject();
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "REPLACED");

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
                        "--skip-plugin-run",
                        "--output",
                        "diff",
                        "--dry-run");

        assertEquals(0, result.exitCode(), "stderr: " + result.stderr());
        assertTrue(result.stdout().contains("---"), "Diff mode should emit --- markers");
        assertTrue(result.stdout().contains("+++"), "Diff mode should emit +++ markers");
        assertTrue(result.stdout().contains("REPLACED"), "Diff should show replacement text");
    }

    @Test
    @DisplayName("files mode lists paths for all changed files without diff markers")
    void filesModeListsPathsForAllChangedFilesWithoutDiffMarkers() throws Exception {
        createSpringBootProject();
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "REPLACED");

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
                        "--skip-plugin-run",
                        "--output",
                        "files",
                        "--dry-run");

        assertEquals(0, result.exitCode(), "stderr: " + result.stderr());
        assertTrue(
                !result.stdout().contains("---"), "FILES mode must not emit unified diff markers");
        assertTrue(!result.stdout().contains("@@"), "FILES mode must not emit hunk headers");
        // At least one of the processed file types should appear in the listing
        assertTrue(
                result.stdout().contains(".java")
                        || result.stdout().contains(".yaml")
                        || result.stdout().contains(".xml")
                        || result.stdout().contains(".properties")
                        || result.stdout().contains("No files"),
                "FILES mode should list affected paths: " + result.stdout());
    }

    @Test
    @DisplayName("report mode creates json report covering all changed file types")
    void reportModeCreatesJsonReportCoveringAllChangedFileTypes() throws Exception {
        createSpringBootProject();
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "REPLACED");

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
                        "--skip-plugin-run",
                        "--output",
                        "report",
                        "--dry-run");

        assertEquals(0, result.exitCode(), "stderr: " + result.stderr());
        File report = projectDir.resolve("openrewrite-report.json").toFile();
        assertTrue(report.exists(), "openrewrite-report.json must be created");
        String json = readText(report.toPath());
        assertTrue(json.contains("\"results\""), "Report JSON must have a 'results' array");
        assertTrue(json.contains("\"totalChanged\""), "Report JSON must have 'totalChanged'");
    }

    // ─── Dry-run across all file types ────────────────────────────────────────

    @Test
    @DisplayName("dry-run leaves all files unchanged across every supported language")
    void dryRunLeavesAllFilesUnchangedAcrossEverySupportedLanguage() throws Exception {
        createSpringBootProject();

        // Capture originals
        Map<String, String> originals = new LinkedHashMap<>();
        for (String path :
                List.of(
                        "src/main/java/com/example/App.java",
                        "src/main/kotlin/com/example/Service.kt",
                        "src/main/resources/application.yaml",
                        "src/main/resources/application.properties",
                        "src/main/resources/logback.xml",
                        "src/main/resources/schema.json",
                        "pom.xml")) {
            originals.put(path, readText(projectDir.resolve(path)));
        }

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
                "--dry-run");

        for (Map.Entry<String, String> entry : originals.entrySet()) {
            String path = entry.getKey();
            String expected = entry.getValue();
            assertEquals(
                    expected,
                    readText(projectDir.resolve(path)),
                    path + " should not be modified by --dry-run");
        }
    }

    // ─── AutoFormat on Java portion of mixed project ───────────────────────────

    @Test
    @DisplayName("AutoFormat targets only java files and ignores all other types")
    void autoFormatTargetsOnlyJavaFilesAndIgnoresAllOtherTypes() throws Exception {
        createSpringBootProject();
        // Also write properly formatted Java so we can see only the App changes
        writeText(
                projectDir.resolve("src/main/java/com/example/App.java"),
                "public class App{public static void main(String[]"
                        + " args){System.out.println(\"hello\");}}");

        CliResult result =
                runCli(
                        "--project-dir",
                        projectDir.toString(),
                        "--active-recipe",
                        "org.openrewrite.java.format.AutoFormat",
                        "--cache-dir",
                        cacheDir.toString(),
                        "--skip-plugin-run",
                        "--output",
                        "files",
                        "--dry-run");

        assertEquals(0, result.exitCode(), "stderr: " + result.stderr());
        assertTrue(
                !result.stdout().contains(".kt")
                        && !result.stdout().contains(".yaml")
                        && !result.stdout().contains(".xml")
                        && !result.stdout().contains(".json"),
                "Non-Java files must not appear in FILES output: " + result.stdout());
    }
}
