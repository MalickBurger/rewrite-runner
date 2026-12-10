package io.github.skhokhlov.rewriterunner.plugin;

import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Internal API: not part of the supported library surface.
 *
 * @param unresolvedRecipeFailure Verdict on captured plugin output: a failure reason when the build
 *     tool reported that it could not resolve a recipe it was asked to run, {@code null} when it
 *     reported no such gap.
 *     <p>Per-strategy, mirroring {@code estimatedTimeSaved}, so tool-specific wording (and, should
 *     the plugins ever diverge, tool-specific markers) stays with the strategy that owns the tool.
 *     Both strategies currently delegate to {@link PluginOutputReader#unresolvedRecipeFailure}
 *     because the markers originate in shared rewrite-core code and are byte-identical across the
 *     two plugins; duplicating the literals per tool would only invite drift.
 */
public record DirectPluginInvocation(
        List<String> dryRunCommand,
        List<String> applyCommand,
        Supplier<List<DirectPluginPatchFile>> patchFiles,
        Function<String, @Nullable Duration> estimatedTimeSaved,
        Function<@Nullable Integer, String> dryRunFailureMessage,
        Function<@Nullable Integer, String> applyFailureMessage,
        Function<String, @Nullable String> unresolvedRecipeFailure) {}
