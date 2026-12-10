package io.github.skhokhlov.rewriterunner.output;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.skhokhlov.rewriterunner.ExecutionDiagnostics;
import io.github.skhokhlov.rewriterunner.ParseFailure;
import io.github.skhokhlov.rewriterunner.RunResult;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.openrewrite.ExecutionContext;
import org.openrewrite.InMemoryExecutionContext;
import org.openrewrite.Recipe;
import org.openrewrite.Result;
import org.openrewrite.SourceFile;
import org.openrewrite.TreeVisitor;
import org.openrewrite.internal.InMemoryLargeSourceSet;
import org.openrewrite.text.PlainText;
import org.openrewrite.text.PlainTextParser;
import org.openrewrite.text.PlainTextVisitor;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.function.Consumer;
import java.util.stream.Stream;

class ResultFormatterTest {
    private Path reportDir = Path.of("");

    // NOTE(java-port): the Kotlin mapper also registered KotlinModule, which only affects binding
    // to Kotlin classes; this test reads untyped JsonNode trees.
    private final JsonMapper json = JsonMapper.builder().build();
    private final InMemoryExecutionContext ctx = new InMemoryExecutionContext(t -> {});

    @BeforeEach
    void createReportDir() throws Exception {
        reportDir = Files.createTempDirectory("rft-");
    }

    @AfterEach
    void deleteReportDir() {
        deleteRecursively(reportDir);
    }

    /**
     * Run an inline recipe that replaces the full text of every PlainText file. Going through the
     * proper recipe pipeline ensures Result.diff() works correctly.
     */
    private Result makeResult(String name, String before, String after) {
        PlainTextParser parser = new PlainTextParser();
        List<SourceFile> sourceFiles =
                parser.parse(ctx, before)
                        .map(it -> (SourceFile) ((PlainText) it).withSourcePath(Path.of(name)))
                        .toList();

        Recipe replaceRecipe =
                new Recipe() {
                    @Override
                    public String getDisplayName() {
                        return "ReplaceText";
                    }

                    @Override
                    public String getDescription() {
                        return "Replaces full PlainText content for testing";
                    }

                    @Override
                    public TreeVisitor<?, ExecutionContext> getVisitor() {
                        return new PlainTextVisitor<ExecutionContext>() {
                            @Override
                            public PlainText visitText(PlainText text, ExecutionContext p) {
                                return text.withText(after);
                            }
                        };
                    }
                };

        List<Result> results =
                replaceRecipe
                        .run(new InMemoryLargeSourceSet(sourceFiles), ctx)
                        .getChangeset()
                        .getAllResults();
        if (results.isEmpty()) {
            throw new NoSuchElementException("List is empty.");
        }
        return results.get(0);
    }

    private static String captureOutput(Consumer<PrintWriter> block) {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        PrintWriter pw = new PrintWriter(baos, true);
        block.accept(pw);
        pw.flush();
        return baos.toString();
    }

    private static String readText(Path path) throws IOException {
        return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
    }

    private static List<String> lines(String s) {
        return Arrays.asList(s.split("\r\n|\n|\r", -1));
    }

