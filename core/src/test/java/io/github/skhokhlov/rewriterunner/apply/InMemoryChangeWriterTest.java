package io.github.skhokhlov.rewriterunner.apply;

import static io.github.skhokhlov.rewriterunner.apply.ChangeWriterTestSupport.rewriteResult;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.openrewrite.Result;

import java.util.List;
import java.util.Set;

class InMemoryChangeWriterTest {
    @Test
    @DisplayName("records successes with change kind and path")
    void recordsSuccessesWithChangeKindAndPath() throws Exception {
        InMemoryChangeWriter writer = new InMemoryChangeWriter();
        Result create = rewriteResult("created.txt", null, "new\n");
        Result modify = rewriteResult("modified.txt", "old\n", "new\n");
        Result delete = rewriteResult("deleted.txt", "gone\n", null);

        WriteOutcome outcome = writer.apply(List.of(create, modify, delete));

        assertEquals(
                List.of(
                        new AppliedChange(ChangeKind.CREATED, "created.txt"),
                        new AppliedChange(ChangeKind.MODIFIED, "modified.txt"),
                        new AppliedChange(ChangeKind.DELETED, "deleted.txt")),
                outcome.successes());
        assertTrue(outcome.failures().isEmpty());
        assertEquals(List.of(create, modify, delete), writer.getRecordedResults());
    }

    @Test
    @DisplayName("configured failPaths become failures and remaining results still succeed")
    void configuredFailPathsBecomeFailuresAndRemainingResultsStillSucceed() throws Exception {
        InMemoryChangeWriter writer = new InMemoryChangeWriter(Set.of("bad.txt"));
        Result bad = rewriteResult("bad.txt", "old\n", "new\n");
        Result good = rewriteResult("good.txt", "old\n", "new\n");

        WriteOutcome outcome = writer.apply(List.of(bad, good));

        assertEquals(
                List.of(new ApplyFailure(ChangeKind.MODIFIED, "bad.txt", "configured failure")),
                outcome.failures());
        assertEquals(
                List.of(new AppliedChange(ChangeKind.MODIFIED, "good.txt")), outcome.successes());
        assertTrue(outcome.failed());
    }
}
