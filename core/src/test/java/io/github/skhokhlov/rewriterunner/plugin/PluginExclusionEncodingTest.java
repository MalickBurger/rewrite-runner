package io.github.skhokhlov.rewriterunner.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.List;

class PluginExclusionEncodingTest {
    @Nested
    @DisplayName("gradleDsl")
    class GradleDsl {
        @Test
        @DisplayName("returns empty list when excludePaths is empty")
        void returnsEmptyListWhenExcludePathsIsEmpty() throws Exception {
            assertEquals(List.of(), PluginExclusionEncoding.gradleDsl(List.of()));
        }

        @Test
        @DisplayName("returns one exclusion(...) line per glob")
        void returnsOneExclusionLinePerGlob() throws Exception {
            assertEquals(
                    List.of("exclusion(\"**/generated/**\")", "exclusion(\"src/test/**\")"),
                    PluginExclusionEncoding.gradleDsl(List.of("**/generated/**", "src/test/**")));
        }

        @Test
        @DisplayName("escapes Groovy specials in glob patterns")
        void escapesGroovySpecialsInGlobPatterns() throws Exception {
            assertEquals(
                    List.of(
                            "exclusion(\"path\\\\with\\\\backslash\")",
                            "exclusion(\"has\\\"quote\")",
                            "exclusion(\"has\\$dollar\")"),
                    PluginExclusionEncoding.gradleDsl(
                            List.of("path\\with\\backslash", "has\"quote", "has$dollar")));
        }
    }

    @Nested
    @DisplayName("mavenCsv")
    class MavenCsv {
        @Test
        @DisplayName("returns null when excludePaths is empty")
        void returnsNullWhenExcludePathsIsEmpty() throws Exception {
            assertNull(PluginExclusionEncoding.mavenCsv(List.of()));
        }

        @Test
        @DisplayName("returns the single glob unchanged")
        void returnsTheSingleGlobUnchanged() throws Exception {
            assertEquals("src/test/**", PluginExclusionEncoding.mavenCsv(List.of("src/test/**")));
        }

        @Test
        @DisplayName("joins multiple globs with comma")
        void joinsMultipleGlobsWithComma() throws Exception {
            assertEquals(
                    "**/generated/**,**/*.md,src/test/**",
                    PluginExclusionEncoding.mavenCsv(
                            List.of("**/generated/**", "**/*.md", "src/test/**")));
        }
    }
}
