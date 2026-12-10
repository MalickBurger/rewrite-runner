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
 * Integration tests for Docker/container projects.
 *
 * <p>Verifies that Dockerfile and Containerfile variants are correctly parsed and modified by the
 * CLI using the DockerParser. Files are matched both by extension ({@code .dockerfile}, {@code
 * .containerfile}) and by filename prefix ({@code Dockerfile*}, {@code Containerfile*}) when {@code
 * .dockerfile} is in the effective extension set.
 */
@Tag("integration")
class DockerProjectIntegrationTest extends BaseIntegrationTest {
    private Path projectDir = Path.of("");
    private Path cacheDir = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        projectDir = Files.createTempDirectory("docker-it-project-");
        cacheDir = Files.createTempDirectory("docker-it-cache-");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(projectDir);
        deleteRecursively(cacheDir);
    }

    // ─── Dockerfile without extension (name-based detection) ─────────────────

    @Test
    @DisplayName("FindAndReplace modifies Dockerfile (no extension) content")
    void findAndReplaceModifiesDockerfileNoExtensionContent() throws Exception {
        Path dockerfile = projectDir.resolve("Dockerfile");
        writeText(
                dockerfile,
                """
                FROM ubuntu:PLACEHOLDER
                RUN apt-get update && apt-get install -y curl
                CMD ["bash"]\
                """);
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "22.04");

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
        String content = readText(dockerfile);
        assertTrue(
                content.contains("ubuntu:22.04"), "PLACEHOLDER should be replaced in Dockerfile");
        assertTrue(!content.contains("PLACEHOLDER"), "Original placeholder should be removed");
    }

    @Test
    @DisplayName("FindAndReplace with --dry-run does not modify Dockerfile")
    void findAndReplaceWithDryRunDoesNotModifyDockerfile() throws Exception {
        Path dockerfile = projectDir.resolve("Dockerfile");
        String original = "FROM ubuntu:PLACEHOLDER\nRUN echo hello\n";
        writeText(dockerfile, original);
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "20.04");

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
                readText(dockerfile),
                "--dry-run must not write Dockerfile changes to disk");
    }

    // ─── Dockerfile variants (name prefix matching) ───────────────────────────

    @Test
    @DisplayName("FindAndReplace modifies Dockerfile.dev (name prefix match)")
    void findAndReplaceModifiesDockerfileDevNamePrefixMatch() throws Exception {
        Path devDockerfile = projectDir.resolve("Dockerfile.dev");
        writeText(devDockerfile, "FROM node:PLACEHOLDER-alpine\nWORKDIR /app\n");
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "20");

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
                readText(devDockerfile).contains("node:20-alpine"),
                "PLACEHOLDER should be replaced in Dockerfile.dev");
    }

    @Test
    @DisplayName("FindAndReplace modifies Containerfile (no extension, name prefix match)")
    void findAndReplaceModifiesContainerfileNoExtensionNamePrefixMatch() throws Exception {
        Path containerfile = projectDir.resolve("Containerfile");
        writeText(containerfile, "FROM fedora:PLACEHOLDER\nRUN dnf -y update\n");
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "39");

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
                readText(containerfile).contains("fedora:39"),
                "PLACEHOLDER should be replaced in Containerfile");
    }

    // ─── .dockerfile extension ────────────────────────────────────────────────

    @Test
    @DisplayName("FindAndReplace modifies file with .dockerfile extension")
    void findAndReplaceModifiesFileWithDockerfileExtension() throws Exception {
        Path dockerfileExt = projectDir.resolve("service.dockerfile");
        writeText(dockerfileExt, "FROM python:PLACEHOLDER-slim\nWORKDIR /app\n");
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "3.12");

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
                readText(dockerfileExt).contains("python:3.12-slim"),
                "PLACEHOLDER should be replaced in .dockerfile file");
    }

    // ─── Diff output ──────────────────────────────────────────────────────────

    @Test
    @DisplayName("FindAndReplace produces unified diff for Dockerfile")
    void findAndReplaceProducesUnifiedDiffForDockerfile() throws Exception {
        writeText(
                projectDir.resolve("Dockerfile"), "FROM ubuntu:PLACEHOLDER\nRUN apt-get update\n");
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "24.04");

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
                result.stdout().contains("24.04"),
                "Diff should show added text:\n" + result.stdout());
    }

    // ─── Multiple Dockerfile variants ─────────────────────────────────────────

    @Test
    @DisplayName("FindAndReplace updates multiple Docker files across naming conventions")
    void findAndReplaceUpdatesMultipleDockerFilesAcrossNamingConventions() throws Exception {
        writeText(projectDir.resolve("Dockerfile"), "FROM ubuntu:PLACEHOLDER\n");
        writeText(projectDir.resolve("Dockerfile.prod"), "FROM alpine:PLACEHOLDER\n");
        writeText(projectDir.resolve("service.dockerfile"), "FROM debian:PLACEHOLDER\n");
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "latest");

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
                result.stdout().contains("Dockerfile")
                        && result.stdout().contains("Dockerfile.prod")
                        && result.stdout().contains("service.dockerfile"),
                "All Docker files should be reported as changed: " + result.stdout());
    }
}
