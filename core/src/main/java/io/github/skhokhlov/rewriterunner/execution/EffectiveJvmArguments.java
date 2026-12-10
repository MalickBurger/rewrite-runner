package io.github.skhokhlov.rewriterunner.execution;

import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * The resolved arguments and a safe, compact diagnostic view of their heap setting.
 *
 * <p>Internal API: not part of the supported library surface.
 */
public record EffectiveJvmArguments(
        List<String> args,
        JvmConfigurationSource source,
        @Nullable Long maximumHeapBytes,
        @Nullable String warning) {
    public EffectiveJvmArguments(
            List<String> args, JvmConfigurationSource source, @Nullable Long maximumHeapBytes) {
        this(args, source, maximumHeapBytes, null);
    }
}
