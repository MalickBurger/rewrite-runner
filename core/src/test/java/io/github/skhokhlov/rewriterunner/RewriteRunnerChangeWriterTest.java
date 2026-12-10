package io.github.skhokhlov.rewriterunner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.skhokhlov.rewriterunner.apply.AppliedChange;
import io.github.skhokhlov.rewriterunner.apply.ApplyFailure;
import io.github.skhokhlov.rewriterunner.apply.ChangeKind;
import io.github.skhokhlov.rewriterunner.apply.InMemoryChangeWriter;
import io.github.skhokhlov.rewriterunner.apply.WriteOutcome;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.stream.Collectors;

class RewriteRunnerChangeWriterTest {
    private record PathKind(String path, ChangeKind kind) {}

    private Path projectDir = Path.of("");
    private Path cacheDir = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        projectDir = Files.createTempDirectory("rrcwt-project-");
        cacheDir = Files.createTempDirectory("rrcwt-cache-");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(projectDir);
        deleteRecursively(cacheDir);
    }

    // NOTE(java-port): the Kotlin spec registered one test per (mode, dryRun) pair in a loop; a
    // parameterized test produces the same display names in the same order.
    static List<Arguments> renameCases() {
        List<Arguments> cases = new ArrayList<>();
        for (ExecutionMode mode : ExecutionMode.values()) {
            for (boolean dryRun : List.of(false, true)) {
                cases.add(Arguments.of(mode, dryRun));
            }
        }
        return cases;
    }

    @ParameterizedTest(name = "rename recipe honors dryRun={1} in {0} execution")
    @MethodSource("renameCases")
    void renameRecipeHonorsDryRunInModeExecution(ExecutionMode mode, boolean dryRun)
            throws Exception {
        Files.writeString(projectDir.resolve("old.txt"), "old\n");
        Files.writeString(
                projectDir.resolve("rewrite.yaml"),
                """
                ---
                type: specs.openrewrite.org/v1beta/recipe
                name: com.test.RenameText
                recipeList:
                  - org.openrewrite.RenameFile:
                      fileMatcher: old.txt
                      fileName: new.txt
                  - org.openrewrite.text.FindAndReplace:
                      find: old
                      replace: new
                      plaintextOnly: true\
                """);

        RunResult result =
                RewriteRunner.builder()
                        .projectDir(projectDir)
                        .activeRecipe("com.test.RenameText")
                        .cacheDir(cacheDir)
                        .skipPluginRun(true)
                        .executionMode(mode)
                        .plainTextMasks(List.of("**/*.txt"))
                        .dryRun(dryRun)
                        .build()
                        .run();

        assertTrue(result.hasChanges());
        WriteOutcome outcome = result.executionDiagnostics().writeOutcome();
        assertTrue(outcome.failures().isEmpty());
        if (dryRun) {
            assertEquals("old\n", Files.readString(projectDir.resolve("old.txt")));
            assertFalse(Files.exists(projectDir.resolve("new.txt")));
            assertTrue(result.changedFiles().isEmpty());
            assertTrue(outcome.successes().isEmpty());
        } else {
            assertFalse(Files.exists(projectDir.resolve("old.txt")));
            assertEquals("new\n", Files.readString(projectDir.resolve("new.txt")));
            assertEquals(List.of(projectDir.resolve("new.txt")), result.changedFiles());
            assertEquals(
                    List.of("new.txt"),
                    outcome.successes().stream().map(AppliedChange::path).toList());
            assertEquals(ChangeKind.MODIFIED, single(outcome.successes()).kind());
        }
    }

    @Test
    @DisplayName("injected change writer reports partial failures and changedFiles only successes")
    void injectedChangeWriterReportsPartialFailuresAndChangedFilesOnlySuccesses() throws Exception {
        Files.writeString(
                projectDir.resolve("rewrite.yaml"),
                """
                ---
                type: specs.openrewrite.org/v1beta/recipe
                name: com.test.ModifyAndDelete
                recipeList:
                  - org.openrewrite.text.FindAndReplace:
                      find: old
                      replace: new
                      regex: false
                      filePattern: "**/*.txt"
                      plaintextOnly: true
                  - org.openrewrite.DeleteSourceFiles:
                      filePattern: "**/*.properties"\
                """);
        Files.writeString(projectDir.resolve("ok.txt"), "old\n");
        Files.writeString(projectDir.resolve("fail.txt"), "old\n");
        Files.createDirectories(projectDir.resolve("config"));
        Files.writeString(projectDir.resolve("config/delete.properties"), "key=value\n");
        InMemoryChangeWriter writer = new InMemoryChangeWriter(Set.of("fail.txt"));

        RunResult result =
                RewriteRunner.builder()
                        .projectDir(projectDir)
                        .activeRecipe("com.test.ModifyAndDelete")
                        .cacheDir(cacheDir)
                        .skipPluginRun(true)
                        .executionMode(ExecutionMode.IN_PROCESS)
                        .plainTextMasks(List.of("**/*.txt"))
                        .changeWriter(writer)
                        .build()
                        .run();

        WriteOutcome outcome = result.executionDiagnostics().writeOutcome();
        assertEquals(List.of(projectDir.resolve("ok.txt")), result.changedFiles());
        assertEquals(
                List.of("fail.txt"), outcome.failures().stream().map(ApplyFailure::path).toList());
        assertEquals(ChangeKind.MODIFIED, single(outcome.failures()).kind());
        assertEquals(
                Set.of(
                        new PathKind("ok.txt", ChangeKind.MODIFIED),
                        new PathKind("config/delete.properties", ChangeKind.DELETED)),
                outcome.successes().stream()
                        .map(it -> new PathKind(it.path(), it.kind()))
                        .collect(Collectors.toSet()));
    }

    private static <T> T single(List<T> list) {
        if (list.isEmpty()) {
            throw new NoSuchElementException("List is empty.");
        }
        if (list.size() > 1) {
            throw new IllegalArgumentException("List has more than one element.");
        }
        return list.get(0);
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
