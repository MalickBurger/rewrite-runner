package io.github.skhokhlov.rewriterunner.execution;

import io.github.skhokhlov.rewriterunner.ExecutorAttempt;

/** Internal API: not part of the supported library surface. */
public record ForkedExecutionResult(LstExecutionOutcome outcome, ExecutorAttempt attempt) {}
