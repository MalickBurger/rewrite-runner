package io.github.skhokhlov.rewriterunner.plugin;

import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.List;
import java.util.function.Supplier;

/** Internal API: not part of the supported library surface. */
public final class EstimatedTimeSavedResolver {
    private EstimatedTimeSavedResolver() {}

    public static @Nullable Duration resolve(List<Supplier<@Nullable Duration>> sources) {
        for (Supplier<@Nullable Duration> source : sources) {
            Duration value = source.get();
            if (value != null && value.compareTo(Duration.ZERO) > 0) {
                return value;
            }
        }
        return null;
    }
}
