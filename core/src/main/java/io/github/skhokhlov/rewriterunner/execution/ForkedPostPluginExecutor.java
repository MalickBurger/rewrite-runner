package io.github.skhokhlov.rewriterunner.execution;

import io.github.skhokhlov.rewriterunner.RunnerLogger;
import io.github.skhokhlov.rewriterunner.WorkerCommandFactory;

import org.jspecify.annotations.Nullable;

import java.time.Duration;

/**
 * Forked adapter whose launch and framing mechanics remain encapsulated by {@link
 * ForkedLstExecutor}.
 *
 * <p>Internal API: not part of the supported library surface.
 */
public final class ForkedPostPluginExecutor implements PostPluginExecutor {
    private final RunnerLogger logger;
    private final EffectiveJvmArguments jvm;
    private final @Nullable Duration timeout;
    private final @Nullable WorkerCommandFactory commandFactory;

    public ForkedPostPluginExecutor(
            RunnerLogger logger, EffectiveJvmArguments jvm, @Nullable Duration timeout) {
        this(logger, jvm, timeout, null);
    }

    public ForkedPostPluginExecutor(
            RunnerLogger logger,
            EffectiveJvmArguments jvm,
            @Nullable Duration timeout,
            @Nullable WorkerCommandFactory commandFactory) {
        this.logger = logger;
        this.jvm = jvm;
        this.timeout = timeout;
        this.commandFactory = commandFactory;
    }

    @Override
    public PostPluginExecutionOutcome execute(ResolvedExecutionRequest request) {
        ForkedExecutionResult it =
                new ForkedLstExecutor(logger, commandFactory).execute(request, jvm, timeout);
        return new PostPluginExecutionOutcome(it.outcome(), it.attempt());
    }
}
