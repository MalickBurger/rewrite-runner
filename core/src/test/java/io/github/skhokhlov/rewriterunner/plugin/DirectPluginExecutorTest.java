package io.github.skhokhlov.rewriterunner.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.skhokhlov.rewriterunner.ExecutorOutcome;
import io.github.skhokhlov.rewriterunner.ExecutorPhase;
import io.github.skhokhlov.rewriterunner.LogicalExecutor;
import io.github.skhokhlov.rewriterunner.Unchecked;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;

class DirectPluginExecutorTest {
    private static final String DRY_RUN_MARKER = "dry-run";
    private static final String APPLY_MARKER = "apply";

    /**
     * Exact upstream text emitted when a declarative recipe's {@code recipeList} names a recipe
     * that is not on the plugin's classpath. The plugin logs it at ERROR, then exits 0 having run
     * only the entries it could resolve.
     */
    private static final String UNRESOLVED_SUB_RECIPE_OUTPUT =
            """
            [ERROR] Recipe validation error in demo.BrokenComposite for property demo.BrokenComposite.recipeList[1]: recipe 'com.example.TotallyMissingRecipe' does not exist.
            [ERROR] Recipe validation errors detected as part of one or more activeRecipe(s). Execution will continue regardless.
            [INFO] BUILD SUCCESS\
            """;

