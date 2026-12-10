package io.github.skhokhlov.rewriterunner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.skhokhlov.rewriterunner.apply.ChangeWriter;
import io.github.skhokhlov.rewriterunner.apply.WriteOutcome;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.openrewrite.Result;
import org.openrewrite.SourceFile;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

@Tag("worker")
class ForkedExecutionTest {
    private Path projectDir = Path.of("");
    private Path cacheDir = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        projectDir = Files.createTempDirectory("forked-runner-project-");
        cacheDir = Files.createTempDirectory("forked-runner-cache-");
        Files.writeString(
                projectDir.resolve("rewrite.yaml"),
                """
                ---
                type: specs.openrewrite.org/v1beta/recipe
                name: com.example.ReplaceOld
                recipeList:
                  - org.openrewrite.text.FindAndReplace:
                      find: old
                      replace: new
                      regex: false
                      filePattern: "**/*.txt"
                      plaintextOnly: true\
                """);
        Files.writeString(projectDir.resolve("sample.txt"), "old\n");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(projectDir);
        deleteRecursively(cacheDir);
    }

    @Test
    @DisplayName("forked mode is the default and returns transportable diffs instead of Results")
    void forkedModeIsTheDefaultAndReturnsTransportableDiffsInsteadOfResults() throws Exception {
        RunResult result =
                RewriteRunner.builder()
                        .projectDir(projectDir)
                        .activeRecipe("com.example.ReplaceOld")
                        .cacheDir(cacheDir)
                        .skipPluginRun(true)
                        .plainTextMasks(List.of("**/*.txt"))
                        .build()
                        .run();

        ExecutorAttempt worker =
                single(
                        result.executionDiagnostics().executorAttempts(),
                        it -> it.executor() == LogicalExecutor.LST_WORKER);
        assertTrue(result.results().isEmpty());
        assertTrue(result.rawDiffs().containsKey(Path.of("sample.txt")));
        assertEquals("new\n", Files.readString(projectDir.resolve("sample.txt")));
        assertNotEquals(ProcessHandle.current().pid(), worker.processId());
        assertEquals(ExecutorOutcome.SUCCESS, worker.outcome());
    }

    @Test
    @DisplayName("worker observes an explicit JVM heap argument")
    void workerObservesAnExplicitJvmHeapArgument() {
        RunResult result =
                RewriteRunner.builder()
                        .projectDir(projectDir)
                        .activeRecipe("com.example.ReplaceOld")
                        .cacheDir(cacheDir)
                        .skipPluginRun(true)
                        .plainTextMasks(List.of("**/*.txt"))
                        .lstWorkerJvmArgs(List.of("-Xmx128m"))
                        .build()
                        .run();

        ExecutorAttempt worker =
                single(
                        result.executionDiagnostics().executorAttempts(),
                        it -> it.executor() == LogicalExecutor.LST_WORKER);
        long expected = 128L * 1024L * 1024L;
        assertEquals(expected, worker.requestedMaximumHeapBytes());
        long observed = Objects.requireNonNull(worker.observedMaximumHeapBytes());
        assertTrue(
                observed >= expected && observed <= expected + 2L * 1024L * 1024L,
                "worker reported "
                        + worker.observedMaximumHeapBytes()
                        + " rather than an approximately 128 MiB heap");
    }

    @Test
    @DisplayName("forked and in-process execution produce matching changed paths and diffs")
    void forkedAndInProcessExecutionProduceMatchingChangedPathsAndDiffs() throws Exception {
        Path inProcessProjectDir = Files.createTempDirectory("in-process-runner-project-");
        Path inProcessCacheDir = Files.createTempDirectory("in-process-runner-cache-");
        try {
            configureProject(inProcessProjectDir);
            RunResult forked = runner(projectDir, cacheDir, ExecutionMode.FORKED).run();
            RunResult inProcess =
                    runner(inProcessProjectDir, inProcessCacheDir, ExecutionMode.IN_PROCESS).run();

            assertTrue(forked.results().isEmpty());
            assertTrue(!inProcess.results().isEmpty());
            assertEquals(normalizedChangedPaths(inProcess), normalizedChangedPaths(forked));
            assertEquals(inProcessDiffs(inProcess), normalizePaths(forked.rawDiffs()));
        } finally {
            deleteRecursively(inProcessProjectDir);
            deleteRecursively(inProcessCacheDir);
        }
    }

    @Test
    @DisplayName("custom change writers are rejected before a forked run starts")
    void customChangeWritersAreRejectedBeforeAForkedRunStarts() throws Exception {
        IllegalArgumentException error =
                assertThrows(
                        IllegalArgumentException.class,
                        () ->
                                RewriteRunner.builder()
                                        .projectDir(projectDir)
                                        .activeRecipe("com.example.ReplaceOld")
                                        .changeWriter(
                                                new ChangeWriter() {
                                                    @Override
                                                    public WriteOutcome apply(
                                                            List<Result> results) {
                                                        return WriteOutcome.EMPTY;
                                                    }
                                                })
                                        .build()
                                        .run());

        assertTrue(
                Objects.requireNonNull(error.getMessage()).contains("executionMode(IN_PROCESS)"));
        assertFalse(Files.readString(projectDir.resolve("sample.txt")).contains("new"));
    }

    private static void configureProject(Path projectDir) throws Exception {
        Files.writeString(
                projectDir.resolve("rewrite.yaml"),
                """
                ---
                type: specs.openrewrite.org/v1beta/recipe
                name: com.example.ReplaceOld
                recipeList:
                  - org.openrewrite.text.FindAndReplace:
                      find: old
                      replace: new
                      regex: false
                      filePattern: "**/*.txt"
                      plaintextOnly: true\
                """);
        Files.writeString(projectDir.resolve("sample.txt"), "old\n");
    }

    private static RewriteRunner runner(Path projectDir, Path cacheDir, ExecutionMode mode) {
        return RewriteRunner.builder()
                .projectDir(projectDir)
                .activeRecipe("com.example.ReplaceOld")
                .cacheDir(cacheDir)
                .skipPluginRun(true)
                .plainTextMasks(List.of("**/*.txt"))
                .executionMode(mode)
                .build();
    }

    private static Set<String> normalizedChangedPaths(RunResult result) {
        Set<String> paths = new LinkedHashSet<>();
        for (Path changed : result.changedFiles()) {
            paths.add(result.projectDir().relativize(changed).toString().replace('\\', '/'));
        }
        return paths;
    }

    private static Map<String, String> inProcessDiffs(RunResult result) {
        Map<String, String> diffs = new LinkedHashMap<>();
        for (Result rewriteResult : result.results()) {
            SourceFile source =
                    rewriteResult.getAfter() != null
                            ? rewriteResult.getAfter()
                            : rewriteResult.getBefore();
            if (source == null) {
                throw new IllegalArgumentException("Required value was null.");
            }
            Path path = source.getSourcePath();
            diffs.put(path.toString().replace('\\', '/'), rewriteResult.diff());
        }
        return diffs;
    }

    private static Map<String, String> normalizePaths(Map<Path, String> rawDiffs) {
        Map<String, String> normalized = new LinkedHashMap<>();
        for (Map.Entry<Path, String> entry : rawDiffs.entrySet()) {
            normalized.put(entry.getKey().toString().replace('\\', '/'), entry.getValue());
        }
        return normalized;
    }

    private static <T> T single(List<T> list, Predicate<T> predicate) {
        T found = null;
        boolean seen = false;
        for (T element : list) {
            if (predicate.test(element)) {
                if (seen) {
                    throw new IllegalArgumentException(
                            "Collection contains more than one matching element.");
                }
                found = element;
                seen = true;
            }
        }
        if (!seen) {
            throw new NoSuchElementException(
                    "Collection contains no element matching the predicate.");
        }
        return found;
    }

    private static boolean deleteRecursively(Path root) {
        if (!Files.exists(root)) {
            return true;
        }
        boolean[] ok = {true};
        try {
            Files.walkFileTree(
                    root,
                    new SimpleFileVisitor<>() {
                        @Override
                        public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                            try {
                                Files.delete(file);
                            } catch (IOException e) {
                                ok[0] = false;
                            }
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult visitFileFailed(Path file, IOException exc) {
                            ok[0] = false;
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult postVisitDirectory(Path dir, IOException exc) {
                            try {
                                Files.delete(dir);
                            } catch (IOException e) {
                                ok[0] = false;
                            }
                            return FileVisitResult.CONTINUE;
                        }
                    });
        } catch (IOException e) {
            return false;
        }
        return ok[0];
    }
}
