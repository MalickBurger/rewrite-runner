package io.github.skhokhlov.rewriterunner.execution;

import io.github.skhokhlov.rewriterunner.ExecutorAttempt;

/**
 * LST outcome together with the compact executor record the coordinator must aggregate.
 *
 * <p>Internal API: not part of the supported library surface.
 */
public record PostPluginExecutionOutcome(LstExecutionOutcome outcome, ExecutorAttempt attempt) {}
