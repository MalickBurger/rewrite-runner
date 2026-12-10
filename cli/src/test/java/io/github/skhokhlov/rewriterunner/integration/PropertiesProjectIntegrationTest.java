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
 * Integration tests for Java .properties projects.
 *
 * <p>Exercises {@link org.openrewrite.properties.ChangePropertyValue} to verify that the Properties
 * OpenRewrite parser is wired correctly and produces precise key-targeted changes.
 */
@Tag("integration")
class PropertiesProjectIntegrationTest extends BaseIntegrationTest {
    private Path projectDir = Path.of("");
    private Path cacheDir = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        projectDir = Files.createTempDirectory("props-it-project-");
        cacheDir = Files.createTempDirectory("props-it-cache-");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(projectDir);
        deleteRecursively(cacheDir);
    }

    // ─── ChangePropertyValue (structured, key-targeted) ───────────────────────

    @Test
    @DisplayName("ChangePropertyValue updates a single property")
    void changePropertyValueUpdatesASingleProperty() throws Exception {
        Path propsFile = projectDir.resolve("application.properties");
        writeText(
                propsFile,
                """
                server.port=8080
                spring.application.name=my-app
                spring.datasource.url=jdbc:h2:mem:testdb\
                """);
        writeRewriteYaml(
                projectDir,
                "com.example.integration.ChangePort",
                """
                - org.openrewrite.properties.ChangePropertyValue:
                    propertyKey: server.port
                    newValue: "9090"\
                """);

        CliResult result =
                runCli(
                        "--project-dir",
                        projectDir.toString(),
                        "--active-recipe",
                        "com.example.integration.ChangePort",
                        "--rewrite-config",
                        projectDir.resolve("rewrite.yaml").toString(),
                        "--cache-dir",
                        cacheDir.toString());

        assertEquals(0, result.exitCode(), "stderr: " + result.stderr());
        String content = readText(propsFile);
        assertTrue(content.contains("server.port=9090"), "server.port should be updated to 9090");
        assertTrue(
                content.contains("spring.application.name=my-app"),
                "Unrelated property should be preserved");
    }

    @Test
    @DisplayName("ChangePropertyValue produces unified diff")
    void changePropertyValueProducesUnifiedDiff() throws Exception {
        writeText(
                projectDir.resolve("application.properties"),
                "server.port=8080\nlogging.level.root=INFO\n");
        writeRewriteYaml(
                projectDir,
                "com.example.integration.ChangePort",
                """
                - org.openrewrite.properties.ChangePropertyValue:
                    propertyKey: server.port
                    newValue: "9090"\
                """);

        CliResult result =
                runCli(
                        "--project-dir",
                        projectDir.toString(),
                        "--active-recipe",
                        "com.example.integration.ChangePort",
                        "--rewrite-config",
                        projectDir.resolve("rewrite.yaml").toString(),
                        "--cache-dir",
                        cacheDir.toString(),
                        "--dry-run");

        assertEquals(0, result.exitCode(), "stderr: " + result.stderr());
        assertTrue(
                result.stdout().contains("-server.port=8080"),
                "Diff should show removed old value:\n" + result.stdout());
        assertTrue(
                result.stdout().contains("+server.port=9090"),
                "Diff should show added new value:\n" + result.stdout());
    }

    @Test
    @DisplayName("ChangePropertyValue with --dry-run does not modify properties file")
    void changePropertyValueWithDryRunDoesNotModifyPropertiesFile() throws Exception {
        Path propsFile = projectDir.resolve("application.properties");
        String original = "server.port=8080\n";
        writeText(propsFile, original);
        writeRewriteYaml(
                projectDir,
                "com.example.integration.ChangePort",
                """
                - org.openrewrite.properties.ChangePropertyValue:
                    propertyKey: server.port
                    newValue: "9090"\
                """);

        runCli(
                "--project-dir",
                projectDir.toString(),
                "--active-recipe",
                "com.example.integration.ChangePort",
                "--rewrite-config",
                projectDir.resolve("rewrite.yaml").toString(),
                "--cache-dir",
                cacheDir.toString(),
                "--dry-run");

        assertEquals(original, readText(propsFile), "--dry-run must not modify .properties files");
    }

    // ─── FindAndReplace fallback ───────────────────────────────────────────────

    @Test
    @DisplayName("FindAndReplace also processes properties files")
    void findAndReplaceAlsoProcessesPropertiesFiles() throws Exception {
        Path propsFile = projectDir.resolve("application.properties");
        writeText(propsFile, "datasource.url=jdbc:postgresql://PLACEHOLDER:5432/mydb\n");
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
                readText(propsFile).contains("localhost"), "Host placeholder should be replaced");
    }

    // ─── Multiple .properties files ───────────────────────────────────────────

    @Test
    @DisplayName("ChangePropertyValue updates matching property in all properties files")
    void changePropertyValueUpdatesMatchingPropertyInAllPropertiesFiles() throws Exception {
        writeText(projectDir.resolve("application.properties"), "server.port=8080\n");
        writeText(
                projectDir.resolve("application-dev.properties"),
                "server.port=8080\nlogging.level.root=DEBUG\n");
        writeRewriteYaml(
                projectDir,
                "com.example.integration.ChangePort",
                """
                - org.openrewrite.properties.ChangePropertyValue:
                    propertyKey: server.port
                    newValue: "9090"\
                """);

        CliResult result =
                runCli(
                        "--project-dir",
                        projectDir.toString(),
                        "--active-recipe",
                        "com.example.integration.ChangePort",
                        "--rewrite-config",
                        projectDir.resolve("rewrite.yaml").toString(),
                        "--cache-dir",
                        cacheDir.toString(),
                        "--output",
                        "files",
                        "--dry-run");

        assertEquals(0, result.exitCode(), "stderr: " + result.stderr());
        assertTrue(
                result.stdout().contains("application.properties")
                        && result.stdout().contains("application-dev.properties"),
                "Both properties files should be listed: " + result.stdout());
    }

    // ─── Spring Boot sample project structure ─────────────────────────────────

    @Test
    @DisplayName("ChangePropertyValue processes properties nested in src main resources")
    void changePropertyValueProcessesPropertiesNestedInSrcMainResources() throws Exception {
        Path resourcesDir = projectDir.resolve("src/main/resources");
        resourcesDir.toFile().mkdirs();
        Path propsFile = resourcesDir.resolve("application.properties");
        writeText(propsFile, "server.port=8080\nmanagement.port=9001\n");

        writeRewriteYaml(
                projectDir,
                "com.example.integration.ChangePort",
                """
                - org.openrewrite.properties.ChangePropertyValue:
                    propertyKey: server.port
                    newValue: "8443"\
                """);

        CliResult result =
                runCli(
                        "--project-dir",
                        projectDir.toString(),
                        "--active-recipe",
                        "com.example.integration.ChangePort",
                        "--rewrite-config",
                        projectDir.resolve("rewrite.yaml").toString(),
                        "--cache-dir",
                        cacheDir.toString());

        assertEquals(0, result.exitCode(), "stderr: " + result.stderr());
        assertTrue(
                readText(propsFile).contains("server.port=8443"),
                "Port in nested resources should be updated");
    }
}
