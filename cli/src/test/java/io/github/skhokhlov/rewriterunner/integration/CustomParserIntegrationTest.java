package io.github.skhokhlov.rewriterunner.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.skhokhlov.rewriterunner.ExecutionMode;
import io.github.skhokhlov.rewriterunner.ExecutorOutcome;
import io.github.skhokhlov.rewriterunner.ExecutorPhase;
import io.github.skhokhlov.rewriterunner.LogicalExecutor;
import io.github.skhokhlov.rewriterunner.RewriteRunner;
import io.github.skhokhlov.rewriterunner.RunResult;
import io.github.skhokhlov.rewriterunner.UsedExecutionStage;
import io.github.skhokhlov.rewriterunner.lst.ParserFileSelection;
import io.github.skhokhlov.rewriterunner.lst.ParserRegistration;
import io.github.skhokhlov.rewriterunner.lst.SpecializedOwnership;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Tag("integration")
class CustomParserIntegrationTest extends BaseIntegrationTest {
    private Path dir = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        dir = Files.createTempDirectory("custom-stage0-");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(dir);
    }

    private final String recipe =
            """
            type: specs.openrewrite.org/v1beta/recipe
            name: example.Migration
            recipeList:
              - org.openrewrite.text.FindAndReplace:
                  find: BEFORE
                  replace: AFTER\
            """;

    private RewriteRunner.Builder builder() {
        return RewriteRunner.builder()
                .projectDir(dir)
                .cacheDir(dir.resolve("cache"))
                .activeRecipe("example.Migration")
                .rewriteConfigContent(recipe)
                .configure(it -> it.registerParser("language", IntegrationLanguageProvider.class));
    }

    private static void pom(Path directory) throws Exception {
        Files.createDirectories(directory);
        Files.writeString(
                directory.resolve("pom.xml"),
                """
                <project><modelVersion>4.0.0</modelVersion><groupId>example</groupId>
                <artifactId>sample</artifactId><version>1</version></project>\
                """);
    }

    private void plugin(String tool) throws Exception {
        plugin(tool, true);
    }

    private void plugin(String tool, boolean expectSchema) throws Exception {
        Files.writeString(dir.resolve("plugin.properties"), "key=old\n");
        if (tool.equals("Gradle")) {
            Files.writeString(dir.resolve("settings.gradle.kts"), "rootProject.name = \"test\"\n");
            Files.writeString(dir.resolve("build.gradle.kts"), "");
            List<String> requiredExclusions =
                    new ArrayList<>(SpecializedOwnership.STAGE0_EXCLUDE_GLOBS);
            requiredExclusions.add("sample.language");
            requiredExclusions.addAll(expectSchema ? List.of("schema.json") : List.of());
            writeFakeGradlewWithExclusionChecks(
                    dir,
                    "plugin.properties",
                    "key=old",
                    "key=plugin",
                    "key=plugin\n",
                    requiredExclusions);
        } else {
            pom(dir);
            writeFakeMvnwSimple(dir, "plugin.properties", "key=old", "key=plugin", "key=plugin\n");
            Path wrapper = dir.resolve("mvnw");
            Files.writeString(
                    wrapper,
                    readText(wrapper)
                            .replace(
                                    "goal=\"\"",
                                    """
                                    case " $* " in
                                      *sample.language*schema.json*) ;;
                                      *) echo "missing custom exclusions" >&2; exit 2 ;;
                                    esac
                                    goal=""\
                                    """));
        }
    }

    static Stream<Arguments> stage0MergeCases() {
        List<Arguments> cases = new ArrayList<>();
        for (String tool : List.of("Gradle", "Maven")) {
            for (ExecutionMode mode : ExecutionMode.values()) {
                for (boolean dryRun : List.of(false, true)) {
                    cases.add(Arguments.of(tool, mode, dryRun));
                }
            }
        }
        return cases.stream();
    }

    // NOTE(java-port): the Kotest spec generated these cases with nested for-loops; each
    // invocation's display name is the Kotest test name.
    @ParameterizedTest(
            name = "{0} Stage 0 merges custom and built-in specialized results in {1}, dryRun={2}",
            quoteTextArguments = false)
    @MethodSource("stage0MergeCases")
    @DisabledOnOs(OS.WINDOWS)
    void stage0MergesCustomAndBuiltInSpecializedResults(
            String tool, ExecutionMode mode, boolean dryRun) throws Exception {
        Files.writeString(dir.resolve("sample.language"), "BEFORE\n");
        Files.writeString(dir.resolve("schema.json"), "BEFORE custom language, invalid JSON\n");
        Files.writeString(dir.resolve("main.tf"), "value = \"BEFORE\"\n");
        Files.writeString(dir.resolve("untouched.properties"), "key=BEFORE\n");
        plugin(tool);
        RunResult result =
                builder()
                        .executionMode(mode)
                        .dryRun(dryRun)
                        .configure(it ->
                                it.registerParser(
                                        "schema",
                                        IntegrationLanguageProvider.class,
                                        new ParserFileSelection(Set.of(), Set.of("schema.json")),
                                        Map.of(),
                                        Set.of("json")))
                        .build()
                        .run();
        assertEquals(UsedExecutionStage.PLUGIN, result.executionDiagnostics().stageUsed());
        Set<Path> paths =
                Stream.concat(
                                result.rawDiffs().keySet().stream(),
                                result.results().stream()
                                        .map(r -> Objects.requireNonNull(r.getAfter()))
                                        .map(after -> after.getSourcePath()))
                        .collect(Collectors.toSet());
        assertEquals(
                Set.of("plugin.properties", "sample.language", "schema.json", "main.tf"),
                paths.stream().map(Path::toString).collect(Collectors.toSet()));
        assertEquals(dryRun ? "BEFORE\n" : "AFTER\n", readText(dir.resolve("sample.language")));
        assertEquals("key=BEFORE\n", readText(dir.resolve("untouched.properties")));
        assertEquals(3, result.executionDiagnostics().parsedFileCount());
        assertTrue(result.executionDiagnostics().parseFailures().isEmpty());
        assertTrue(
                result.executionDiagnostics().executorAttempts().stream()
                        .anyMatch(it -> it.phase() == ExecutorPhase.SPECIALIZED_ONLY));
        assertTrue(
                result.executionDiagnostics().executorAttempts().stream()
                        .noneMatch(it -> it.phase() == ExecutorPhase.FULL_FALLBACK));
    }

    @Test
    @DisplayName("Stage 0 no changes still executes custom parsers")
    @DisabledOnOs(OS.WINDOWS)
    void stage0NoChangesStillExecutesCustomParsers() throws Exception {
        Files.writeString(dir.resolve("build.gradle"), "");
        Path gradlew = dir.resolve("gradlew");
        Files.writeString(gradlew, "#!/bin/sh\nexit 0\n");
        gradlew.toFile().setExecutable(true);
        Files.writeString(dir.resolve("sample.language"), "BEFORE\n");
        RunResult result = builder().build().run();
        assertEquals("AFTER\n", readText(dir.resolve("sample.language")));
        assertEquals(UsedExecutionStage.PLUGIN, result.executionDiagnostics().stageUsed());
    }

    @Test
    @DisplayName("provider failure after Stage 0 preserves plugin changes")
    @DisabledOnOs(OS.WINDOWS)
    void providerFailureAfterStage0PreservesPluginChanges() throws Exception {
        Files.writeString(dir.resolve("sample.language"), "BEFORE\n");
        Files.writeString(dir.resolve("schema.json"), "{}");
        plugin("Gradle", false);
        RunResult result =
                builder()
                        .configure(it -> {
                            List<ParserRegistration> parsers = it.getParsers();
                            int index = -1;
                            for (int i = 0; i < parsers.size(); i++) {
                                if (parsers.get(i).id().equals("language")) {
                                    index = i;
                                    break;
                                }
                            }
                            parsers.set(
                                    index,
                                    parsers.get(index).withProviderClassName("missing.Provider"));
                        })
                        .build()
                        .run();
        assertEquals("key=plugin\n", readText(dir.resolve("plugin.properties")));
        assertEquals("BEFORE\n", readText(dir.resolve("sample.language")));
        assertEquals(Set.of(Path.of("plugin.properties")), result.rawDiffs().keySet());
        assertTrue(
                result.executionDiagnostics().executorAttempts().stream()
                        .anyMatch(it ->
                                it.phase() == ExecutorPhase.SPECIALIZED_ONLY
                                        && it.outcome() == ExecutorOutcome.FAILED));
    }

    @Test
    @DisplayName("no custom candidates avoids starting an LST worker")
    @DisabledOnOs(OS.WINDOWS)
    void noCustomCandidatesAvoidsStartingAnLstWorker() throws Exception {
        Files.writeString(dir.resolve("build.gradle"), "");
        Path gradlew = dir.resolve("gradlew");
        Files.writeString(gradlew, "#!/bin/sh\nexit 0\n");
        gradlew.toFile().setExecutable(true);
        RunResult result =
                builder()
                        .workerCommandFactory(request -> {
                            throw new IllegalStateException("Worker must not start");
                        })
                        .build()
                        .run();
        assertEquals(UsedExecutionStage.PLUGIN, result.executionDiagnostics().stageUsed());
        assertTrue(
                result.executionDiagnostics().executorAttempts().stream()
                        .noneMatch(it -> it.executor() == LogicalExecutor.LST_WORKER));
    }

    @Test
    @DisplayName("unrepresentable Stage 0 exclusions use full fallback safely")
    @DisabledOnOs(OS.WINDOWS)
    void unrepresentableStage0ExclusionsUseFullFallbackSafely() throws Exception {
        Files.writeString(dir.resolve("build.gradle"), "");
        Path gradlew = dir.resolve("gradlew");
        Files.writeString(
                gradlew,
                """
                #!/bin/sh
                case "$1" in
                  rewriteDryRun|rewriteRun) touch plugin-was-run ;;
                esac
                exit 1\
                """);
        gradlew.toFile().setExecutable(true);
        Files.writeString(dir.resolve("comma,name.language"), "BEFORE\n");
        RunResult result = builder().build().run();
        assertEquals("AFTER\n", readText(dir.resolve("comma,name.language")));
        assertTrue(!Files.exists(dir.resolve("plugin-was-run")));
        assertTrue(
                result.executionDiagnostics().executorAttempts().stream()
                        .anyMatch(it -> it.phase() == ExecutorPhase.FULL_FALLBACK));
    }

    @Test
    @DisplayName("ambiguous assignments fail before Stage 0 can modify project files")
    @DisabledOnOs(OS.WINDOWS)
    void ambiguousAssignmentsFailBeforeStage0CanModifyProjectFiles() throws Exception {
        Files.writeString(dir.resolve("schema.json"), "BEFORE\n");
        plugin("Gradle");
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        builder()
                                .configure(it ->
                                        it.registerParser(
                                                "conflict",
                                                IntegrationLanguageProvider.class,
                                                new ParserFileSelection(
                                                        Set.of(), Set.of("schema.json"))))
                                .build()
                                .run());
        assertEquals("key=old\n", readText(dir.resolve("plugin.properties")));
    }

    @Test
    @DisplayName(
            "partial Stage 0 keeps collision protection while full fallback includes custom files")
    @DisabledOnOs(OS.WINDOWS)
    void partialStage0KeepsCollisionProtectionWhileFullFallbackIncludesCustomFiles()
            throws Exception {
        Path a = dir.resolve("a");
        Path b = dir.resolve("b");
        pom(a);
        pom(b);
        Files.writeString(a.resolve("plugin.properties"), "key=old\n");
        writeFakeMvnwSimple(a, "plugin.properties", "key=old", "key=BEFORE", "key=BEFORE\n");
        Path mvnw = b.resolve("mvnw");
        Files.writeString(mvnw, "#!/bin/sh\nexit 1\n");
        mvnw.toFile().setExecutable(true);
        Files.writeString(b.resolve("sample.language"), "BEFORE\n");
        Files.writeString(b.resolve("ordinary.properties"), "key=BEFORE\n");
        RunResult result = builder().build().run();
        assertEquals(UsedExecutionStage.PLUGIN, result.executionDiagnostics().stageUsed());
        assertEquals("key=BEFORE\n", readText(a.resolve("plugin.properties")));
        assertEquals("AFTER\n", readText(b.resolve("sample.language")));
        assertEquals("key=AFTER\n", readText(b.resolve("ordinary.properties")));
        assertTrue(
                result.executionDiagnostics().executorAttempts().stream()
                        .anyMatch(it -> it.phase() == ExecutorPhase.FULL_FALLBACK));
    }
}
