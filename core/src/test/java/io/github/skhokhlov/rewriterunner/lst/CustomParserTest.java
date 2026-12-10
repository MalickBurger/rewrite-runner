package io.github.skhokhlov.rewriterunner.lst;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.skhokhlov.rewriterunner.ExecutionMode;
import io.github.skhokhlov.rewriterunner.NoOpRunnerLogger;
import io.github.skhokhlov.rewriterunner.RewriteRunner;
import io.github.skhokhlov.rewriterunner.RunResult;
import io.github.skhokhlov.rewriterunner.config.ToolConfig;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.openrewrite.json.tree.Json;
import org.openrewrite.marker.OperatingSystemProvenance;
import org.openrewrite.tree.ParseError;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

class CustomParserTest {
    private Path dir = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        dir = Files.createTempDirectory("custom-parser-");
        TestLanguageProvider.contexts.clear();
        TestLanguageProvider.batches.clear();
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(dir);
    }

    private static ParserRegistration registration() {
        return registration("ok");
    }

    private static ParserRegistration registration(String mode) {
        return new ParserRegistration(
                "my-language",
                TestLanguageProvider.class.getName(),
                new ParserFileSelection(Set.of(".mylang")),
                Map.of("mode", mode));
    }

    private LstBuilder builder(List<ParserRegistration> registrations) {
        return new LstBuilder(
                        NoOpRunnerLogger.INSTANCE,
                        dir.resolve("cache"),
                        new ToolConfig(NoOpRunnerLogger.INSTANCE),
                        new ProjectBuildStage(NoOpRunnerLogger.INSTANCE) {
                            @Override
                            public @Nullable List<Path> extractClasspath(Path projectDir) {
                                throw new IllegalStateException(
                                        "Classpath stages must not run for a classpath-free"
                                                + " parser");
                            }
                        })
                .withParserRegistrations(registrations);
    }

    @Test
    @DisplayName("custom files share context and provenance, batch together and respect exclusions")
    void customFilesShareContextAndProvenanceBatchTogetherAndRespectExclusions() throws Exception {
        Files.writeString(dir.resolve("one.mylang"), "hello");
        Files.createDirectories(dir.resolve("nested"));
        Files.writeString(dir.resolve("nested/two.mylang"), "world");
        Files.writeString(dir.resolve("ignored.mylang"), "ignored");
        Files.createDirectories(dir.resolve("build"));
        Files.writeString(dir.resolve("build/output.mylang"), "ignored");
        List<ParserRegistration> registrations =
                new ArrayList<>(BuiltinParserProviders.registrations());
        registrations.add(registration());
        LstBuildResult result = builder(registrations).build(dir, List.of("ignored.mylang"));
        assertEquals(2, result.sourceFiles().size());
        assertEquals(1, TestLanguageProvider.batches.size());
        assertEquals(2, single(TestLanguageProvider.batches).size());
        assertTrue(
                result.sourceFiles().stream()
                        .allMatch(it ->
                                it.getMarkers()
                                        .findFirst(OperatingSystemProvenance.class)
                                        .isPresent()));
        assertEquals(List.of(), single(TestLanguageProvider.contexts).getClasspath());
        assertEquals(List.of(), result.executionDiagnostics().parseFailures());
    }

    @Test
    @DisplayName("ordinary custom parse exceptions and dropped inputs retain existing diagnostics")
    void ordinaryCustomParseExceptionsAndDroppedInputsRetainExistingDiagnostics() throws Exception {
        Files.writeString(dir.resolve("one.mylang"), "hello");
        for (String mode : List.of("throw", "drop")) {
            LstBuildResult result = builder(List.of(registration(mode))).build(dir);
            assertEquals(0, result.sourceFiles().size());
            assertEquals(
                    "my-language", single(result.executionDiagnostics().parseFailures()).parser());
            assertEquals(
                    "one.mylang", single(result.executionDiagnostics().parseFailures()).path());
        }
        assertThrows(LinkageError.class, () -> builder(List.of(registration("fatal"))).build(dir));
    }

    @Test
    @DisplayName("provider loading and construction errors do not silently omit selected files")
    void providerLoadingAndConstructionErrorsDoNotSilentlyOmitSelectedFiles() throws Exception {
        Files.writeString(dir.resolve("one.mylang"), "hello");
        IllegalStateException missing =
                assertThrows(
                        IllegalStateException.class,
                        () ->
                                builder(
                                                List.of(
                                                        registration()
                                                                .withProviderClassName(
                                                                        "missing.Provider")))
                                        .build(dir));
        assertTrue(missing.getMessage().contains("my-language"));
        IllegalStateException failure =
                assertThrows(
                        IllegalStateException.class,
                        () ->
                                builder(
                                                List.of(
                                                        registration()
                                                                .withProviderClassName(
                                                                        FailingLanguageProvider
                                                                                .class
                                                                                .getName())))
                                        .build(dir));
        assertTrue(failure.getMessage().contains("bad provider settings"));
        assertThrows(
                AssertionError.class,
                () ->
                        builder(
                                        List.of(
                                                registration()
                                                        .withProviderClassName(
                                                                FatalConstructorProvider.class
                                                                        .getName())))
                                .build(dir));
    }

    @Test
    @DisplayName(
            "custom semantic trees and ParseError trees retain the shared diagnostics contract")
    void customSemanticTreesAndParseErrorTreesRetainTheSharedDiagnosticsContract()
            throws Exception {
        Files.writeString(dir.resolve("valid.semantic"), "{\"old\": true}");
        Files.writeString(dir.resolve("broken.semantic"), "{ invalid json");
        ParserRegistration registration =
                new ParserRegistration(
                        "semantic",
                        TestSemanticLanguageProvider.class.getName(),
                        new ParserFileSelection(Set.of(".semantic")));
        LstBuildResult result = builder(List.of(registration)).build(dir);
        assertEquals(
                1, result.sourceFiles().stream().filter(it -> it instanceof Json.Document).count());
        assertEquals(
                1, result.sourceFiles().stream().filter(it -> it instanceof ParseError).count());
        assertEquals(1, result.executionDiagnostics().parsedFileCount());
        assertEquals("semantic", single(result.executionDiagnostics().parseFailures()).parser());
    }

    @Test
    @DisplayName("custom providers can request the project classpath and share one JVM type cache")
    void customProvidersCanRequestTheProjectClasspathAndShareOneJvmTypeCache() throws Exception {
        Files.writeString(dir.resolve("custom.mylang"), "hello");
        Files.writeString(dir.resolve("other.ext"), "world");
        Path jar = dir.resolve("dependency.jar");
        Files.write(jar, new byte[0]);
        AtomicInteger resolutions = new AtomicInteger();
        LstBuildResult result =
                new LstBuilder(
                                NoOpRunnerLogger.INSTANCE,
                                dir.resolve("cache"),
                                new ToolConfig(NoOpRunnerLogger.INSTANCE),
                                new ProjectBuildStage(NoOpRunnerLogger.INSTANCE) {
                                    @Override
                                    public List<Path> extractClasspath(Path projectDir) {
                                        resolutions.incrementAndGet();
                                        return List.of(jar);
                                    }
                                })
                        .withParserRegistrations(
                                List.of(
                                        registration()
                                                .withProviderClassName(
                                                        ClasspathLanguageProvider.class.getName()),
                                        registration()
                                                .withId("other")
                                                .withProviderClassName(
                                                        ClasspathLanguageProvider.class.getName())
                                                .withSelection(
                                                        new ParserFileSelection(Set.of(".ext")))))
                        .build(dir);
        assertEquals(2, result.sourceFiles().size());
        assertEquals(1, resolutions.get());
        assertTrue(TestLanguageProvider.contexts.get(0).getClasspath().contains(jar));
        assertSame(
                TestLanguageProvider.contexts.get(0).getTypeCache(),
                TestLanguageProvider.contexts
                        .get(TestLanguageProvider.contexts.size() - 1)
                        .getTypeCache());
    }

    @Test
    @DisplayName("Java clients can implement and explicitly register a provider")
    void javaClientsCanImplementAndExplicitlyRegisterAProvider() throws Exception {
        Files.writeString(dir.resolve("example.javalang"), "hello");
        RunResult result =
                JavaParserProviderFixture.configure(
                                RewriteRunner.builder()
                                        .projectDir(dir)
                                        .cacheDir(dir.resolve("cache"))
                                        .activeRecipe("org.openrewrite.FindSourceFiles")
                                        .skipPluginRun(true)
                                        .dryRun(true)
                                        .executionMode(ExecutionMode.IN_PROCESS))
                        .build()
                        .run();
        assertEquals(1, result.executionDiagnostics().parsedFileCount());
    }

    @Test
    @DisplayName("builder snapshots config and allows replacing a built-in provider")
    void builderSnapshotsConfigAndAllowsReplacingABuiltInProvider() throws Exception {
        Files.writeString(dir.resolve("data.json"), "language syntax which is not JSON");
        AtomicReference<@Nullable RunnerConfiguration> retained = new AtomicReference<>(null);
        RewriteRunner.Builder runnerBuilder =
                RewriteRunner.builder()
                        .projectDir(dir)
                        .cacheDir(dir.resolve("cache"))
                        .activeRecipe("org.openrewrite.FindSourceFiles")
                        .skipPluginRun(true)
                        .dryRun(true)
                        .executionMode(ExecutionMode.IN_PROCESS)
                        .configure(config -> {
                            retained.set(config);
                            int index = -1;
                            for (int i = 0; i < config.getParsers().size(); i++) {
                                if (config.getParsers().get(i).id().equals("json")) {
                                    index = i;
                                    break;
                                }
                            }
                            config.getParsers()
                                    .set(
                                            index,
                                            config.getParsers()
                                                    .get(index)
                                                    .withProviderClassName(
                                                            TestLanguageProvider.class.getName()));
                        })
                        .configure(it ->
                                assertEquals(
                                        TestLanguageProvider.class.getName(),
                                        it.getParsers().stream()
                                                .filter(p -> p.id().equals("json"))
                                                .findFirst()
                                                .orElseThrow()
                                                .providerClassName()));
        RewriteRunner runner = runnerBuilder.build();
        RunnerConfiguration retainedConfig = retained.get();
        assertNotNull(retainedConfig);
        retainedConfig.getParsers().clear();
        runnerBuilder.configure(it -> it.getParsers().clear());
        RunResult result = runner.run();
        assertEquals(1, result.executionDiagnostics().parsedFileCount());
        assertTrue(result.executionDiagnostics().parseFailures().isEmpty());
    }

    /** Kotlin {@code single()}: the only element, or an exception for zero or several elements. */
    private static <T> T single(List<T> list) {
        if (list.isEmpty()) {
            throw new NoSuchElementException("List is empty.");
        }
        if (list.size() > 1) {
            throw new IllegalArgumentException("List has more than one element.");
        }
        return list.get(0);
    }

    /** Best-effort recursive delete, as Kotlin's {@code File.deleteRecursively()}. */
    private static boolean deleteRecursively(Path root) {
        if (!Files.exists(root)) {
            return true;
        }
        boolean[] ok = {true};
        try (Stream<Path> walk = Files.walk(root)) {
            walk.sorted(Comparator.reverseOrder())
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException e) {
                            ok[0] = false;
                        }
                    });
        } catch (IOException | RuntimeException e) {
            return false;
        }
        return ok[0];
    }
}
