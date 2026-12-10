package io.github.skhokhlov.rewriterunner.execution;

import io.github.skhokhlov.rewriterunner.ExecutorAttempt;
import io.github.skhokhlov.rewriterunner.ExecutorOutcome;
import io.github.skhokhlov.rewriterunner.LogicalExecutor;
import io.github.skhokhlov.rewriterunner.RunnerLogger;

/**
 * Explicit compatibility executor that keeps rich Result objects in the coordinator JVM.
 *
 * <p>Internal API: not part of the supported library surface.
 */
public final class InProcessLstExecutor implements PostPluginExecutor {
    private final RunnerLogger logger;

    public InProcessLstExecutor(RunnerLogger logger) {
        this.logger = logger;
    }

    @Override
    public PostPluginExecutionOutcome execute(ResolvedExecutionRequest request) {
        long startedAt = System.nanoTime();
        LstExecutionOutcome outcome = new LstExecutionEngine(logger).execute(request);
        return new PostPluginExecutionOutcome(
                outcome,
                new ExecutorAttempt(
                        LogicalExecutor.LST_WORKER,
                        WorkerProtocol.phaseFor(request.scope()),
                        ".",
                        null,
                        JvmConfigurationSource.RUNNER,
                        Runtime.getRuntime().maxMemory(),
                        Runtime.getRuntime().maxMemory(),
                        WorkerProtocol.elapsedMillis(startedAt),
                        outcome.rawDiffs().isEmpty()
                                ? ExecutorOutcome.NO_CHANGES
                                : ExecutorOutcome.SUCCESS,
                        null,
                        null));
    }
}
