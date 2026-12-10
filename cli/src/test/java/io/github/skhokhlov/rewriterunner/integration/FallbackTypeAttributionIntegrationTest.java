package io.github.skhokhlov.rewriterunner.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.skhokhlov.rewriterunner.ExecutorAttempt;
import io.github.skhokhlov.rewriterunner.ExecutorOutcome;
import io.github.skhokhlov.rewriterunner.ExecutorPhase;
import io.github.skhokhlov.rewriterunner.LogicalExecutor;
import io.github.skhokhlov.rewriterunner.RewriteRunner;
import io.github.skhokhlov.rewriterunner.RunResult;
import io.github.skhokhlov.rewriterunner.RunnerLogger;
import io.github.skhokhlov.rewriterunner.Unchecked;
import io.github.skhokhlov.rewriterunner.UsedExecutionStage;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.openrewrite.InMemoryExecutionContext;
import org.openrewrite.Result;
import org.openrewrite.SourceFile;
import org.openrewrite.internal.InMemoryLargeSourceSet;
import org.openrewrite.java.ChangeType;
import org.openrewrite.java.JavaParser;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

@Tag("integration")
class FallbackTypeAttributionIntegrationTest extends BaseIntegrationTest {
    @Test
    @DisplayName("ChangeType requires the external type to be attributed")
    void changeTypeRequiresTheExternalTypeToBeAttributed() throws Exception {
        try (ExternalDependencyFixture fixture = ExternalDependencyFixture.create()) {
            assertTrue(
                    changeTypeResults(List.of()).isEmpty(),
                    "ChangeType must not match an unattributed external type");

            List<Result> attributedResults = changeTypeResults(List.of(fixture.jar()));
            assertEquals(1, attributedResults.size());
            SourceFile after = single(attributedResults).getAfter();
            assertEquals(EXPECTED_SOURCE, after == null ? null : after.printAll());
        }
    }

    @Test
    @DisplayName("Stage 1 build-tool classpath attributes the external type after Stage 0 fails")
    void stage1BuildToolClasspathAttributesTheExternalTypeAfterStage0Fails() throws Exception {
        try (FallbackScenarioFixture fixture = FallbackScenarioFixture.create(false)) {
            RunResult result = fixture.run();

            assertRecovery(result, fixture, UsedExecutionStage.BUILD_TOOL);
        }
    }

    @Test
    @DisplayName("Stage 2 dependency resolution attributes the type when Stage 1 fails")
    void stage2DependencyResolutionAttributesTheTypeWhenStage1Fails() throws Exception {
        try (FallbackScenarioFixture fixture = FallbackScenarioFixture.create(true)) {
            RunResult result = fixture.run();

            assertNotEquals(
                    0,
                    fixture.exitCodeFor("printClasspathForOpenRewrite"),
                    "The unresolved runtime dependency must make Stage 1 fail");
            assertEquals(
                    0,
                    fixture.exitCodeFor("dependencies"),
                    "Gradle dependency reporting must remain usable for Stage 2");
            assertRecovery(result, fixture, UsedExecutionStage.DEPENDENCY_RESOLUTION);
        }
    }

    private static List<Result> changeTypeResults(List<Path> classpath) {
        InMemoryExecutionContext ctx =
                new InMemoryExecutionContext(failure -> {
                    throw new AssertionError(
                            "OpenRewrite failed while exercising ChangeType", failure);
                });
        JavaParser parser = JavaParser.fromJavaVersion().classpath(classpath).build();
        List<SourceFile> sourceFiles = parser.parse(ctx, ORIGINAL_SOURCE).toList();
        return new ChangeType(EXTERNAL_TYPE, REPLACEMENT_TYPE, true)
                .run(new InMemoryLargeSourceSet(sourceFiles), ctx)
                .getChangeset()
                .getAllResults();
    }

    private record ExternalDependencyFixture(Path root, Path jar) implements AutoCloseable {
        @Override
        public void close() {
            deleteRecursively(root);
        }

        static ExternalDependencyFixture create() throws Exception {
            Path root = Files.createTempDirectory("fallback-type-attribution-dependency-");
            return new ExternalDependencyFixture(root, compileExternalDependency(root));
        }
    }

