package io.github.skhokhlov.rewriterunner.config;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import io.github.skhokhlov.rewriterunner.ExecutionMode;

import java.util.List;

/**
 * Configuration shared by runner-owned executors.
 *
 * <p>An empty list means that no runner arguments were supplied; the coordinator then either
 * preserves explicit environment/project configuration or calculates a conservative heap.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ExecutionConfig(
        ExecutionMode mode,
        List<String> executorJvmArgs,
        PluginExecutionConfig plugin,
        LstWorkerExecutionConfig lstWorker) {
    public ExecutionConfig {
        // NOTE(java-port): Jackson passes null for an absent YAML key; the Kotlin defaults apply.
        if (mode == null) {
            mode = ExecutionMode.FORKED;
        }
        if (executorJvmArgs == null) {
            executorJvmArgs = List.of();
        }
        if (plugin == null) {
            plugin = new PluginExecutionConfig();
        }
        if (lstWorker == null) {
            lstWorker = new LstWorkerExecutionConfig();
        }
    }

    public ExecutionConfig() {
        this(
                ExecutionMode.FORKED,
                List.of(),
                new PluginExecutionConfig(),
                new LstWorkerExecutionConfig());
    }

    public ExecutionConfig withMode(ExecutionMode mode) {
        return new ExecutionConfig(mode, executorJvmArgs, plugin, lstWorker);
    }

    public ExecutionConfig withExecutorJvmArgs(List<String> executorJvmArgs) {
        return new ExecutionConfig(mode, executorJvmArgs, plugin, lstWorker);
    }

    public ExecutionConfig withPlugin(PluginExecutionConfig plugin) {
        return new ExecutionConfig(mode, executorJvmArgs, plugin, lstWorker);
    }

    public ExecutionConfig withLstWorker(LstWorkerExecutionConfig lstWorker) {
        return new ExecutionConfig(mode, executorJvmArgs, plugin, lstWorker);
    }
}
