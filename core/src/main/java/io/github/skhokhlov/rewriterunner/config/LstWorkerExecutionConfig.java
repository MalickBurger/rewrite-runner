package io.github.skhokhlov.rewriterunner.config;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.List;

/** JVM configuration for the short-lived LST worker executor. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record LstWorkerExecutionConfig(List<String> jvmArgs, @Nullable Duration timeout) {
    public LstWorkerExecutionConfig {
        // NOTE(java-port): Jackson passes null for an absent YAML key; the Kotlin default applies.
        if (jvmArgs == null) {
            jvmArgs = List.of();
        }
    }

    public LstWorkerExecutionConfig() {
        this(List.of(), null);
    }

    public LstWorkerExecutionConfig withJvmArgs(List<String> jvmArgs) {
        return new LstWorkerExecutionConfig(jvmArgs, timeout);
    }

    public LstWorkerExecutionConfig withTimeout(@Nullable Duration timeout) {
        return new LstWorkerExecutionConfig(jvmArgs, timeout);
    }
}
