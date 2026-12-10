package io.github.skhokhlov.rewriterunner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.skhokhlov.rewriterunner.config.RepositoryConfig;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.List;
import java.util.jar.JarOutputStream;

class RewriteRunnerTest {
    private Path projectDir = Path.of("");
    private Path cacheDir = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        projectDir = Files.createTempDirectory("orrt-project-");
        cacheDir = Files.createTempDirectory("orrt-cache-");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(projectDir);
        deleteRecursively(cacheDir);
    }

    /**
     * Builds a rewrite.yaml that uses DeleteSourceFiles to remove all .properties files, then runs
     * RewriteRunner against a project containing one such file.
     */
    private void runDeletePropertiesRecipe() throws Exception {
        runDeletePropertiesRecipe(false);
    }

    private void runDeletePropertiesRecipe(boolean dryRun) throws Exception {
        Files.writeString(
                projectDir.resolve("rewrite.yaml"),
                """
                ---
                type: specs.openrewrite.org/v1beta/recipe
                name: com.test.DeleteProperties
                recipeList:
                  - org.openrewrite.DeleteSourceFiles:
                      filePattern: "**/*.properties"\
                """);

        RewriteRunner.builder()
                .projectDir(projectDir)
                .activeRecipe("com.test.DeleteProperties")
                .cacheDir(cacheDir)
                .dryRun(dryRun)
                .build()
                .run();
    }

    private static void writeEmptyJar(Path path) throws Exception {
        Files.createDirectories(path.getParent());
        new JarOutputStream(Files.newOutputStream(path)).close();
    }

    private static void writeModulePom(Path moduleDir, String artifactId) throws Exception {
        Files.writeString(
                moduleDir.resolve("pom.xml"),
                String.join(
                        "\n",
                        "<project>",
                        "  <modelVersion>4.0.0</modelVersion>",
                        "  <groupId>com.example</groupId>",
                        "  <artifactId>" + artifactId + "</artifactId>",
                        "  <version>1.0.0</version>",
                        "</project>"));
    }

    private static void writeClasspathMvnw(Path moduleDir, Path jar, Path callLog)
            throws Exception {
        File mvnw = moduleDir.resolve("mvnw").toFile();
        Files.writeString(
                mvnw.toPath(),
                String.join(
                        "\n",
                        "#!/bin/sh",
                        "if [ \"$1\" = \"compile\" ]; then",
                        "  echo \"compile:$(pwd)\" >> \"" + callLog.toAbsolutePath() + "\"",
                        "  mkdir -p target/classes",
                        "  exit 0",
                        "fi",
                        "if [ \"$1\" = \"dependency:build-classpath\" ]; then",
                        "  echo \"classpath:$(pwd)\" >> \"" + callLog.toAbsolutePath() + "\"",
                        "  for arg in \"$@\"; do",
                        "    case \"$arg\" in",
                        "      -Dmdep.outputFile=*) output=\"${arg#-Dmdep.outputFile=}\" ;;",
                        "    esac",
                        "  done",
                        "  printf \"%s\" \"" + jar.toAbsolutePath() + "\" > \"$output\"",
                        "  exit 0",
                        "fi",
                        "exit 1"));
        mvnw.setExecutable(true);
    }

    // ─── File deletion ────────────────────────────────────────────────────────

    @Test
    @DisplayName("recipe-deleted files are removed from disk")
    void recipeDeletedFilesAreRemovedFromDisk() throws Exception {
        // Put the file in a subdirectory so "**/*.properties" glob matches unambiguously
        projectDir.resolve("config").toFile().mkdirs();
        Path propsFile = projectDir.resolve("config/app.properties");
        Files.writeString(propsFile, "key=value\n");
        assertTrue(Files.exists(propsFile), "File should exist before run");

        runDeletePropertiesRecipe();

        assertFalse(Files.exists(propsFile), "Recipe-deleted file should be removed from disk");
    }

    @Test
    @DisplayName("dry-run does not delete recipe-deleted files")
    void dryRunDoesNotDeleteRecipeDeletedFiles() throws Exception {
        projectDir.resolve("config").toFile().mkdirs();
        Path propsFile = projectDir.resolve("config/app.properties");
        Files.writeString(propsFile, "key=value\n");

        runDeletePropertiesRecipe(true);

        assertTrue(Files.exists(propsFile), "Dry-run must not delete files from disk");
    }

    // ─── excludePaths builder property ───────────────────────────────────────

    @Test
    @DisplayName("builder excludePaths skips matching files")
    void builderExcludePathsSkipsMatchingFiles() throws Exception {
        projectDir.resolve("excluded").toFile().mkdirs();
        projectDir.resolve("included").toFile().mkdirs();
        Path excludedFile = projectDir.resolve("excluded/app.properties");
        Path includedFile = projectDir.resolve("included/app.properties");
        Files.writeString(excludedFile, "key=value\n");
        Files.writeString(includedFile, "key=value\n");

        Files.writeString(
                projectDir.resolve("rewrite.yaml"),
                """
                ---
                type: specs.openrewrite.org/v1beta/recipe
                name: com.test.DeleteProperties
                recipeList:
                  - org.openrewrite.DeleteSourceFiles:
                      filePattern: "**/*.properties"\
                """);

        RewriteRunner.builder()
                .projectDir(projectDir)
                .activeRecipe("com.test.DeleteProperties")
                .cacheDir(cacheDir)
                .excludePaths(List.of("excluded/**"))
                .build()
                .run();

        assertTrue(Files.exists(excludedFile), "File in excluded path should not be deleted");
        assertFalse(Files.exists(includedFile), "File in included path should be deleted");
    }

    // ─── repositories builder property ───────────────────────────────────────

    @Test
    @DisplayName("builder repositories are accepted without error")
    void builderRepositoriesAreAcceptedWithoutError() throws Exception {
        // Verify that supplying a RepositoryConfig programmatically does not throw.
        // Full resolution behaviour is covered by integration tests.
        Files.writeString(
                projectDir.resolve("rewrite.yaml"),
                """
                ---
                type: specs.openrewrite.org/v1beta/recipe
                name: com.test.DeleteProperties
                recipeList:
                  - org.openrewrite.DeleteSourceFiles:
                      filePattern: "**/*.properties"\
                """);

        RewriteRunner.builder()
                .projectDir(projectDir)
                .activeRecipe("com.test.DeleteProperties")
                .cacheDir(cacheDir)
                .artifactRepository(new RepositoryConfig("https://repo.example.com/maven"))
                .artifactRepositories(
                        List.of(new RepositoryConfig("https://other.example.com/maven")))
                .build()
                .run();
        // No assertion needed — the test passes if no exception is thrown
    }

    // ─── timeout propagation ────────────────────────────────────────────────

    @Test
    @DisplayName("builder process timeout override reaches fallback ToolConfig")
    @DisabledOnOs(OS.WINDOWS)
    void builderProcessTimeoutOverrideReachesFallbackToolConfig() throws Exception {
        Files.writeString(projectDir.resolve("pom.xml"), "<project/>");
        Files.writeString(projectDir.resolve("Hello.java"), "class Hello {}");
        Path completedMarker = projectDir.resolve("mvnw-completed");
        File mvnw = projectDir.resolve("mvnw").toFile();
        Files.writeString(
                mvnw.toPath(),
                String.join(
                        "\n",
                        "#!/bin/sh",
                        "sleep 2",
                        "touch \"" + completedMarker.toAbsolutePath() + "\"",
                        "exit 0"));
        mvnw.setExecutable(true);

        RewriteRunner.builder()
                .projectDir(projectDir)
                .activeRecipe("org.openrewrite.FindSourceFiles")
                .cacheDir(cacheDir)
                .skipPluginRun(true)
                .subprocessRunTimeout(Duration.ofMillis(100))
                .build()
                .run();

        assertFalse(
                Files.exists(completedMarker),
                "Configured process timeout should stop the wrapper before it completes");
    }

    @Test
    @DisplayName("root-less Maven modules use build-unit Stage 1 classpath")
    @DisabledOnOs(OS.WINDOWS)
    void rootLessMavenModulesUseBuildUnitStage1Classpath() throws Exception {
        Path callLog = projectDir.resolve("build-unit-calls.log");
        Path fakeJar = cacheDir.resolve("deps/fake-dep.jar");
        writeEmptyJar(fakeJar);

        Path api = projectDir.resolve("services/api");
        Files.createDirectories(api.resolve("src/main/java/com/example"));
        writeModulePom(api, "api");
        Files.writeString(
                api.resolve("src/main/java/com/example/Api.java"),
                "package com.example; class Api {}\n");
        writeClasspathMvnw(api, fakeJar, callLog);

        Path worker = projectDir.resolve("services/worker");
        Files.createDirectories(worker.resolve("src/main/java/com/example"));
        writeModulePom(worker, "worker");
        Files.writeString(
                worker.resolve("src/main/java/com/example/Worker.java"),
                "package com.example; class Worker {}\n");
        writeClasspathMvnw(worker, fakeJar, callLog);

        RunResult result =
                RewriteRunner.builder()
                        .projectDir(projectDir)
                        .activeRecipe("org.openrewrite.FindSourceFiles")
                        .cacheDir(cacheDir)
                        .skipPluginRun(true)
                        .build()
                        .run();

        assertEquals(UsedExecutionStage.BUILD_TOOL, result.executionDiagnostics().stageUsed());
        assertTrue(result.executionDiagnostics().resolvedJarCount() > 0);
        String calls = Files.readString(callLog);
        assertTrue(calls.contains("classpath:" + api.toRealPath()), calls);
        assertTrue(calls.contains("classpath:" + worker.toRealPath()), calls);
    }

    // ─── plugin version config ──────────────────────────────────────────────

    @Test
    @DisplayName("plugin-first Gradle run uses configured rewrite plugin version")
    @DisabledOnOs(OS.WINDOWS)
    void pluginFirstGradleRunUsesConfiguredRewritePluginVersion() throws Exception {
        Path marker = projectDir.resolve("plugin-version-used.txt");
        Path configFile = projectDir.resolve("rewriterunner.yml");
        Files.writeString(configFile, "rewriteGradlePluginVersion: 7.20.0");
        Files.writeString(projectDir.resolve("build.gradle.kts"), "");
        File gradlew = projectDir.resolve("gradlew").toFile();
        Files.writeString(
                gradlew.toPath(),
                String.join(
                        "\n",
                        "#!/bin/sh",
                        "marker=\"" + marker.toAbsolutePath() + "\"",
                        "init_script=\"\"",
                        "previous=\"\"",
                        "for arg in \"$@\"; do",
                        "    if [ \"$previous\" = \"--init-script\" ]; then",
                        "        init_script=\"$arg\"",
                        "    fi",
                        "    previous=\"$arg\"",
                        "done",
                        "if grep -q 'org.openrewrite:plugin:7.20.0' \"$init_script\"; then",
                        "    echo \"$1\" > \"$marker\"",
                        "    exit 0",
                        "fi",
                        "echo \"configured Gradle plugin version was not used\" > \"$marker\"",
                        "exit 1"));
        gradlew.setExecutable(true);

        RunResult result =
                RewriteRunner.builder()
                        .projectDir(projectDir)
                        .activeRecipe("com.example.Recipe")
                        .configFile(configFile)
                        .dryRun(true)
                        .build()
                        .run();

        assertEquals("rewriteDryRun", Files.readString(marker).strip());
        assertEquals(
                UsedExecutionStage.PLUGIN,
                result.executionDiagnostics().stageUsed(),
                "Plugin-first path should report stageUsed == PLUGIN");
    }

    @Test
    @DisplayName("plugin-first Maven run uses configured rewrite plugin version")
    @DisabledOnOs(OS.WINDOWS)
    void pluginFirstMavenRunUsesConfiguredRewritePluginVersion() throws Exception {
        Path marker = projectDir.resolve("plugin-version-used.txt");
        Path configFile = projectDir.resolve("rewriterunner.yml");
        Files.writeString(configFile, "rewriteMavenPluginVersion: 6.23.0");
        Files.writeString(projectDir.resolve("pom.xml"), "<project/>");
        File mvnw = projectDir.resolve("mvnw").toFile();
        Files.writeString(
                mvnw.toPath(),
                String.join(
                        "\n",
                        "#!/bin/sh",
                        "marker=\"" + marker.toAbsolutePath() + "\"",
                        "for arg in \"$@\"; do",
                        "    if [ \"$arg\" ="
                                + " \"org.openrewrite.maven:rewrite-maven-plugin:6.23.0:dryRun\" ];"
                                + " then",
                        "        echo \"$arg\" > \"$marker\"",
                        "        exit 0",
                        "    fi",
                        "done",
                        "printf \"configured Maven plugin version was not used: %s\\n\" \"$*\" >"
                                + " \"$marker\"",
                        "exit 1"));
        mvnw.setExecutable(true);

        RewriteRunner.builder()
                .projectDir(projectDir)
                .activeRecipe("com.example.Recipe")
                .configFile(configFile)
                .dryRun(true)
                .build()
                .run();

        assertEquals(
                "org.openrewrite.maven:rewrite-maven-plugin:6.23.0:dryRun",
                Files.readString(marker).strip());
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
