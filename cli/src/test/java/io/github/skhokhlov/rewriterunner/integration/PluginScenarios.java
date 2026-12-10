package io.github.skhokhlov.rewriterunner.integration;

import static io.github.skhokhlov.rewriterunner.integration.BaseIntegrationTest.writeFindAndReplaceRecipe;

import io.github.skhokhlov.rewriterunner.Unchecked;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Pre-defined Stage 0 scenarios shared across the fake-wrapper and real-wrapper test suites. */
public final class PluginScenarios {
    private static final String FIND_AND_REPLACE_RECIPE = "com.example.integration.FindAndReplace";

    private PluginScenarios() {}

    public static final PluginScenario GRADLE_SINGLE_FILE =
            new PluginScenario(
                    "Gradle single-file FindAndReplace",
                    dir -> {
                        // settings.gradle.kts is required by Gradle 9; java plugin declares
                        // src/main/java.
                        writeText(
                                dir.resolve("settings.gradle.kts"),
                                "rootProject.name = \"test\"\n");
                        writeText(dir.resolve("build.gradle.kts"), "plugins { java }\n");
                        dir.resolve("src/main/java").toFile().mkdirs();
                        writeText(dir.resolve("src/main/java/App.java"), "class App{}\n");
                        writeFindAndReplaceRecipe(dir, "class App{}", "class App { }");
                    },
                    FIND_AND_REPLACE_RECIPE,
                    Map.of("src/main/java/App.java", "class App { }\n"),
                    List.of("-class App{}", "+class App { }"));

    public static final PluginScenario MAVEN_SINGLE_FILE =
            new PluginScenario(
                    "Maven single-file FindAndReplace",
                    dir -> {
                        // Minimal but valid POM; <project/> fails Maven model validation.
                        writeText(
                                dir.resolve("pom.xml"),
                                """
                                <?xml version="1.0" encoding="UTF-8"?>
                                <project>
                                  <modelVersion>4.0.0</modelVersion>
                                  <groupId>com.example</groupId>
                                  <artifactId>test</artifactId>
                                  <version>1.0-SNAPSHOT</version>
                                </project>\
                                """);
                        dir.resolve("src/main/java").toFile().mkdirs();
                        writeText(dir.resolve("src/main/java/App.java"), "class App{}\n");
                        writeFindAndReplaceRecipe(dir, "class App{}", "class App { }");
                    },
                    FIND_AND_REPLACE_RECIPE,
                    Map.of("src/main/java/App.java", "class App { }\n"),
                    List.of("-class App{}", "+class App { }"));

    public static final PluginScenario MAVEN_MULTI_MODULE =
            new PluginScenario(
                    "Maven multi-module FindAndReplace",
                    dir -> {
                        writeText(
                                dir.resolve("pom.xml"),
                                """
                                <?xml version="1.0" encoding="UTF-8"?>
                                <project>
                                  <modelVersion>4.0.0</modelVersion>
                                  <groupId>com.example</groupId>
                                  <artifactId>parent</artifactId>
                                  <version>1.0-SNAPSHOT</version>
                                  <packaging>pom</packaging>
                                  <modules>
                                    <module>module-a</module>
                                    <module>module-b</module>
                                  </modules>
                                </project>\
                                """);
                        dir.resolve("module-a").toFile().mkdirs();
                        writeText(
                                dir.resolve("module-a/pom.xml"),
                                """
                                <?xml version="1.0" encoding="UTF-8"?>
                                <project>
                                  <modelVersion>4.0.0</modelVersion>
                                  <parent>
                                    <groupId>com.example</groupId>
                                    <artifactId>parent</artifactId>
                                    <version>1.0-SNAPSHOT</version>
                                  </parent>
                                  <artifactId>module-a</artifactId>
                                </project>\
                                """);
                        dir.resolve("module-a/src/main/java").toFile().mkdirs();
                        writeText(
                                dir.resolve("module-a/src/main/java/AppA.java"),
                                "// FINDME\nclass AppA{}\n");
                        dir.resolve("module-b").toFile().mkdirs();
                        writeText(
                                dir.resolve("module-b/pom.xml"),
                                """
                                <?xml version="1.0" encoding="UTF-8"?>
                                <project>
                                  <modelVersion>4.0.0</modelVersion>
                                  <parent>
                                    <groupId>com.example</groupId>
                                    <artifactId>parent</artifactId>
                                    <version>1.0-SNAPSHOT</version>
                                  </parent>
                                  <artifactId>module-b</artifactId>
                                </project>\
                                """);
                        dir.resolve("module-b/src/main/java").toFile().mkdirs();
                        writeText(
                                dir.resolve("module-b/src/main/java/AppB.java"),
                                "// FINDME\nclass AppB{}\n");
                        writeFindAndReplaceRecipe(dir, "FINDME", "REPLACED");
                    },
                    FIND_AND_REPLACE_RECIPE,
                    orderedMap(
                            "module-a/src/main/java/AppA.java", "// REPLACED\nclass AppA{}\n",
                            "module-b/src/main/java/AppB.java", "// REPLACED\nclass AppB{}\n"),
                    List.of("-// FINDME", "+// REPLACED"));

    public static final PluginScenario GRADLE_MULTI_PROJECT =
            new PluginScenario(
                    "Gradle multi-project FindAndReplace",
                    dir -> {
                        writeText(
                                dir.resolve("settings.gradle.kts"),
                                "rootProject.name = \"multi\"\n"
                                        + "include(\"module-a\", \"module-b\")\n");
                        writeText(
                                dir.resolve("build.gradle.kts"),
                                "subprojects { apply(plugin = \"java\") }\n");
                        dir.resolve("module-a").toFile().mkdirs();
                        writeText(dir.resolve("module-a/build.gradle.kts"), "");
                        dir.resolve("module-a/src/main/java").toFile().mkdirs();
                        writeText(
                                dir.resolve("module-a/src/main/java/AppA.java"),
                                "// FINDME\nclass AppA{}\n");
                        dir.resolve("module-b").toFile().mkdirs();
                        writeText(dir.resolve("module-b/build.gradle.kts"), "");
                        dir.resolve("module-b/src/main/java").toFile().mkdirs();
                        writeText(
                                dir.resolve("module-b/src/main/java/AppB.java"),
                                "// FINDME\nclass AppB{}\n");
                        writeFindAndReplaceRecipe(dir, "FINDME", "REPLACED");
                    },
                    FIND_AND_REPLACE_RECIPE,
                    orderedMap(
                            "module-a/src/main/java/AppA.java", "// REPLACED\nclass AppA{}\n",
                            "module-b/src/main/java/AppB.java", "// REPLACED\nclass AppB{}\n"),
                    List.of("-// FINDME", "+// REPLACED"));

    // Shared scenarios use rewrite-core recipes. The real-plugin suite also publishes its
    // own permissive test recipes to exercise recipeArtifact resolution; it must not pull
    // MSAL recipe artifacts such as rewrite-static-analysis or rewrite-spring.

    private static void writeText(Path path, String text) {
        try {
            Files.writeString(path, text);
        } catch (IOException e) {
            throw Unchecked.rethrow(e);
        }
    }

    private static Map<String, String> orderedMap(String k1, String v1, String k2, String v2) {
        Map<String, String> map = new LinkedHashMap<>();
        map.put(k1, v1);
        map.put(k2, v2);
        return map;
    }
}