    private record FallbackScenarioFixture(
            Path root,
            Path projectDir,
            Path cacheDir,
            Path runnerUserHome,
            Path wrapperLog,
            Path sourceFile,
            RecordingRunnerLogger logger)
            implements AutoCloseable {
        int exitCodeFor(String argument) throws IOException {
            String exit =
                    single(
                            Files.readAllLines(wrapperLog),
                            it ->
                                    it.startsWith("EXIT|")
                                            && substringAfter(substringAfter(it, '|'), '|')
                                                    .contains(argument));
            return Integer.parseInt(substringBefore(substringAfter(exit, '|'), '|'));
        }

        RunResult run() {
            return RewriteRunner.builder()
                    .projectDir(projectDir)
                    .activeRecipe(CHANGE_EXTERNAL_TYPE_RECIPE)
                    .rewriteConfig(projectDir.resolve("rewrite.yaml"))
                    .configFile(projectDir.resolve("rewriterunner.yml"))
                    .cacheDir(cacheDir)
                    .lstWorkerJvmArgs(
                            List.of("-Xmx1g", "-Duser.home=" + runnerUserHome.toAbsolutePath()))
                    .logger(logger)
                    .build()
                    .run();
        }

        @Override
        public void close() {
            deleteRecursively(root);
        }

        static FallbackScenarioFixture create(boolean forceStage2) throws Exception {
            Path root = Files.createTempDirectory("fallback-type-attribution-");
            Path projectDir = Files.createDirectories(root.resolve("project"));
            Path cacheDir = Files.createDirectories(root.resolve("cache"));
            Path runnerUserHome = Files.createDirectories(root.resolve("runner-user-home"));
            Path gradleUserHome = Files.createDirectories(root.resolve("gradle-user-home"));
            Path repository = Files.createDirectories(root.resolve("maven-repository"));
            Path wrapperLog = root.resolve("gradle-invocations.log");

            Path dependencyRoot = Files.createDirectories(root.resolve("dependency"));
            Path dependency = compileExternalDependency(dependencyRoot);
            publishExternalDependency(dependency, repository);

            Files.writeString(
                    projectDir.resolve("settings.gradle.kts"),
                    "rootProject.name = \"type-attribution-fixture\"\n");
            StringBuilder buildScript = new StringBuilder();
            buildScript.append("plugins { java }").append('\n');
            buildScript.append("repositories {").append('\n');
            buildScript
                    .append("    maven { url = uri(\"" + repository.toUri() + "\") }")
                    .append('\n');
            buildScript.append("}").append('\n');
            buildScript.append("dependencies {").append('\n');
            buildScript.append("    implementation(\"" + EXTERNAL_COORDINATE + "\")").append('\n');
            if (forceStage2) {
                buildScript
                        .append("    runtimeOnly(\"" + MISSING_RUNTIME_COORDINATE + "\")")
                        .append('\n');
            }
            buildScript.append("}").append('\n');
            Files.writeString(projectDir.resolve("build.gradle.kts"), buildScript.toString());
            Files.writeString(
                    projectDir.resolve("rewrite.yaml"),
                    String.join(
                                    "\n",
                                    "---",
                                    "type: specs.openrewrite.org/v1beta/recipe",
                                    "name: " + CHANGE_EXTERNAL_TYPE_RECIPE,
                                    "recipeList:",
                                    "  - org.openrewrite.java.ChangeType:",
                                    "      oldFullyQualifiedTypeName: " + EXTERNAL_TYPE,
                                    "      newFullyQualifiedTypeName: " + REPLACEMENT_TYPE,
                                    "      ignoreDefinition: true")
                            + "\n");
            Files.writeString(
                    projectDir.resolve("rewriterunner.yml"),
                    String.join(
                                    "\n",
                                    "includeMavenCentral: false",
                                    "rewriteGradlePluginVersion: " + UNAVAILABLE_PLUGIN_VERSION,
                                    "artifactRepositories:",
                                    "  - url: \"" + repository.toUri() + "\"")
                            + "\n");
            Path sourceFile = projectDir.resolve(SOURCE_PATH);
            Files.createDirectories(sourceFile.getParent());
            Files.writeString(sourceFile, ORIGINAL_SOURCE);
            installGradleWrapper(projectDir, gradleUserHome, wrapperLog);

            return new FallbackScenarioFixture(
                    root,
                    projectDir,
                    cacheDir,
                    runnerUserHome,
                    wrapperLog,
                    sourceFile,
                    new RecordingRunnerLogger());
        }
    }

