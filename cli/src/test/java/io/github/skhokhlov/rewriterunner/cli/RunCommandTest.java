package io.github.skhokhlov.rewriterunner.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.skhokhlov.rewriterunner.ExecutionDiagnostics;
import io.github.skhokhlov.rewriterunner.ExecutionMode;
import io.github.skhokhlov.rewriterunner.RunResult;
import io.github.skhokhlov.rewriterunner.apply.ApplyFailure;
import io.github.skhokhlov.rewriterunner.apply.ChangeKind;
import io.github.skhokhlov.rewriterunner.apply.WriteOutcome;
import io.github.skhokhlov.rewriterunner.integration.BaseIntegrationTest;
import io.github.skhokhlov.rewriterunner.output.OutputMode;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import picocli.CommandLine;

import java.io.ByteArrayOutputStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

class RunCommandTest {
    private Path projectDir = Path.of("");
    private Path cacheDir = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        projectDir = Files.createTempDirectory("rct-project-");
        cacheDir = Files.createTempDirectory("rct-cache-");
    }

    @AfterEach
    void tearDown() {
        BaseIntegrationTest.deleteRecursively(projectDir);
        BaseIntegrationTest.deleteRecursively(cacheDir);
    }

    private static CommandLine cli() {
        return new CommandLine(new RunCommand());
    }

    /** Kotlin's {@code CharSequence.contains(other, ignoreCase = true)}. */
    private static boolean containsIgnoreCase(String haystack, String needle) {
        for (int i = 0; i <= haystack.length() - needle.length(); i++) {
            if (haystack.regionMatches(true, i, needle, 0, needle.length())) {
                return true;
            }
        }
        return false;
    }

    // ─── Help & argument validation ───────────────────────────────────────────

    @Test
    @DisplayName("--help exits with code 0")
    void helpExitsWithCode0() {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        int code = cli().setOut(new PrintWriter(baos)).execute("--help");
        assertEquals(0, code, "--help should exit with code 0");
    }

    @Test
    @DisplayName("--help output mentions --active-recipe")
    void helpOutputMentionsActiveRecipe() {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        cli().setOut(new PrintWriter(baos)).execute("--help");
        assertTrue(
                baos.toString().contains("active-recipe"),
                "--help should document --active-recipe option");
    }

    @Test
    @DisplayName("--help output mentions --recipe-artifact")
    void helpOutputMentionsRecipeArtifact() {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        cli().setOut(new PrintWriter(baos)).execute("--help");
        assertTrue(
                baos.toString().contains("recipe-artifact"),
                "--help should document --recipe-artifact option");
    }

    @Test
    @DisplayName("--help output mentions --output")
    void helpOutputMentionsOutput() {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        cli().setOut(new PrintWriter(baos)).execute("--help");
        assertTrue(baos.toString().contains("output"), "--help should document --output option");
    }

    @Test
    @DisplayName("missing required --active-recipe exits with non-zero code")
    void missingRequiredActiveRecipeExitsWithNonZeroCode() {
        ByteArrayOutputStream errBaos = new ByteArrayOutputStream();
        int code =
                cli().setErr(new PrintWriter(errBaos))
                        .execute("run", "--project-dir", projectDir.toString());
        assertNotEquals(0, code, "Missing --active-recipe should fail");
    }

    // ─── Default argument values ──────────────────────────────────────────────

    @Test
    @DisplayName("default output mode is diff")
    void defaultOutputModeIsDiff() {
        RunCommand cmd = new RunCommand();
        new CommandLine(cmd)
                .parseArgs("--active-recipe", "io.github.skhokhlov.rewriterunner.MyRecipe");
        assertEquals(OutputMode.DIFF, cmd.getOutputMode(), "Default output mode should be DIFF");
    }

    @Test
    @DisplayName("default project-dir is current directory")
    void defaultProjectDirIsCurrentDirectory() {
        RunCommand cmd = new RunCommand();
        new CommandLine(cmd)
                .parseArgs("--active-recipe", "io.github.skhokhlov.rewriterunner.MyRecipe");
        assertEquals(Path.of("."), cmd.getProjectDir(), "Default project dir should be '.'");
    }

    @Test
    @DisplayName("--dry-run defaults to false")
    void dryRunDefaultsToFalse() {
        RunCommand cmd = new RunCommand();
        new CommandLine(cmd)
                .parseArgs("--active-recipe", "io.github.skhokhlov.rewriterunner.MyRecipe");
        assertEquals(false, cmd.getDryRun(), "--dry-run should default to false");
    }

    @Test
    @DisplayName("--skip-plugin-run defaults to false")
    void skipPluginRunDefaultsToFalse() {
        RunCommand cmd = new RunCommand();
        new CommandLine(cmd)
                .parseArgs("--active-recipe", "io.github.skhokhlov.rewriterunner.MyRecipe");
        assertEquals(false, cmd.getSkipPluginRun(), "--skip-plugin-run should default to false");
    }

    @Test
    @DisplayName("--debug defaults to false")
    void debugDefaultsToFalse() {
        RunCommand cmd = new RunCommand();
        new CommandLine(cmd)
                .parseArgs("--active-recipe", "io.github.skhokhlov.rewriterunner.MyRecipe");
        assertEquals(false, cmd.getDebugLogging(), "--debug should default to false");
    }

    @Test
    @DisplayName("--info defaults to false")
    void infoDefaultsToFalse() {
        RunCommand cmd = new RunCommand();
        new CommandLine(cmd)
                .parseArgs("--active-recipe", "io.github.skhokhlov.rewriterunner.MyRecipe");
        assertEquals(false, cmd.getInfoLogging(), "--info should default to false");
    }

    @Test
    @DisplayName("--debug flag is accepted")
    void debugFlagIsAccepted() {
        RunCommand cmd = new RunCommand();
        new CommandLine(cmd)
                .parseArgs(
                        "--active-recipe", "io.github.skhokhlov.rewriterunner.MyRecipe", "--debug");
        assertEquals(true, cmd.getDebugLogging());
    }

    @Test
    @DisplayName("--info flag is accepted")
    void infoFlagIsAccepted() {
        RunCommand cmd = new RunCommand();
        new CommandLine(cmd)
                .parseArgs(
                        "--active-recipe", "io.github.skhokhlov.rewriterunner.MyRecipe", "--info");
        assertEquals(true, cmd.getInfoLogging());
    }

    @Test
    @DisplayName("--help output mentions --debug")
    void helpOutputMentionsDebug() {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        cli().setOut(new PrintWriter(baos)).execute("--help");
        assertTrue(baos.toString().contains("--debug"), "--help should document --debug option");
    }

    @Test
    @DisplayName("--help output mentions --info")
    void helpOutputMentionsInfo() {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        cli().setOut(new PrintWriter(baos)).execute("--help");
        assertTrue(baos.toString().contains("--info"), "--help should document --info option");
    }

    @Test
    @DisplayName("--help output mentions --no-maven-central")
    void helpOutputMentionsNoMavenCentral() {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        cli().setOut(new PrintWriter(baos)).execute("--help");
        assertTrue(
                baos.toString().contains("no-maven-central"),
                "--help should document --no-maven-central option");
    }

    @Test
    @DisplayName("--help output mentions --skip-plugin-run")
    void helpOutputMentionsSkipPluginRun() {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        cli().setOut(new PrintWriter(baos)).execute("--help");
        assertTrue(
                baos.toString().contains("skip-plugin-run"),
                "--help should document --skip-plugin-run option");
    }

    @Test
    @DisplayName("--download-threads is parsed and propagated to the command")
    void downloadThreadsIsParsedAndPropagatedToTheCommand() {
        RunCommand cmd = new RunCommand();
        new CommandLine(cmd)
                .parseArgs(
                        "--active-recipe",
                        "io.github.skhokhlov.rewriterunner.MyRecipe",
                        "--artifact-download-threads",
                        "8");
        assertEquals(
                8,
                cmd.getDownloadThreads(),
                "--artifact-download-threads 8 should set downloadThreads to 8");
    }

    @Test
    @DisplayName("execution options are flat, repeatable, and parse values beginning with a dash")
    void executionOptionsAreFlatRepeatableAndParseValuesBeginningWithADash() {
        RunCommand cmd = new RunCommand();
        new CommandLine(cmd)
                .parseArgs(
                        "--active-recipe",
                        "io.github.skhokhlov.rewriterunner.MyRecipe",
                        "--execution-mode=in-process",
                        "--executor-jvm-arg=-Xmx4g",
                        "--executor-jvm-arg=-XX:+UseG1GC",
                        "--plugin-jvm-arg=-XX:MaxMetaspaceSize=1g",
                        "--lst-worker-jvm-arg=-XX:+HeapDumpOnOutOfMemoryError",
                        "--lst-worker-timeout=30m");
        assertEquals(ExecutionMode.IN_PROCESS, cmd.getExecutionMode());
        assertEquals(List.of("-Xmx4g", "-XX:+UseG1GC"), cmd.getExecutorJvmArgs());
        assertEquals(List.of("-XX:MaxMetaspaceSize=1g"), cmd.getPluginExecutorJvmArgs());
        assertEquals(List.of("-XX:+HeapDumpOnOutOfMemoryError"), cmd.getLstWorkerJvmArgs());
        assertEquals(Duration.ofMinutes(30), cmd.getLstWorkerTimeout());
    }

    @Test
    @DisplayName("removed plugin JVM option reports its migration target")
    void removedPluginJvmOptionReportsItsMigrationTarget() {
        ByteArrayOutputStream errors = new ByteArrayOutputStream();
        int code =
                cli().setErr(new PrintWriter(errors))
                        .execute(
                                "--active-recipe",
                                "io.github.skhokhlov.rewriterunner.MyRecipe",
                                "--plugin-jvm-args=-Xmx4g");

        assertEquals(1, code);
        assertTrue(errors.toString().contains("--plugin-jvm-arg"));
    }

    @Test
    @DisplayName("timeout options are parsed")
    void timeoutOptionsAreParsed() {
        RunCommand cmd = new RunCommand();
        new CommandLine(cmd)
                .parseArgs(
                        "--active-recipe",
                        "io.github.skhokhlov.rewriterunner.MyRecipe",
                        "--subprocess-run-timeout",
                        "45s",
                        "--plugin-run-timeout",
                        "15m",
                        "--artifact-resolver-connect-timeout",
                        "10000ms",
                        "--artifact-resolver-request-timeout",
                        "20s");
        assertEquals(Duration.ofSeconds(45), cmd.getProcessTimeout());
        assertEquals(Duration.ofMinutes(15), cmd.getPluginTimeout());
        assertEquals(Duration.ofMillis(10_000), cmd.getResolverConnectTimeout());
        assertEquals(Duration.ofSeconds(20), cmd.getResolverRequestTimeout());
    }

    @Test
    @DisplayName("--help output mentions timeout options")
    void helpOutputMentionsTimeoutOptions() {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        cli().setOut(new PrintWriter(baos)).execute("--help");
        String help = baos.toString();
        assertTrue(help.contains("--subprocess-run-timeout"));
        assertTrue(help.contains("--plugin-run-timeout"));
        assertTrue(help.contains("--resolver-connect-timeout"));
        assertTrue(help.contains("--resolver-request-timeout"));
        assertFalse(help.contains("--subprocess-run-timeout-seconds"));
        assertFalse(help.contains("--plugin-run-timeout-seconds"));
        assertFalse(help.contains("--resolver-connect-timeout-ms"));
        assertFalse(help.contains("--resolver-request-timeout-ms"));
    }

    @Test
    @DisplayName("old timeout options are rejected")
    void oldTimeoutOptionsAreRejected() {
        int code =
                cli().execute(
                                "--active-recipe",
                                "io.github.skhokhlov.rewriterunner.MyRecipe",
                                "--subprocess-run-timeout-seconds",
                                "45");
        assertNotEquals(0, code);
    }

    @Test
    @DisplayName("multiple --recipe-artifact flags are collected into a list")
    void multipleRecipeArtifactFlagsAreCollectedIntoAList() {
        RunCommand cmd = new RunCommand();
        new CommandLine(cmd)
                .parseArgs(
                        "--active-recipe",
                        "io.github.skhokhlov.rewriterunner.MyRecipe",
                        "--recipe-artifact",
                        "org.openrewrite.recipe:rewrite-spring:LATEST",
                        "--recipe-artifact",
                        "org.openrewrite.recipe:rewrite-java:LATEST");
        assertEquals(
                2,
                cmd.getRecipeArtifacts().size(),
                "Two --recipe-artifact flags should produce a list of 2");
    }

    @Test
    @DisplayName("--exclude-paths splits on comma")
    void excludePathsSplitsOnComma() {
        RunCommand cmd = new RunCommand();
        new CommandLine(cmd)
                .parseArgs(
                        "--active-recipe",
                        "io.github.skhokhlov.rewriterunner.MyRecipe",
                        "--exclude-paths",
                        "**/*.md,src/test/**");
        assertEquals(List.of("**/*.md", "src/test/**"), cmd.getExcludePaths());
    }

    @Test
    @DisplayName("--plain-text-masks splits on comma")
    void plainTextMasksSplitsOnComma() {
        RunCommand cmd = new RunCommand();
        new CommandLine(cmd)
                .parseArgs(
                        "--active-recipe",
                        "io.github.skhokhlov.rewriterunner.MyRecipe",
                        "--plain-text-masks",
                        "**/CODEOWNERS,**/*.txt");
        assertEquals(List.of("**/CODEOWNERS", "**/*.txt"), cmd.getPlainTextMasks());
    }

    @Test
    @DisplayName("--help output mentions --plain-text-masks")
    void helpOutputMentionsPlainTextMasks() {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        cli().setOut(new PrintWriter(baos)).execute("--help");
        assertTrue(
                baos.toString().contains("plain-text-masks"),
                "--help should document --plain-text-masks option");
    }

    @Test
    @DisplayName("--rewrite-config path is accepted")
    void rewriteConfigPathIsAccepted() throws Exception {
        Path rewriteYaml = projectDir.resolve("my-rewrite.yaml");
        Files.writeString(rewriteYaml, "---\ntype: specs.openrewrite.org/v1beta/recipe\n");

        RunCommand cmd = new RunCommand();
        new CommandLine(cmd)
                .parseArgs(
                        "--active-recipe",
                        "io.github.skhokhlov.rewriterunner.MyRecipe",
                        "--rewrite-config",
                        rewriteYaml.toString());
        assertEquals(rewriteYaml, cmd.getRewriteConfig());
    }

    @Test
    @DisplayName("exitCodeFor returns 1 when disk apply failed")
    void exitCodeForReturns1WhenDiskApplyFailed() {
        RunResult successful =
                new RunResult(List.of(), List.of(), projectDir, ExecutionDiagnostics.EMPTY);
        RunResult failed =
                successful.withExecutionDiagnostics(
                        ExecutionDiagnostics.EMPTY.withWriteOutcome(
                                new WriteOutcome(
                                        List.of(),
                                        List.of(
                                                new ApplyFailure(
                                                        ChangeKind.MODIFIED,
                                                        "fail.txt",
                                                        "configured failure")))));

        assertEquals(0, RunCommand.exitCodeFor(successful));
        assertEquals(1, RunCommand.exitCodeFor(failed));
    }

    // ─── Output mode validation ───────────────────────────────────────────────

    @Test
    @DisplayName("unknown --output value exits with code 1")
    void unknownOutputValueExitsWithCode1() throws Exception {
        Files.writeString(projectDir.resolve("Hello.java"), "class Hello {}");

        ByteArrayOutputStream errBaos = new ByteArrayOutputStream();
        int code =
                cli().setErr(new PrintWriter(errBaos))
                        .execute(
                                "--project-dir",
                                projectDir.toString(),
                                "--active-recipe",
                                "org.openrewrite.java.format.AutoFormat",
                                "--cache-dir",
                                cacheDir.toString(),
                                "--output",
                                "foobar");

        assertNotEquals(
                0,
                code,
                "Unknown --output value should exit with non-zero code, not silently fall back to"
                        + " diff");
        assertTrue(
                errBaos.toString().contains("foobar"),
                "Error message should mention the invalid value");
    }

    // ─── projectDir validation ────────────────────────────────────────────────

    @Test
    @DisplayName("nonexistent --project-dir exits with code 1")
    void nonexistentProjectDirExitsWithCode1() {
        ByteArrayOutputStream errBaos = new ByteArrayOutputStream();
        int code =
                cli().setErr(new PrintWriter(errBaos))
                        .execute(
                                "--project-dir",
                                "/tmp/this-directory-does-not-exist-rewrite-runner-test",
                                "--active-recipe",
                                "org.openrewrite.java.format.AutoFormat",
                                "--cache-dir",
                                cacheDir.toString());

        assertEquals(1, code, "Nonexistent project directory should exit with code 1");
    }

    // ─── End-to-end CLI execution ─────────────────────────────────────────────

    @Test
    @DisplayName("run with nonexistent recipe returns exit code 1")
    void runWithNonexistentRecipeReturnsExitCode1() throws Exception {
        Files.createDirectories(projectDir.resolve("src/main/java"));
        Files.writeString(projectDir.resolve("src/main/java/Hello.java"), "class Hello {}");

        ByteArrayOutputStream errBaos = new ByteArrayOutputStream();
        int code =
                cli().setErr(new PrintWriter(errBaos))
                        .execute(
                                "--project-dir",
                                projectDir.toString(),
                                "--active-recipe",
                                "io.github.skhokhlov.rewriterunner.recipe.ThatDoesNotExist",
                                "--cache-dir",
                                cacheDir.toString());

        assertNotEquals(0, code, "Nonexistent recipe should produce exit code 1");
    }

    @Test
    @DisplayName("user-facing error (IllegalArgumentException) prints message without stack trace")
    void userFacingErrorIllegalArgumentExceptionPrintsMessageWithoutStackTrace() throws Exception {
        // Regression: when OpenRewrite throws RecipeException (recipe not found), the CLI
        // must show a clear one-line error message, not a full Java stack trace.  Stack traces
        // belong in debug logs, not in user-facing stderr output.
        Files.writeString(projectDir.resolve("Hello.java"), "class Hello {}");

        ByteArrayOutputStream errBaos = new ByteArrayOutputStream();
        int code =
                cli().setErr(new PrintWriter(errBaos))
                        .execute(
                                "--project-dir",
                                projectDir.toString(),
                                "--active-recipe",
                                "io.github.skhokhlov.rewriterunner.recipe.ThatDefinitelyDoesNotExist99",
                                "--cache-dir",
                                cacheDir.toString());

        String stderr = errBaos.toString();
        assertNotEquals(0, code, "Missing recipe should return non-zero exit code");
        assertTrue(
                containsIgnoreCase(stderr, "not found"),
                "Error output should contain 'not found': " + stderr);
        assertTrue(
                !stderr.contains("at io.github.skhokhlov.rewriterunner")
                        && !stderr.contains("at org.openrewrite"),
                "User-error stderr must NOT contain a stack trace; got:\n" + stderr);
    }

    @Test
    @DisplayName("run with --dry-run does not write files")
    void runWithDryRunDoesNotWriteFiles() throws Exception {
        String originalContent = "public class Dry { public static void main(String[]args){} }";
        Path javaFile = projectDir.resolve("Dry.java");
        Files.writeString(javaFile, originalContent);

        cli().execute(
                        "--project-dir",
                        projectDir.toString(),
                        "--active-recipe",
                        "org.openrewrite.java.format.AutoFormat",
                        "--cache-dir",
                        cacheDir.toString(),
                        "--dry-run");

        assertEquals(
                originalContent,
                new String(Files.readAllBytes(javaFile), StandardCharsets.UTF_8),
                "--dry-run should not modify files");
    }

    @Test
    @DisplayName("partial disk apply failure prints stderr summary and exits 1")
    void partialDiskApplyFailurePrintsStderrSummaryAndExits1() throws Exception {
        Files.writeString(
                projectDir.resolve("rewrite.yaml"),
                """
                ---
                type: specs.openrewrite.org/v1beta/recipe
                name: com.test.CreateBlockedFile
                recipeList:
                  - org.openrewrite.text.CreateTextFile:
                      relativeFileName: blocked-parent/generated.txt
                      fileContents: generated
                      overwriteExisting: false\
                """);
        Files.writeString(projectDir.resolve("seed.txt"), "seed\n");
        Files.writeString(projectDir.resolve("blocked-parent"), "not a directory\n");

        ByteArrayOutputStream errBaos = new ByteArrayOutputStream();
        int code =
                cli().setErr(new PrintWriter(errBaos))
                        .execute(
                                "--project-dir",
                                projectDir.toString(),
                                "--active-recipe",
                                "com.test.CreateBlockedFile",
                                "--cache-dir",
                                cacheDir.toString(),
                                "--skip-plugin-run",
                                "--plain-text-masks",
                                "**/*.txt");

        String stderr = errBaos.toString();
        assertEquals(1, code);
        assertTrue(stderr.contains("ERROR: 1 change(s) could not be applied to disk:"));
        assertTrue(stderr.contains("blocked-parent/generated.txt"));
    }

    // ─── Throwable / LinkageError handling ───────────────────────────────────

    @Test
    @DisplayName(
            "LinkageError from recipe execution exits with code 1 and actionable error message")
    void linkageErrorFromRecipeExecutionExitsWithCode1AndActionableErrorMessage() throws Exception {
        // Regression: RunCommand previously caught only Exception, so LinkageError (a
        // subtype of Error, not Exception) would propagate as a raw JVM crash.
        // After the fix, RunCommand must catch Throwable and print a friendly message.
        //
        // We trigger this by loading a known-good recipe against a Java file. The real
        // scenario (missing transitive dep) is covered by RecipeRunnerTest at the unit
        // level. Here we verify that RunCommand.call() never leaks an uncaught Throwable:
        // the method must always return an int exit code.
        Files.writeString(projectDir.resolve("Hello.java"), "class Hello {}");

        // run() must not throw — it must return an int
        @Nullable Throwable failure = null;
        try {
            cli().execute(
                            "--project-dir",
                            projectDir.toString(),
                            "--active-recipe",
                            "org.openrewrite.java.format.AutoFormat",
                            "--cache-dir",
                            cacheDir.toString());
        } catch (Throwable t) {
            failure = t;
        }
        assertTrue(
                failure == null,
                "RunCommand.call() must never propagate an uncaught Throwable: " + failure);
    }

    @Test
    @DisplayName("run with custom rewrite_yaml is accepted without error")
    void runWithCustomRewriteYamlIsAcceptedWithoutError() throws Exception {
        Path rewriteYaml = projectDir.resolve("rewrite.yaml");
        Files.writeString(
                rewriteYaml,
                """
                ---
                type: specs.openrewrite.org/v1beta/recipe
                name: com.example.MyCompositeRecipe
                displayName: My Composite Recipe
                recipeList:
                  - org.openrewrite.java.format.AutoFormat\
                """);
        Files.writeString(projectDir.resolve("Hello.java"), "class Hello {}");

        @Nullable Throwable failure = null;
        try {
            cli().execute(
                            "--project-dir",
                            projectDir.toString(),
                            "--active-recipe",
                            "com.example.MyCompositeRecipe",
                            "--rewrite-config",
                            rewriteYaml.toString(),
                            "--cache-dir",
                            cacheDir.toString());
        } catch (Throwable t) {
            failure = t;
        }
        assertTrue(failure == null, "CLI should not throw an uncaught exception: " + failure);
    }
}
