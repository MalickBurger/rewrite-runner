package io.github.skhokhlov.rewriterunner.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.skhokhlov.rewriterunner.ExecutorPhase;
import io.github.skhokhlov.rewriterunner.RewriteRunner;
import io.github.skhokhlov.rewriterunner.RunResult;
import io.github.skhokhlov.rewriterunner.UsedExecutionStage;
import io.github.skhokhlov.rewriterunner.lst.ParserFileSelection;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Real plugin exclusions must partition custom files even inside Maven/Gradle subprojects. */
// NOTE(java-port): the Kotlin spec registered one test per scenario from a `for` loop; each is an
// explicit @Test method here with the display name the Kotlin template produced, and the loop
// body moved to a private helper.
@Tag("real-plugin")
class CustomParserRealPluginTest extends BaseIntegrationTest {

    @Test
    @DisplayName(
            "real Gradle multi-project FindAndReplace: custom files run exactly once through"
                    + " specialized ownership")
    @DisabledOnOs(OS.WINDOWS)
    void realGradleMultiProjectFindAndReplaceCustomFilesRunExactlyOnceThroughSpecializedOwnership()
            throws Exception {
        runScenario(PluginScenarios.GRADLE_MULTI_PROJECT);
    }

    @Test
    @DisplayName(
            "real Maven multi-module FindAndReplace: custom files run exactly once through"
                    + " specialized ownership")
    @DisabledOnOs(OS.WINDOWS)
    void realMavenMultiModuleFindAndReplaceCustomFilesRunExactlyOnceThroughSpecializedOwnership()
            throws Exception {
        runScenario(PluginScenarios.MAVEN_MULTI_MODULE);
    }

    private static void runScenario(PluginScenario scenario) throws Exception {
        PluginRealExecutionIntegrationTest.requireMavenCentralReachable();
        Path dir = Files.createTempDirectory("custom-real-plugin-");
        Path cache = Files.createTempDirectory("custom-real-cache-");
        try {
            scenario.setUpProject().accept(dir);
            PluginRealExecutionIntegrationTest.installRealWrapper(dir);
            Path customDir = Files.createDirectories(dir.resolve("module-a/spec"));
            writeText(customDir.resolve("sample.language"), "BEFORE\n");
            writeText(customDir.resolve("schema.json"), "{\"key\":\"BEFORE\"}");
            Path pluginFile = dir.resolve("module-b/config.json");
            writeText(pluginFile, "{\"key\":\"BEFORE\"}");
            writeFindAndReplaceRecipe(dir, "BEFORE", "BEFORE_AFTER");
            RunResult result =
                    RewriteRunner.builder()
                            .projectDir(dir)
                            .cacheDir(cache)
                            .activeRecipe("com.example.integration.FindAndReplace")
                            .rewriteConfigContent(readText(dir.resolve("rewrite.yaml")))
                            .plainTextMasks(List.of("**/*.language"))
                            .configure(it -> {
                                it.registerParser("language", IntegrationLanguageProvider.class);
                                it.registerParser(
                                        "schema",
                                        IntegrationLanguageProvider.class,
                                        new ParserFileSelection()
                                                .withPathGlobs(
                                                        List.of("module-a/spec/schema.json")),
                                        Map.of(),
                                        Set.of("json"));
                            })
                            .build()
                            .run();
            assertEquals(UsedExecutionStage.PLUGIN, result.executionDiagnostics().stageUsed());
            assertTrue(result.rawDiffs().containsKey(Path.of("module-b/config.json")));
            assertEquals("{\"key\":\"BEFORE_AFTER\"}", readText(pluginFile));
            assertEquals("BEFORE_AFTER\n", readText(customDir.resolve("sample.language")));
            assertEquals("{\"key\":\"BEFORE_AFTER\"}", readText(customDir.resolve("schema.json")));
            assertEquals(2, result.executionDiagnostics().parsedFileCount());
            assertTrue(
                    result.executionDiagnostics().executorAttempts().stream()
                            .anyMatch(it -> it.phase() == ExecutorPhase.SPECIALIZED_ONLY));
            assertTrue(
                    result.executionDiagnostics().executorAttempts().stream()
                            .noneMatch(it -> it.phase() == ExecutorPhase.FULL_FALLBACK));
        } finally {
            deleteRecursively(dir);
            deleteRecursively(cache);
        }
    }
}
