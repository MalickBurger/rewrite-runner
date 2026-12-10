package io.github.skhokhlov.rewriterunner.execution;

/**
 * Domain seam between the coordinator and either form of post-plugin LST execution.
 *
 * <p>Internal API: not part of the supported library surface.
 */
@FunctionalInterface
public interface PostPluginExecutor {
    PostPluginExecutionOutcome execute(ResolvedExecutionRequest request);
}
