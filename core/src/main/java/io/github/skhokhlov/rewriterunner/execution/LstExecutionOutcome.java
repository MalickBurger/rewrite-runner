package io.github.skhokhlov.rewriterunner.execution;

import io.github.skhokhlov.rewriterunner.ExecutionDiagnostics;

import org.openrewrite.Result;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * Internal outcome retains Results only while it is safe to do so in the current JVM.
 *
 * <p>Internal API: not part of the supported library surface.
 */
public record LstExecutionOutcome(
        List<Result> results,
        Map<Path, String> rawDiffs,
        List<Path> changedFiles,
        ExecutionDiagnostics diagnostics) {}
