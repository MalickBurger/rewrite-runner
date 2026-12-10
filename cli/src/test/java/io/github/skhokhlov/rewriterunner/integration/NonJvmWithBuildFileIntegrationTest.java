package io.github.skhokhlov.rewriterunner.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Integration tests for the non-JVM workflow matrix described in issue #175.
 *
 * <p>Covers YAML-only and Dockerfile-only recipes in projects that also contain a Gradle or Maven
 * build file. For each combination the tests distinguish:
 *
 * <ul>
 *   <li>{@code --skip-plugin-run} (LST fallback path, no build-tool wrapper invoked)
 *   <li>default plugin-first path (fake wrapper validates orchestration end-to-end)
 * </ul>
 *
 * <p>All plugin-first tests require POSIX {@code chmod +x} and are skipped on Windows.
 */
@Tag("integration")
class NonJvmWithBuildFileIntegrationTest extends BaseIntegrationTest {
    private Path projectDir = Path.of("");
    private Path cacheDir = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        projectDir = Files.createTempDirectory("njvm-it-project-");
        cacheDir = Files.createTempDirectory("njvm-it-cache-");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(projectDir);
        deleteRecursively(cacheDir);
    }

    // ─── Section 1: YAML-only + build.gradle.kts ─────────────────────────────

    @Test
    @DisplayName("yaml + build.gradle.kts: --skip-plugin-run modifies yaml via LST fallback")
    void yamlBuildGradleKtsSkipPluginRunModifiesYamlViaLstFallback() throws Exception {
        Files.writeString(projectDir.resolve("build.gradle.kts"), "");
        Path yamlFile = projectDir.resolve("application.yaml");
        Files.writeString(yamlFile, "port: PLACEHOLDER\n");
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "8080");
        writeFakeGradlew(
                projectDir, "application.yaml", "port: PLACEHOLDER", "port: 8080", "port: 8080\n");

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
        assertTrue(readText(yamlFile).contains("8080"), "yaml should be updated via LST");
        assertFalse(
                Files.exists(projectDir.resolve("wrapper-calls.log")),
                "gradlew must not be called");
    }

    @Test
    @DisplayName("yaml + build.gradle.kts: --skip-plugin-run --dry-run does not mutate yaml")
    void yamlBuildGradleKtsSkipPluginRunDryRunDoesNotMutateYaml() throws Exception {
        Files.writeString(projectDir.resolve("build.gradle.kts"), "");
        Path yamlFile = projectDir.resolve("application.yaml");
        String original = "port: PLACEHOLDER\n";
        Files.writeString(yamlFile, original);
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
                "--skip-plugin-run",
                "--dry-run");

        assertEquals(original, readText(yamlFile), "--dry-run must not write yaml changes to disk");
    }

    @Test
    @DisplayName("yaml + build.gradle.kts: plugin-first invokes gradlew wrapper and modifies yaml")
    @DisabledOnOs(OS.WINDOWS)
    void yamlBuildGradleKtsPluginFirstInvokesGradlewWrapperAndModifiesYaml() throws Exception {
        Files.writeString(projectDir.resolve("build.gradle.kts"), "");
        Path yamlFile = projectDir.resolve("application.yaml");
        Files.writeString(yamlFile, "port: PLACEHOLDER\n");
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "8080");
        writeFakeGradlew(
                projectDir, "application.yaml", "port: PLACEHOLDER", "port: 8080", "port: 8080\n");

        CliResult result =
                runCli(
                        "--project-dir", projectDir.toString(),
                        "--active-recipe", "com.example.integration.FindAndReplace",
                        "--rewrite-config", projectDir.resolve("rewrite.yaml").toString(),
                        "--cache-dir", cacheDir.toString(),
                        "--output", "files");

        assertEquals(0, result.exitCode(), "stderr: " + result.stderr());
        assertTrue(readText(yamlFile).contains("8080"), "yaml should be updated via plugin-first");
        assertEquals(
                "rewriteDryRun\nrewriteRun\n",
                readText(projectDir.resolve("wrapper-calls.log")),
                "gradlew must be called dry-run then apply");
    }

    // ─── Section 2: YAML-only + pom.xml ──────────────────────────────────────

    @Test
    @DisplayName("yaml + pom.xml: --skip-plugin-run modifies yaml via LST fallback")
    void yamlPomXmlSkipPluginRunModifiesYamlViaLstFallback() throws Exception {
        Files.writeString(projectDir.resolve("pom.xml"), "<project/>");
        Path yamlFile = projectDir.resolve("application.yaml");
        Files.writeString(yamlFile, "port: PLACEHOLDER\n");
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "8080");
        writeFakeMvnwSimple(
                projectDir, "application.yaml", "port: PLACEHOLDER", "port: 8080", "port: 8080\n");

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
        assertTrue(readText(yamlFile).contains("8080"), "yaml should be updated via LST");
        assertFalse(
                Files.exists(projectDir.resolve("wrapper-calls.log")), "mvnw must not be called");
    }

    @Test
    @DisplayName("yaml + pom.xml: plugin-first invokes mvnw wrapper and modifies yaml")
    @DisabledOnOs(OS.WINDOWS)
    void yamlPomXmlPluginFirstInvokesMvnwWrapperAndModifiesYaml() throws Exception {
        Files.writeString(projectDir.resolve("pom.xml"), "<project/>");
        Path yamlFile = projectDir.resolve("application.yaml");
        Files.writeString(yamlFile, "port: PLACEHOLDER\n");
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "8080");
        writeFakeMvnwSimple(
                projectDir, "application.yaml", "port: PLACEHOLDER", "port: 8080", "port: 8080\n");

        CliResult result =
                runCli(
                        "--project-dir", projectDir.toString(),
                        "--active-recipe", "com.example.integration.FindAndReplace",
                        "--rewrite-config", projectDir.resolve("rewrite.yaml").toString(),
                        "--cache-dir", cacheDir.toString(),
                        "--output", "files");

        assertEquals(0, result.exitCode(), "stderr: " + result.stderr());
        assertTrue(readText(yamlFile).contains("8080"), "yaml should be updated via plugin-first");
        assertEquals(
                "dryRun\nrun\n",
                readText(projectDir.resolve("wrapper-calls.log")),
                "mvnw must be called dry-run then apply");
    }

    // ─── Section 3: Dockerfile-only + build.gradle.kts ───────────────────────

    @Test
    @DisplayName(
            "dockerfile + build.gradle.kts: --skip-plugin-run modifies dockerfile via LST fallback")
    void dockerfileBuildGradleKtsSkipPluginRunModifiesDockerfileViaLstFallback() throws Exception {
        Files.writeString(projectDir.resolve("build.gradle.kts"), "");
        Path dockerfile = projectDir.resolve("Dockerfile");
        Files.writeString(dockerfile, "FROM ubuntu:PLACEHOLDER\n");
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "22.04");
        writeFakeGradlew(
                projectDir,
                "Dockerfile",
                "FROM ubuntu:PLACEHOLDER",
                "FROM ubuntu:22.04",
                "FROM ubuntu:22.04\n");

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
                readText(dockerfile).contains("ubuntu:22.04"),
                "Dockerfile should be updated via LST");
        assertFalse(
                Files.exists(projectDir.resolve("wrapper-calls.log")),
                "gradlew must not be called");
    }

    @Test
    @DisplayName(
            "dockerfile + build.gradle.kts: plugin-first invokes gradlew wrapper and modifies"
                    + " dockerfile")
    @DisabledOnOs(OS.WINDOWS)
    void dockerfileBuildGradleKtsPluginFirstInvokesGradlewWrapperAndModifiesDockerfile()
            throws Exception {
        Files.writeString(projectDir.resolve("build.gradle.kts"), "");
        Path dockerfile = projectDir.resolve("Dockerfile");
        Files.writeString(dockerfile, "FROM ubuntu:PLACEHOLDER\n");
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "22.04");
        writeFakeGradlew(
                projectDir,
                "Dockerfile",
                "FROM ubuntu:PLACEHOLDER",
                "FROM ubuntu:22.04",
                "FROM ubuntu:22.04\n");

        CliResult result =
                runCli(
                        "--project-dir", projectDir.toString(),
                        "--active-recipe", "com.example.integration.FindAndReplace",
                        "--rewrite-config", projectDir.resolve("rewrite.yaml").toString(),
                        "--cache-dir", cacheDir.toString(),
                        "--output", "files");

        assertEquals(0, result.exitCode(), "stderr: " + result.stderr());
        assertTrue(
                readText(dockerfile).contains("ubuntu:22.04"),
                "Dockerfile should be updated via plugin-first");
        assertEquals(
                "rewriteDryRun\nrewriteRun\n",
                readText(projectDir.resolve("wrapper-calls.log")),
                "gradlew must be called dry-run then apply");
    }

    // ─── Section 4: Dockerfile-only + pom.xml ────────────────────────────────

    @Test
    @DisplayName("dockerfile + pom.xml: --skip-plugin-run modifies dockerfile via LST fallback")
    void dockerfilePomXmlSkipPluginRunModifiesDockerfileViaLstFallback() throws Exception {
        Files.writeString(projectDir.resolve("pom.xml"), "<project/>");
        Path dockerfile = projectDir.resolve("Dockerfile");
        Files.writeString(dockerfile, "FROM ubuntu:PLACEHOLDER\n");
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "22.04");
        writeFakeMvnwSimple(
                projectDir,
                "Dockerfile",
                "FROM ubuntu:PLACEHOLDER",
                "FROM ubuntu:22.04",
                "FROM ubuntu:22.04\n");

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
                readText(dockerfile).contains("ubuntu:22.04"),
                "Dockerfile should be updated via LST");
        assertFalse(
                Files.exists(projectDir.resolve("wrapper-calls.log")), "mvnw must not be called");
    }

    @Test
    @DisplayName("dockerfile + pom.xml: plugin-first invokes mvnw wrapper and modifies dockerfile")
    @DisabledOnOs(OS.WINDOWS)
    void dockerfilePomXmlPluginFirstInvokesMvnwWrapperAndModifiesDockerfile() throws Exception {
        Files.writeString(projectDir.resolve("pom.xml"), "<project/>");
        Path dockerfile = projectDir.resolve("Dockerfile");
        Files.writeString(dockerfile, "FROM ubuntu:PLACEHOLDER\n");
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "22.04");
        writeFakeMvnwSimple(
                projectDir,
                "Dockerfile",
                "FROM ubuntu:PLACEHOLDER",
                "FROM ubuntu:22.04",
                "FROM ubuntu:22.04\n");

        CliResult result =
                runCli(
                        "--project-dir", projectDir.toString(),
                        "--active-recipe", "com.example.integration.FindAndReplace",
                        "--rewrite-config", projectDir.resolve("rewrite.yaml").toString(),
                        "--cache-dir", cacheDir.toString(),
                        "--output", "files");

        assertEquals(0, result.exitCode(), "stderr: " + result.stderr());
        assertTrue(
                readText(dockerfile).contains("ubuntu:22.04"),
                "Dockerfile should be updated via plugin-first");
        assertEquals(
                "dryRun\nrun\n",
                readText(projectDir.resolve("wrapper-calls.log")),
                "mvnw must be called dry-run then apply");
    }

    // ─── Section 5: --exclude-paths removes JVM files, YAML still processed ──

    @Test
    @DisplayName(
            "exclude-paths removes all jvm files: yaml still processed, classpath stages skipped")
    void excludePathsRemovesAllJvmFilesYamlStillProcessedClasspathStagesSkipped() throws Exception {
        Files.writeString(projectDir.resolve("build.gradle.kts"), "");
        Files.writeString(projectDir.resolve("App.java"), "class App {}\n");
        Path yamlFile = projectDir.resolve("application.yaml");
        Files.writeString(yamlFile, "port: PLACEHOLDER\n");
        writeFindAndReplaceRecipe(projectDir, "PLACEHOLDER", "8080");
        writeFakeGradlew(
                projectDir, "application.yaml", "port: PLACEHOLDER", "port: 8080", "port: 8080\n");

        // Exclude both .java sources and .kts build scripts so no JVM file survives — this is
        // the scenario where LstBuilder skips classpath resolution stages entirely.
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
                        "--exclude-paths",
                        "**/*.java,**/*.kts");

        assertEquals(0, result.exitCode(), "stderr: " + result.stderr());
        assertTrue(
                readText(yamlFile).contains("8080"),
                "yaml should be updated when jvm files are excluded");
        assertEquals(
                "class App {}\n",
                readText(projectDir.resolve("App.java")),
                "java file must be untouched");
        assertFalse(
                Files.exists(projectDir.resolve("wrapper-calls.log")),
                "gradlew must not be called — no JVM files survive excludePaths");
    }
}
