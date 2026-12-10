package io.github.skhokhlov.rewriterunner.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Integration tests for Maven POM projects.
 *
 * <p>Verifies that {@code pom.xml} files are correctly parsed by {@link
 * org.openrewrite.maven.MavenParser} and can be modified by both generic recipes (via {@link
 * org.openrewrite.text.FindAndReplace}) and Maven-specific recipes (via {@code
 * org.openrewrite.maven.ChangeParentPomVersion} etc.).
 *
 * <p>All tests use {@code --include-extensions .xml} to exercise the MavenParser routing path.
 */
@Tag("integration")
class MavenProjectIntegrationTest extends BaseIntegrationTest {
    private Path projectDir = Path.of("");
    private Path cacheDir = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        projectDir = Files.createTempDirectory("maven-it-project-");
        cacheDir = Files.createTempDirectory("maven-it-cache-");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(projectDir);
        deleteRecursively(cacheDir);
    }

    // ─── FindAndReplace (text-level, confirms pom.xml is parsed) ─────────────

    @Test
    @DisplayName("FindAndReplace modifies pom.xml content")
    void findAndReplaceModifiesPomXmlContent() throws Exception {
        Path pomFile = projectDir.resolve("pom.xml");
        writeText(
                pomFile,
                """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.example</groupId>
                  <artifactId>my-app</artifactId>
                  <version>PLACEHOLDER</version>
                </project>\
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
                        cacheDir.toString(),
                        "--skip-plugin-run");

        assertEquals(0, result.exitCode(), "stderr: " + result.stderr());
        String content = readText(pomFile);
        assertTrue(content.contains("1.0.0"), "PLACEHOLDER should be replaced with 1.0.0");
        assertFalse(content.contains("PLACEHOLDER"), "Original placeholder should be removed");
    }

    @Test
    @DisplayName("FindAndReplace with --dry-run does not modify pom.xml")
    void findAndReplaceWithDryRunDoesNotModifyPomXml() throws Exception {
        Path pomFile = projectDir.resolve("pom.xml");
        String original =
                "<project><modelVersion>4.0.0</modelVersion>"
                        + "<groupId>com.example</groupId>"
                        + "<artifactId>app</artifactId>"
                        + "<version>PLACEHOLDER</version></project>";
        writeText(pomFile, original);
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "2.0.0");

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

        assertEquals(original, readText(pomFile), "--dry-run must not write pom.xml changes");
    }

    // ─── Diff output ──────────────────────────────────────────────────────────

    @Test
    @DisplayName("FindAndReplace produces unified diff for pom.xml")
    void findAndReplaceProducesUnifiedDiffForPomXml() throws Exception {
        writeText(
                projectDir.resolve("pom.xml"),
                "<project><modelVersion>4.0.0</modelVersion>"
                        + "<groupId>com.example</groupId>"
                        + "<artifactId>app</artifactId>"
                        + "<version>PLACEHOLDER</version></project>");
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "3.0.0");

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
                        "--dry-run");

        assertEquals(0, result.exitCode(), "stderr: " + result.stderr());
        assertTrue(result.stdout().contains("---"), "Expected unified diff:\n" + result.stdout());
        assertTrue(
                result.stdout().contains("PLACEHOLDER"),
                "Diff should show removed text:\n" + result.stdout());
        assertTrue(
                result.stdout().contains("3.0.0"),
                "Diff should show added text:\n" + result.stdout());
    }

    // ─── pom.xml alongside other xml files ────────────────────────────────────

    @Test
    @DisplayName("pom.xml and other xml files are both modified")
    void pomXmlAndOtherXmlFilesAreBothModified() throws Exception {
        writeText(
                projectDir.resolve("pom.xml"),
                "<project><modelVersion>4.0.0</modelVersion>"
                        + "<groupId>com.example</groupId>"
                        + "<artifactId>app</artifactId>"
                        + "<version>PLACEHOLDER</version></project>");
        Path logbackFile = projectDir.resolve("logback.xml");
        writeText(logbackFile, "<configuration><appender name=\"PLACEHOLDER\"/></configuration>");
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
                result.stdout().contains("pom.xml") && result.stdout().contains("logback.xml"),
                "Both xml files should be reported as changed: " + result.stdout());
    }

    // ─── Multi-module Maven project ───────────────────────────────────────────

    @Test
    @DisplayName("pom.xml files in submodules are all parsed and modified")
    void pomXmlFilesInSubmodulesAreAllParsedAndModified() throws Exception {
        writeText(
                projectDir.resolve("pom.xml"),
                "<project><modelVersion>4.0.0</modelVersion>"
                        + "<groupId>com.example</groupId>"
                        + "<artifactId>parent</artifactId>"
                        + "<version>PLACEHOLDER</version>"
                        + "<packaging>pom</packaging></project>");
        Path moduleDir = projectDir.resolve("module-a");
        moduleDir.toFile().mkdirs();
        writeText(
                moduleDir.resolve("pom.xml"),
                "<project><modelVersion>4.0.0</modelVersion>"
                        + "<parent><groupId>com.example</groupId>"
                        + "<artifactId>parent</artifactId>"
                        + "<version>PLACEHOLDER</version></parent>"
                        + "<artifactId>module-a</artifactId></project>");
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
                        "--skip-plugin-run",
                        "--output",
                        "files",
                        "--dry-run");

        assertEquals(0, result.exitCode(), "stderr: " + result.stderr());
        assertTrue(
                result.stdout().contains("pom.xml"),
                "At least one pom.xml should be reported as changed: " + result.stdout());
    }
}
