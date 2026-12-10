package io.github.skhokhlov.rewriterunner.lst;

import io.github.skhokhlov.rewriterunner.ExecutionDiagnostics;

import org.openrewrite.SourceFile;

import java.util.List;

/** Result of a single {@link LstBuilder#build} invocation. */
public record LstBuildResult(
        List<SourceFile> sourceFiles, ExecutionDiagnostics executionDiagnostics) {}
