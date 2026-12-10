package io.github.skhokhlov.rewriterunner.output;

import io.github.skhokhlov.rewriterunner.ExecutionDiagnostics;
import io.github.skhokhlov.rewriterunner.ExecutorAttempt;
import io.github.skhokhlov.rewriterunner.ParseFailure;
import io.github.skhokhlov.rewriterunner.RunResult;

import org.jspecify.annotations.Nullable;
import org.openrewrite.Result;
import org.openrewrite.SourceFile;

import tools.jackson.databind.json.JsonMapper;

import java.io.File;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * Formats the OpenRewrite {@link org.openrewrite.Result} changeset in one of three modes.
 *
 * <p>The secondary constructor accepts a picocli {@link java.io.PrintWriter} for CLI integration.
 * Library consumers that do not need formatted output can ignore this class entirely and work with
 * {@link io.github.skhokhlov.rewriterunner.RunResult#results} directly.
 *
 * @see OutputMode
 */
public final class ResultFormatter {
    private final OutputMode outputMode;
    private final PrintStream out;

    // NOTE(java-port): the Kotlin mapper also registered KotlinModule, which has no effect on the
    // String/Boolean/Integer/Long/List/LinkedHashMap values serialized here.
    private final JsonMapper json = JsonMapper.builder().build();

    /** Uses {@link OutputMode#DIFF} and {@link System#out} (the Kotlin default arguments). */
    public ResultFormatter() {
        this(OutputMode.DIFF, System.out);
    }

    /** Writes to {@link System#out} (the Kotlin default argument). */
    public ResultFormatter(OutputMode outputMode) {
        this(outputMode, System.out);
    }

    /**
     * @param outputMode Controls the output format. See {@link OutputMode} for details.
     * @param out Destination for textual output. Defaults to {@link System#out}.
     */
    public ResultFormatter(OutputMode outputMode, PrintStream out) {
        this.outputMode = outputMode;
        this.out = out;
    }

    /** Secondary constructor accepting a picocli-style PrintWriter. */
    public ResultFormatter(OutputMode outputMode, PrintWriter writer) {
        this(
                outputMode,
                new PrintStream(
                        new OutputStream() {
                            // OutputStream.write(int) receives a single byte (0–255);
                            // Writer.write(int)
                            // treats its argument as a Unicode codepoint, so we must convert
                            // explicitly.
                            @Override
                            public void write(int b) {
                                writer.write(
                                        new String(new byte[] {(byte) b}, StandardCharsets.UTF_8));
                            }

                            @Override
                            public void write(byte[] b, int off, int len) {
                                writer.write(new String(b, off, len, StandardCharsets.UTF_8));
                            }

                            @Override
                            public void flush() {
                                writer.flush();
                            }
                        },
                        true));
    }

    /**
     * Write formatted output for the given {@code results}, with the report directory defaulting to
     * the current directory.
     *
     * @param results The changeset from a recipe run. May be empty.
     */
    public void format(List<Result> results) {
        format(results, null);
    }

    /**
     * Write formatted output for the given {@code results}.
     *
     * @param results The changeset from a recipe run. May be empty.
     * @param reportDir Directory where {@code openrewrite-report.json} is written when {@code
     *     outputMode} is {@link OutputMode#REPORT}. Defaults to the current directory. Ignored for
     *     {@link OutputMode#DIFF} and {@link OutputMode#FILES}.
     */
    public void format(List<Result> results, @Nullable Path reportDir) {
        switch (outputMode) {
            case DIFF -> printDiffs(results);
            case FILES -> printFiles(results);
            case REPORT -> writeReport(results, reportDir != null ? reportDir : Path.of("."), null);
        }
    }

    /**
     * Write formatted output for a full {@link RunResult}, including plugin-first raw diffs and
     * in-process OpenRewrite {@link Result} objects when both are present.
     *
     * <p>In {@link OutputMode#REPORT} mode the emitted JSON additionally carries the {@link
     * ExecutionDiagnostics#parseFailures} collected during the LST build, so library consumers can
     * see which files the parsers could not handle.
     */
    public void format(RunResult runResult) {
        switch (outputMode) {
            case DIFF -> printRunResultDiffs(runResult);

            case FILES -> printRunResultFiles(runResult);

            case REPORT ->
                    writeRunResultReport(
                            runResult.results(),
                            runResult.rawDiffs(),
                            runResult.projectDir(),
                            runResult.executionDiagnostics());
        }
    }

    // NOTE(java-port): Kotlin's `result.after?.sourcePath ?: result.before?.sourcePath`.
    private static @Nullable Path sourcePathOf(Result result) {
        SourceFile after = result.getAfter();
        @Nullable Path path = after != null ? after.getSourcePath() : null;
        if (path == null) {
            SourceFile before = result.getBefore();
            path = before != null ? before.getSourcePath() : null;
        }
        return path;
    }

    // ─── diff ─────────────────────────────────────────────────────────────────

    private void printDiffs(List<Result> results) {
        if (results.isEmpty()) {
            out.println("No changes produced.");
            return;
        }
        for (Result result : results) {
            String diff = result.diff();
            if (!diff.isBlank()) {
                out.println(diff);
            }
        }
    }

    private void printRunResultDiffs(RunResult runResult) {
        if (runResult.results().isEmpty() && runResult.rawDiffs().isEmpty()) {
            out.println("No changes produced.");
            return;
        }
        for (String it : runResult.rawDiffs().values()) {
            out.println(it.stripTrailing());
        }
        for (Result result : runResult.results()) {
            String diff = result.diff();
            if (!diff.isBlank()) {
                out.println(diff);
            }
        }
    }

    // ─── files ────────────────────────────────────────────────────────────────

    private void printFiles(List<Result> results) {
        if (results.isEmpty()) {
            out.println("No files changed.");
            return;
        }
        for (Result result : results) {
            @Nullable Path path = sourcePathOf(result);
            if (path != null) {
                out.println(path);
            }
        }
    }

    private void printRunResultFiles(RunResult runResult) {
        LinkedHashSet<String> distinct = new LinkedHashSet<>();
        for (Path it : runResult.rawDiffs().keySet()) {
            distinct.add(it.toString());
        }
        for (Result result : runResult.results()) {
            @Nullable Path path = sourcePathOf(result);
            if (path != null) {
                distinct.add(path.toString());
            }
        }
        List<String> paths = new ArrayList<>(distinct);
        if (paths.isEmpty()) {
            out.println("No files changed.");
            return;
        }
        for (String it : paths) {
            out.println(it);
        }
    }

    // ─── report ───────────────────────────────────────────────────────────────

    private void writeReport(
            List<Result> results, Path reportDir, @Nullable ExecutionDiagnostics diagnostics) {
        File reportFile = reportDir.resolve("openrewrite-report.json").toFile();
        List<Map<String, @Nullable Object>> resultEntries = new ArrayList<>();
        for (Result r : results) {
            resultEntries.add(resultEntry(r));
        }
        Map<String, @Nullable Object> report = new LinkedHashMap<>();
        report.put("totalChanged", results.size());
        report.put("results", resultEntries);
        report.put("parsedFileCount", diagnostics != null ? diagnostics.parsedFileCount() : null);
        report.put("parseFailures", parseFailuresJson(diagnostics));
        report.put("executorAttempts", executorAttemptsJson(diagnostics));
        json.writerWithDefaultPrettyPrinter().writeValue(reportFile, report);
        out.println("Report written to: " + reportFile.getAbsolutePath());
    }

    private void writeRunResultReport(
            List<Result> results,
            Map<Path, String> rawDiffs,
            Path reportDir,
            @Nullable ExecutionDiagnostics diagnostics) {
        File reportFile = reportDir.resolve("openrewrite-report.json").toFile();
        List<Map<String, @Nullable Object>> rawEntries = new ArrayList<>();
        for (Map.Entry<Path, String> entry : rawDiffs.entrySet()) {
            Path path = entry.getKey();
            String diff = entry.getValue();
            Map<String, @Nullable Object> rawEntry = new LinkedHashMap<>();
            rawEntry.put("filePath", path.toString());
            rawEntry.put("isNewFile", diff.contains("\n--- /dev/null\n"));
            rawEntry.put("isDeletedFile", diff.contains("\n+++ /dev/null\n"));
            rawEntry.put("diff", diff);
            rawEntries.add(rawEntry);
        }
        List<Map<String, @Nullable Object>> resultEntries = new ArrayList<>();
        for (Result r : results) {
            resultEntries.add(resultEntry(r));
        }
        List<Map<String, @Nullable Object>> allEntries = new ArrayList<>(rawEntries);
        allEntries.addAll(resultEntries);
        Map<String, @Nullable Object> report = new LinkedHashMap<>();
        report.put("totalChanged", rawDiffs.size() + results.size());
        report.put("results", allEntries);
        report.put("parsedFileCount", diagnostics != null ? diagnostics.parsedFileCount() : null);
        report.put("parseFailures", parseFailuresJson(diagnostics));
        report.put("executorAttempts", executorAttemptsJson(diagnostics));
        json.writerWithDefaultPrettyPrinter().writeValue(reportFile, report);
        out.println("Report written to: " + reportFile.getAbsolutePath());
    }

    // NOTE(java-port): the per-Result entry map built inline by both report writers in Kotlin.
    private static Map<String, @Nullable Object> resultEntry(Result r) {
        @Nullable Path path = sourcePathOf(r);
        Map<String, @Nullable Object> entry = new LinkedHashMap<>();
        entry.put("filePath", path != null ? path.toString() : null);
        entry.put("isNewFile", r.getBefore() == null);
        entry.put("isDeletedFile", r.getAfter() == null);
        entry.put("diff", r.diff());
        return entry;
    }

    private List<Map<String, String>> parseFailuresJson(
            @Nullable ExecutionDiagnostics diagnostics) {
        List<ParseFailure> failures = diagnostics != null ? diagnostics.parseFailures() : List.of();
        List<Map<String, String>> entries = new ArrayList<>();
        for (ParseFailure f : failures) {
            Map<String, String> entry = new LinkedHashMap<>();
            entry.put("path", f.path());
            entry.put("reason", f.reason());
            entry.put("parser", f.parser());
            entries.add(entry);
        }
        return entries;
    }

    private List<Map<String, @Nullable Object>> executorAttemptsJson(
            @Nullable ExecutionDiagnostics diagnostics) {
        List<ExecutorAttempt> attempts =
                diagnostics != null ? diagnostics.executorAttempts() : List.of();
        List<Map<String, @Nullable Object>> entries = new ArrayList<>();
        for (ExecutorAttempt attempt : attempts) {
            Map<String, @Nullable Object> entry = new LinkedHashMap<>();
            entry.put("executor", attempt.executor().name());
            entry.put("phase", attempt.phase().name());
            entry.put("workingDirectory", attempt.workingDirectory());
            entry.put("processId", attempt.processId());
            entry.put("jvmConfigurationSource", attempt.jvmConfigurationSource().name());
            entry.put("requestedMaximumHeapBytes", attempt.requestedMaximumHeapBytes());
            entry.put("observedMaximumHeapBytes", attempt.observedMaximumHeapBytes());
            entry.put("durationMillis", attempt.durationMillis());
            entry.put("outcome", attempt.outcome().name());
            entry.put("exitCode", attempt.exitCode());
            entry.put("message", attempt.message());
            entries.add(entry);
        }
        return entries;
    }
}
