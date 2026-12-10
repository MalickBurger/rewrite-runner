package io.github.skhokhlov.rewriterunner.execution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.skhokhlov.rewriterunner.ExecutionMode;
import io.github.skhokhlov.rewriterunner.ExecutorPhase;
import io.github.skhokhlov.rewriterunner.RewriteRunner;
import io.github.skhokhlov.rewriterunner.RunResult;
import io.github.skhokhlov.rewriterunner.lst.FailingLanguageProvider;
import io.github.skhokhlov.rewriterunner.lst.ParserFileSelection;
import io.github.skhokhlov.rewriterunner.lst.ParserRegistration;
import io.github.skhokhlov.rewriterunner.lst.TestLanguageProvider;
import io.github.skhokhlov.rewriterunner.lst.TestSemanticLanguageProvider;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.openrewrite.Result;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

@Tag("worker")
class CustomParserWorkerTest {
    private Path dir = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        dir = Files.createTempDirectory("custom-parser-worker-");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(dir);
    }

    private final String recipe =
            """
            type: specs.openrewrite.org/v1beta/recipe
            name: example.CustomLanguageMigration
            recipeList:
              - org.openrewrite.text.FindAndReplace:
                  find: BEFORE
                  replace: AFTER\
            """;

    private RewriteRunner.Builder builder() {
        return RewriteRunner.builder()
                .projectDir(dir)
                .cacheDir(dir.resolve("cache"))
                .activeRecipe("example.CustomLanguageMigration")
                .rewriteConfigContent(recipe)
                .skipPluginRun(true);
    }

    // NOTE(java-port): the Kotlin spec registered these tests in a loop over ExecutionMode (and
    // dryRun); parameterized tests produce the same display names.
    @ParameterizedTest(name = "semantic recipes operate on custom file types in {0}")
    @EnumSource(ExecutionMode.class)
    void semanticRecipesOperateOnCustomFileTypesInMode(ExecutionMode mode) throws Exception {
        Path file = dir.resolve("example.semantic");
        Files.writeString(file, "{\"old\": true}");
        RunResult result =
                builder()
                        .executionMode(mode)
                        .activeRecipe("example.SemanticMigration")
                        .rewriteConfigContent(
                                """
                                type: specs.openrewrite.org/v1beta/recipe
                                name: example.SemanticMigration
                                recipeList:
                                  - org.openrewrite.json.ChangeKey:
                                      oldKeyPath: $.old
                                      newKey: '"renamed"'\
                                """)
                        .configure(it ->
                                it.registerParser("semantic", TestSemanticLanguageProvider.class))
                        .build()
                        .run();
        assertTrue(Files.readString(file).contains("\"renamed\""), Files.readString(file));
        assertEquals(1, result.changeCount());
        assertTrue(result.executionDiagnostics().parseFailures().isEmpty());
    }

    static List<Arguments> providerCases() {
        List<Arguments> cases = new ArrayList<>();
        for (ExecutionMode mode : ExecutionMode.values()) {
            for (boolean dryRun : List.of(true, false)) {
                cases.add(Arguments.of(mode, dryRun));
            }
        }
        return cases;
    }

    @ParameterizedTest(name = "custom provider and settings execute in {0} with dryRun={1}")
    @MethodSource("providerCases")
    void customProviderAndSettingsExecuteInModeWithDryRun(ExecutionMode mode, boolean dryRun)
            throws Exception {
        Path file = dir.resolve("example.mylang");
        Files.writeString(file, "BEFORE\n");
        Files.writeString(dir.resolve("ordinary.properties"), "key=BEFORE\n");
        RunResult result =
                builder()
                        .executionMode(mode)
                        .dryRun(dryRun)
                        .configure(it ->
                                it.registerParser(
                                        "my-language",
                                        TestLanguageProvider.class,
                                        null,
                                        Map.of("marker", "settings arrived in the executor")))
                        .build()
                        .run();
        assertEquals(
                "settings arrived in the executor", Files.readString(dir.resolve("provider.log")));
        assertEquals(dryRun ? "BEFORE\n" : "AFTER\n", Files.readString(file));
        Set<Path> changedPaths = new LinkedHashSet<>(result.rawDiffs().keySet());
        for (Result it : result.results()) {
            changedPaths.add(Objects.requireNonNull(it.getAfter()).getSourcePath());
        }
        assertEquals(
                Set.of(Path.of("example.mylang"), Path.of("ordinary.properties")), changedPaths);
        assertTrue(result.executionDiagnostics().parseFailures().isEmpty());
        assertTrue(
                result.executionDiagnostics().executorAttempts().stream()
                        .anyMatch(it -> it.phase() == ExecutorPhase.FULL_FALLBACK));
        assertEquals(mode == ExecutionMode.IN_PROCESS, !result.results().isEmpty());
    }

    @Test
    @DisplayName(
            "missing worker provider fails with registration context and does not retry in process")
    void missingWorkerProviderFailsWithRegistrationContextAndDoesNotRetryInProcess()
            throws Exception {
        Files.writeString(dir.resolve("example.mylang"), "BEFORE\n");
        ForkedWorkerException failure =
                assertThrows(
                        ForkedWorkerException.class,
                        () ->
                                builder()
                                        .configure(it ->
                                                it.getParsers()
                                                        .add(
                                                                new ParserRegistration(
                                                                        "missing-language",
                                                                        "missing.Provider",
                                                                        new ParserFileSelection(
                                                                                Set.of(
                                                                                        ".mylang")))))
                                        .build()
                                        .run());
        assertTrue(
                Objects.requireNonNull(failure.getMessage()).contains("missing-language"),
                failure.getMessage());
        assertEquals("BEFORE\n", Files.readString(dir.resolve("example.mylang")));
    }

    @Test
    @DisplayName("provider construction failure is terminal in full fallback")
    void providerConstructionFailureIsTerminalInFullFallback() throws Exception {
        Files.writeString(dir.resolve("example.mylang"), "BEFORE\n");
        ForkedWorkerException failure =
                assertThrows(
                        ForkedWorkerException.class,
                        () ->
                                builder()
                                        .configure(it ->
                                                it.registerParser(
                                                        "broken",
                                                        FailingLanguageProvider.class,
                                                        new ParserFileSelection(Set.of(".mylang"))))
                                        .build()
                                        .run());
        assertTrue(
                Objects.requireNonNull(failure.getMessage()).contains("broken"),
                failure.getMessage());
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
