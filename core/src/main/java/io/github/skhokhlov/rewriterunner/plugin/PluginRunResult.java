package io.github.skhokhlov.rewriterunner.plugin;

import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/** Result of attempting recipe execution through an official OpenRewrite build plugin. */
public sealed interface PluginRunResult
        permits PluginRunResult.Success,
                PluginRunResult.NoChanges,
                PluginRunResult.Failed,
                PluginRunResult.Skipped,
                PluginRunResult.Partial {
    record Success(
            List<Path> changedFiles, Map<Path, String> diffs, @Nullable Duration estimatedTimeSaved)
            implements PluginRunResult {}

    final class NoChanges implements PluginRunResult {
        public static final NoChanges INSTANCE = new NoChanges();

        private NoChanges() {}

        @Override
        public String toString() {
            return "NoChanges";
        }
    }

    record Failed(String reason) implements PluginRunResult {}

    record Skipped(String reason) implements PluginRunResult {}

    /**
     * Some discovered build units produced usable diffs while others failed, were skipped, or could
     * not be fully covered (e.g. truncated discovery). Only arises from the multi-unit orphan
     * (root-less monorepo) branch in {@link PluginRecipeRunner}.
     *
     * <p>The caller keeps {@code diffs} (already rebased to the repository root) and falls back to
     * the in-process LST pipeline for the remainder of the project, merging the two with Stage 0
     * winning on any path collision.
     *
     * @param diffs Successful units' diffs, keyed by repository-root-relative path.
     * @param estimatedTimeSaved Sum of the successful units' estimates, or {@code null} when none
     *     reported a positive value.
     * @param failures Human-readable reasons for the units that did not succeed.
     */
    record Partial(
            List<Path> changedFiles,
            Map<Path, String> diffs,
            @Nullable Duration estimatedTimeSaved,
            List<String> failures)
            implements PluginRunResult {}
}
