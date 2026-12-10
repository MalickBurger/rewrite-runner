package io.github.skhokhlov.rewriterunner.apply;

import java.util.List;

/**
 * Per-file outcome for applying OpenRewrite results to a target.
 *
 * <p>Dry-run, plugin-only, and no-change runs use {@link #EMPTY}.
 */
public record WriteOutcome(List<AppliedChange> successes, List<ApplyFailure> failures) {
    public static final WriteOutcome EMPTY = new WriteOutcome();

    public WriteOutcome() {
        this(List.of(), List.of());
    }

    public boolean failed() {
        return !failures.isEmpty();
    }
}
