package io.github.skhokhlov.rewriterunner.config;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

/** JVM configuration for the official OpenRewrite Gradle/Maven plugin executor. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record PluginExecutionConfig(List<String> jvmArgs) {
    public PluginExecutionConfig {
        // NOTE(java-port): Jackson passes null for an absent YAML key; the Kotlin default applies.
        if (jvmArgs == null) {
            jvmArgs = List.of();
        }
    }

    public PluginExecutionConfig() {
        this(List.of());
    }

    public PluginExecutionConfig withJvmArgs(List<String> jvmArgs) {
        return new PluginExecutionConfig(jvmArgs);
    }
}
