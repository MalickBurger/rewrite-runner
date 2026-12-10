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
 * Integration tests for Protobuf projects.
 *
 * <p>Verifies that {@code .proto} files are correctly parsed and modified by the CLI using the
 * ProtoParser.
 */
@Tag("integration")
class ProtoProjectIntegrationTest extends BaseIntegrationTest {
    private Path projectDir = Path.of("");
    private Path cacheDir = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        projectDir = Files.createTempDirectory("proto-it-project-");
        cacheDir = Files.createTempDirectory("proto-it-cache-");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(projectDir);
        deleteRecursively(cacheDir);
    }

    // ─── FindAndReplace (text-level, guaranteed change) ───────────────────────

    @Test
    @DisplayName("FindAndReplace modifies proto file content")
    void findAndReplaceModifiesProtoFileContent() throws Exception {
        Path protoFile = projectDir.resolve("hello.proto");
        writeText(
                protoFile,
                """
                syntax = "proto3";
                package PLACEHOLDER;

                message HelloRequest {
                  string name = 1;
                }

                message HelloReply {
                  string message = 1;
                }\
                """);
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "com.example");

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
        String content = readText(protoFile);
        assertTrue(
                content.contains("com.example"),
                "PLACEHOLDER should be replaced with package name");
        assertTrue(!content.contains("PLACEHOLDER"), "Original placeholder should be removed");
    }

    @Test
    @DisplayName("FindAndReplace with --dry-run does not modify proto file")
    void findAndReplaceWithDryRunDoesNotModifyProtoFile() throws Exception {
        Path protoFile = projectDir.resolve("service.proto");
        String original = "syntax = \"proto3\";\npackage PLACEHOLDER;\nmessage Empty {}\n";
        writeText(protoFile, original);
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "example.v1");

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
                original, readText(protoFile), "--dry-run must not write proto changes to disk");
    }

    // ─── Diff output ──────────────────────────────────────────────────────────

    @Test
    @DisplayName("FindAndReplace produces unified diff for proto file")
    void findAndReplaceProducesUnifiedDiffForProtoFile() throws Exception {
        writeText(
                projectDir.resolve("api.proto"),
                "syntax = \"proto3\";\npackage PLACEHOLDER;\nmessage Request {}\n");
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "api.v2");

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
                result.stdout().contains("api.v2"),
                "Diff should show added text:\n" + result.stdout());
    }

    // ─── Multiple proto files ─────────────────────────────────────────────────

    @Test
    @DisplayName("FindAndReplace updates all proto files in project")
    void findAndReplaceUpdatesAllProtoFilesInProject() throws Exception {
        writeText(
                projectDir.resolve("user.proto"),
                "syntax = \"proto3\";\npackage PLACEHOLDER;\nmessage User {}\n");
        writeText(
                projectDir.resolve("order.proto"),
                "syntax = \"proto3\";\npackage PLACEHOLDER;\nmessage Order {}\n");
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "shop.v1");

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
                result.stdout().contains("user.proto") && result.stdout().contains("order.proto"),
                "Both proto files should be reported as changed: " + result.stdout());
    }
}
