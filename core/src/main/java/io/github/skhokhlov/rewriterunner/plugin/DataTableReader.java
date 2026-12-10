package io.github.skhokhlov.rewriterunner.plugin;

import io.github.skhokhlov.rewriterunner.Unchecked;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/** Internal API: not part of the supported library surface. */
public final class DataTableReader {
    private static final String SOURCES_FILE_RESULTS =
            "org.openrewrite.table.SourcesFileResults.csv";
    private static final String SOURCE_PATH = "sourcePath";
    private static final String ESTIMATED_TIME_SAVING = "estimatedTimeSaving";

    private DataTableReader() {}

    public static @Nullable Duration sumEstimatedTimeSaved(Path datatablesRoot) {
        if (!Files.exists(datatablesRoot) || !Files.isDirectory(datatablesRoot)) {
            return null;
        }

        Path latestDir = latestTimestampDir(datatablesRoot);
        if (latestDir == null) {
            return null;
        }
        Path csv = latestDir.resolve(SOURCES_FILE_RESULTS);
        if (!Files.exists(csv)) {
            return null;
        }

        return sumEstimatedTimeSavedCsv(csv);
    }

    private static @Nullable Path latestTimestampDir(Path datatablesRoot) {
        try (Stream<Path> paths = Files.list(datatablesRoot)) {
            return paths.filter(path -> Files.isDirectory(path))
                    .max(
                            Comparator.comparing((Path path) -> path.getFileName().toString())
                                    .thenComparing(path -> safeModifiedMillis(path)))
                    .orElse(null);
        } catch (IOException e) {
            throw Unchecked.rethrow(e);
        }
    }

    private static @Nullable Duration sumEstimatedTimeSavedCsv(Path csv) {
        List<String> lines;
        try {
            lines = Files.readAllLines(csv, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw Unchecked.rethrow(e);
        }
        if (lines.isEmpty()) {
            return null;
        }

        List<String> parsedHeader = parseCsvLine(lines.get(0));
        if (parsedHeader == null) {
            return null;
        }
        List<String> header = new ArrayList<>(parsedHeader.size());
        for (int index = 0; index < parsedHeader.size(); index++) {
            String value = parsedHeader.get(index);
            header.add(index == 0 && value.startsWith("﻿") ? value.substring("﻿".length()) : value);
        }
        int sourcePathColumn = header.indexOf(SOURCE_PATH);
        int estimatedColumn = header.indexOf(ESTIMATED_TIME_SAVING);
        if (sourcePathColumn < 0 || estimatedColumn < 0) {
            return null;
        }

        Map<String, Long> secondsBySourcePath = new LinkedHashMap<>();
        for (String line : lines.subList(1, lines.size())) {
            if (line.isBlank()) {
                continue;
            }
            List<String> fields = parseCsvLine(line);
            if (fields == null) {
                return null;
            }
            String value = getOrNullStripped(fields, estimatedColumn);
            if (value == null || value.isBlank()) {
                continue;
            }
            String sourcePath = getOrNullStripped(fields, sourcePathColumn);
            if (sourcePath == null || sourcePath.isBlank()) {
                return null;
            }
            long rowSeconds;
            try {
                rowSeconds = Long.parseLong(value);
            } catch (ArithmeticException e) {
                return null;
            } catch (NumberFormatException e) {
                return null;
            }
            Long existing = secondsBySourcePath.get(sourcePath);
            secondsBySourcePath.put(
                    sourcePath, Math.max(existing != null ? existing : rowSeconds, rowSeconds));
        }

        long seconds = 0L;
        for (long value : secondsBySourcePath.values()) {
            try {
                seconds = Math.addExact(seconds, value);
            } catch (ArithmeticException e) {
                return null;
            }
        }
        return Duration.ofSeconds(seconds);
    }

    private static @Nullable String getOrNullStripped(List<String> fields, int index) {
        if (index < 0 || index >= fields.size()) {
            return null;
        }
        return fields.get(index).strip();
    }

    private static @Nullable List<String> parseCsvLine(String line) {
        List<String> fields = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inQuotes = false;
        int index = 0;

        while (index < line.length()) {
            char ch = line.charAt(index);
            if (inQuotes) {
                if (ch == '"' && index + 1 < line.length() && line.charAt(index + 1) == '"') {
                    current.append('"');
                    index++;
                } else if (ch == '"') {
                    inQuotes = false;
                } else {
                    current.append(ch);
                }
            } else {
                switch (ch) {
                    case ',' -> {
                        fields.add(current.toString());
                        current.setLength(0);
                    }

                    case '"' -> inQuotes = true;

                    default -> current.append(ch);
                }
            }
            index++;
        }

        if (inQuotes) {
            return null;
        }
        fields.add(current.toString());
        return fields;
    }

    private static long safeModifiedMillis(Path path) {
        try {
            return Files.getLastModifiedTime(path).toMillis();
        } catch (Exception e) {
            return 0L;
        }
    }
}
