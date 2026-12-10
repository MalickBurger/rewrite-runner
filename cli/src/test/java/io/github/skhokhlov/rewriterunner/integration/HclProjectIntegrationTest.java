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
 * Integration tests for HCL/Terraform projects.
 *
 * <p>Verifies that {@code .hcl}, {@code .tf}, and {@code .tfvars} files are correctly parsed and
 * modified by the CLI using the HclParser.
 */
@Tag("integration")
class HclProjectIntegrationTest extends BaseIntegrationTest {
    private Path projectDir = Path.of("");
    private Path cacheDir = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        projectDir = Files.createTempDirectory("hcl-it-project-");
        cacheDir = Files.createTempDirectory("hcl-it-cache-");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(projectDir);
        deleteRecursively(cacheDir);
    }

    // ─── FindAndReplace on .tf files ──────────────────────────────────────────

    @Test
    @DisplayName("FindAndReplace modifies tf file content")
    void findAndReplaceModifiesTfFileContent() throws Exception {
        Path tfFile = projectDir.resolve("main.tf");
        writeText(
                tfFile,
                """
                provider "aws" {
                  region = "PLACEHOLDER"
                }

                resource "aws_instance" "web" {
                  ami           = "ami-12345678"
                  instance_type = "t3.micro"
                }\
                """);
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "us-east-1");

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
        String content = readText(tfFile);
        assertTrue(content.contains("us-east-1"), "PLACEHOLDER should be replaced with region");
        assertTrue(!content.contains("PLACEHOLDER"), "Original placeholder should be removed");
    }

    @Test
    @DisplayName("FindAndReplace modifies hcl file content")
    void findAndReplaceModifiesHclFileContent() throws Exception {
        Path hclFile = projectDir.resolve("config.hcl");
        writeText(
                hclFile,
                """
                variable "environment" {
                  default = "PLACEHOLDER"
                }\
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
                        cacheDir.toString());

        assertEquals(0, result.exitCode(), "stderr: " + result.stderr());
        assertTrue(
                readText(hclFile).contains("production"),
                "PLACEHOLDER should be replaced in .hcl file");
    }

    @Test
    @DisplayName("FindAndReplace modifies tfvars file content")
    void findAndReplaceModifiesTfvarsFileContent() throws Exception {
        Path tfvarsFile = projectDir.resolve("terraform.tfvars");
        writeText(tfvarsFile, "region = \"PLACEHOLDER\"\nenvironment = \"staging\"\n");
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "eu-west-1");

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
                readText(tfvarsFile).contains("eu-west-1"),
                "PLACEHOLDER should be replaced in .tfvars file");
    }

    @Test
    @DisplayName("FindAndReplace with --dry-run does not modify tf file")
    void findAndReplaceWithDryRunDoesNotModifyTfFile() throws Exception {
        Path tfFile = projectDir.resolve("variables.tf");
        String original = "variable \"region\" {\n  default = \"PLACEHOLDER\"\n}\n";
        writeText(tfFile, original);
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "us-west-2");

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

        assertEquals(original, readText(tfFile), "--dry-run must not write tf changes to disk");
    }

    // ─── Diff output ──────────────────────────────────────────────────────────

    @Test
    @DisplayName("FindAndReplace produces unified diff for tf file")
    void findAndReplaceProducesUnifiedDiffForTfFile() throws Exception {
        writeText(
                projectDir.resolve("main.tf"),
                "provider \"aws\" {\n  region = \"PLACEHOLDER\"\n}\n");
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "ap-southeast-1");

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
                result.stdout().contains("ap-southeast-1"),
                "Diff should show added text:\n" + result.stdout());
    }

    // ─── Multiple HCL-family files ────────────────────────────────────────────

    @Test
    @DisplayName("FindAndReplace updates hcl tf and tfvars files together")
    void findAndReplaceUpdatesHclTfAndTfvarsFilesTogether() throws Exception {
        writeText(
                projectDir.resolve("main.tf"),
                "provider \"aws\" {\n  region = \"PLACEHOLDER\"\n}\n");
        writeText(
                projectDir.resolve("config.hcl"),
                "variable \"region\" {\n  default = \"PLACEHOLDER\"\n}\n");
        writeText(projectDir.resolve("terraform.tfvars"), "region = \"PLACEHOLDER\"\n");
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "us-east-2");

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
                result.stdout().contains("main.tf")
                        && result.stdout().contains("config.hcl")
                        && result.stdout().contains("terraform.tfvars"),
                "All three HCL-family files should be reported as changed: " + result.stdout());
    }
}
