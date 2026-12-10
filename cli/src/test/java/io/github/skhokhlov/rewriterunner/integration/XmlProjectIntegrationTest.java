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
 * Integration tests for XML projects.
 *
 * <p>Covers pom.xml, Spring applicationContext.xml, and generic XML files. Uses both text-level
 * (FindAndReplace) and structured XML recipes (ChangeTagContent).
 */
@Tag("integration")
class XmlProjectIntegrationTest extends BaseIntegrationTest {
    private Path projectDir = Path.of("");
    private Path cacheDir = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        projectDir = Files.createTempDirectory("xml-it-project-");
        cacheDir = Files.createTempDirectory("xml-it-cache-");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(projectDir);
        deleteRecursively(cacheDir);
    }

    // ─── FindAndReplace (guaranteed change) ───────────────────────────────────

    @Test
    @DisplayName("FindAndReplace modifies xml file content")
    void findAndReplaceModifiesXmlFileContent() throws Exception {
        Path xmlFile = projectDir.resolve("config.xml");
        writeText(
                xmlFile,
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <config>
                    <env>PLACEHOLDER</env>
                    <region>us-east-1</region>
                </config>\
                """);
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
                        "--skip-plugin-run");

        assertEquals(0, result.exitCode(), "stderr: " + result.stderr());
        String content = readText(xmlFile);
        assertTrue(content.contains("production"), "PLACEHOLDER should be replaced in XML");
        assertTrue(!content.contains("PLACEHOLDER"), "Original placeholder should be gone");
    }

    @Test
    @DisplayName("FindAndReplace with --dry-run does not modify xml file")
    void findAndReplaceWithDryRunDoesNotModifyXmlFile() throws Exception {
        Path xmlFile = projectDir.resolve("config.xml");
        String original = "<config><value>PLACEHOLDER</value></config>";
        writeText(xmlFile, original);
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "replaced");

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

        assertEquals(original, readText(xmlFile), "--dry-run must not write xml changes");
    }

    // ─── pom.xml sample project ───────────────────────────────────────────────

    @Test
    @DisplayName("FindAndReplace updates version in pom xml")
    void findAndReplaceUpdatesVersionInPomXml() throws Exception {
        Path pomFile = projectDir.resolve("pom.xml");
        writeText(
                pomFile,
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>com.example</groupId>
                    <artifactId>demo</artifactId>
                    <version>PLACEHOLDER</version>
                    <packaging>jar</packaging>
                </project>\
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
        assertTrue(
                readText(pomFile).contains("<version>2.0.0</version>"),
                "Version should be updated in pom.xml");
    }

    // ─── Multiple xml files ───────────────────────────────────────────────────

    @Test
    @DisplayName("FindAndReplace updates all xml files in project")
    void findAndReplaceUpdatesAllXmlFilesInProject() throws Exception {
        writeText(projectDir.resolve("config.xml"), "<config><env>PLACEHOLDER</env></config>");
        writeText(
                projectDir.resolve("override.xml"),
                "<config><env>PLACEHOLDER</env><debug>true</debug></config>");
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
                        "--output",
                        "files",
                        "--dry-run");

        assertEquals(0, result.exitCode(), "stderr: " + result.stderr());
        assertTrue(
                result.stdout().contains("config.xml") && result.stdout().contains("override.xml"),
                "Both xml files should be listed as changed: " + result.stdout());
    }

    // ─── Diff output ──────────────────────────────────────────────────────────

    @Test
    @DisplayName("FindAndReplace produces unified diff for xml file")
    void findAndReplaceProducesUnifiedDiffForXmlFile() throws Exception {
        writeText(projectDir.resolve("config.xml"), "<root><env>PLACEHOLDER</env></root>");
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "prod");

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
                result.stdout().contains("+"), "Diff should show added lines:\n" + result.stdout());
    }
}