    private static boolean deleteRecursively(Path root) {
        if (!Files.exists(root)) {
            return true;
        }
        boolean ok = true;
        try (Stream<Path> walk = Files.walk(root)) {
            List<Path> paths = new ArrayList<>(walk.sorted(Comparator.reverseOrder()).toList());
            for (Path p : paths) {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException e) {
                    ok = false;
                }
            }
        } catch (IOException | RuntimeException e) {
            ok = false;
        }
        return ok;
    }

    // ─── DIFF mode ────────────────────────────────────────────────────────────

    @Test
    @DisplayName("DIFF mode prints unified diff for changed file")
    void diffModePrintsUnifiedDiffForChangedFile() {
        Result result = makeResult("Hello.txt", "hello\n", "hello world\n");
        String output =
                captureOutput(
                        pw -> new ResultFormatter(OutputMode.DIFF, pw).format(List.of(result)));
        assertTrue(output.contains("---"), "Diff output should contain '---' header");
        assertTrue(output.contains("+++"), "Diff output should contain '+++' header");
        assertTrue(output.contains("hello world"), "Diff should show new content");
    }

    @Test
    @DisplayName("DIFF mode prints message when no changes")
    void diffModePrintsMessageWhenNoChanges() {
        String output =
                captureOutput(pw -> new ResultFormatter(OutputMode.DIFF, pw).format(List.of()));
        assertTrue(
                output.contains("No changes"),
                "Should indicate no changes when result list is empty");
    }

    @Test
    @DisplayName("DIFF mode handles multiple results")
    void diffModeHandlesMultipleResults() {
        Result r1 = makeResult("Foo.txt", "foo\n", "foo bar\n");
        Result r2 = makeResult("Bar.txt", "bar\n", "bar baz\n");
        String output =
                captureOutput(
                        pw -> new ResultFormatter(OutputMode.DIFF, pw).format(List.of(r1, r2)));
        assertTrue(output.contains("Foo"), "Should contain first file diff");
        assertTrue(output.contains("Bar"), "Should contain second file diff");
    }

    // ─── FILES mode ───────────────────────────────────────────────────────────

    @Test
    @DisplayName("FILES mode prints only changed file paths")
    void filesModePrintsOnlyChangedFilePaths() {
        Result result1 = makeResult("Foo.txt", "foo\n", "foo bar\n");
        Result result2 = makeResult("Bar.txt", "bar\n", "bar baz\n");
        String output =
                captureOutput(pw ->
                        new ResultFormatter(OutputMode.FILES, pw)
                                .format(List.of(result1, result2)));
        assertTrue(output.contains("Foo.txt"), "Should print Foo.txt path");
        assertTrue(output.contains("Bar.txt"), "Should print Bar.txt path");
        assertFalse(output.contains("---"), "FILES mode should not include diff content");
        assertFalse(output.contains("+++"), "FILES mode should not include diff content");
    }

    @Test
    @DisplayName("FILES mode prints message when no changes")
    void filesModePrintsMessageWhenNoChanges() {
        String output =
                captureOutput(pw -> new ResultFormatter(OutputMode.FILES, pw).format(List.of()));
        assertTrue(output.contains("No files changed"), "Should indicate no changes");
    }

    @Test
    @DisplayName("FILES mode lists each file on its own line")
    void filesModeListsEachFileOnItsOwnLine() {
        List<Result> results =
                List.of(makeResult("a.txt", "a\n", "aa\n"), makeResult("b.txt", "b\n", "bb\n"));
        String output =
                captureOutput(pw -> new ResultFormatter(OutputMode.FILES, pw).format(results));
        List<String> lines = lines(output.strip()).stream().filter(it -> !it.isBlank()).toList();
        assertEquals(2, lines.size(), "Each changed file should appear on its own line");
    }

    // ─── REPORT mode ──────────────────────────────────────────────────────────

    @Test
    @DisplayName("REPORT mode writes openrewrite-report_json to reportDir")
    void reportModeWritesOpenrewriteReportJsonToReportDir() {
        Result result = makeResult("Hello.txt", "hello\n", "hello world\n");
        captureOutput(pw ->
                new ResultFormatter(OutputMode.REPORT, pw).format(List.of(result), reportDir));
        java.io.File reportFile = reportDir.resolve("openrewrite-report.json").toFile();
        assertTrue(reportFile.exists(), "Report JSON file should be created");
    }

    @Test
    @DisplayName("REPORT mode JSON contains changed file path")
    void reportModeJsonContainsChangedFilePath() throws Exception {
        Result result = makeResult("Hello.txt", "hello\n", "hi\n");
        captureOutput(pw ->
                new ResultFormatter(OutputMode.REPORT, pw).format(List.of(result), reportDir));
        String reportContent = readText(reportDir.resolve("openrewrite-report.json"));
        assertTrue(reportContent.contains("Hello.txt"), "Report should contain the file path");
    }

    @Test
    @DisplayName("REPORT mode JSON is valid and has expected top-level structure")
    void reportModeJsonIsValidAndHasExpectedTopLevelStructure() throws Exception {
        Result result = makeResult("Foo.txt", "foo\n", "bar\n");
        captureOutput(pw ->
                new ResultFormatter(OutputMode.REPORT, pw).format(List.of(result), reportDir));
        JsonNode tree = json.readTree(readText(reportDir.resolve("openrewrite-report.json")));

        assertTrue(tree.has("results"), "Report JSON should have 'results' field");
        assertTrue(tree.has("totalChanged"), "Report JSON should have 'totalChanged' field");
        assertEquals(1, tree.get("totalChanged").asInt(), "totalChanged should be 1");
        assertEquals(1, tree.get("results").size(), "results array should have 1 entry");
    }

    @Test
    @DisplayName("REPORT mode JSON result entry has required fields")
    void reportModeJsonResultEntryHasRequiredFields() throws Exception {
        Result result = makeResult("Foo.txt", "foo\n", "bar\n");
        captureOutput(pw ->
                new ResultFormatter(OutputMode.REPORT, pw).format(List.of(result), reportDir));
        JsonNode entry =
                json.readTree(readText(reportDir.resolve("openrewrite-report.json")))
                        .get("results")
                        .get(0);

        assertTrue(entry.has("filePath"), "Each result should have filePath");
        assertTrue(entry.has("diff"), "Each result should have diff");
        assertTrue(entry.has("isNewFile"), "Each result should have isNewFile");
        assertTrue(entry.has("isDeletedFile"), "Each result should have isDeletedFile");
        assertFalse(
                entry.get("isNewFile").asBoolean(), "Modified file should not be marked as new");
        assertFalse(
                entry.get("isDeletedFile").asBoolean(),
                "Modified file should not be marked as deleted");
    }

    @Test
    @DisplayName("REPORT mode prints path of generated report file to stdout")
    void reportModePrintsPathOfGeneratedReportFileToStdout() {
        String output =
                captureOutput(pw ->
                        new ResultFormatter(OutputMode.REPORT, pw).format(List.of(), reportDir));
        assertTrue(output.contains("openrewrite-report.json"), "Should print path to report file");
    }

    @Test
    @DisplayName("REPORT mode JSON totalChanged is zero for empty results")
    void reportModeJsonTotalChangedIsZeroForEmptyResults() throws Exception {
        captureOutput(
                pw -> new ResultFormatter(OutputMode.REPORT, pw).format(List.of(), reportDir));
        JsonNode tree = json.readTree(readText(reportDir.resolve("openrewrite-report.json")));
        assertEquals(0, tree.get("totalChanged").asInt());
        assertEquals(0, tree.get("results").size());
    }

    // ─── Raw diff / plugin mode ──────────────────────────────────────────────

    @Test
    @DisplayName("format RunResult prints raw diffs when OpenRewrite results are empty")
    void formatRunResultPrintsRawDiffsWhenOpenRewriteResultsAreEmpty() {
        String output =
                captureOutput(pw ->
                        new ResultFormatter(OutputMode.DIFF, pw)
                                .format(
                                        new RunResult(
                                                List.of(),
                                                List.of(),
                                                reportDir,
                                                Map.of(
                                                        Path.of("Foo.java"),
                                                        "diff --git a/Foo.java b/Foo.java\n"),
                                                ExecutionDiagnostics.PLUGIN)));
        assertTrue(output.contains("diff --git a/Foo.java b/Foo.java"));
    }

    @Test
    @DisplayName("format RunResult files mode prints raw diff paths")
    void formatRunResultFilesModePrintsRawDiffPaths() {
        String output =
                captureOutput(pw ->
                        new ResultFormatter(OutputMode.FILES, pw)
                                .format(
                                        new RunResult(
                                                List.of(),
                                                List.of(),
                                                reportDir,
                                                Map.of(Path.of("Foo.java"), "diff"),
                                                ExecutionDiagnostics.PLUGIN)));
        assertEquals("Foo.java", output.strip());
    }

    @Test
    @DisplayName("format RunResult report mode writes raw diff report")
    void formatRunResultReportModeWritesRawDiffReport() throws Exception {
        captureOutput(pw ->
                new ResultFormatter(OutputMode.REPORT, pw)
                        .format(
                                new RunResult(
                                        List.of(),
                                        List.of(),
                                        reportDir,
                                        Map.of(
                                                Path.of("Foo.java"),
                                                "diff --git a/Foo.java b/Foo.java\n"),
                                        ExecutionDiagnostics.PLUGIN)));
        JsonNode tree = json.readTree(readText(reportDir.resolve("openrewrite-report.json")));
        assertEquals(1, tree.get("totalChanged").asInt());
        // NOTE(java-port): Jackson 3 deprecates asText() in favor of asString() (same value).
        assertEquals("Foo.java", tree.get("results").get(0).get("filePath").asString());
        assertTrue(tree.has("parsedFileCount"), "Raw plugin report should expose parsedFileCount");
        assertTrue(
                tree.get("parsedFileCount").isNull(),
                "Plugin path does not build an in-process LST, so parsedFileCount is null");
    }

    @Test
    @DisplayName("format RunResult diff mode emits raw diffs and OpenRewrite result diffs")
    void formatRunResultDiffModeEmitsRawDiffsAndOpenRewriteResultDiffs() {
        Result specializedResult =
                makeResult("Dockerfile", "FROM ubuntu:22.04\n", "FROM ubuntu:24.04\n");
        String output =
                captureOutput(pw ->
                        new ResultFormatter(OutputMode.DIFF, pw)
                                .format(
                                        new RunResult(
                                                List.of(specializedResult),
                                                List.of(),
                                                reportDir,
                                                Map.of(
                                                        Path.of("src/main/java/App.java"),
                                                        "diff --git a/src/main/java/App.java"
                                                                + " b/src/main/java/App.java\n"),
                                                ExecutionDiagnostics.PLUGIN)));

        assertTrue(output.contains("diff --git a/src/main/java/App.java b/src/main/java/App.java"));
        assertTrue(output.contains("Dockerfile"));
        assertTrue(output.contains("ubuntu:24.04"));
    }

    @Test
    @DisplayName("format RunResult files mode emits raw diff paths and OpenRewrite result paths")
    void formatRunResultFilesModeEmitsRawDiffPathsAndOpenRewriteResultPaths() {
        Result specializedResult = makeResult("main.tf", "old\n", "new\n");
        String output =
                captureOutput(pw ->
                        new ResultFormatter(OutputMode.FILES, pw)
                                .format(
                                        new RunResult(
                                                List.of(specializedResult),
                                                List.of(),
                                                reportDir,
                                                Map.of(Path.of("src/main/java/App.java"), "diff"),
                                                ExecutionDiagnostics.PLUGIN)));
        List<String> lines = lines(output.strip());

        assertEquals(List.of("src/main/java/App.java", "main.tf"), lines);
    }

    @Test
    @DisplayName("format RunResult report mode combines raw diffs and OpenRewrite results")
    void formatRunResultReportModeCombinesRawDiffsAndOpenRewriteResults() throws Exception {
        Result specializedResult = makeResult("hello.proto", "message A {}\n", "message B {}\n");
        captureOutput(pw ->
                new ResultFormatter(OutputMode.REPORT, pw)
                        .format(
                                new RunResult(
                                        List.of(specializedResult),
                                        List.of(),
                                        reportDir,
                                        Map.of(
                                                Path.of("src/main/java/App.java"),
                                                "diff --git a/src/main/java/App.java"
                                                        + " b/src/main/java/App.java\n"),
                                        new ExecutionDiagnostics(null, 0).withParsedFileCount(1))));
        JsonNode tree = json.readTree(readText(reportDir.resolve("openrewrite-report.json")));

        assertEquals(2, tree.get("totalChanged").asInt());
        JsonNode resultsNode = tree.get("results");
        List<String> paths = new ArrayList<>();
        for (int index = 0; index < resultsNode.size(); index++) {
            paths.add(resultsNode.get(index).get("filePath").asString());
        }
        assertEquals(List.of("src/main/java/App.java", "hello.proto"), paths);
        assertEquals(1, tree.get("parsedFileCount").asInt());
    }

    // ─── parseFailures in REPORT JSON ─────────────────────────────────────────

    @Test
    @DisplayName("REPORT mode includes parsedFileCount from executionDiagnostics")
    void reportModeIncludesParsedFileCountFromExecutionDiagnostics() throws Exception {
        RunResult runResult =
                new RunResult(
                        List.of(),
                        List.of(),
                        reportDir,
                        new ExecutionDiagnostics(null, 0).withParsedFileCount(3));

        captureOutput(pw -> new ResultFormatter(OutputMode.REPORT, pw).format(runResult));

        JsonNode tree = json.readTree(readText(reportDir.resolve("openrewrite-report.json")));
        assertTrue(tree.has("parsedFileCount"), "REPORT JSON should expose parsedFileCount");
        assertEquals(3, tree.get("parsedFileCount").asInt());
    }

    @Test
    @DisplayName("REPORT mode includes parseFailures from executionDiagnostics")
    void reportModeIncludesParseFailuresFromExecutionDiagnostics() throws Exception {
        RunResult runResult =
                new RunResult(
                        List.of(),
                        List.of(),
                        reportDir,
                        new ExecutionDiagnostics(null, 0)
                                .withParseFailures(
                                        List.of(
                                                new ParseFailure(
                                                        "src/Broken.java",
                                                        "unterminated comment",
                                                        "JavaParser"))));

        captureOutput(pw -> new ResultFormatter(OutputMode.REPORT, pw).format(runResult));

        JsonNode tree = json.readTree(readText(reportDir.resolve("openrewrite-report.json")));
        assertTrue(tree.has("parseFailures"), "REPORT JSON should expose a parseFailures array");
        assertEquals(1, tree.get("parseFailures").size());
        JsonNode entry = tree.get("parseFailures").get(0);
        assertEquals("src/Broken.java", entry.get("path").asString());
        assertEquals("unterminated comment", entry.get("reason").asString());
        assertEquals("JavaParser", entry.get("parser").asString());
    }

    @Test
    @DisplayName("REPORT mode emits empty parseFailures array when none recorded")
    void reportModeEmitsEmptyParseFailuresArrayWhenNoneRecorded() throws Exception {
        RunResult runResult =
                new RunResult(List.of(), List.of(), reportDir, new ExecutionDiagnostics(null, 0));

        captureOutput(pw -> new ResultFormatter(OutputMode.REPORT, pw).format(runResult));

        JsonNode tree = json.readTree(readText(reportDir.resolve("openrewrite-report.json")));
        assertTrue(tree.has("parseFailures"));
        assertEquals(0, tree.get("parseFailures").size());
    }
}