    private static void assertRecovery(
            RunResult result, FallbackScenarioFixture fixture, UsedExecutionStage expectedStage)
            throws Exception {
        ExecutorAttempt pluginAttempt =
                single(
                        result.executionDiagnostics().executorAttempts(),
                        it -> it.executor() == LogicalExecutor.GRADLE_PLUGIN);
        assertEquals(ExecutorPhase.PLUGIN_DRY_RUN, pluginAttempt.phase());
        assertEquals(ExecutorOutcome.FAILED, pluginAttempt.outcome());
        Integer pluginExitCode = pluginAttempt.exitCode();
        assertNotNull(pluginExitCode);
        assertNotEquals(0, pluginExitCode);
        assertEquals(pluginExitCode, fixture.exitCodeFor("rewriteDryRun"));
        assertTrue(
                first(Files.readAllLines(fixture.wrapperLog())).contains("rewriteDryRun"),
                "The first real Gradle invocation must be the Stage 0 plugin attempt");
        assertTrue(
                fixture.logger().debugMessages.stream()
                        .anyMatch(it ->
                                it.contains(
                                        "Could not find org.openrewrite:plugin:"
                                                + UNAVAILABLE_PLUGIN_VERSION)),
                "Stage 0 did not fail for the deliberately unavailable OpenRewrite plugin:\n"
                        + String.join("\n", fixture.logger().debugMessages));

        assertEquals(expectedStage, result.executionDiagnostics().stageUsed());
        assertEquals(1, result.executionDiagnostics().resolvedJarCount());
        assertEquals(Set.of(Path.of(SOURCE_PATH)), result.rawDiffs().keySet());
        assertEquals(EXPECTED_SOURCE, readText(fixture.sourceFile()));
        assertEquals(
                EXPECTED_SEMANTIC_DIFF,
                semanticChangeLines(getValue(result.rawDiffs(), Path.of(SOURCE_PATH))));

        ExecutorAttempt workerAttempt =
                single(
                        result.executionDiagnostics().executorAttempts(),
                        it -> it.executor() == LogicalExecutor.LST_WORKER);
        assertEquals(ExecutorOutcome.SUCCESS, workerAttempt.outcome());
        Long workerPid = workerAttempt.processId();
        assertNotNull(workerPid);
        assertNotEquals(ProcessHandle.current().pid(), workerPid);
    }

    private static Path compileExternalDependency(Path root) throws Exception {
        Path sourceDir = Files.createDirectories(root.resolve("source/com/acme"));
        Path classesDir = Files.createDirectories(root.resolve("classes"));
        Path source = sourceDir.resolve("External.java");
        Files.writeString(
                source,
                """
                package com.acme;

                public class External {
                }
                """);
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new IllegalStateException(
                    "A JDK compiler is required for the type-attribution integration fixture");
        }
        assertEquals(
                0,
                compiler.run(null, null, null, "-d", classesDir.toString(), source.toString()),
                "Could not compile the external dependency fixture");