    private Path projectDir = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        projectDir = Files.createTempDirectory("dpe-");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(projectDir);
    }

    private List<DirectPluginPatchFile> writePatch() throws IOException {
        Path patch = projectDir.resolve("rewrite.patch");
        Files.writeString(
                patch,
                """
                diff --git a/src/App.java b/src/App.java
                --- a/src/App.java
                +++ b/src/App.java
                @@ -1 +1 @@
                -class App{}
                +class App { }\
                """);
        return List.of(new DirectPluginPatchFile(patch, projectDir));
    }

    private Supplier<List<DirectPluginPatchFile>> writePatchSupplier() {
        return () -> {
            try {
                return writePatch();
            } catch (IOException e) {
                throw Unchecked.rethrow(e);
            }
        };
    }

    private static DirectPluginInvocation invocation(
            Supplier<List<DirectPluginPatchFile>> patchFiles,
            Function<String, @Nullable String> unresolvedRecipeFailure) {
        return new DirectPluginInvocation(
                List.of(DRY_RUN_MARKER),
                List.of(APPLY_MARKER),
                patchFiles,
                output -> null,
                exit -> "dry run failed with " + exit,
                exit -> "apply failed with " + exit,
                unresolvedRecipeFailure);
    }

    // The crux of #268: an unresolved sub-recipe coexists with real patches. Gating the
    // check on "no diffs" would miss the entire defect, so this scenario deliberately
    // produces diffs alongside the marker.
    @Test
    @DisplayName("exit 0 with an unresolved recipe fails the stage even though diffs were produced")
    void exit0WithAnUnresolvedRecipeFailsTheStageEvenThoughDiffsWereProduced() throws Exception {
        List<List<String>> commands = new ArrayList<>();
        DirectPluginExecutor executor =
                new DirectPluginExecutor(
                        projectDir,
                        false,
                        (dir, command, output) -> {
                            commands.add(command);
                            if (output != null) {
                                output.append(UNRESOLVED_SUB_RECIPE_OUTPUT);
                            }
                            return 0;
                        },
                        LogicalExecutor.MAVEN_PLUGIN);

        PluginRunResult result =
                executor.run(
                        invocation(
                                writePatchSupplier(),
                                output ->
                                        PluginOutputReader.unresolvedRecipeFailure(
                                                output, "Maven rewrite:dryRun")));

        PluginRunResult.Failed failed = assertInstanceOf(PluginRunResult.Failed.class, result);
        assertTrue(failed.reason().contains("com.example.TotallyMissingRecipe"), failed.reason());
        // The apply goal must not run: a partially initialized recipe must never write a
        // partial migration to disk before the fallback gets its turn.
        assertEquals(List.of(List.of(DRY_RUN_MARKER)), commands);
    }

    @Test
    @DisplayName("exit 0 with an unresolved recipe fails the stage when no diffs were produced")
    void exit0WithAnUnresolvedRecipeFailsTheStageWhenNoDiffsWereProduced() throws Exception {
        DirectPluginExecutor executor =
                new DirectPluginExecutor(
                        projectDir,
                        true,
                        (dir, command, output) -> {
                            if (output != null) {
                                output.append(UNRESOLVED_SUB_RECIPE_OUTPUT);
                            }
                            return 0;
                        },
                        LogicalExecutor.GRADLE_PLUGIN);

        PluginRunResult result =
                executor.run(
                        invocation(
                                List::of,
                                output ->
                                        PluginOutputReader.unresolvedRecipeFailure(
                                                output, "Gradle rewriteDryRun")));

        assertInstanceOf(PluginRunResult.Failed.class, result);
    }

    @Test
    @DisplayName("an unresolved recipe is recorded as a failed dry-run attempt")
    void anUnresolvedRecipeIsRecordedAsAFailedDryRunAttempt() throws Exception {
        List<PluginProcessAttempt> attempts = new ArrayList<>();
        DirectPluginExecutor executor =
                new DirectPluginExecutor(
                        projectDir,
                        false,
                        (dir, command, output) -> {
                            if (output != null) {
                                output.append(UNRESOLVED_SUB_RECIPE_OUTPUT);
                            }
                            return 0;
                        },
                        LogicalExecutor.MAVEN_PLUGIN,
                        attempts::add);

        executor.run(
                invocation(
                        writePatchSupplier(),
                        output ->
                                PluginOutputReader.unresolvedRecipeFailure(
                                        output, "Maven rewrite:dryRun")));

        assertEquals(1, attempts.size());
        assertEquals(ExecutorPhase.PLUGIN_DRY_RUN, single(attempts).phase());
        assertEquals(ExecutorOutcome.FAILED, single(attempts).outcome());
        assertEquals(0, single(attempts).exitCode());
        assertNotNull(single(attempts).message());
    }

    @Test
    @DisplayName("clean plugin output still yields a success carrying the diffs")
    void cleanPluginOutputStillYieldsASuccessCarryingTheDiffs() throws Exception {
        List<List<String>> commands = new ArrayList<>();
        DirectPluginExecutor executor =
                new DirectPluginExecutor(
                        projectDir,
                        false,
                        (dir, command, output) -> {
                            commands.add(command);
                            if (output != null) {
                                output.append("BUILD SUCCESS");
                            }
                            return 0;
                        },
                        LogicalExecutor.MAVEN_PLUGIN);

        PluginRunResult result =
                executor.run(
                        invocation(
                                writePatchSupplier(),
                                output ->
                                        PluginOutputReader.unresolvedRecipeFailure(
                                                output, "Maven rewrite:dryRun")));

        PluginRunResult.Success success = assertInstanceOf(PluginRunResult.Success.class, result);
        assertEquals(Set.of(Path.of("src/App.java")), success.diffs().keySet());
        assertEquals(List.of(List.of(DRY_RUN_MARKER), List.of(APPLY_MARKER)), commands);
    }

    /** Kotlin's {@code List.single()}. */
    private static <T> T single(List<T> list) {
        if (list.size() != 1) {
            throw new IllegalArgumentException("List has " + list.size() + " elements.");
        }
        return list.get(0);
    }

    /** Kotlin's {@code File.deleteRecursively()}: best effort, never throws. */
    private static boolean deleteRecursively(Path root) {
        if (!Files.exists(root)) {
            return true;
        }
        boolean[] ok = {true};
        try (Stream<Path> paths = Files.walk(root)) {
            paths.sorted(Comparator.reverseOrder())
                    .forEach(path -> {
                        try {
                            Files.deleteIfExists(path);
                        } catch (IOException e) {
                            ok[0] = false;
                        }
                    });
        } catch (IOException e) {
            return false;
        }
        return ok[0];
    }
}
