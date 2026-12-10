package io.github.skhokhlov.rewriterunner.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.stream.Stream;

class DataTableReaderTest {
    private static final String SOURCES_FILE_RESULTS =
            "org.openrewrite.table.SourcesFileResults.csv";

    private Path root = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        root = Files.createTempDirectory("dtr-");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(root);
    }

    private void writeCsv(String timestamp, String content) throws Exception {
        Path dir = Files.createDirectories(root.resolve(timestamp));
        Files.writeString(dir.resolve(SOURCES_FILE_RESULTS), trimIndent(content));
    }

    @Test
    @DisplayName("sums estimated time savings from the latest SourcesFileResults table")
    void sumsEstimatedTimeSavingsFromTheLatestSourcesFileResultsTable() throws Exception {
        writeCsv(
                "2024-01-01T00-00-00Z",
                """
                sourcePath,recipes,estimatedTimeSaving
                "src/A,WithComma.java","Recipe, One",60
                src/B.java,Recipe Two,120
                src/C.java,Recipe Three,
                """);

        assertEquals(Duration.ofSeconds(180), DataTableReader.sumEstimatedTimeSaved(root));
    }

    @Test
    @DisplayName("uses the lexicographically latest timestamp directory")
    void usesTheLexicographicallyLatestTimestampDirectory() throws Exception {
        writeCsv(
                "2024-01-01T00-00-00Z",
                """
                sourcePath,estimatedTimeSaving
                src/A.java,90
                """);
        writeCsv(
                "2024-01-02T00-00-00Z",
                """
                sourcePath,estimatedTimeSaving
                src/A.java,30
                """);

        assertEquals(Duration.ofSeconds(30), DataTableReader.sumEstimatedTimeSaved(root));
    }

    @Test
    @DisplayName("deduplicates source path rows before summing")
    void deduplicatesSourcePathRowsBeforeSumming() throws Exception {
        writeCsv(
                "2024-01-01T00-00-00Z",
                """
                sourcePath,parentRecipe,recipe,estimatedTimeSaving
                src/A.java,com.example.Composite,com.example.Child,300
                src/A.java,com.example.Composite,com.example.Composite,300
                src/B.java,com.example.Composite,com.example.Child,120
                """);

        assertEquals(Duration.ofSeconds(420), DataTableReader.sumEstimatedTimeSaved(root));
    }

    @Test
    @DisplayName("returns null when root, latest file, or column is missing")
    void returnsNullWhenRootLatestFileOrColumnIsMissing() throws Exception {
        assertNull(DataTableReader.sumEstimatedTimeSaved(root.resolve("missing")));

        Files.createDirectories(root.resolve("2024-01-01T00-00-00Z"));
        assertNull(DataTableReader.sumEstimatedTimeSaved(root));

        writeCsv(
                "2024-01-02T00-00-00Z",
                """
                sourcePath,recipe
                src/A.java,Recipe
                """);
        assertNull(DataTableReader.sumEstimatedTimeSaved(root));

        writeCsv(
                "2024-01-03T00-00-00Z",
                """
                recipe,estimatedTimeSaving
                Recipe,300
                """);
        assertNull(DataTableReader.sumEstimatedTimeSaved(root));
    }

    @Test
    @DisplayName("returns zero for a header-only table")
    void returnsZeroForAHeaderOnlyTable() throws Exception {
        writeCsv(
                "2024-01-01T00-00-00Z",
                """
                sourcePath,estimatedTimeSaving
                """);

        assertEquals(Duration.ZERO, DataTableReader.sumEstimatedTimeSaved(root));
    }

    @Test
    @DisplayName("returns null when an estimated time value is not parseable")
    void returnsNullWhenAnEstimatedTimeValueIsNotParseable() throws Exception {
        writeCsv(
                "2024-01-01T00-00-00Z",
                """
                sourcePath,estimatedTimeSaving
                src/A.java,nope
                """);

        assertNull(DataTableReader.sumEstimatedTimeSaved(root));
    }

    /** Kotlin's {@code String.trimIndent()}. */
    private static String trimIndent(String text) {
        String[] lines = text.split("\r\n|\n|\r", -1);
        int minIndent = Integer.MAX_VALUE;
        for (String line : lines) {
            if (!line.isBlank()) {
                minIndent = Math.min(minIndent, indentWidth(line));
            }
        }
        if (minIndent == Integer.MAX_VALUE) {
            minIndent = 0;
        }
        StringBuilder result = new StringBuilder();
        boolean first = true;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if ((i == 0 || i == lines.length - 1) && line.isBlank()) {
                continue;
            }
            if (!first) {
                result.append('\n');
            }
            result.append(line.length() <= minIndent ? "" : line.substring(minIndent));
            first = false;
        }
        return result.toString();
    }

    private static int indentWidth(String line) {
        int i = 0;
        while (i < line.length() && Character.isWhitespace(line.charAt(i))) {
            i++;
        }
        return i;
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
