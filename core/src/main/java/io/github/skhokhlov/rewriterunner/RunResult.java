package io.github.skhokhlov.rewriterunner;

import org.openrewrite.Result;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * The result of a single {@link RewriteRunner} invocation.
 *
 * @param results The raw OpenRewrite {@link Result} list produced by an explicit in-process LST
 *     run. Forked execution deliberately leaves this empty so LST graphs never return to the
 *     coordinator.
 * @param changedFiles Paths of files that were written to disk during this run. Empty when {@link
 *     RewriteRunner.Builder#dryRun} is {@code true} or when {@code results} is empty.
 * @param projectDir The project directory that was analysed, for reference.
 * @param rawDiffs Unified diffs keyed by relative file path. Populated by the official plugin and
 *     by the default forked LST worker.
 * @param executionDiagnostics Diagnostic info about which execution path produced the run. See
 *     {@link ExecutionDiagnostics} and {@link UsedExecutionStage} for details.
 */
public record RunResult(
        List<Result> results,
        List<Path> changedFiles,
        Path projectDir,
        Map<Path, String> rawDiffs,
        ExecutionDiagnostics executionDiagnostics) {
    public RunResult(
            List<Result> results,
            List<Path> changedFiles,
            Path projectDir,
            ExecutionDiagnostics executionDiagnostics) {
        this(results, changedFiles, projectDir, Map.of(), executionDiagnostics);
    }

    /**
     * {@code true} when the recipe produced at least one change, regardless of whether changes were
     * written to disk.
     */
    public boolean hasChanges() {
        return !results.isEmpty() || !rawDiffs.isEmpty();
    }

    /** Number of source files changed by the recipe. */
    public int changeCount() {
        return results.size() + rawDiffs.size();
    }

    public RunResult withExecutionDiagnostics(ExecutionDiagnostics executionDiagnostics) {
        return new RunResult(results, changedFiles, projectDir, rawDiffs, executionDiagnostics);
    }
}