        Path jar = root.resolve("external-1.0.jar");
        try (JarOutputStream output = new JarOutputStream(Files.newOutputStream(jar));
                Stream<Path> compiled = Files.walk(classesDir)) {
            compiled.filter(Files::isRegularFile)
                    .forEach(classFile -> {
                        String entryName =
                                classesDir.relativize(classFile).toString().replace('\\', '/');
                        try {
                            output.putNextEntry(new JarEntry(entryName));
                            Files.copy(classFile, output);
                            output.closeEntry();
                        } catch (IOException e) {
                            throw Unchecked.rethrow(e);
                        }
                    });
        }
        return jar;
    }

    private static void publishExternalDependency(Path jar, Path repository) throws Exception {
        Path artifactDir = Files.createDirectories(repository.resolve("com/acme/external/1.0"));
        Files.copy(
                jar, artifactDir.resolve("external-1.0.jar"), StandardCopyOption.REPLACE_EXISTING);
        Files.writeString(
                artifactDir.resolve("external-1.0.pom"),
                """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.acme</groupId>
                  <artifactId>external</artifactId>
                  <version>1.0</version>
                </project>
                """);
    }

    private static void installGradleWrapper(Path projectDir, Path gradleUserHome, Path log)
            throws Exception {
        String executableProperty = System.getProperty("rewriterunner.test.gradleExecutable");
        if (executableProperty == null) {
            throw new IllegalStateException(
                    "Run this test through the :cli:testIntegration Gradle task");
        }
        Path executable = Path.of(executableProperty).toAbsolutePath();

        if (IS_WINDOWS) {
            Files.writeString(
                    projectDir.resolve("gradlew.bat"),
                    String.join(
                                    "\n",
                                    "@echo off",
                                    "echo START^|%*>>\"" + log.toAbsolutePath() + "\"",
                                    "set \"GRADLE_USER_HOME="
                                            + gradleUserHome.toAbsolutePath()
                                            + "\"",
                                    "call \"" + executable + "\" --offline %*",
                                    "set \"status=%ERRORLEVEL%\"",
                                    "echo EXIT^|%status%^|%*>>\"" + log.toAbsolutePath() + "\"",
                                    "exit /b %status%")
                            + "\r\n");
        } else {
            Path gradlew = projectDir.resolve("gradlew");
            Files.writeString(
                    gradlew,
                    String.join(
                                    "\n",
                                    "#!/bin/sh",
                                    "set -u",
                                    "printf 'START|%s\\n' \"$*\" >> '"
                                            + shellSingleQuoted(log.toAbsolutePath())
                                            + "'",
                                    "export GRADLE_USER_HOME='"
                                            + shellSingleQuoted(gradleUserHome.toAbsolutePath())
                                            + "'",
                                    "'" + shellSingleQuoted(executable) + "' --offline \"$@\"",
                                    "status=\"$?\"",
                                    "printf 'EXIT|%s|%s\\n' \"$status\" \"$*\" >> '"
                                            + shellSingleQuoted(log.toAbsolutePath())
                                            + "'",
                                    "exit \"$status\"")
                            + "\n");
            Files.setPosixFilePermissions(gradlew, POSIX_EXECUTABLE);
        }
    }

    private static String shellSingleQuoted(Path path) {
        return path.toString().replace("'", "'\"'\"'");
    }

    private static List<String> semanticChangeLines(String text) {
        return Arrays.stream(text.split("\r\n|\n|\r", -1))
                .filter(it ->
                        (it.startsWith("+") && !it.startsWith("+++"))
                                || (it.startsWith("-") && !it.startsWith("---")))
                .toList();
    }

    /** Kotlin's {@code substringAfter(delimiter)}: the whole string when it is absent. */
    private static String substringAfter(String text, char delimiter) {
        int index = text.indexOf(delimiter);
        return index < 0 ? text : text.substring(index + 1);
    }

    /** Kotlin's {@code substringBefore(delimiter)}: the whole string when it is absent. */
    private static String substringBefore(String text, char delimiter) {
        int index = text.indexOf(delimiter);
        return index < 0 ? text : text.substring(0, index);
    }

    /** Kotlin's {@code single()}. */
    private static <T> T single(List<T> list) {
        if (list.isEmpty()) {
            throw new NoSuchElementException("List is empty.");
        }
        if (list.size() > 1) {
            throw new IllegalArgumentException("List has more than one element.");
        }
        return list.get(0);
    }

    /** Kotlin's {@code single(predicate)}. */
    private static <T> T single(List<T> list, Predicate<T> predicate) {
        List<T> matches = new ArrayList<>();
        for (T element : list) {
            if (predicate.test(element)) {
                matches.add(element);
            }
        }
        if (matches.isEmpty()) {
            throw new NoSuchElementException(
                    "Collection contains no element matching the predicate.");
        }
        if (matches.size() > 1) {
            throw new IllegalArgumentException(
                    "Collection contains more than one matching element.");
        }
        return matches.get(0);
    }

    /** Kotlin's {@code first()}. */
    private static <T> T first(List<T> list) {
        if (list.isEmpty()) {
            throw new NoSuchElementException("List is empty.");
        }
        return list.get(0);
    }

    /** Kotlin's {@code Map.getValue(key)}. */
    private static <K, V> V getValue(Map<K, V> map, K key) {
        V value = map.get(key);
        if (value == null && !map.containsKey(key)) {
            throw new NoSuchElementException("Key " + key + " is missing in the map.");
        }
        return value;
    }

    private static final class RecordingRunnerLogger implements RunnerLogger {
        final List<String> debugMessages = new CopyOnWriteArrayList<>();

        @Override
        public void lifecycle(String message) {}

        @Override
        public void info(String message) {}

        @Override
        public void debug(String message) {
            debugMessages.add(message);
        }

        @Override
        public void warn(String message) {}

        @Override
        public void error(String message, @Nullable Throwable cause) {}
    }

    private static final String EXTERNAL_TYPE = "com.acme.External";
    private static final String REPLACEMENT_TYPE = "com.acme.Replacement";
    private static final String EXTERNAL_COORDINATE = "com.acme:external:1.0";
    private static final String MISSING_RUNTIME_COORDINATE = "com.acme:missing-runtime:1.0";
    private static final String UNAVAILABLE_PLUGIN_VERSION = "0.0.0-stage0-must-fail";
    private static final String CHANGE_EXTERNAL_TYPE_RECIPE = "com.acme.ChangeExternalType";
    private static final String SOURCE_PATH = "src/main/java/com/example/UsesExternal.java";

    private static final String ORIGINAL_SOURCE =
            """
            package com.example;

            import com.acme.External;

            final class UsesExternal {
                private External value;

                External getValue() {
                    return value;
                }
            }
            """;

    private static final String EXPECTED_SOURCE =
            """
            package com.example;

            import com.acme.Replacement;

            final class UsesExternal {
                private Replacement value;

                Replacement getValue() {
                    return value;
                }
            }
            """;

    private static final List<String> EXPECTED_SEMANTIC_DIFF =
            List.of(
                    "-import com.acme.External;",
                    "+import com.acme.Replacement;",
                    "-    private External value;",
                    "+    private Replacement value;",
                    "-    External getValue() {",
                    "+    Replacement getValue() {");
}
