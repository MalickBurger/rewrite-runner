package io.github.skhokhlov.rewriterunner.apply;

import org.openrewrite.Result;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public final class InMemoryChangeWriter implements ChangeWriter {
    private final Set<String> failPaths;
    private final List<Result> recordedResults = new ArrayList<>();

    public InMemoryChangeWriter() {
        this(Set.of());
    }

    public InMemoryChangeWriter(Set<String> failPaths) {
        this.failPaths = failPaths;
    }

    public List<Result> getRecordedResults() {
        return recordedResults;
    }

    @Override
    public WriteOutcome apply(List<Result> results) {
        List<AppliedChange> successes = new ArrayList<>();
        List<ApplyFailure> failures = new ArrayList<>();

        for (Result result : results) {
            recordedResults.add(result);
            ChangeKind kind = ChangeKind.from(result);
            String path = ChangeWriter.changePath(result);
            if (failPaths.contains(path)) {
                failures.add(new ApplyFailure(kind, path, "configured failure"));
            } else {
                successes.add(new AppliedChange(kind, path));
            }
        }

        return new WriteOutcome(successes, failures);
    }
}
