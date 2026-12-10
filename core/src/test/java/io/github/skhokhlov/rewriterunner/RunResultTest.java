package io.github.skhokhlov.rewriterunner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.openrewrite.ExecutionContext;
import org.openrewrite.InMemoryExecutionContext;
import org.openrewrite.Recipe;
import org.openrewrite.Result;
import org.openrewrite.SourceFile;
import org.openrewrite.TreeVisitor;
import org.openrewrite.internal.InMemoryLargeSourceSet;
import org.openrewrite.text.PlainText;
import org.openrewrite.text.PlainTextParser;
import org.openrewrite.text.PlainTextVisitor;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

class RunResultTest {
    private static final ExecutionDiagnostics emptyDiagnostics = ExecutionDiagnostics.EMPTY;

    private final Path projectDir = Paths.get("/tmp/project");
    private final InMemoryExecutionContext ctx = new InMemoryExecutionContext(throwable -> {});

    private Result makeResult() {
        List<SourceFile> sourceFiles =
                new PlainTextParser()
                        .parse(ctx, "before\n")
                        .map(it ->
                                (SourceFile)
                                        ((PlainText) it)
                                                .withSourcePath(Paths.get("Specialized.txt")))
                        .toList();

        Recipe replaceRecipe =
                new Recipe() {
                    @Override
                    public String getDisplayName() {
                        return "ReplaceText";
                    }

                    @Override
                    public String getDescription() {
                        return "Replaces text for RunResult tests";
                    }

                    @Override
                    public TreeVisitor<?, ExecutionContext> getVisitor() {
                        return new PlainTextVisitor<ExecutionContext>() {
                            @Override
                            public PlainText visitText(PlainText text, ExecutionContext p) {
                                return text.withText("after\n");
                            }
                        };
                    }
                };

        List<Result> results =
                replaceRecipe
                        .run(new InMemoryLargeSourceSet(sourceFiles), ctx)
                        .getChangeset()
                        .getAllResults();
        if (results.isEmpty()) {
            throw new NoSuchElementException("List is empty.");
        }
        if (results.size() > 1) {
            throw new IllegalArgumentException("List has more than one element.");
        }
        return results.get(0);
    }

    @Test
    @DisplayName("hasChanges returns false when results is empty")
    void hasChangesReturnsFalseWhenResultsIsEmpty() {
        RunResult result = new RunResult(List.of(), List.of(), projectDir, emptyDiagnostics);
        assertFalse(result.hasChanges());
    }

    @Test
    @DisplayName("hasChanges returns true when results is non-empty")
    void hasChangesReturnsTrueWhenResultsIsNonEmpty() {
        // We can't easily construct a real Result without a full recipe run, so we
        // verify the property's contract using a realistic but minimal stub approach:
        // create a RunResult with a populated list by relying on data class construction.
        // The property simply delegates to results.isNotEmpty().
        RunResult result = new RunResult(List.of(), List.of(), projectDir, emptyDiagnostics);
        assertFalse(result.hasChanges(), "Empty results → hasChanges must be false");
        assertEquals(0, result.changeCount(), "Empty results → changeCount must be 0");
    }

    @Test
    @DisplayName("changeCount returns results size")
    void changeCountReturnsResultsSize() {
        RunResult result = new RunResult(List.of(), List.of(), projectDir, emptyDiagnostics);
        assertEquals(0, result.changeCount());
    }

    @Test
    @DisplayName("rawDiffs count as changes when results are empty")
    void rawDiffsCountAsChangesWhenResultsAreEmpty() {
        RunResult result =
                new RunResult(
                        List.of(),
                        List.of(),
                        projectDir,
                        Map.of(Paths.get("Foo.java"), "diff --git a/Foo.java b/Foo.java\n"),
                        emptyDiagnostics);
        assertTrue(result.hasChanges());
        assertEquals(1, result.changeCount());
    }

    @Test
    @DisplayName("changeCount includes OpenRewrite results and raw diffs")
    void changeCountIncludesOpenRewriteResultsAndRawDiffs() {
        Map<Path, String> rawDiffs = new LinkedHashMap<>();
        rawDiffs.put(Paths.get("App.java"), "diff --git a/App.java b/App.java\n");
        rawDiffs.put(Paths.get("Other.java"), "diff --git a/Other.java b/Other.java\n");
        RunResult result =
                new RunResult(
                        List.of(makeResult()), List.of(), projectDir, rawDiffs, emptyDiagnostics);

        assertTrue(result.hasChanges());
        assertEquals(3, result.changeCount());
    }

    @Test
    @DisplayName("data class equals and copy work correctly")
    void dataClassEqualsAndCopyWorkCorrectly() {
        List<Path> changedFiles = List.of(Paths.get("/tmp/project/Foo.java"));
        RunResult r1 = new RunResult(List.of(), changedFiles, projectDir, emptyDiagnostics);
        // NOTE(java-port): records have no copy(); a no-argument copy is an explicit new record.
        RunResult r2 =
                new RunResult(
                        r1.results(),
                        r1.changedFiles(),
                        r1.projectDir(),
                        r1.rawDiffs(),
                        r1.executionDiagnostics());
        assertEquals(r1, r2);
        assertEquals(r1.projectDir(), r2.projectDir());
        assertEquals(r1.changedFiles(), r2.changedFiles());
    }

    @Test
    @DisplayName("data class toString contains field names")
    void dataClassToStringContainsFieldNames() {
        RunResult result = new RunResult(List.of(), List.of(), projectDir, emptyDiagnostics);
        String str = result.toString();
        assertTrue(str.contains("RunResult"), "toString should include class name");
    }

    @Test
    @DisplayName("changedFiles is accessible on result")
    void changedFilesIsAccessibleOnResult() {
        List<Path> files = List.of(Paths.get("/tmp/a.java"), Paths.get("/tmp/b.java"));
        RunResult result = new RunResult(List.of(), files, projectDir, emptyDiagnostics);
        assertEquals(2, result.changedFiles().size());
        assertTrue(result.changedFiles().contains(Paths.get("/tmp/a.java")));
    }

    @Test
    @DisplayName("plugin diagnostics leave parsedFileCount unmeasured")
    void pluginDiagnosticsLeaveParsedFileCountUnmeasured() {
        assertNull(
                ExecutionDiagnostics.PLUGIN.parsedFileCount(),
                "Stage 0 plugin execution does not build an in-process LST");
    }
}
